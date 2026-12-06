package de.makibytes.registerwerk.crypto.api;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CryptoKeyRepository extends JpaRepository<CryptoKey, UUID> {

    Optional<CryptoKey> findByKid(String kid);

    Optional<CryptoKey> findByPurposeAndAlgorithmAndState(String purpose, String algorithm, KeyState state);

    List<CryptoKey> findAllByOrderByCreatedAtDesc();

    List<CryptoKey> findAllByPurposeAndAlgorithmOrderByCreatedAtDesc(String purpose, String algorithm);
}
