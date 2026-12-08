package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.ContentDigest;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.DigestService;
import org.springframework.stereotype.Service;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

@Service
class JcaDigestService implements DigestService {

    private final CryptoPolicy policy;
    private final CryptoMetrics metrics;

    JcaDigestService(CryptoPolicy policy, CryptoMetrics metrics) {
        this.policy = policy;
        this.metrics = metrics;
    }

    @Override
    public AlgorithmId algorithm(CryptoPurpose purpose) {
        AlgorithmId algorithm = policy.purpose(purpose).produce().get(0);
        if (!policy.state(algorithm).canProduce()) {
            throw new CryptoException(purpose + ": " + algorithm + " is declared BROKEN and cannot make new digests");
        }
        return algorithm;
    }

    @Override
    public ContentDigest digest(CryptoPurpose purpose, byte[] data) {
        AlgorithmId algorithm = algorithm(purpose);
        metrics.used(purpose, algorithm, "digest");
        return new ContentDigest(algorithm, compute(algorithm, data));
    }

    @Override
    public byte[] hash(CryptoPurpose purpose, byte[] data) {
        AlgorithmId algorithm = algorithm(purpose);
        metrics.used(purpose, algorithm, "digest");
        return compute(algorithm, data);
    }

    @Override
    public byte[] hashWith(AlgorithmId algorithm, byte[] data) {
        if (algorithm.kind() != AlgorithmId.Kind.DIGEST) {
            throw new CryptoException(algorithm + " is not a digest algorithm");
        }
        return compute(algorithm, data);
    }

    @Override
    public Hasher hasher(CryptoPurpose purpose) {
        AlgorithmId algorithm = algorithm(purpose);
        metrics.used(purpose, algorithm, "digest");
        MessageDigest md = newDigest(algorithm);
        return new Hasher() {
            @Override
            public Hasher update(byte[] data) {
                md.update(data);
                return this;
            }

            @Override
            public Hasher update(byte[] data, int offset, int length) {
                md.update(data, offset, length);
                return this;
            }

            @Override
            public ContentDigest finish() {
                return new ContentDigest(algorithm, md.digest());
            }
        };
    }

    @Override
    public Match matches(CryptoPurpose purpose, byte[] data, String stored) {
        ContentDigest parsed = ContentDigest.parse(stored).orElse(null);
        if (parsed == null || !acceptedFor(purpose, parsed.algorithm())) {
            return Match.ALGORITHM_NOT_ACCEPTED;
        }
        metrics.used(purpose, parsed.algorithm(), "digest-verify");
        boolean same = MessageDigest.isEqual(compute(parsed.algorithm(), data), parsed.value());
        if (!same) {
            return Match.MISMATCH;
        }
        return parsed.legacyFormat() ? Match.MATCH_LEGACY_FORMAT : Match.MATCH;
    }

    private boolean acceptedFor(CryptoPurpose purpose, AlgorithmId algorithm) {
        return policy.state(algorithm) != AlgorithmState.BROKEN
                && policy.purpose(purpose).accepts(List.of(algorithm));
    }

    private static byte[] compute(AlgorithmId algorithm, byte[] data) {
        return newDigest(algorithm).digest(data);
    }

    private static MessageDigest newDigest(AlgorithmId algorithm) {
        if (algorithm.jcaName() == null) {
            throw new CryptoException("The software backend does not implement " + algorithm);
        }
        try {
            return MessageDigest.getInstance(algorithm.jcaName());
        } catch (NoSuchAlgorithmException e) {
            throw new CryptoException("No JCA implementation of " + algorithm + " (" + algorithm.jcaName() + ")", e);
        }
    }
}
