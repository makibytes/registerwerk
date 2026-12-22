package de.makibytes.registerwerk.asset.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.api.AssetStatus;
import de.makibytes.registerwerk.connection.api.ConnectionGate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Open offerings")
class OfferingServiceTest {

    @Mock private AssetRepository assets;
    @Mock private ConnectionGate connections;
    @Mock private InvestorLimitService limits;
    @Mock private SubscriptionOrderService orders;

    private final UUID investor = UUID.randomUUID();
    private final UUID connectedIssuer = UUID.randomUUID();
    private final UUID otherIssuer = UUID.randomUUID();

    private static Asset asset(UUID issuer, String name) {
        Asset a = new Asset();
        a.setId(UUID.randomUUID());
        a.setIssuerId(issuer);
        a.setName(name);
        return a;
    }

    @Test
    @DisplayName("only assets of connected issuers, by name, with the wallets an order may name")
    void listsOnlyConnectedIssuers() {
        Asset zeta = asset(connectedIssuer, "zeta bond");
        Asset alpha = asset(connectedIssuer, "Alpha bond");
        Asset hidden = asset(otherIssuer, "Hidden bond");
        Asset own = asset(investor, "Own bond");
        when(assets.findByStatusIn(SubscriptionOrderService.ORDERABLE_STATUSES))
                .thenReturn(List.of(zeta, hidden, own, alpha));
        when(connections.isAccepted(connectedIssuer, investor)).thenReturn(true);
        when(connections.isAccepted(otherIssuer, investor)).thenReturn(false);
        when(limits.effectiveMinInvestment(alpha, investor)).thenReturn(BigDecimal.TEN);
        when(orders.settlementWallets(alpha.getId(), investor)).thenReturn(List.of("0xabc"));

        var offerings = new OfferingService(assets, connections, limits, orders).openFor(investor);

        assertThat(offerings).extracting(OfferingService.Offering::asset).containsExactly(alpha, zeta);
        assertThat(offerings.getFirst().minInvestment()).isEqualByComparingTo("10");
        assertThat(offerings.getFirst().wallets()).containsExactly("0xabc");
    }

    @Test
    @DisplayName("a caller without a company sees nothing")
    void noCompanyNoOfferings() {
        assertThat(new OfferingService(assets, connections, limits, orders).openFor(null)).isEmpty();
        verifyNoInteractions(assets, connections);
    }

    @Test
    @DisplayName("approved and issued assets are the ones open for orders")
    void orderableStatuses() {
        assertThat(SubscriptionOrderService.ORDERABLE_STATUSES)
                .containsExactlyInAnyOrder(AssetStatus.APPROVED, AssetStatus.ISSUED);
    }
}
