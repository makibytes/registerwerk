package de.makibytes.registerwerk.trading.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.payment.api.PaymentRail;
import de.makibytes.registerwerk.payment.api.PaymentRailChainAddress;
import de.makibytes.registerwerk.payment.api.PaymentRailChainAddressRepository;
import de.makibytes.registerwerk.payment.api.PaymentRailRepository;
import de.makibytes.registerwerk.payment.api.PaymentRailType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Which trades can settle delivery versus payment")
class TradeDvpPlannerTest {

    private static final String BOND_ADDRESS = "0xE7f1725E7734CE288F8367e1Bb143E90bb3F0512";
    private static final String CASH_ADDRESS = "0x9fE46736679d2D9a65F0992F2272dE9f3c7fa6e0";
    private static final String SETTLEMENT_ADDRESS = "0x5FbDB2315678afecb367f032d93F642f64180aa3";

    private final AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
    private final ChainConfigRepository chains = mock(ChainConfigRepository.class);
    private final PaymentRailRepository rails = mock(PaymentRailRepository.class);
    private final PaymentRailChainAddressRepository addresses = mock(PaymentRailChainAddressRepository.class);
    private final TradeDvpPlanner planner = new TradeDvpPlanner(deployments, chains, rails, addresses);

    private final UUID chainId = UUID.randomUUID();
    private final List<PaymentRail> enabled = new ArrayList<>();
    private Asset asset;
    private AssetDeployment deployment;

    @BeforeEach
    void setUp() {
        asset = new Asset();
        asset.setId(UUID.randomUUID());
        asset.setTokenStandard(TokenStandard.ERC20);

        deployment = new AssetDeployment();
        deployment.setDeploymentStatus(AssetDeployment.DeploymentStatus.CONFIRMED);
        deployment.setChainConfigId(chainId);
        deployment.setContractAddress(BOND_ADDRESS);
        deployment.setTokenDecimals(0);
        when(deployments.findByAssetId(asset.getId())).thenReturn(List.of(deployment));

        ChainConfig chain = new ChainConfig();
        ReflectionTestUtils.setField(chain, "id", chainId);
        chain.setChainId(11155111L);
        when(chains.findById(chainId)).thenReturn(Optional.of(chain));

        rail("aueur", PaymentRailType.STABLECOIN, "EUR", 6, CASH_ADDRESS);
        rail("erc7573-dvp", PaymentRailType.ERC7573_DVP, "EUR", null, SETTLEMENT_ADDRESS);
        when(rails.findByEnabledTrueOrderByCodeAsc()).thenReturn(enabled);
    }

    private PaymentRail rail(String code, PaymentRailType type, String currency, Integer decimals, String address) {
        PaymentRail rail = new PaymentRail();
        ReflectionTestUtils.setField(rail, "id", UUID.randomUUID());
        rail.setCode(code);
        rail.setRailType(type);
        rail.setCurrency(currency);
        rail.setDecimals(decimals);
        enabled.add(rail);
        PaymentRailChainAddress onChain = new PaymentRailChainAddress();
        onChain.setChainConfigId(chainId);
        onChain.setTokenAddress(address);
        when(addresses.findByPaymentRailId(rail.getId())).thenReturn(List.of(onChain));
        return rail;
    }

    @Test
    @DisplayName("an ERC-20 bond and a stablecoin of its currency on one chain: settles there, addresses lower case")
    void settles() {
        TradeDvpPlanner.Venue venue = planner.venueFor(asset, "EUR", "aueur").orElseThrow();

        assertThat(venue.settlementContract()).isEqualTo(SETTLEMENT_ADDRESS.toLowerCase());
        assertThat(venue.assetToken()).isEqualTo(BOND_ADDRESS.toLowerCase());
        assertThat(venue.paymentToken()).isEqualTo(CASH_ADDRESS.toLowerCase());
        assertThat(venue.paymentDecimals()).isEqualTo(6);
        assertThat(planner.offers(asset)).isTrue();
    }

    @Test
    @DisplayName("not for another currency, another rail or another token standard")
    void refusesWhatItCannotDeliver() {
        assertThat(planner.venueFor(asset, "USD", null)).isEmpty();
        assertThat(planner.venueFor(asset, null, null)).isEmpty();
        assertThat(planner.venueFor(asset, "EUR", "usdc")).isEmpty();
        asset.setTokenStandard(TokenStandard.ERC721);
        assertThat(planner.venueFor(asset, "EUR", "aueur")).isEmpty();
    }

    @Test
    @DisplayName("not without exactly one confirmed deployment of a whole-unit token")
    void needsOneWholeUnitDeployment() {
        deployment.setTokenDecimals(18);
        assertThat(planner.venueFor(asset, "EUR", "aueur")).isEmpty();
        deployment.setTokenDecimals(0);
        when(deployments.findByAssetId(asset.getId())).thenReturn(List.of(deployment, deployment));
        assertThat(planner.venueFor(asset, "EUR", "aueur")).isEmpty();
        when(deployments.findByAssetId(asset.getId())).thenReturn(List.of());
        assertThat(planner.venueFor(asset, "EUR", "aueur")).isEmpty();
    }

    @Test
    @DisplayName("not while the registry offers no settlement contract on that chain")
    void needsTheContract() {
        enabled.removeIf(r -> r.getRailType() == PaymentRailType.ERC7573_DVP);

        assertThat(planner.venueFor(asset, "EUR", "aueur")).isEmpty();
        assertThat(planner.offers(asset)).isFalse();
    }
}
