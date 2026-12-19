package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyRegistry;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.VerifyingKey;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Provider;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Real keys held in memory, for tests of everything that signs or verifies. */
final class TestKeys {

    private static final Provider BC = new BouncyCastleProvider();

    private TestKeys() {
    }

    static KeyPair generate(AlgorithmId algorithm) throws Exception {
        KeyPairGenerator generator = switch (algorithm) {
            case ECDSA_P256, ECDSA_P384 -> {
                KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                g.initialize(new ECGenParameterSpec(algorithm == AlgorithmId.ECDSA_P256 ? "secp256r1" : "secp384r1"));
                yield g;
            }
            case RSA_PKCS1_SHA256 -> {
                KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
                g.initialize(2048);
                yield g;
            }
            default -> "BC".equals(algorithm.jcaProvider())
                    ? KeyPairGenerator.getInstance(algorithm.jcaName(), BC)
                    : KeyPairGenerator.getInstance(algorithm.jcaName());
        };
        return generator.generateKeyPair();
    }

    /** One key of one algorithm that can both sign and be registered as a verifier. */
    static final class Pair implements SigningKey {
        final String kid;
        final AlgorithmId algorithm;
        final KeyPair keys;
        KeyState state = KeyState.ACTIVE;

        Pair(String kid, AlgorithmId algorithm) throws Exception {
            this.kid = kid;
            this.algorithm = algorithm;
            this.keys = generate(algorithm);
        }

        @Override
        public String kid() { return kid; }

        @Override
        public AlgorithmId algorithm() { return algorithm; }

        @Override
        public byte[] sign(byte[] message) {
            try {
                Signature signature = Jca.signature(algorithm);
                signature.initSign(keys.getPrivate());
                signature.update(message);
                return signature.sign();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        VerifyingKey verifying() {
            try {
                return new SoftwareVerifyingKey(kid, algorithm, state, keys.getPublic().getEncoded());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    static final class InMemoryRegistry implements KeyRegistry {
        private final Map<String, Pair> byKid = new HashMap<>();

        InMemoryRegistry add(Pair pair) {
            byKid.put(pair.kid, pair);
            return this;
        }

        Pair get(String kid) {
            return byKid.get(kid);
        }

        @Override
        public Optional<SigningKey> activeSigningKey(CryptoPurpose purpose, AlgorithmId algorithm) {
            return byKid.values().stream()
                    .filter(p -> p.algorithm == algorithm && p.state == KeyState.ACTIVE)
                    .map(p -> (SigningKey) p).findFirst();
        }

        @Override
        public Optional<VerifyingKey> verifyingKey(CryptoPurpose purpose, String kid) {
            return Optional.ofNullable(byKid.get(kid)).map(Pair::verifying);
        }

        @Override
        public java.util.List<VerifyingKey> verifyingKeys(CryptoPurpose purpose, AlgorithmId algorithm) {
            return byKid.values().stream().filter(p -> p.algorithm == algorithm && p.state.canVerify())
                    .map(Pair::verifying).toList();
        }
    }
}
