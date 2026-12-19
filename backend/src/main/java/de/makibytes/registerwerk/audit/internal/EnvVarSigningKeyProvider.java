package de.makibytes.registerwerk.audit.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.time.Instant;

/**
 * Development and test signing keys derived from an environment-configured seed, so a restart does not
 * orphan earlier signatures. Not an external anchor: whoever reads the seed can sign. Production uses
 * {@link GcpKmsSigningKeyProvider} or {@link AwsKmsSigningKeyProvider}.
 */
@Component
@ConditionalOnProperty(name = "registerwerk.audit.signing.provider", havingValue = "ENV_VAR")
class EnvVarSigningKeyProvider extends HybridSigningKeyProvider {

    private static final Logger log = LoggerFactory.getLogger(EnvVarSigningKeyProvider.class);

    private final PrivateKey ed25519;
    private final PrivateKey mlDsa65;
    private final Instant loadedAt = Instant.now();

    EnvVarSigningKeyProvider(@Value("${registerwerk.audit.signing.seed:}") String seed) {
        if (seed == null || seed.isBlank()) {
            log.warn("registerwerk.audit.signing.seed is not set; using ephemeral keys that will NOT survive a "
                    + "restart — every signed row will fail verification after the next restart.");
            seed = java.util.UUID.randomUUID().toString();
        }
        // The Ed25519 derivation is unchanged, so rows signed before hybrid signing keep verifying.
        KeyPair classical = derive("Ed25519", "SHA-256", seed);
        KeyPair postQuantum = derive("ML-DSA-65", "SHA-384", "ml-dsa-65|" + seed);
        this.ed25519 = classical.getPrivate();
        this.mlDsa65 = postQuantum.getPrivate();
        usePublicKeys(classical.getPublic().getEncoded(), postQuantum.getPublic().getEncoded());
        log.warn("Using seed-derived audit signing keys — for development and tests only.");
    }

    @Override
    public String name() {
        return "ENV_VAR_ED25519_ML_DSA_65";
    }

    @Override
    public boolean developmentOnly() {
        return true;
    }

    @Override
    protected byte[] signEd25519(byte[] data) {
        return sign("Ed25519", ed25519, data);
    }

    @Override
    protected byte[] signMlDsa65(byte[] data) {
        return sign("ML-DSA-65", mlDsa65, data);
    }

    @Override
    public Instant createdAt() {
        return loadedAt;
    }

    private static byte[] sign(String algorithm, PrivateKey key, byte[] data) {
        try {
            Signature signature = Signature.getInstance(algorithm);
            signature.initSign(key);
            signature.update(data);
            return signature.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(algorithm + " signing failed", e);
        }
    }

    /**
     * A reproducible key pair from the seed: the JDK has no "seed in, key pair out" API, so a generator is
     * fed by a SHA1PRNG seeded with the digest of the seed. The generator draws only from it.
     */
    private static KeyPair derive(String algorithm, String digest, String seed) {
        try {
            byte[] material = MessageDigest.getInstance(digest).digest(seed.getBytes(StandardCharsets.UTF_8));
            SecureRandom deterministic = SecureRandom.getInstance("SHA1PRNG");
            deterministic.setSeed(material);
            KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
            if (algorithm.equals("Ed25519")) {
                generator.initialize(java.security.spec.NamedParameterSpec.ED25519, deterministic);
            } else {
                generator.initialize(java.security.spec.NamedParameterSpec.ML_DSA_65, deterministic);
            }
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(algorithm + " key derivation failed", e);
        }
    }
}
