package de.makibytes.registerwerk.asset.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.connection.api.ConnectionGate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * What a company can subscribe to: assets open for subscription whose issuer it is connected with. Without
 * an accepted connection an issuer's offerings stay invisible.
 */
@Service
@Transactional(readOnly = true)
public class OfferingService {

    private final AssetRepository assets;
    private final ConnectionGate connections;
    private final InvestorLimitService limits;
    private final SubscriptionOrderService orders;

    OfferingService(AssetRepository assets, ConnectionGate connections, InvestorLimitService limits,
                    SubscriptionOrderService orders) {
        this.assets = assets;
        this.connections = connections;
        this.limits = limits;
        this.orders = orders;
    }

    /**
     * @param minInvestment the company's own minimum, or null when there is none
     * @param wallets       the wallets an order may name; empty until the company has bound one
     */
    public record Offering(Asset asset, BigDecimal minInvestment, List<String> wallets) {}

    public List<Offering> openFor(UUID investorEntityId) {
        if (investorEntityId == null) {
            return List.of();
        }
        return assets.findByStatusIn(SubscriptionOrderService.ORDERABLE_STATUSES).stream()
                .filter(asset -> !investorEntityId.equals(asset.getIssuerId()))
                .filter(asset -> connections.isAccepted(asset.getIssuerId(), investorEntityId))
                .sorted(Comparator.comparing(Asset::getName, String.CASE_INSENSITIVE_ORDER))
                .map(asset -> new Offering(asset,
                        limits.effectiveMinInvestment(asset, investorEntityId),
                        orders.settlementWallets(asset.getId(), investorEntityId)))
                .toList();
    }
}
