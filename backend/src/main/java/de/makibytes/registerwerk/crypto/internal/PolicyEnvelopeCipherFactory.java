package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.EnvelopeCipher;
import de.makibytes.registerwerk.crypto.api.EnvelopeCipherFactory;
import de.makibytes.registerwerk.crypto.api.KeyWrapper;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
class PolicyEnvelopeCipherFactory implements EnvelopeCipherFactory {

    private final CryptoPolicy policy;
    private final EnvelopeCipher.Format writeFormat;
    private final CryptoMetrics metrics;

    PolicyEnvelopeCipherFactory(CryptoPolicy policy, CryptoProperties properties, CryptoMetrics metrics) {
        this.policy = policy;
        this.metrics = metrics;
        this.writeFormat = properties.envelopeFormat();
    }

    @Override
    public EnvelopeCipher forSecrets(KeyWrapper kek) {
        return new EnvelopeCipher(kek, () -> aead(CryptoPurpose.SECRET_AT_REST),
                algorithm -> accepts(CryptoPurpose.SECRET_AT_REST, algorithm), writeFormat);
    }

    @Override
    public AlgorithmId aead(CryptoPurpose purpose) {
        AlgorithmId algorithm = policy.purpose(purpose).produce().get(0);
        if (!policy.state(algorithm).canProduce()) {
            throw new CryptoException(purpose + ": " + algorithm + " is declared BROKEN and cannot encrypt new data");
        }
        metrics.used(purpose, algorithm, "aead");
        return algorithm;
    }

    /**
     * Reading is deliberately not refused for a BROKEN cipher: a broken AEAD means the data may have been read, not
     * that opening it does harm, and the operator needs to open it to re-encrypt under another cipher.
     */
    @Override
    public boolean accepts(CryptoPurpose purpose, AlgorithmId algorithm) {
        return policy.purpose(purpose).accepts(List.of(algorithm));
    }

    @Override
    public EnvelopeCipher.Format writeFormat() {
        return writeFormat;
    }
}
