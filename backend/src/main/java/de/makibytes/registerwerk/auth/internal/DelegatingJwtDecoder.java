package de.makibytes.registerwerk.auth.internal;

import java.text.ParseException;

import com.nimbusds.jose.JWSObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import de.makibytes.registerwerk.auth.api.TokenKeyRing;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Map;
import java.util.Optional;

/**
 * Routes a bearer token to the decoder that can actually verify it, based on the JWS
 * {@code alg} header: {@code HS512} means Registerwerk minted it locally, anything else means
 * it came from the OIDC issuer and must be checked against the JWKS.
 *
 * <p><strong>Why this exists.</strong> Both portals hit the same URLs
 * ({@code /api/v1/wallets}, {@code /api/v1/holder-blocks}, …), so path-scoped
 * {@code SecurityFilterChain}s cannot separate them. With only one decoder bean, turning on
 * Entra sign-in made the operator portal — which keeps built-in HS512 login and local TOTP
 * step-up — completely unusable, and made every self-minted step-up token unverifiable.
 *
 * <p><strong>Why routing on {@code alg} is safe.</strong> The header is unauthenticated input,
 * so it must not be trusted for anything but decoder <em>selection</em>. It isn't: each branch
 * then performs full signature and claim validation. An attacker who flips {@code alg} to
 * {@code RS256} merely gets their token checked against the tenant's JWKS, where it fails. The
 * one genuine risk is cross-acceptance — a token intended for one branch being honoured by the
 * other — which is why both decoders are issuer-pinned and the Entra branch is also
 * audience-pinned. See {@link JwtDecoderFactory}.
 */
class DelegatingJwtDecoder implements JwtDecoder {

    private static final Logger log = LoggerFactory.getLogger(DelegatingJwtDecoder.class);

    private static final String HS512 = "HS512";

    /**
     * The JWS algorithms that map to an entry of the algorithm registry. A token signed with an algorithm the policy
     * declares {@code BROKEN} is refused before any decoder runs: that is the emergency switch for sign-in
     * ({@code registerwerk.crypto.algorithm-states.rsa-pkcs1-sha256=broken} stops accepting RS256 tokens from the
     * identity provider). Algorithms that are not listed are left to the decoders, as before.
     */
    static final Map<String, AlgorithmId> REGISTERED = Map.of(
            "HS512", AlgorithmId.HMAC_SHA512,
            "RS256", AlgorithmId.RSA_PKCS1_SHA256,
            "ES256", AlgorithmId.ECDSA_P256,
            "ES384", AlgorithmId.ECDSA_P384,
            "EdDSA", AlgorithmId.ED25519);

    private final JwtDecoder localDecoder;
    private final JwtDecoder issuerDecoder;
    private final CryptoPolicy policy;
    private final TokenKeyRing ring;
    private final MeterRegistry meters;

    /**
     * @param localDecoder  HS512 decoder for locally minted session, impersonation and
     *                      step-up tokens; never null
     * @param issuerDecoder JWKS decoder for the configured OIDC issuer, or null when no
     *                      issuer is configured (local-only deployment)
     */
    DelegatingJwtDecoder(JwtDecoder localDecoder, JwtDecoder issuerDecoder) {
        this(localDecoder, issuerDecoder, null, null, null);
    }

    /**
     * @param policy the crypto policy whose {@code BROKEN} states refuse tokens; null checks nothing
     * @param ring   the local key ring, to tell tokens signed with a verify-only secret apart; may be null
     * @param meters where {@code registerwerk_auth_token_verifications_total} is counted; may be null
     */
    DelegatingJwtDecoder(JwtDecoder localDecoder, JwtDecoder issuerDecoder, CryptoPolicy policy, TokenKeyRing ring,
                         MeterRegistry meters) {
        this.localDecoder = localDecoder;
        this.issuerDecoder = issuerDecoder;
        this.policy = policy;
        this.ring = ring;
        this.meters = meters;
    }

    @Override
    public Jwt decode(String token) throws JwtException {
        String algorithm;
        String kid;
        try {
            var header = JWSObject.parse(token).getHeader();
            algorithm = header.getAlgorithm().getName();
            kid = header.getKeyID();
        } catch (ParseException | IllegalArgumentException | NullPointerException e) {
            // Malformed, or not a JWS at all. Hand it to the local decoder so the caller gets
            // the same error they would have got before this class existed.
            return localDecoder.decode(token);
        }
        refuseBroken(algorithm);

        if (HS512.equals(algorithm)) {
            Jwt jwt = localDecoder.decode(token);
            count(localSource(kid));
            return jwt;
        }
        if (issuerDecoder == null) {
            log.debug("Rejecting {} token: no OIDC issuer configured (JWT_ISSUER_URI is blank)", algorithm);
            throw new BadJwtException(
                    "Token is signed with " + algorithm + " but no OIDC issuer is configured.");
        }
        Jwt jwt = issuerDecoder.decode(token);
        count("oidc");
        return jwt;
    }

    private String localSource(String kid) {
        if (ring != null && ring.isVerifyOnly(kid)) {
            return "local-previous-key";
        }
        return kid == null ? "local-no-kid" : "local";
    }

    private void refuseBroken(String jwsAlgorithm) {
        if (policy == null) {
            return;
        }
        Optional.ofNullable(REGISTERED.get(jwsAlgorithm)).filter(a -> policy.state(a) == AlgorithmState.BROKEN)
                .ifPresent(a -> {
                    throw new BadJwtException("Tokens signed with " + jwsAlgorithm + " are refused: the crypto policy "
                            + "declares " + a.id() + " broken.");
                });
    }

    /**
     * Counted by where the key came from, so an operator can see when no token signed with the previous secret
     * arrives any more ({@code local-previous-key} stays at zero) and the secret can leave
     * {@code JWT_PREVIOUS_SECRETS}; {@code local-no-kid} are tokens from before key ids existed.
     */
    private void count(String source) {
        if (meters != null) {
            meters.counter("registerwerk_auth_token_verifications_total", "source", source).increment();
        }
    }
}
