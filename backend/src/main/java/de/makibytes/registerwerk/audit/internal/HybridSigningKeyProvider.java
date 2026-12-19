package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.api.SigningKeyProvider;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.SigningKeySource;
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
abstract class HybridSigningKeyProvider implements SigningKeyProvider, SigningKeySource {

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

    @Override
    public boolean supports(String provider) {
        return custody().equals(provider);
    }

    /**
     * Opens the key a registry row names. This deployment holds the credentials for the keys it is configured with
     * only, so a row whose reference differs (a rotation not yet followed by a configuration change, or the reverse)
     * is refused with both references named, instead of signing with the wrong key.
     */
    @Override
    public SigningKey open(String kid, AlgorithmId algorithm, String keyRef) {
        String configured = switch (algorithm) {
            case ED25519 -> ed25519KeyReference();
            case ML_DSA_65 -> mlDsa65KeyReference();
            default -> throw new IllegalStateException(name() + " signs Ed25519 and ML-DSA-65 only, not " + algorithm);
        };
        if (!configured.equals(keyRef)) {
            throw new IllegalStateException("Key " + kid + " lives at '" + keyRef + "' but this deployment is configured "
                    + "with '" + configured + "'. Point registerwerk.audit.signing at the registered key, or register "
                    + "and activate the configured one.");
        }
        return new SigningKey() {
            @Override public String kid() { return kid; }
            @Override public AlgorithmId algorithm() { return algorithm; }
            @Override public byte[] sign(byte[] message) {
                return algorithm == AlgorithmId.ED25519 ? signEd25519(message) : signMlDsa65(message);
            }
        };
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
