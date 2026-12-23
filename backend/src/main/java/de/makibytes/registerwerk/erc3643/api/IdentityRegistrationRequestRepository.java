package de.makibytes.registerwerk.erc3643.api;

import de.makibytes.registerwerk.erc3643.api.IdentityRegistrationRequest.Status;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface IdentityRegistrationRequestRepository extends JpaRepository<IdentityRegistrationRequest, UUID> {

    List<IdentityRegistrationRequest> findByEntityIdOrderByRequestedAtDesc(UUID entityId);

    List<IdentityRegistrationRequest> findByEntityIdAndDeploymentIdOrderByRequestedAtDesc(
            UUID entityId, UUID deploymentId);

    List<IdentityRegistrationRequest> findByDeploymentIdAndWalletAddressAndStatus(
            UUID deploymentId, String walletAddress, Status status);

    boolean existsByEntityIdAndDeploymentIdAndWalletAddressAndStatus(
            UUID entityId, UUID deploymentId, String walletAddress, Status status);

    long countByEntityIdAndStatus(UUID entityId, Status status);

    Page<IdentityRegistrationRequest> findByStatus(Status status, Pageable pageable);
}
