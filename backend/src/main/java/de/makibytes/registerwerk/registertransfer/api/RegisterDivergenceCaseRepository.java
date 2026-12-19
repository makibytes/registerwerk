package de.makibytes.registerwerk.registertransfer.api;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface RegisterDivergenceCaseRepository extends JpaRepository<RegisterDivergenceCase, UUID> {

    List<RegisterDivergenceCase> findByStatusOrderByOpenedAtDesc(RegisterDivergenceCase.Status status);

    List<RegisterDivergenceCase> findAllByOrderByOpenedAtDesc();

    long countByStatus(RegisterDivergenceCase.Status status);

    boolean existsByDeploymentIdAndStatus(UUID deploymentId, RegisterDivergenceCase.Status status);

    @Query("SELECT COUNT(c) > 0 FROM RegisterDivergenceCase c WHERE c.deploymentId = :deploymentId "
            + "AND c.txHash = :txHash AND c.logIndex = :logIndex AND LOWER(c.fromAddress) = LOWER(:from)")
    boolean isKnown(@Param("deploymentId") UUID deploymentId, @Param("txHash") String txHash,
                    @Param("logIndex") int logIndex, @Param("from") String from);
}
