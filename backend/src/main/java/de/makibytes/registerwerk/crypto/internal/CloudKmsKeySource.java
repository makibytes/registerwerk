package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.SigningKeySource;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Signing keys held by a cloud KMS, for any signature purpose of the key registry. The key is made in the KMS (by the
 * operator's infrastructure code, so the backend never needs the right to create keys) and registered with its
 * reference; every signature is made there.
 *
 * <p>Before a key signs, the KMS is asked what kind of key the reference names, once per reference (a KMS key's type
 * never changes): a reference that names a key of another algorithm than the registered one is refused instead of
 * producing signatures nobody can verify. These sources come before the audit module's configured providers of the same
 * name, which can only open the two keys they are configured with.
 */
abstract class CloudKmsKeySource implements SigningKeySource {

    /** What the KMS reports about a key: the algorithm it signs with, and its public key as SubjectPublicKeyInfo. */
    record Remote(AlgorithmId algorithm, byte[] spki) {
    }

    private final Map<String, Remote> described = new ConcurrentHashMap<>();

    /** The provider name a registry row carries for keys of this KMS. */
    abstract String provider();

    /** Asks the KMS about the key; refuses a malformed reference and a key this source does not sign with. */
    abstract Remote fetch(String keyRef);

    /** Signs {@code message} (the message itself, not a digest) with the key; the result is the algorithm's standard encoding. */
    abstract byte[] sign(String keyRef, Remote remote, byte[] message);

    @Override
    public boolean supports(String provider) {
        return provider().equals(provider);
    }

    Remote describe(String keyRef) {
        Remote known = described.get(keyRef);
        if (known != null) {
            return known;
        }
        Remote fetched = fetch(keyRef);
        described.putIfAbsent(keyRef, fetched);
        return fetched;
    }

    /** Same algorithm and same key bits; tolerant of encodings that differ only in how they write the parameters. */
    static boolean samePublicKey(byte[] a, byte[] b) {
        SubjectPublicKeyInfo first = SubjectPublicKeyInfo.getInstance(a);
        SubjectPublicKeyInfo second = SubjectPublicKeyInfo.getInstance(b);
        return first.getAlgorithm().getAlgorithm().equals(second.getAlgorithm().getAlgorithm())
                && Arrays.equals(first.getPublicKeyData().getBytes(), second.getPublicKeyData().getBytes());
    }

    @Override
    public SigningKey open(String kid, AlgorithmId algorithm, String keyRef) {
        Remote remote = describe(keyRef);
        if (remote.algorithm() != algorithm) {
            throw new CryptoException(provider() + " key " + keyRef + " is a " + remote.algorithm().id()
                    + " key, but key " + kid + " is registered as " + algorithm.id());
        }
        return new SigningKey() {
            @Override
            public String kid() {
                return kid;
            }

            @Override
            public AlgorithmId algorithm() {
                return algorithm;
            }

            @Override
            public byte[] sign(byte[] message) {
                return CloudKmsKeySource.this.sign(keyRef, remote, message);
            }
        };
    }
}
