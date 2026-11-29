package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.api.SigningKeyProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;

/**
 * Combines an Ed25519 and an ML-DSA-65 signer. Verification runs locally with the JDK against the public
 * keys, so checking the whole chain never calls a KMS.
 */
abstract class HybridSigningKeyProvider implements SigningKeyProvider {

    private static final Logger log = LoggerFactory.getLogger(HybridSigningKeyProvider.class);

    private PublicKey ed25519;
    private PublicKey mlDsa65;
    private PublicKeys encoded;

    /** Sets the public keys (X.509 SubjectPublicKeyInfo); refuses keys of another algorithm. */
    protected final void usePublicKeys(byte[] ed25519Spki, byte[] mlDsa65Spki) {
        this.ed25519 = publicKey("Ed25519", ed25519Spki);
        this.mlDsa65 = publicKey("ML-DSA-65", mlDsa65Spki);
        this.encoded = new PublicKeys(ed25519Spki.clone(), mlDsa65Spki.clone());
    }

    private static PublicKey publicKey(String algorithm, byte[] spki) {
        try {
            return KeyFactory.getInstance(algorithm).generatePublic(new X509EncodedKeySpec(spki));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("The configured key is not an " + algorithm + " public key", e);
        }
    }

    protected abstract byte[] signEd25519(byte[] data);

    protected abstract byte[] signMlDsa65(byte[] data);

    @Override
    public final byte[] sign(byte[] data) {
        return HybridSignature.encode(signEd25519(data), signMlDsa65(data));
    }

    @Override
    public final PublicKeys publicKeys() {
        return encoded;
    }

    @Override
    public final boolean verify(byte[] data, byte[] signature) {
        return HybridSignature.parse(signature)
                .map(parts -> check("Ed25519", ed25519, data, parts.ed25519())
                        && check("ML-DSA-65", mlDsa65, data, parts.mlDsa65()))
                .orElse(false);
    }

    @Override
    public final boolean verifyEd25519(byte[] data, byte[] signature) {
        return check("Ed25519", ed25519, data, signature);
    }

    private static boolean check(String algorithm, PublicKey key, byte[] data, byte[] signature) {
        try {
            Signature verifier = Signature.getInstance(algorithm);
            verifier.initVerify(key);
            verifier.update(data);
            return verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            log.error("{} signature verification failed: {}", algorithm, e.getMessage());
            return false;
        }
    }
}
