package de.makibytes.registerwerk.auth.api;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.OctetSequenceKey;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The HS512 secrets Registerwerk's own tokens (session, impersonation, step-up, dual-control) are signed with: one
 * <em>active</em> secret that signs, and any number of <em>previous</em> secrets that only verify.
 *
 * <p>Every token names the secret that signed it in its {@code kid} header, so replacing {@code JWT_DEV_SECRET} does not
 * log everybody out: the old secret moves to {@code JWT_PREVIOUS_SECRETS} until the tokens it signed have expired
 * (token lifetime, 8 hours by default). Tokens minted before this existed carry no {@code kid}; they are checked against
 * every secret in the ring.
 *
 * <p>The {@code kid} is the RFC 7638 thumbprint of the key (shortened), so it follows the secret and never has to be
 * kept by hand: whichever role a secret has, it has the same id. A thumbprint of a symmetric key is a hash of the
 * secret; that is acceptable for a secret of at least 64 random bytes and is why such a secret is required. The id
 * identifies a key, it is not a security decision, so it is derived here and not through the crypto policy: a policy
 * change must not make every token's {@code kid} unknown.
 */
public final class TokenKeyRing {

    /** HMAC-SHA-512 needs a key at least as long as its output (RFC 7518 §3.2). */
    public static final int MIN_SECRET_BYTES = 64;
    /** More than a couple of previous secrets means rotations are not being finished. */
    public static final int MAX_PREVIOUS_SECRETS = 4;
    private static final int KID_LENGTH = 16;

    /** One secret and its identifier. */
    public record Entry(String kid, byte[] secret, boolean active) {
        public Entry {
            secret = secret.clone();
        }

        @Override
        public byte[] secret() {
            return secret.clone();
        }

        OctetSequenceKey jwk() {
            return new OctetSequenceKey.Builder(secret).keyID(kid).build();
        }
    }

    private final List<Entry> entries;

    private TokenKeyRing(List<Entry> entries) {
        this.entries = Collections.unmodifiableList(entries);
    }

    public static TokenKeyRing from(RegisterwerkAuthProperties props) {
        return of(props.getDevSecret(), props.getPreviousSecrets());
    }

    /**
     * @param activeSecret    signs new tokens ({@code JWT_DEV_SECRET})
     * @param previousSecrets verify only ({@code JWT_PREVIOUS_SECRETS}); blank entries are ignored
     * @throws IllegalStateException when a secret is too short or the same secret is listed twice
     */
    public static TokenKeyRing of(String activeSecret, List<String> previousSecrets) {
        List<Entry> entries = new ArrayList<>();
        Set<String> kids = new LinkedHashSet<>();
        entries.add(entry("JWT_DEV_SECRET", activeSecret, true, kids));
        int index = 0;
        for (String previous : previousSecrets == null ? List.<String>of() : previousSecrets) {
            if (previous == null || previous.isBlank()) {
                continue;
            }
            entries.add(entry("JWT_PREVIOUS_SECRETS[" + index + "]", previous.trim(), false, kids));
            index++;
        }
        if (index > MAX_PREVIOUS_SECRETS) {
            throw new IllegalStateException("JWT_PREVIOUS_SECRETS lists " + index + " secrets; at most "
                    + MAX_PREVIOUS_SECRETS + " are kept. Drop the ones whose tokens have expired.");
        }
        return new TokenKeyRing(entries);
    }

    private static Entry entry(String source, String secret, boolean active, Set<String> kids) {
        byte[] bytes = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(source + " must be at least " + MIN_SECRET_BYTES + " bytes (it is "
                    + bytes.length + "): it is an HS512 key of the tokens Registerwerk issues. Generate one with "
                    + "`openssl rand -base64 64 | tr -d '\\n'`.");
        }
        String kid = kidOf(bytes);
        if (!kids.add(kid)) {
            throw new IllegalStateException(source + " is the same secret as another entry of the key ring.");
        }
        return new Entry(kid, bytes, active);
    }

    /** The identifier a secret has in the {@code kid} header, whichever role it plays. */
    static String kidOf(byte[] secret) {
        try {
            return new OctetSequenceKey.Builder(secret).build().computeThumbprint().toString().substring(0, KID_LENGTH);
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot derive a key id", e);
        }
    }

    public Entry active() {
        return entries.get(0);
    }

    public String activeKid() {
        return active().kid();
    }

    /** Active key first, then the verify-only ones. */
    public List<Entry> entries() {
        return entries;
    }

    public boolean isVerifyOnly(String kid) {
        return entries.stream().anyMatch(e -> !e.active() && e.kid().equals(kid));
    }

    /** What verifies: every secret of the ring. */
    public JWKSet verificationKeys() {
        return new JWKSet(entries.stream().map(Entry::jwk).map(k -> (com.nimbusds.jose.jwk.JWK) k).toList());
    }

    /** What signs: the active secret only. */
    public JWKSet signingKeys() {
        return new JWKSet(active().jwk());
    }
}
