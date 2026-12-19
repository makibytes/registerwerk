package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.MacService;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.List;

@Service
class JcaMacService implements MacService {

    private final CryptoPolicy policy;
    private final CryptoMetrics metrics;

    JcaMacService(CryptoPolicy policy, CryptoMetrics metrics) {
        this.policy = policy;
        this.metrics = metrics;
    }

    @Override
    public AlgorithmId algorithm(CryptoPurpose purpose) {
        AlgorithmId algorithm = policy.purpose(purpose).produce().get(0);
        if (!policy.state(algorithm).canProduce()) {
            throw new CryptoException(purpose + ": " + algorithm + " is declared BROKEN and cannot make new tags");
        }
        return algorithm;
    }

    @Override
    public byte[] mac(CryptoPurpose purpose, byte[] key, byte[] data) {
        AlgorithmId algorithm = algorithm(purpose);
        metrics.used(purpose, algorithm, "mac");
        return compute(algorithm, key, data);
    }

    @Override
    public byte[] mac(CryptoPurpose purpose, AlgorithmId algorithm, byte[] key, byte[] data) {
        if (policy.state(algorithm) == AlgorithmState.BROKEN || !policy.purpose(purpose).accepts(List.of(algorithm))) {
            throw new CryptoException(purpose + " does not accept " + algorithm);
        }
        metrics.used(purpose, algorithm, "mac");
        return compute(algorithm, key, data);
    }

    @Override
    public boolean verify(CryptoPurpose purpose, AlgorithmId algorithm, byte[] key, byte[] data, byte[] tag) {
        if (policy.state(algorithm) == AlgorithmState.BROKEN || !policy.purpose(purpose).accepts(List.of(algorithm))) {
            return false;
        }
        metrics.used(purpose, algorithm, "mac-verify");
        return MessageDigest.isEqual(compute(algorithm, key, data), tag);
    }

    private static byte[] compute(AlgorithmId algorithm, byte[] key, byte[] data) {
        if (algorithm.kind() != AlgorithmId.Kind.MAC || algorithm.jcaName() == null) {
            throw new CryptoException(algorithm + " is not a MAC the software backend implements");
        }
        try {
            Mac mac = Mac.getInstance(algorithm.jcaName());
            mac.init(new SecretKeySpec(key, algorithm.jcaName()));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new CryptoException("MAC " + algorithm + " failed", e);
        }
    }
}
