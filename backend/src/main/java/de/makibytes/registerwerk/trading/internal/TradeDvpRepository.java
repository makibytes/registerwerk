package de.makibytes.registerwerk.trading.internal;

import de.makibytes.registerwerk.trading.api.SettlementStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface TradeDvpRepository extends JpaRepository<TradeDvp, UUID> {

    @Query("select d.executionId from TradeDvp d where d.chainClosed = false")
    List<UUID> findOpenExecutionIds();

    /** The companies a delivery of this asset to this wallet was agreed with. */
    @Query("select distinct e.buyerEntityId from TradeExecution e, TradeDvp d where d.executionId = e.id "
            + "and e.assetId = :assetId and d.buyerWallet = :wallet and e.settlementStatus in :statuses")
    List<UUID> findBuyersOfDelivery(@Param("assetId") UUID assetId, @Param("wallet") String wallet,
                                    @Param("statuses") Collection<SettlementStatus> statuses);
}
