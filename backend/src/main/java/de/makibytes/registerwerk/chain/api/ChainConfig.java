package de.makibytes.registerwerk.chain.api;

import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Dynamic chain registry entry. Represents a concrete blockchain network that the registry
 * can interact with (index, deploy to, etc.).
 */
@Entity
@Table(name = "chain_config")
public class ChainConfig {

    public enum ChainType { EVM, SOLANA, STARKNET, STELLAR, CANTON }

    public enum NetworkType { MAINNET, TESTNET }

    /** Where this chain's SAFE/FINALIZED promotions and reorg retractions come from. Fully
     *  auto-derived, never operator-set (no create/update DTO field for it — see
     *  {@code chain.web.dto.ChainConfigCreateRequest}/{@code ChainConfigUpdateRequest}):
     *  {@code RpcNodeService#recomputeFinalitySource} recomputes it after every node lifecycle
     *  event from whether the chain currently has an enabled {@code RpcNode} of
     *  {@code NodeKind.CHAINCACHE}, switching it to {@link #CHAINCACHE} (push-based, gap-free,
     *  replayable retractions) or back to {@link #RPC_SELF_PROBE} (this registry's own poll-based
     *  tag/depth probing) as that changes. See {@code blockchain.internal.ChaincacheDurableStreamManager}. */
    public enum FinalitySource { RPC_SELF_PROBE, CHAINCACHE }

    /**
     * How a transaction/block on this chain becomes irreversible — the policy an EVM
     * confirmation gate (e.g. {@code EvmUtils.isFinal}) evaluates against. Only meaningful for
     * {@link ChainType#EVM} today; non-EVM chains use their own protocol-native finality signal
     * (e.g. Starknet's {@code finality_status}, Solana/Stellar/Canton's final-on-write model)
     * regardless of this field.
     */
    public enum FinalityModel {
        /** Real {@code safe}/{@code finalized} block tags via {@code eth_getBlockByNumber}
         *  (Ethereum L1, OP-Stack L2s). Reflects the chain's actual finality guarantee (e.g.
         *  Casper FFG), not a depth heuristic. */
        TAG_BASED,
        /** No meaningful {@code finalized} tag; finality is derived from confirmation depth via
         *  {@code BlockchainTxProperties#confirmationsFor}. Default — preserves the depth-only
         *  behavior this registry always had. */
        DEPTH_BASED,
        /** Permissioned BFT consensus (Besu/Quorum QBFT, IBFT) where a block cannot be produced
         *  until it is already final — there is no fork/reorg path, so the first-seen receipt is
         *  final immediately. */
        INSTANT
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** Stable machine-readable identifier, e.g. "ETHEREUM_MAINNET". Must be unique. */
    @Column(nullable = false, unique = true, length = 80)
    private String identifier;

    @Column(name = "display_name", nullable = false, length = 120)
    private String displayName;

    @Enumerated(EnumType.STRING)
    @Column(name = "chain_type", nullable = false, length = 20)
    private ChainType chainType;

    @Enumerated(EnumType.STRING)
    @Column(name = "network_type", nullable = false, length = 20)
    private NetworkType networkType;

    /** EVM chain ID (e.g. 1 for Ethereum mainnet). Null for Solana. */
    @Column(name = "chain_id")
    private Long chainId;

    @Column(name = "rpc_url", nullable = false, length = 512)
    private String rpcUrl;

    @Column(name = "ws_url", length = 512)
    private String wsUrl;

    /**
     * Comma-separated list of fallback RPC URLs. Use {@link #getFallbackRpcUrlList()} for
     * a parsed {@link List}.
     */
    @Column(name = "fallback_rpc_urls", columnDefinition = "text")
    private String fallbackRpcUrls;

    /** Block explorer base URL without a trailing slash, e.g. "https://etherscan.io". */
    @Column(name = "block_explorer_url", length = 512)
    private String blockExplorerUrl;

    /** Base URL of the Graph Node indexer, e.g. "https://graph.example.com". */
    @Column(name = "graph_node_url", length = 512)
    private String graphNodeUrl;

    /** Subgraph name deployed on the Graph Node. */
    @Column(name = "graph_subgraph_name", length = 200)
    private String graphSubgraphName;

    /** Canton: application ID registered with the participant (e.g. "registerwerk"). */
    @Column(name = "application_id", length = 255)
    private String applicationId;

    /** Canton: synchronizer/domain alias (e.g. "global-synchronizer" for public CN). */
    @Column(name = "synchronizer_id", length = 255)
    private String synchronizerId;

    /** @see FinalityModel */
    @Enumerated(EnumType.STRING)
    @Column(name = "finality_model", nullable = false, length = 20)
    private FinalityModel finalityModel = FinalityModel.DEPTH_BASED;

    /** Average seconds between blocks on this chain, used only to estimate "time until this
     *  level is reached" for a caller blocked by the finality gate. Null (the default) means
     *  unknown — callers must show no estimate at all rather than guess one. Operator-supplied;
     *  nothing in this codebase derives or updates it automatically. */
    @Column(name = "avg_block_seconds")
    private Integer avgBlockSeconds;

    /** @see FinalitySource */
    @Enumerated(EnumType.STRING)
    @Column(name = "finality_source", nullable = false, length = 20)
    private FinalitySource finalitySource = FinalitySource.RPC_SELF_PROBE;

    /** Fee ceiling (wei) for maxFeePerGas / legacy gasPrice; null = global default cap. */
    @Column(name = "max_fee_per_gas_wei", precision = 38, scale = 0)
    private java.math.BigInteger maxFeePerGasWei;

    /** Fee ceiling (wei) for maxPriorityFeePerGas; null = global default cap. */
    @Column(name = "max_priority_fee_per_gas_wei", precision = 38, scale = 0)
    private java.math.BigInteger maxPriorityFeePerGasWei;

    /** Pinned genesis block hash (EVM block 0 / Solana genesis hash), captured once from the first
     *  node whose chain id matched the pin and never overwritten by a node afterwards (P4C-1). */
    @Column(name = "genesis_hash", length = 80)
    private String genesisHash;

    /** Optional comma-separated host allow-list for RPC node URLs; blank = any host (P4C-6). */
    @Column(name = "rpc_allowed_hosts")
    private String rpcAllowedHosts;

    @Column(nullable = false)
    private boolean enabled = true;

    /** Operator-confirmed: this EVM chain runs the Glamsterdam (Amsterdam) rules the registry's contracts are
     *  compiled for. Meaningless for non-EVM chains. See {@link #requireAmsterdam()}. */
    @Column(name = "supports_amsterdam", nullable = false)
    private boolean supportsAmsterdam;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Refuses contract deployment to an EVM chain that has not been confirmed to run Glamsterdam: the
     * registry's bytecode relies on EIP-7954's 64 KiB code limit and its gas budgets on EIP-8037/8038.
     * Non-EVM chains are not affected.
     *
     * @throws InvalidStateTransitionException (HTTP 409) for an unconfirmed EVM chain
     */
    public void requireAmsterdam() {
        if (chainType == ChainType.EVM && !supportsAmsterdam) {
            throw new InvalidStateTransitionException("Chain " + identifier + " is not confirmed to run the "
                    + "Glamsterdam (Amsterdam) EVM rules this registry's contracts are built for. Once the "
                    + "network has activated Glamsterdam, a registry administrator can confirm it on the chain "
                    + "configuration page.");
        }
    }

    /**
     * Returns fallback RPC URLs as a parsed list. Never null.
     */
    public List<String> getFallbackRpcUrlList() {
        if (fallbackRpcUrls == null || fallbackRpcUrls.isBlank()) {
            return Collections.emptyList();
        }
        return Arrays.stream(fallbackRpcUrls.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    /**
     * Sets fallback RPC URLs from a list by joining with commas.
     */
    public void setFallbackRpcUrlList(List<String> urls) {
        this.fallbackRpcUrls = (urls == null || urls.isEmpty()) ? null : String.join(",", urls);
    }

    // ── Getters & Setters ──────────────────────────────────────────────────

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public String getIdentifier() { return identifier; }
    public void setIdentifier(String identifier) { this.identifier = identifier; }

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public ChainType getChainType() { return chainType; }
    public void setChainType(ChainType chainType) { this.chainType = chainType; }

    public NetworkType getNetworkType() { return networkType; }
    public void setNetworkType(NetworkType networkType) { this.networkType = networkType; }

    public Long getChainId() { return chainId; }
    public void setChainId(Long chainId) { this.chainId = chainId; }

    public java.math.BigInteger getMaxFeePerGasWei() { return maxFeePerGasWei; }
    public void setMaxFeePerGasWei(java.math.BigInteger maxFeePerGasWei) { this.maxFeePerGasWei = maxFeePerGasWei; }

    public java.math.BigInteger getMaxPriorityFeePerGasWei() { return maxPriorityFeePerGasWei; }
    public void setMaxPriorityFeePerGasWei(java.math.BigInteger v) { this.maxPriorityFeePerGasWei = v; }

    public String getRpcUrl() { return rpcUrl; }
    public void setRpcUrl(String rpcUrl) { this.rpcUrl = rpcUrl; }

    public String getWsUrl() { return wsUrl; }
    public void setWsUrl(String wsUrl) { this.wsUrl = wsUrl; }

    public String getFallbackRpcUrls() { return fallbackRpcUrls; }
    public void setFallbackRpcUrls(String fallbackRpcUrls) { this.fallbackRpcUrls = fallbackRpcUrls; }

    public String getBlockExplorerUrl() { return blockExplorerUrl; }
    public void setBlockExplorerUrl(String blockExplorerUrl) { this.blockExplorerUrl = blockExplorerUrl; }

    public String getGraphNodeUrl() { return graphNodeUrl; }
    public void setGraphNodeUrl(String graphNodeUrl) { this.graphNodeUrl = graphNodeUrl; }

    public String getGraphSubgraphName() { return graphSubgraphName; }
    public void setGraphSubgraphName(String graphSubgraphName) { this.graphSubgraphName = graphSubgraphName; }

    public String getApplicationId() { return applicationId; }
    public void setApplicationId(String applicationId) { this.applicationId = applicationId; }

    public String getSynchronizerId() { return synchronizerId; }
    public void setSynchronizerId(String synchronizerId) { this.synchronizerId = synchronizerId; }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public boolean isSupportsAmsterdam() { return supportsAmsterdam; }
    public void setSupportsAmsterdam(boolean supportsAmsterdam) { this.supportsAmsterdam = supportsAmsterdam; }

    public FinalityModel getFinalityModel() { return finalityModel; }
    public void setFinalityModel(FinalityModel finalityModel) { this.finalityModel = finalityModel; }

    public Integer getAvgBlockSeconds() { return avgBlockSeconds; }
    public void setAvgBlockSeconds(Integer avgBlockSeconds) { this.avgBlockSeconds = avgBlockSeconds; }

    public FinalitySource getFinalitySource() { return finalitySource; }
    public void setFinalitySource(FinalitySource finalitySource) { this.finalitySource = finalitySource; }

    public String getGenesisHash() { return genesisHash; }
    public void setGenesisHash(String genesisHash) { this.genesisHash = genesisHash; }

    public String getRpcAllowedHosts() { return rpcAllowedHosts; }
    public void setRpcAllowedHosts(String rpcAllowedHosts) { this.rpcAllowedHosts = rpcAllowedHosts; }

    public Instant getCreatedAt() { return createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
}
