package de.makibytes.registerwerk.registertransfer.api;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface HolderKeyMigrationItemRepository extends JpaRepository<HolderKeyMigrationItem, UUID> {

    List<HolderKeyMigrationItem> findByMigrationId(UUID migrationId);

    /**
     * Takes an item for a submission, so that two concurrent executions cannot both send it.
     *
     * @return 1 when this caller has it
     */
    @Modifying
    @Query("UPDATE HolderKeyMigrationItem i SET i.status = de.makibytes.registerwerk.registertransfer.api."
            + "HolderKeyMigrationItem.Status.SUBMITTED, i.transferTxId = null, i.txHash = null WHERE i.id = :id "
            + "AND i.status = :from")
    int claim(@Param("id") UUID id, @Param("from") HolderKeyMigrationItem.Status from);

    /** Every completed wallet change of an asset as {@code [oldWallet, newWallet]}, oldest first. */
    @Query("SELECT m.oldWalletAddress, m.newWalletAddress FROM HolderKeyMigration m WHERE m.status = "
            + "de.makibytes.registerwerk.registertransfer.api.HolderKeyMigration.Status.COMPLETED AND EXISTS "
            + "(SELECT 1 FROM HolderKeyMigrationItem i WHERE i.migrationId = m.id AND i.assetId = :assetId) "
            + "ORDER BY m.completedAt")
    List<Object[]> completedWalletChanges(@Param("assetId") UUID assetId);
}
