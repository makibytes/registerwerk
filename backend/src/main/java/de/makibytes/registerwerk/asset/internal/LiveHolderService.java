package de.makibytes.registerwerk.asset.internal;

import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.web.dto.LiveHolderResponse;
import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.ChainDescriptor;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetHolder;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.TransientChainException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.Utils;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.crypto.Hash;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameter;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.DefaultBlockParameterNumber;
import org.web3j.protocol.core.methods.request.EthFilter;
import org.web3j.protocol.core.methods.response.EthLog;
import org.web3j.protocol.core.methods.response.Log;
import org.web3j.utils.Numeric;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Live holder balances of an EVM deployment, rebuilt from the token's public events and enriched with the
 * register's identity data (investor, whitelist status). Balances count as the register counts them: ERC-20,
 * ERC-3643 and vault shares by amount, ERC-721 one per token, ERC-1155 summed over token ids, ERC-3525 by the
 * summed value of the tokens an address owns.
 *
 * <p>Unknown holders: any address with a non-zero balance not linked to an AssetHolder record.
 */
@Service
@Transactional(readOnly = true)
public class LiveHolderService {

    private static final Logger log = LoggerFactory.getLogger(LiveHolderService.class);

    private static final Set<Chain> NON_EVM_CHAINS =
            EnumSet.of(Chain.SOLANA, Chain.STARKNET, Chain.STELLAR, Chain.CANTON);
    /** Their amounts are encrypted on chain; the confidential views show them to authorised viewers. */
    private static final Set<TokenStandard> CONFIDENTIAL = EnumSet.of(TokenStandard.CONF_ERC20, TokenStandard.CONF_ERC3643);

    private static final String ZERO_ADDRESS = "0x" + "0".repeat(40);

    /** ERC-20 and ERC-721; ERC-721 indexes the third argument, the token id. */
    private static final String TRANSFER_TOPIC = Hash.sha3String("Transfer(address,address,uint256)");
    private static final String TRANSFER_SINGLE_TOPIC =
            Hash.sha3String("TransferSingle(address,address,address,uint256,uint256)");
    private static final String TRANSFER_BATCH_TOPIC =
            Hash.sha3String("TransferBatch(address,address,address,uint256[],uint256[])");
    /** ERC-3525: value moving between token ids (0 mints or burns it). */
    private static final String TRANSFER_VALUE_TOPIC = Hash.sha3String("TransferValue(uint256,uint256,uint256)");

    private final AssetDeploymentRepository deploymentRepository;
    private final HolderService holderService;
    private final LegalEntityRepository legalEntityRepository;
    private final BlockchainClientRegistry clientRegistry;
    private final AssetRepository assetRepository;

    public LiveHolderService(
            AssetDeploymentRepository deploymentRepository,
            HolderService holderService,
            LegalEntityRepository legalEntityRepository,
            BlockchainClientRegistry clientRegistry,
            AssetRepository assetRepository) {
        this.deploymentRepository = deploymentRepository;
        this.holderService = holderService;
        this.legalEntityRepository = legalEntityRepository;
        this.clientRegistry = clientRegistry;
        this.assetRepository = assetRepository;
    }

    /**
     * Rebuilds the live balances of a deployment from its events.
     *
     * @return empty when the deployment has no live view (not an EVM chain, or encrypted amounts)
     * @throws EntityNotFoundException if the deployment or its asset does not exist
     * @throws TransientChainException if the node cannot answer
     */
    public Optional<List<LiveHolderResponse>> refreshLiveHolders(UUID deploymentId) {
        AssetDeployment dep = deploymentRepository.findById(deploymentId)
                .orElseThrow(() -> new EntityNotFoundException("AssetDeployment", deploymentId));
        TokenStandard standard = assetRepository.findById(dep.getAssetId())
                .orElseThrow(() -> new EntityNotFoundException("Asset", dep.getAssetId()))
                .getTokenStandard();
        if (NON_EVM_CHAINS.contains(dep.getChain()) || CONFIDENTIAL.contains(standard)) {
            return Optional.empty();
        }
        if (dep.getContractAddress() == null || dep.getContractAddress().startsWith("0x-PENDING")) {
            log.warn("Token contract not deployed for deployment={}", deploymentId);
            return Optional.of(Collections.emptyList());
        }
        log.info("Refreshing live holders for deployment={}", deploymentId);

        Map<String, BigDecimal> balanceMap = balances(standard, tokenEvents(dep));

        // Enrich with Registerwerk data
        List<LiveHolderResponse> result = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> entry : balanceMap.entrySet()) {
            String walletAddress = entry.getKey();
            BigDecimal balance = entry.getValue();

            // Look up holder record in DB
            Optional<AssetHolder> holder = holderService.findByAssetIdAndWalletAddress(dep.getAssetId(), walletAddress);

            UUID entityId = null;
            String entityName = null;
            boolean known = holder.isPresent();
            boolean whitelisted = holder.map(AssetHolder::getWhitelisted).orElse(false);

            if (holder.isPresent()) {
                entityId = holder.get().getInvestorId();
                Optional<LegalEntity> entity = legalEntityRepository.findById(entityId);
                if (entity.isPresent()) {
                    entityName = entity.get().getCurrentName();
                }
            }

            result.add(new LiveHolderResponse(
                    walletAddress,
                    balance,
                    entityId,
                    entityName,
                    known,
                    whitelisted
            ));

            log.debug("Live holder: address={}, balance={}, name={}, known={}, whitelisted={}",
                    walletAddress, balance, entityName, known, whitelisted);
        }

        log.info("Refreshed {} live holders for deployment={}", result.size(), deploymentId);
        return Optional.of(result);
    }

    /** The token's transfer events, oldest first. */
    private List<Log> tokenEvents(AssetDeployment dep) {
        Web3j evmClient = clientRegistry.getEvmClient(new ChainDescriptor(dep.getChain(), dep.getNetwork()));
        // From the creation block where it is known: a node with pruned history reads "earliest" as its oldest
        // block and would return part of the history without saying so, which adds up to wrong balances.
        DefaultBlockParameter from = dep.getBlockNumber() != null
                ? new DefaultBlockParameterNumber(dep.getBlockNumber())
                : DefaultBlockParameterName.EARLIEST;
        EthFilter filter = new EthFilter(from, DefaultBlockParameterName.LATEST, dep.getContractAddress());
        filter.addOptionalTopics(TRANSFER_TOPIC, TRANSFER_SINGLE_TOPIC, TRANSFER_BATCH_TOPIC, TRANSFER_VALUE_TOPIC);
        EthLog response;
        try {
            response = evmClient.ethGetLogs(filter).send();
        } catch (IOException e) {
            throw new TransientChainException("Could not read the token events: " + e.getMessage());
        }
        if (response.hasError()) {
            throw new TransientChainException("The node refused the event query: " + response.getError().getMessage());
        }
        return response.getLogs().stream()
                .filter(Log.class::isInstance).map(Log.class::cast)
                .sorted(Comparator.comparing(Log::getBlockNumber).thenComparing(Log::getLogIndex))
                .toList();
    }

    private static Map<String, BigDecimal> balances(TokenStandard standard, List<Log> events) {
        Map<String, BigInteger> balances = new HashMap<>();
        // ERC-3525 only: who owns each token id, and the value each token id holds.
        Map<BigInteger, String> owners = new HashMap<>();
        Map<BigInteger, BigInteger> values = new HashMap<>();
        boolean semiFungible = standard == TokenStandard.ERC3525;

        for (Log event : events) {
            List<String> topics = event.getTopics();
            String name = topics.getFirst();
            if (TRANSFER_TOPIC.equals(name)) {
                if (semiFungible) {
                    owners.put(Numeric.toBigInt(topics.get(3)), address(topics.get(2)));
                } else {
                    BigInteger amount = topics.size() == 4 ? BigInteger.ONE : word(event.getData(), 0);
                    move(balances, address(topics.get(1)), address(topics.get(2)), amount);
                }
            } else if (TRANSFER_SINGLE_TOPIC.equals(name)) {
                move(balances, address(topics.get(2)), address(topics.get(3)), word(event.getData(), 1));
            } else if (TRANSFER_BATCH_TOPIC.equals(name)) {
                move(balances, address(topics.get(2)), address(topics.get(3)), batchTotal(event.getData()));
            } else if (semiFungible && TRANSFER_VALUE_TOPIC.equals(name)) {
                BigInteger amount = word(event.getData(), 0);
                BigInteger from = Numeric.toBigInt(topics.get(1));
                BigInteger to = Numeric.toBigInt(topics.get(2));
                if (from.signum() != 0) values.merge(from, amount.negate(), BigInteger::add);
                if (to.signum() != 0) values.merge(to, amount, BigInteger::add);
            }
        }
        owners.forEach((token, owner) -> {
            if (!ZERO_ADDRESS.equals(owner)) {
                balances.merge(owner, values.getOrDefault(token, BigInteger.ZERO), BigInteger::add);
            }
        });

        Map<String, BigDecimal> held = new LinkedHashMap<>();
        balances.forEach((holder, balance) -> {
            if (balance.signum() != 0) held.put(holder, new BigDecimal(balance));
        });
        return held;
    }

    /** Mints come from and burns go to the zero address, which holds nothing. */
    private static void move(Map<String, BigInteger> balances, String from, String to, BigInteger amount) {
        if (!ZERO_ADDRESS.equals(from)) balances.merge(from, amount.negate(), BigInteger::add);
        if (!ZERO_ADDRESS.equals(to)) balances.merge(to, amount, BigInteger::add);
    }

    private static String address(String topic) {
        return "0x" + topic.substring(topic.length() - 40);
    }

    private static BigInteger word(String data, int index) {
        String hex = Numeric.cleanHexPrefix(data);
        return new BigInteger(hex.substring(index * 64, (index + 1) * 64), 16);
    }

    /** The sum of the {@code values} array of a TransferBatch ({@code ids} comes first). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BigInteger batchTotal(String data) {
        List<Type> decoded = FunctionReturnDecoder.decode(data, Utils.convert(List.of(
                new TypeReference<DynamicArray<Uint256>>() {}, new TypeReference<DynamicArray<Uint256>>() {})));
        return ((DynamicArray<Uint256>) decoded.get(1)).getValue().stream()
                .map(Uint256::getValue)
                .reduce(BigInteger.ZERO, BigInteger::add);
    }
}
