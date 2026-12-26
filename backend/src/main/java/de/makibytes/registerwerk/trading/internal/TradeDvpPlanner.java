package de.makibytes.registerwerk.trading.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.blockchain.api.EvmUtils;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.RegisterUnits;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.payment.api.PaymentRail;
import de.makibytes.registerwerk.payment.api.PaymentRailChainAddress;
import de.makibytes.registerwerk.payment.api.PaymentRailChainAddressRepository;
import de.makibytes.registerwerk.payment.api.PaymentRailRepository;
import de.makibytes.registerwerk.payment.api.PaymentRailType;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Whether, and with which contracts, a trade in an asset can settle delivery versus payment: an ERC-20 or ERC-3643
 * token counting in whole units, with one confirmed deployment on an EVM chain, a DvP contract and a stablecoin of the trade's currency
 * that the operator has put on that chain in the payment-rail catalogue.
 */
@Component
public class TradeDvpPlanner {

    private static final Set<TokenStandard> SUPPORTED = EnumSet.of(TokenStandard.ERC20, TokenStandard.ERC3643);
    private static final String EVM_ADDRESS = "0x[0-9a-fA-F]{40}";

    record Venue(UUID chainConfigId, long chainId, String settlementContract, String assetToken,
                 String paymentToken, int paymentDecimals, String paymentRailCode) {
    }

    private final AssetDeploymentRepository deployments;
    private final ChainConfigRepository chains;
    private final PaymentRailRepository rails;
    private final PaymentRailChainAddressRepository railAddresses;

    TradeDvpPlanner(AssetDeploymentRepository deployments, ChainConfigRepository chains,
                    PaymentRailRepository rails, PaymentRailChainAddressRepository railAddresses) {
        this.deployments = deployments;
        this.chains = chains;
        this.rails = rails;
        this.railAddresses = railAddresses;
    }

    /**
     * @param paymentRailCode the stablecoin the listing names; null picks the first enabled one of the currency
     * @return empty when such a trade cannot settle on chain
     */
    Optional<Venue> venueFor(Asset asset, String currency, String paymentRailCode) {
        if (asset == null || currency == null || !SUPPORTED.contains(asset.getTokenStandard())) {
            return Optional.empty();
        }
        List<AssetDeployment> confirmed = deployments.findByAssetId(asset.getId()).stream()
                .filter(d -> d.getDeploymentStatus() == AssetDeployment.DeploymentStatus.CONFIRMED)
                .toList();
        // With more than one, the register does not say on which chain the seller's units are.
        if (confirmed.size() != 1) {
            return Optional.empty();
        }
        AssetDeployment deployment = confirmed.get(0);
        if (deployment.getChainConfigId() == null || !isAddress(deployment.getContractAddress())
                || !RegisterUnits.isWholeUnit(deployment)) {
            return Optional.empty();
        }
        ChainConfig chain = chains.findById(deployment.getChainConfigId()).orElse(null);
        if (chain == null || chain.getChainId() == null) {
            return Optional.empty();
        }
        List<PaymentRail> enabled = rails.findByEnabledTrueOrderByCodeAsc();
        String contract = enabled.stream()
                .filter(rail -> rail.getRailType() == PaymentRailType.ERC7573_DVP)
                .flatMap(rail -> addressOn(rail, chain.getId()).stream())
                .findFirst().orElse(null);
        if (contract == null) {
            return Optional.empty();
        }
        return enabled.stream()
                .filter(rail -> rail.getRailType() == PaymentRailType.STABLECOIN && rail.getDecimals() != null)
                .filter(rail -> currency.equalsIgnoreCase(rail.getCurrency()))
                .filter(rail -> paymentRailCode == null || paymentRailCode.equals(rail.getCode()))
                .flatMap(rail -> addressOn(rail, chain.getId()).stream()
                        .map(token -> new Venue(chain.getId(), chain.getChainId(), contract,
                                EvmUtils.normalizeAddress(deployment.getContractAddress()), token,
                                rail.getDecimals(), rail.getCode())))
                .findFirst();
    }

    /** Whether the asset could settle on chain against any stablecoin the registry offers. */
    boolean offers(Asset asset) {
        return rails.findByEnabledTrueOrderByCodeAsc().stream()
                .filter(rail -> rail.getRailType() == PaymentRailType.STABLECOIN)
                .map(PaymentRail::getCurrency)
                .distinct()
                .anyMatch(currency -> venueFor(asset, currency, null).isPresent());
    }

    private Optional<String> addressOn(PaymentRail rail, UUID chainConfigId) {
        return railAddresses.findByPaymentRailId(rail.getId()).stream()
                .filter(address -> chainConfigId.equals(address.getChainConfigId()))
                .map(PaymentRailChainAddress::getTokenAddress)
                .filter(TradeDvpPlanner::isAddress)
                .map(EvmUtils::normalizeAddress)
                .findFirst();
    }

    static boolean isAddress(String value) {
        return value != null && value.matches(EVM_ADDRESS);
    }
}
