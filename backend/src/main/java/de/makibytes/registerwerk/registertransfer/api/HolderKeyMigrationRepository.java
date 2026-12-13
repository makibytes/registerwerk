package de.makibytes.registerwerk.registertransfer.api;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface HolderKeyMigrationRepository extends JpaRepository<HolderKeyMigration, UUID> {

    List<HolderKeyMigration> findByStatusInOrderByRequestedAtDesc(Collection<HolderKeyMigration.Status> statuses);

    List<HolderKeyMigration> findByLegalEntityIdOrderByRequestedAtDesc(UUID legalEntityId);

    List<HolderKeyMigration> findAllByOrderByRequestedAtDesc();

    @Query("SELECT COUNT(m) > 0 FROM HolderKeyMigration m WHERE m.status IN :open "
            + "AND (LOWER(m.oldWalletAddress) IN :wallets OR LOWER(m.newWalletAddress) IN :wallets)")
    boolean existsOpenFor(@Param("wallets") Collection<String> lowerCaseWallets,
                          @Param("open") Collection<HolderKeyMigration.Status> open);
}
