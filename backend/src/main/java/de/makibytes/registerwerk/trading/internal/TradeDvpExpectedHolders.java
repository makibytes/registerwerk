package de.makibytes.registerwerk.trading.internal;

import de.makibytes.registerwerk.indexer.api.ExpectedHolderProvider;
import de.makibytes.registerwerk.trading.api.SettlementStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The buyer of a delivery versus payment is the holder of the wallet the units are delivered to. */
@Component
class TradeDvpExpectedHolders implements ExpectedHolderProvider {

    // PAYMENT_LOCKED too: the holder sync can see the delivery before the trade watcher does.
    private static final List<SettlementStatus> DELIVERY_DUE_OR_DONE =
            List.of(SettlementStatus.PAYMENT_LOCKED, SettlementStatus.SETTLED);

    private final TradeDvpRepository dvpRepository;

    TradeDvpExpectedHolders(TradeDvpRepository dvpRepository) {
        this.dvpRepository = dvpRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UUID> investorFor(UUID assetId, String walletAddress) {
        List<UUID> buyers = dvpRepository.findBuyersOfDelivery(assetId, walletAddress, DELIVERY_DUE_OR_DONE);
        // Two companies claiming one wallet is for the operator to sort out, not for a guess.
        return buyers.size() == 1 ? Optional.of(buyers.getFirst()) : Optional.empty();
    }
}
