package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyAdmin;
import de.makibytes.registerwerk.crypto.api.CryptoKeyGeneration;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Generates a key pair in a custody and registers it. The checks registration would make run first, so a request
 * that cannot be registered never leaves an object on the token; if registration still fails, the new objects are
 * removed again.
 */
@Service
class CryptoKeyGenerationService implements CryptoKeyGeneration {

    private static final Logger log = LoggerFactory.getLogger(CryptoKeyGenerationService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final List<KeyCustody> custodies;
    private final CryptoKeyAdmin admin;
    private final CryptoKeyRepository repository;

    CryptoKeyGenerationService(List<KeyCustody> custodies, CryptoKeyAdmin admin, CryptoKeyRepository repository) {
        this.custodies = custodies;
        this.admin = admin;
        this.repository = repository;
    }

    @Override
    public List<String> providers() {
        return custodies.stream().map(KeyCustody::provider).sorted().toList();
    }

    @Override
    public CryptoKey generate(String kid, CryptoPurpose purpose, AlgorithmId algorithm, String provider, UUID actorId,
                              String actorRole) {
        KeyCustody custody = custody(provider);
        if (algorithm.kind() != AlgorithmId.Kind.SIGNATURE || !algorithm.softwareSupported()) {
            throw new IllegalArgumentException(algorithm + " cannot be registered: only signature algorithms the "
                    + "software verifier implements");
        }
        if (purpose.kind() != AlgorithmId.Kind.SIGNATURE) {
            throw new IllegalArgumentException(purpose + " is not a signature purpose");
        }
        String effectiveKid = kid == null || kid.isBlank()
                ? purpose.id() + "-" + algorithm.id() + "-" + HexFormat.of().formatHex(randomBytes(6)) : kid.trim();
        if (!CryptoKeyService.KID.matcher(effectiveKid).matches()) {
            throw new IllegalArgumentException("A key id is 1 to 128 characters: letters, digits and . _ : -");
        }
        if (repository.findByKid(effectiveKid).isPresent()) {
            throw new InvalidStateTransitionException("A key with id " + effectiveKid + " is already registered");
        }
        KeyCustody.Generated generated = custody.generate(effectiveKid, algorithm);
        try {
            return admin.register(effectiveKid, purpose, algorithm, custody.provider(), generated.keyRef(),
                    generated.spki(), actorId, actorRole);
        } catch (RuntimeException e) {
            try {
                custody.discard(generated.keyRef());
            } catch (RuntimeException cleanup) {
                log.error("Generated key {} could not be registered and could not be removed from {}: {}",
                        generated.keyRef(), custody.provider(), cleanup.getMessage());
            }
            throw e;
        }
    }

    @Override
    public CustodyStatus status(String provider) {
        return custody(provider).status();
    }

    private KeyCustody custody(String provider) {
        String wanted = provider == null ? "" : provider.trim().toUpperCase(java.util.Locale.ROOT);
        return custodies.stream().filter(c -> c.provider().equals(wanted)).findFirst().orElseThrow(() ->
                new IllegalArgumentException("No custody '" + provider + "' can generate keys here; available: "
                        + providers()));
    }

    private static byte[] randomBytes(int n) {
        byte[] bytes = new byte[n];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
