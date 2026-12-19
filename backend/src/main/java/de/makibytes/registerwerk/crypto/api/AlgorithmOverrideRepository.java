package de.makibytes.registerwerk.crypto.api;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AlgorithmOverrideRepository extends JpaRepository<AlgorithmOverride, UUID> {

    /** The window that has not been revoked, whether or not it has run out (the unique index allows one). */
    Optional<AlgorithmOverride> findByAlgorithmAndRevokedAtIsNull(String algorithm);

    List<AlgorithmOverride> findByRevokedAtIsNullAndExpiresAtAfterOrderByGrantedAtDesc(Instant now);

    long countByRevokedAtIsNullAndExpiresAtAfter(Instant now);

    List<AlgorithmOverride> findTop50ByOrderByGrantedAtDesc();
}
