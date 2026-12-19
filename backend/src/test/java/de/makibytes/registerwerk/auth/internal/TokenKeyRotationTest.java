package de.makibytes.registerwerk.auth.internal;

import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.Payload;
import com.nimbusds.jwt.JWTClaimsSet;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import de.makibytes.registerwerk.auth.api.JwtMintingService;
import de.makibytes.registerwerk.auth.api.RegisterwerkAuthProperties;
import de.makibytes.registerwerk.auth.api.TokenKeyRing;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Token key ring - replacing JWT_DEV_SECRET without logging anybody out")
class TokenKeyRotationTest {

    private static final String OLD = "old-secret-for-the-token-key-ring-test-64-bytes-long-0123456789abcdef";
    private static final String NEW = "new-secret-for-the-token-key-ring-test-64-bytes-long-fedcba9876543210";
    private static final String OLDER = "older-secret-for-the-token-key-ring-test-64-bytes-long-0123456789abc";

    private final UUID userId = UUID.randomUUID();

    private JwtMintingService minter(String active, String... previous) {
        RegisterwerkAuthProperties props = new RegisterwerkAuthProperties();
        props.setDevSecret(active);
        props.setPreviousSecrets(List.of(previous));
        props.setTokenTtlSeconds(3600L);
        props.setAudience("");
        return new JwtMintingService(props);
    }

    private JwtDecoder decoder(String active, String... previous) {
        return JwtDecoderFactory.local(TokenKeyRing.of(active, List.of(previous)), "");
    }

    private AppUser user() {
        AppUser u = new AppUser();
        u.setId(userId);
        u.setEmail("unit@test.local");
        u.setFullName("Unit Test");
        u.setRoles(Set.of(AppUserRole.REGISTRY_ADMIN));
        return u;
    }

    private static String headerOf(String token, String field) throws Exception {
        String json = new String(Base64.getUrlDecoder().decode(token.split("\\.")[0]), StandardCharsets.UTF_8);
        var matcher = java.util.regex.Pattern.compile("\"" + field + "\":\"([^\"]*)\"").matcher(json);
        return matcher.find() ? matcher.group(1) : null;
    }

    @Test
    @DisplayName("every minted token names the key that signed it")
    void tokenCarriesKid() throws Exception {
        String token = minter(NEW, OLD).mint(user());

        assertThat(headerOf(token, "kid")).isEqualTo(TokenKeyRing.of(NEW, List.of(OLD)).activeKid()).hasSize(16);
        assertThat(headerOf(token, "alg")).isEqualTo("HS512");
    }

    @Test
    @DisplayName("a key's id follows the secret, not its role: it is the same before and after a rotation")
    void kidFollowsTheSecret() {
        TokenKeyRing before = TokenKeyRing.of(OLD, List.of());
        TokenKeyRing during = TokenKeyRing.of(NEW, List.of(OLD));

        assertThat(during.entries().get(1).kid()).isEqualTo(before.activeKid());
        assertThat(during.activeKid()).isNotEqualTo(before.activeKid());
        assertThat(during.isVerifyOnly(before.activeKid())).isTrue();
        assertThat(during.isVerifyOnly(during.activeKid())).isFalse();
    }

    @Test
    @DisplayName("a token signed before the rotation still verifies while its secret is in the ring - and stops when removed")
    void rotationKeepsSessions() {
        String signedBeforeRotation = minter(OLD).mint(user());

        assertThat(decoder(NEW, OLD).decode(signedBeforeRotation).getSubject()).isEqualTo(userId.toString());
        assertThatThrownBy(() -> decoder(NEW).decode(signedBeforeRotation)).isInstanceOf(JwtException.class);
    }

    @Test
    @DisplayName("new tokens are signed with the active secret only, never with a verify-only one")
    void previousSecretNeverSigns() {
        JwtMintingService rotated = minter(NEW, OLD);
        String token = rotated.mint(user());

        assertThat(decoder(NEW).decode(token).getSubject()).isEqualTo(userId.toString());
        assertThatThrownBy(() -> decoder(OLD).decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    @DisplayName("the two-step rollout works: nodes that only know the new secret as verify-only accept tokens from both sides")
    void twoStepRollout() {
        // Step 1: every node learns NEW as verify-only while OLD still signs.
        JwtMintingService step1 = minter(OLD, NEW);
        // Step 2: nodes switch, one by one; a node that is still on step 1 must accept what a switched one signs.
        JwtMintingService step2 = minter(NEW, OLD);

        assertThat(decoder(OLD, NEW).decode(step2.mint(user())).getSubject()).isEqualTo(userId.toString());
        assertThat(decoder(NEW, OLD).decode(step1.mint(user())).getSubject()).isEqualTo(userId.toString());
    }

    @Test
    @DisplayName("a token from before key ids existed carries no kid and is tried against every secret")
    void tokenWithoutKidStillVerifies() throws Exception {
        String legacy = signedWithoutKid(OLD);

        assertThat(decoder(NEW, OLD).decode(legacy).getSubject()).isEqualTo(userId.toString());
        assertThatThrownBy(() -> decoder(NEW, OLDER).decode(legacy)).isInstanceOf(JwtException.class);
    }

    @Test
    @DisplayName("a kid that names another secret of the ring is not enough: the signature must be that secret's")
    void wrongKidFails() throws Exception {
        TokenKeyRing ring = TokenKeyRing.of(NEW, List.of(OLD));
        String forged = signed(OLD, ring.activeKid());

        assertThatThrownBy(() -> JwtDecoderFactory.local(ring, "").decode(forged)).isInstanceOf(JwtException.class);
    }

    @Test
    @DisplayName("a token whose kid is unknown is refused")
    void unknownKidFails() throws Exception {
        assertThatThrownBy(() -> decoder(NEW, OLD).decode(signed(OLDER, "does-not-exist"))).isInstanceOf(JwtException.class);
    }

    @Test
    @DisplayName("every secret of the ring must be as strong as the active one, and none may appear twice")
    void ringIsValidated() {
        assertThatThrownBy(() -> TokenKeyRing.of(NEW, List.of("too-short"))).hasMessageContaining("JWT_PREVIOUS_SECRETS[0]")
                .hasMessageContaining("64 bytes");
        assertThatThrownBy(() -> TokenKeyRing.of("short", List.of())).hasMessageContaining("JWT_DEV_SECRET");
        assertThatThrownBy(() -> TokenKeyRing.of(NEW, List.of(NEW))).hasMessageContaining("same secret");
        assertThatThrownBy(() -> TokenKeyRing.of(NEW, List.of(OLD, OLDER, "a".repeat(70), "b".repeat(70), "c".repeat(70))))
                .hasMessageContaining("at most");
        assertThat(TokenKeyRing.of(NEW, java.util.Arrays.asList(" ", null, OLD)).entries()).hasSize(2);
    }

    @Test
    @DisplayName("previous secrets are read from a comma separated setting, ignoring blanks")
    void propertiesSplitAndTrim() {
        RegisterwerkAuthProperties props = new RegisterwerkAuthProperties();
        props.setPreviousSecrets(java.util.Arrays.asList(" " + OLD + " ", "", null));

        assertThat(props.getPreviousSecrets()).containsExactly(OLD);
    }

    @Test
    @DisplayName("tokens signed with a verify-only secret are counted, so an operator can tell when it may be removed")
    void verifyOnlyUseIsCounted() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        TokenKeyRing ring = TokenKeyRing.of(NEW, List.of(OLD));
        DelegatingJwtDecoder delegating = new DelegatingJwtDecoder(JwtDecoderFactory.local(ring, ""), null,
                mock(CryptoPolicy.class), ring, meters);

        delegating.decode(minter(NEW).mint(user()));
        delegating.decode(minter(OLD).mint(user()));
        delegating.decode(minter(OLD).mint(user()));

        assertThat(meters.counter("registerwerk_auth_token_verifications_total", "source", "local").count()).isEqualTo(1);
        assertThat(meters.counter("registerwerk_auth_token_verifications_total", "source", "local-previous-key").count()).isEqualTo(2);
    }

    @Test
    @DisplayName("the emergency switch: a broken algorithm's tokens are refused before any decoder looks at them")
    void brokenAlgorithmRefused() {
        CryptoPolicy policy = mock(CryptoPolicy.class);
        when(policy.state(AlgorithmId.RSA_PKCS1_SHA256)).thenReturn(AlgorithmState.BROKEN);
        when(policy.state(AlgorithmId.HMAC_SHA512)).thenReturn(AlgorithmState.ACCEPTED);
        JwtDecoder issuer = token -> {
            throw new AssertionError("the issuer decoder must not be reached");
        };
        TokenKeyRing ring = TokenKeyRing.of(NEW, List.of());
        DelegatingJwtDecoder delegating = new DelegatingJwtDecoder(JwtDecoderFactory.local(ring, ""), issuer, policy, ring, null);

        assertThatThrownBy(() -> delegating.decode(unsigned("RS256")))
                .isInstanceOf(JwtException.class).hasMessageContaining("rsa-pkcs1-sha256").hasMessageContaining("broken");
        assertThat(delegating.decode(minter(NEW).mint(user())).getSubject()).isEqualTo(userId.toString());

        when(policy.state(AlgorithmId.HMAC_SHA512)).thenReturn(AlgorithmState.BROKEN);
        assertThatThrownBy(() -> delegating.decode(minter(NEW).mint(user())))
                .isInstanceOf(JwtException.class).hasMessageContaining("hmac-sha512");
    }

    // ── helpers ─────────────────────────────────────────────────────────────────

    private String signed(String secret, String kid) throws Exception {
        return sign(secret, new JWSHeader.Builder(JWSAlgorithm.HS512).keyID(kid).build());
    }

    private String signedWithoutKid(String secret) throws Exception {
        return sign(secret, new JWSHeader.Builder(JWSAlgorithm.HS512).build());
    }

    private String sign(String secret, JWSHeader header) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(JwtMintingService.LOCAL_ISSUER).subject(userId.toString())
                .issueTime(new Date()).expirationTime(new Date(System.currentTimeMillis() + 3_600_000)).build();
        JWSObject object = new JWSObject(header, new Payload(claims.toJSONObject()));
        object.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return object.serialize();
    }

    private static String unsigned(String algorithm) {
        Base64.Encoder base64 = Base64.getUrlEncoder().withoutPadding();
        return base64.encodeToString(("{\"alg\":\"" + algorithm + "\",\"typ\":\"JWT\"}").getBytes(StandardCharsets.UTF_8))
                + "." + base64.encodeToString("{\"sub\":\"someone\"}".getBytes(StandardCharsets.UTF_8)) + ".AAAA";
    }
}
