package de.makibytes.registerwerk.chain.internal;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jose.proc.SecurityContext;
import de.makibytes.registerwerk.chain.api.ChaincacheCredentials;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Mints a short-lived HMAC bearer token (HS256 unless {@code registerwerk.chaincache.jwt-algorithm} says otherwise;
 * chaincache must be configured with the same algorithm) for chaincache's read APIs — the same
 * {@code NimbusJwtEncoder}/{@code JwsHeader}/{@code JwtClaimsSet} shape
 * {@code auth.api.JwtMintingService} already uses for Registerwerk's own tokens, but against a
 * <em>separate</em> signing key ({@code registerwerk.chaincache.jwt-secret}) — sharing
 * {@code JWT_DEV_SECRET} with chaincache would let anyone holding chaincache's secret forge a
 * Registerwerk operator token, and vice versa.
 *
 * <p>Deliberately stamps no {@code iss} claim: chaincache's {@code SecurityConfig} configures its
 * {@code NimbusJwtDecoder} with {@code withSecretKey(...).build()} — no issuer validator — so
 * adding one here would be asserting a contract chaincache doesn't actually check.
 * {@code roles: ["OPERATOR"]} maps to chaincache's {@code ROLE_OPERATOR} via its
 * {@code RolesClaimConverter} and satisfies every matcher this client touches
 * ({@code /api/**}, {@code /*}/api/**}, {@code /actuator/**}).
 */
@Component
class ChaincacheTokenFactory implements ChaincacheCredentials {

    private static final long TOKEN_TTL_SECONDS = 300;
    /** Re-minted once fewer than this many seconds remain — comfortably ahead of expiry so a
     *  request that's already in flight when the cached token is handed out never sees it lapse
     *  mid-request. */
    private static final long REFRESH_MARGIN_SECONDS = 60;

    private final NimbusJwtEncoder encoder;

    /** Null when {@code registerwerk.chaincache.jwt-secret} is unset — see {@link #bearerFor}. */
    private final AtomicReference<CachedToken> cached = new AtomicReference<>();

    private final MacAlgorithm algorithm;

    ChaincacheTokenFactory(@Value("${registerwerk.chaincache.jwt-secret:}") String secret,
                           @Value("${registerwerk.chaincache.jwt-algorithm:HS256}") String algorithm) {
        this.algorithm = algorithmNamed(algorithm);
        if (secret == null || secret.isBlank()) {
            this.encoder = null;
            return;
        }
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        int minimum = minimumKeyBytes(this.algorithm);
        if (key.length < minimum) {
            throw new IllegalStateException("registerwerk.chaincache.jwt-secret must be at least " + minimum
                    + " bytes for " + this.algorithm.getName() + " (it is " + key.length + ").");
        }
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<SecurityContext>(key));
    }

    /** The HMAC algorithms chaincache's decoder can be told to expect; a name outside them is a configuration error. */
    static MacAlgorithm algorithmNamed(String name) {
        String wanted = name == null || name.isBlank() ? "HS256" : name.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (wanted) {
            case "HS256" -> MacAlgorithm.HS256;
            case "HS384" -> MacAlgorithm.HS384;
            case "HS512" -> MacAlgorithm.HS512;
            default -> throw new IllegalStateException("registerwerk.chaincache.jwt-algorithm must be HS256, HS384 or "
                    + "HS512, not '" + name + "'.");
        };
    }

    /** RFC 7518 §3.2: an HMAC key must be at least as long as the hash output. */
    private static int minimumKeyBytes(MacAlgorithm algorithm) {
        return switch (algorithm) {
            case HS384 -> 48;
            case HS512 -> 64;
            default -> 32;
        };
    }

    @Override
    public Optional<String> bearerFor(String managementUrl) {
        if (encoder == null) {
            return Optional.empty();
        }
        CachedToken current = cached.get();
        Instant now = Instant.now();
        if (current != null && current.refreshAt().isAfter(now)) {
            return Optional.of(current.value());
        }
        String minted = mint(now);
        cached.set(new CachedToken(minted, now.plusSeconds(TOKEN_TTL_SECONDS - REFRESH_MARGIN_SECONDS)));
        return Optional.of(minted);
    }

    private String mint(Instant now) {
        JwsHeader header = JwsHeader.with(algorithm).build();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .subject("registerwerk")
                .claim("roles", List.of("OPERATOR"))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(TOKEN_TTL_SECONDS))
                .build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private record CachedToken(String value, Instant refreshAt) {}
}
