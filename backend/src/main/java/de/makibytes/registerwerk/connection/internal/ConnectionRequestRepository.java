package de.makibytes.registerwerk.connection.internal;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ConnectionRequestRepository extends JpaRepository<ConnectionRequest, UUID> {

    boolean existsByRequesterEntityIdAndTargetEntityIdAndStatusIn(
            UUID requesterEntityId, UUID targetEntityId, Collection<ConnectionStatus> statuses);

    /** The latest refusal by the investor after {@code since}. */
    Optional<ConnectionRequest> findFirstByRequesterEntityIdAndTargetEntityIdAndStatusInAndDecidedByEntityIdAndDecidedAtAfterOrderByDecidedAtDesc(
            UUID requesterEntityId, UUID targetEntityId, Collection<ConnectionStatus> statuses,
            UUID decidedByEntityId, Instant since);

    List<ConnectionRequest> findByRequesterEntityIdOrderByRequestedAtDesc(UUID requesterEntityId);

    List<ConnectionRequest> findByTargetEntityIdOrderByRequestedAtDesc(UUID targetEntityId);

    Page<ConnectionRequest> findAllByOrderByRequestedAtDesc(Pageable pageable);
}
