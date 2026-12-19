package de.makibytes.registerwerk.indexer.internal;

import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.blockchain.api.BlockchainTxProperties;
import de.makibytes.registerwerk.blockchain.api.EvmUtils;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.ExplorerUrlBuilder;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.IndexedTransferLookup;
import de.makibytes.registerwerk.finality.api.FinalityLevel;
import de.makibytes.registerwerk.indexer.api.IndexerState;
import de.makibytes.registerwerk.indexer.api.IndexerStateRepository;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.crypto.Hash;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameter;
import org.web3j.protocol.core.methods.request.EthFilter;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthBlock;
import org.web3j.protocol.core.methods.response.EthBlockNumber;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.protocol.core.methods.response.EthLog;
import org.web3j.protocol.core.methods.response.Log;
import org.web3j.utils.Numeric;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Fallback indexer for EVM chains that have neither a Graph Node nor Chaincache: it reads ERC-20 {@code Transfer}
 * events with {@code eth_getLogs} over the chain's RPC nodes, so that the register can be credited there (the local
 * demo is such a chain). Off unless {@code registerwerk.indexer.evm-rpc.enabled=true}.
 *
 * <p>Because holder balances are computed from <em>every</em> finalized transfer of a deployment, it is deliberately
 * narrow:
 * <ul>
 *   <li><b>Finalized blocks only</b>, by the chain's finality model. It writes nothing that a reorg could take back,
 *       so it needs no rewind.</li>
 *   <li><b>From the creation block</b>, per deployment, in ranges. Only deployments {@link EvmRpcIndexingPolicy}
 *       accepts.</li>
 *   <li><b>Complete only when the books balance.</b> After catching up, the token's {@code totalSupply()} at the
 *       same block must equal the indexed mints minus burns. Only then does the deployment's cursor carry a
 *       "synced at" time, which is what {@link IndexingCoverageService} requires. A missing or wrong history keeps
 *       the register sync blocked.</li>
 * </ul>
 * It trusts the answers of the RPC node it reads from, as Graph Node does.
 */
@Service
class EvmRpcTransferSyncService {

    private static final Logger log = LoggerFactory.getLogger(EvmRpcTransferSyncService.class);

    static final int MAX_CONSECUTIVE_ERRORS = 10;
    /** {@code keccak256} of the event signature; web3j already prefixes {@code 0x}. */
    static final String TRANSFER_TOPIC = Hash.sha3String("Transfer(address,address,uint256)");
    private static final String ZERO = "0x0000000000000000000000000000000000000000";

    private final ChainConfigRepository chains;
    private final IndexerStateRepository states;
    private final IndexerDeploymentCursorRepository cursors;
    private final TokenTransferRepository transfers;
    private final AssetDeploymentRepository deployments;
    private final IndexedTransferLookup indexed;
    private final BlockchainClientRegistry clients;
    private final BlockchainTxProperties txProperties;
    private final ExplorerUrlBuilder explorerUrls;
    private final IndexerSyncSupport syncSupport;
    private final EvmRpcIndexingPolicy policy;
    private final long maxBlockRange;
    private final int maxRangesPerPass;

    EvmRpcTransferSyncService(ChainConfigRepository chains, IndexerStateRepository states,
            IndexerDeploymentCursorRepository cursors, TokenTransferRepository transfers,
            AssetDeploymentRepository deployments, IndexedTransferLookup indexed, BlockchainClientRegistry clients,
            BlockchainTxProperties txProperties, ExplorerUrlBuilder explorerUrls, IndexerSyncSupport syncSupport,
            EvmRpcIndexingPolicy policy,
            @Value("${registerwerk.indexer.evm-rpc.max-block-range:2000}") long maxBlockRange,
            @Value("${registerwerk.indexer.evm-rpc.max-ranges-per-pass:50}") int maxRangesPerPass) {
        this.chains = chains;
        this.states = states;
        this.cursors = cursors;
        this.transfers = transfers;
        this.deployments = deployments;
        this.indexed = indexed;
        this.clients = clients;
        this.txProperties = txProperties;
        this.explorerUrls = explorerUrls;
        this.syncSupport = syncSupport;
        this.policy = policy;
        this.maxBlockRange = Math.max(1, maxBlockRange);
        this.maxRangesPerPass = Math.max(1, maxRangesPerPass);
    }

    @SchedulerLock(name = "evmRpcTransferSync", lockAtMostFor = "PT5M", lockAtLeastFor = "PT10S")
    @Scheduled(fixedDelayString = "${registerwerk.indexer.evm-rpc.sync-ms:30000}",
            initialDelayString = "${registerwerk.indexer.evm-rpc.initial-delay-ms:60000}")
    public void syncAllChains() {
        if (!policy.enabled()) {
            return;
        }
        for (ChainConfig chain : chains.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.EVM)) {
            try {
                if (policy.indexes(chain)) {
                    syncChain(chain);
                }
            } catch (Exception e) {
                log.error("Unexpected error in the RPC indexer for chain {}: {}", chain.getIdentifier(),
                        e.getMessage(), e);
            }
        }
    }

    /** One pass over one chain, in one transaction; a failure rolls it back and is counted separately. */
    void syncChain(ChainConfig chain) {
        try {
            syncSupport.inTransaction(() -> syncChainOnce(chain));
        } catch (Exception e) {
            syncSupport.recordFailure(chain.getId(), chain.getIdentifier(), IndexerState.IndexerType.EVM_RPC, e,
                    MAX_CONSECUTIVE_ERRORS);
        }
    }

    private void syncChainOnce(ChainConfig chain) {
        List<AssetDeployment> eligible = deployments.findByChainConfigId(chain.getId()).stream()
                .filter(deployment -> policy.gap(deployment).isEmpty())
                .toList();
        if (eligible.isEmpty()) {
            return;
        }
        IndexerState state = states
                .findByChainConfigIdAndIndexerType(chain.getId(), IndexerState.IndexerType.EVM_RPC)
                .orElseGet(() -> {
                    IndexerState fresh = new IndexerState();
                    fresh.setChainConfigId(chain.getId());
                    fresh.setIndexerType(IndexerState.IndexerType.EVM_RPC);
                    fresh.setStatus(IndexerState.IndexerStatus.ACTIVE);
                    return states.save(fresh);
                });
        if (state.getStatus() == IndexerState.IndexerStatus.ERROR
                && state.getConsecutiveErrors() >= MAX_CONSECUTIVE_ERRORS) {
            log.warn("Skipping chain {}: the RPC indexer is in ERROR state; fix the cause and reset it.",
                    chain.getIdentifier());
            return;
        }

        Web3j web3j = clients.getEvmClientByIdentifier(chain.getIdentifier());
        Optional<Long> newestFinal = finalizedBlock(chain, web3j);
        if (newestFinal.isEmpty()) {
            return; // a new chain with fewer blocks than the required confirmations
        }
        long finalized = newestFinal.get();
        Map<Long, Instant> blockTimes = new HashMap<>();
        boolean allComplete = true;
        List<String> mismatches = new ArrayList<>();
        for (AssetDeployment deployment : eligible) {
            IndexerDeploymentCursor cursor = cursors
                    .findByDeploymentIdAndIndexerType(deployment.getId(), IndexerState.IndexerType.EVM_RPC)
                    .orElseGet(() -> {
                        IndexerDeploymentCursor fresh = new IndexerDeploymentCursor();
                        fresh.setDeploymentId(deployment.getId());
                        fresh.setIndexerType(IndexerState.IndexerType.EVM_RPC);
                        return fresh;
                    });
            long next = cursor.getCursorValue() != null
                    ? Long.parseLong(cursor.getCursorValue()) + 1
                    : deployment.getBlockNumber();
            for (int range = 0; next <= finalized && range < maxRangesPerPass; range++) {
                long to = Math.min(finalized, next + maxBlockRange - 1);
                record(chain, web3j, deployment, next, to, blockTimes);
                cursor.setCursorValue(Long.toString(to));
                next = to + 1;
            }
            boolean complete = false;
            if (next > finalized && deployment.getBlockNumber() <= finalized) {
                Optional<String> mismatch = supplyMismatch(web3j, deployment, finalized);
                mismatch.ifPresent(mismatches::add);
                complete = mismatch.isEmpty();
            }
            cursor.setLastSyncedAt(complete ? Instant.now() : null);
            cursors.save(cursor);
            allComplete &= complete;
        }

        state.setLastSyncedBlock(finalized);
        state.setLastSyncedAt(Instant.now());
        // Corporate actions compare this with a record-date cut-off: only meaningful when nothing is missing.
        state.setLastSyncedBlockTime(allComplete ? blockTime(web3j, finalized, blockTimes) : null);
        state.setConsecutiveErrors(0);
        state.setLastError(mismatches.isEmpty() ? null : String.join("; ", mismatches));
        state.setStatus(IndexerState.IndexerStatus.ACTIVE);
        states.save(state);
    }

    /** The newest block the chain's finality model calls final. */
    private Optional<Long> finalizedBlock(ChainConfig chain, Web3j web3j) {
        if (chain.getFinalityModel() == ChainConfig.FinalityModel.TAG_BASED) {
            return Optional.of(EvmUtils.finalizedBlockNumber(web3j).orElseThrow(() -> new IllegalStateException(
                    "the RPC node of " + chain.getIdentifier() + " returned no finalized block")));
        }
        long head;
        try {
            EthBlockNumber response = web3j.ethBlockNumber().send();
            if (response.hasError()) {
                throw new IllegalStateException("eth_blockNumber failed: " + response.getError().getMessage());
            }
            head = response.getBlockNumber().longValueExact();
        } catch (IOException e) {
            throw new IllegalStateException("eth_blockNumber failed: " + e.getMessage(), e);
        }
        if (chain.getFinalityModel() == ChainConfig.FinalityModel.INSTANT) {
            return Optional.of(head);
        }
        long finalized = head - txProperties.confirmationsFor(ReorgGuard.chainNameFrom(chain.getIdentifier()));
        return finalized >= 0 ? Optional.of(finalized) : Optional.empty();
    }

    private void record(ChainConfig chain, Web3j web3j, AssetDeployment deployment, long from, long to,
            Map<Long, Instant> blockTimes) {
        String contract = deployment.getContractAddress().toLowerCase(Locale.ROOT);
        EthFilter filter = new EthFilter(block(from), block(to), contract);
        filter.addSingleTopic(TRANSFER_TOPIC);
        List<Log> logs;
        try {
            EthLog response = web3j.ethGetLogs(filter).send();
            if (response.hasError() || response.getLogs() == null) {
                throw new IllegalStateException("eth_getLogs failed for " + contract + " in blocks " + from + "-" + to
                        + (response.hasError() ? ": " + response.getError().getMessage() : ""));
            }
            logs = response.getLogs().stream().map(result -> (Log) result.get()).sorted(
                    Comparator.comparing(Log::getBlockNumber).thenComparing(Log::getLogIndex)).toList();
        } catch (IOException e) {
            throw new IllegalStateException("eth_getLogs failed for " + contract + ": " + e.getMessage(), e);
        }
        for (Log entry : logs) {
            TokenTransfer transfer = toTransfer(chain, web3j, deployment, contract, entry, blockTimes);
            if (!transfers.existsByChainConfigIdAndTxHashAndLogIndexAndContractAddress(
                    chain.getId(), transfer.getTxHash(), transfer.getLogIndex(), contract)) {
                transfers.save(transfer);
                log.info("RPC indexer: {} of {} on {} in block {}", transfer.getEventType(), transfer.getAmount(),
                        contract, transfer.getBlockNumber());
            }
        }
    }

    private TokenTransfer toTransfer(ChainConfig chain, Web3j web3j, AssetDeployment deployment, String contract,
            Log entry, Map<Long, Instant> blockTimes) {
        List<String> topics = entry.getTopics();
        if (entry.isRemoved() || topics == null || topics.size() != 3 || !TRANSFER_TOPIC.equalsIgnoreCase(topics.get(0))
                || entry.getData() == null || entry.getData().length() != 66
                || !contract.equalsIgnoreCase(entry.getAddress())) {
            // Never guess at register evidence: fail the pass, so nothing is recorded and an operator sees why.
            throw new IllegalStateException("unexpected Transfer log of " + contract + " in transaction "
                    + entry.getTransactionHash() + " (removed=" + entry.isRemoved() + ")");
        }
        String from = addressOf(topics.get(1));
        String to = addressOf(topics.get(2));
        long number = entry.getBlockNumber().longValueExact();
        String txHash = entry.getTransactionHash().toLowerCase(Locale.ROOT);
        int logIndex = entry.getLogIndex().intValueExact();
        Instant occurredAt = blockTime(web3j, number, blockTimes);

        TokenTransfer transfer = new TokenTransfer();
        transfer.setChainConfigId(chain.getId());
        transfer.setDeploymentId(deployment.getId());
        transfer.setAssetId(deployment.getAssetId());
        transfer.setContractAddress(contract);
        transfer.setFromAddress(from);
        transfer.setToAddress(to);
        transfer.setAmount(new BigDecimal(Numeric.toBigInt(entry.getData())));
        transfer.setEventType(ZERO.equals(from) ? TokenTransfer.EventType.MINT
                : ZERO.equals(to) ? TokenTransfer.EventType.BURN : TokenTransfer.EventType.TRANSFER);
        transfer.setTxHash(txHash);
        transfer.setBlockNumber(number);
        transfer.setBlockHash(entry.getBlockHash().toLowerCase(Locale.ROOT));
        transfer.setLogIndex(logIndex);
        transfer.setOccurredAt(IndexerTimestamps.clampFuture(occurredAt, chain.getIdentifier()));
        transfer.setExplorerTxUrl(explorerUrls.buildTxUrl(chain, txHash));
        transfer.setFinalityStatus(FinalityLevel.FINALIZED);
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("source", "evm-rpc");
        raw.put("blockNumber", number);
        raw.put("logIndex", logIndex);
        raw.put("blockTimestamp", occurredAt.getEpochSecond());
        transfer.setRawData(raw);
        return transfer;
    }

    /** Empty when the token's total supply at {@code finalized} equals the indexed mints minus burns. */
    private Optional<String> supplyMismatch(Web3j web3j, AssetDeployment deployment, long finalized) {
        Function totalSupply = new Function("totalSupply", List.of(), List.of(new TypeReference<Uint256>() {}));
        BigInteger onChain;
        try {
            EthCall response = web3j.ethCall(Transaction.createEthCallTransaction(null,
                    deployment.getContractAddress(), FunctionEncoder.encode(totalSupply)), block(finalized)).send();
            List<Type> decoded = response.hasError() || response.getValue() == null
                    ? List.of()
                    : FunctionReturnDecoder.decode(response.getValue(), totalSupply.getOutputParameters());
            if (decoded.isEmpty()) {
                throw new IllegalStateException("totalSupply() of " + deployment.getContractAddress()
                        + " could not be read at block " + finalized);
            }
            onChain = (BigInteger) decoded.getFirst().getValue();
        } catch (IOException e) {
            throw new IllegalStateException("totalSupply() failed: " + e.getMessage(), e);
        }
        // Balance of the zero address over the indexed transfers is burns minus mints.
        BigDecimal recorded = indexed.finalizedBalance(deployment.getId(), ZERO).negate();
        if (recorded.compareTo(new BigDecimal(onChain)) == 0) {
            return Optional.empty();
        }
        String message = "history of " + deployment.getContractAddress() + " is incomplete: total supply " + onChain
                + " at block " + finalized + ", indexed mints minus burns " + recorded.toPlainString();
        log.error("RPC indexer: {}", message);
        return Optional.of(message);
    }

    private static Instant blockTime(Web3j web3j, long number, Map<Long, Instant> known) {
        Instant cached = known.get(number);
        if (cached != null) {
            return cached;
        }
        try {
            EthBlock response = web3j.ethGetBlockByNumber(block(number), false).send();
            if (response.hasError() || response.getBlock() == null) {
                throw new IllegalStateException("block " + number + " could not be read");
            }
            Instant time = Instant.ofEpochSecond(response.getBlock().getTimestamp().longValueExact());
            known.put(number, time);
            return time;
        } catch (IOException e) {
            throw new IllegalStateException("block " + number + " could not be read: " + e.getMessage(), e);
        }
    }

    private static DefaultBlockParameter block(long number) {
        return DefaultBlockParameter.valueOf(BigInteger.valueOf(number));
    }

    private static String addressOf(String topic) {
        return "0x" + topic.substring(topic.length() - 40).toLowerCase(Locale.ROOT);
    }
}
