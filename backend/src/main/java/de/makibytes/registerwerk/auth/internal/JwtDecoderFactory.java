package de.makibytes.registerwerk.auth.internal;

import java.util.List;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.DefaultJOSEObjectTypeVerifier;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import de.makibytes.registerwerk.auth.api.JwtMintingService;
import de.makibytes.registerwerk.auth.api.RegisterwerkAuthProperties;
import de.makibytes.registerwerk.auth.api.TokenKeyRing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Builds the two decoders {@link DelegatingJwtDecoder} routes between, each pinned so that a
 * token accepted by one branch can never be accepted by the other.
 */
final class JwtDecoderFactory {

    private static final Logger log = LoggerFactory.getLogger(JwtDecoderFactory.class);

    private JwtDecoderFactory() {}

    /**
     * HS512 decoder for tokens this application minted itself.
     *
     * <p>Pinned to {@link JwtMintingService#LOCAL_ISSUER}. Without that pin, <em>any</em> HS512
     * token signed with {@code JWT_DEV_SECRET} would be accepted — including one an attacker
     * crafted after obtaining the secret from a lower environment, and including tokens minted
     * for a different purpose entirely. The issuer check costs nothing and turns the secret from
     * a universal forgery key into one scoped to this issuer.
     */
    static NimbusJwtDecoder local(String devSecret, String audience) {
        return local(TokenKeyRing.of(devSecret, List.of()), audience);
    }

    /**
     * The same decoder over a key ring: the token's {@code kid} picks the secret, so tokens signed with a previous
     * secret keep verifying while it is in the ring. A token without a {@code kid} (minted before key ids existed) is
     * tried against every secret. Only HS512 is selected, whatever the token claims.
     */
    static NimbusJwtDecoder local(TokenKeyRing ring, String audience) {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSTypeVerifier(new DefaultJOSEObjectTypeVerifier<>(JOSEObjectType.JWT, null));
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.HS512,
                new ImmutableJWKSet<>(ring.verificationKeys())));
        // Claims are validated by the validators below, as Spring's own builders do.
        processor.setJWTClaimsSetVerifier((claims, context) -> { });
        NimbusJwtDecoder decoder = new NimbusJwtDecoder(processor);
        decoder.setJwtValidator(withAudience(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(),
                new JwtIssuerValidator(JwtMintingService.LOCAL_ISSUER)), audience));
        return decoder;
    }

    /**
     * JWKS decoder for the configured OIDC issuer, with issuer, timestamp and — when configured
     * — audience validation.
     *
     * <p>The audience check is the important addition: Entra signs every token for a tenant with
     * the same keys, so without it an access token minted for <em>any other application</em> in
     * the tenant validates here and is accepted as a Registerwerk session.
     * {@code ProductionReadinessCheck} therefore requires a non-blank audience once Entra sign-in
     * is enabled; a blank one only logs a warning, so local experimentation still works.
     */
    static JwtDecoder issuerBacked(String issuerUri, RegisterwerkAuthProperties props) {
        NimbusJwtDecoder decoder = (NimbusJwtDecoder) JwtDecoders.fromIssuerLocation(issuerUri);
        OAuth2TokenValidator<Jwt> defaults = JwtValidators.createDefaultWithIssuer(issuerUri);
        String audience = props.getAudience();
        decoder.setJwtValidator(withAudience(defaults, audience));
        if (audience.isBlank()) {
            log.warn("JWT_AUDIENCE is not set — access tokens issued to any other application in "
                    + "the same tenant will be accepted by this API. Set JWT_AUDIENCE to the API "
                    + "app registration's client id or Application ID URI.");
        } else {
            log.info("JWT audience validation enabled for aud={}", audience);
        }
        return decoder;
    }

    static OAuth2TokenValidator<Jwt> withAudience(OAuth2TokenValidator<Jwt> base, String audience) {
        if (audience == null || audience.isBlank()) {
            return base;
        }
        OAuth2TokenValidator<Jwt> audienceValidator = new JwtClaimValidator<List<String>>(
                JwtClaimNames.AUD,
                aud -> aud != null && aud.contains(audience));
        return new DelegatingOAuth2TokenValidator<>(base, audienceValidator);
    }
}
