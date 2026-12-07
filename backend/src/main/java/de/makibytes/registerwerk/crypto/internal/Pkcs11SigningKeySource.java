package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKeyGeneration;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.SigningKeySource;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Keys of provider {@code PKCS11}: the key reference is an RFC 7512 URI, the private half stays in the token, and
 * every signature is made there. Verification never asks the token: the registry checks signatures against the
 * registered public key.
 */
@Component
class Pkcs11SigningKeySource implements SigningKeySource, KeyCustody {

    static final String PROVIDER = "PKCS11";

    private final Pkcs11Token token;

    Pkcs11SigningKeySource(Pkcs11Token token) {
        this.token = token;
    }

    @Override
    public boolean supports(String provider) {
        return PROVIDER.equals(provider);
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public SigningKey open(String kid, AlgorithmId algorithm, String keyRef) {
        Pkcs11Uri reference = Pkcs11Uri.parse(keyRef);
        token.requireKey(reference, algorithm);
        return new SigningKey() {
            @Override public String kid() { return kid; }
            @Override public AlgorithmId algorithm() { return algorithm; }
            @Override public byte[] sign(byte[] message) { return token.sign(reference, algorithm, message); }
        };
    }

    @Override
    public Generated generate(String label, AlgorithmId algorithm) {
        Pkcs11Token.Generated generated = token.generate(label, algorithm);
        return new Generated(generated.reference().format(), generated.spki());
    }

    @Override
    public void discard(String keyRef) {
        token.destroy(Pkcs11Uri.parse(keyRef));
    }

    @Override
    public CryptoKeyGeneration.CustodyStatus status() {
        Map<AlgorithmId, Pkcs11Mechanisms.Mechanism> mechanisms = new TreeMap<>(token.mechanisms().all());
        if (!token.enabled()) {
            return new CryptoKeyGeneration.CustodyStatus(PROVIDER, false, null, null, null,
                    supports(mechanisms, null), null);
        }
        try {
            Set<Long> available = token.supportedMechanisms();
            Cryptoki.TokenInfo info = token.info();
            return new CryptoKeyGeneration.CustodyStatus(PROVIDER, true, info.label(), info.manufacturer(), info.model(),
                    supports(mechanisms, available), null);
        } catch (RuntimeException e) {
            return new CryptoKeyGeneration.CustodyStatus(PROVIDER, true, null, null, null, supports(mechanisms, null),
                    e.getMessage());
        }
    }

    private static List<CryptoKeyGeneration.AlgorithmSupport> supports(Map<AlgorithmId, Pkcs11Mechanisms.Mechanism> all,
                                                                        Set<Long> available) {
        List<CryptoKeyGeneration.AlgorithmSupport> out = new ArrayList<>();
        all.forEach((algorithm, m) -> out.add(new CryptoKeyGeneration.AlgorithmSupport(algorithm.id(), hex(m.keyGen()),
                hex(m.sign()), available != null && available.contains(m.keyGen()) && available.contains(m.sign()))));
        return out;
    }

    private static String hex(long mechanism) {
        return "0x" + Long.toHexString(mechanism);
    }
}
