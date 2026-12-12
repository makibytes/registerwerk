package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.wallet.api.ChainSigner;
import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.deployment.api.RegisterUnits;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import de.makibytes.registerwerk.blockchain.api.StarknetFinalityReader;
import de.makibytes.registerwerk.finality.api.ChainSubmissionExecutor;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;

/**
 * Creates and manages Cairo ERC-20 token deployments on Starknet.
 *
 * <p>Token contracts are deployed via the Universal Deployer Contract (UDC), which performs
 * a deterministic CREATE2-style deployment of a pre-declared Cairo class.  The service
 * submits Invoke <b>v3</b> transactions (SNIP-8) signed with the STARK curve ECDSA algorithm —
 * Starknet 0.14 removed v0–v2 support entirely, so v3 with STRK-denominated resource bounds
 * is the only transaction version current sequencers accept.
 *
 * <h3>Signing</h3>
 * The STARK curve is a Weierstrass elliptic curve over the Starkware prime field.  Private-key
 * bytes are stored in the same AES-256-GCM keystore format as Solana wallets (raw 32-byte scalar).
 * Deterministic k-nonce generation uses RFC 6979 with SHA-256.
 *
 * <h3>Transaction hash</h3>
 * Invoke v3 hashes are computed with {@code poseidon_hash_many} (SNIP-8) — see
 * {@link StarkPoseidonHash}, pinned by unit test against independent starknet-rs vectors; the
 * full v3 layout (fee-field sub-hash, DA-mode packing) is pinned by
 * {@code StarknetInvokeV3HashTest} against a starknet.py reference vector.  The Pedersen hash
 * ({@link StarkPedersenHash}) remains in use for the deterministic UDC contract-address
 * precomputation ({@code compute_contract_address} is Pedersen-based in every protocol
 * version, including 0.14).
 *
 * <h3>Regulatory admin controls</h3>
 * <ul>
 *   <li>{@link #freezeAccount} — invokes the {@code pause} / {@code blacklist} selector on the
 *       deployed Cairo ERC-20 contract (eWpG §17, MiCAR Art. 36)</li>
 *   <li>{@link #unfreezeAccount} — reverses a previous freeze</li>
 * </ul>
 */
@Service
public class StarknetTokenService {

    private static final Logger log = LoggerFactory.getLogger(StarknetTokenService.class);

    /** {@code value_decimals} the ERC-3525 constructor is deployed with. */
    public static final int ERC3525_VALUE_DECIMALS = RegisterUnits.WHOLE_UNIT_DECIMALS;

    /**
     * Result of a Cairo token deployment. {@code contractAddress} is the UDC-precomputed
     * felt address (see {@link #computeUdcContractAddress}) — known and persisted at
     * submission time, unlike EVM where the address is only known once the tx is mined.
     */
    public record StarknetDeployment(String txHash, String contractAddress) {}

    // ── STARK curve constants ────────────────────────────────────────────────

    /** Field prime: 2^251 + 17·2^192 + 1 */
    private static final BigInteger P = new BigInteger(
            "800000000000011000000000000000000000000000000000000000000000001", 16);

    /** Curve order N (number of points on the STARK curve). */
    private static final BigInteger N = new BigInteger(
            "800000000000010ffffffffffffffffb781126dcae7b2321e66a241adc64d2f", 16);

    /** Generator point G (affine coordinates). */
    private static final BigInteger GX = new BigInteger(
            "1ef15c18599971b7beced415a40f0c7deacfd9b0d1819e03d723d8bc943cfca", 16);
    private static final BigInteger GY = new BigInteger(
            "5668060aa49730b7be4801df46ec62de53ecd11abe43a32873000c36e8dc1f", 16);

    /** Weierstrass curve coefficient alpha (y² = x³ + alpha·x + beta). */
    private static final BigInteger ALPHA = BigInteger.ONE;

    // ── Starknet protocol constants ──────────────────────────────────────────

    /**
     * OpenZeppelin's Universal Deployer Contract, at the same address on Mainnet, Sepolia and starknet-devnet.
     * Source: https://docs.openzeppelin.com/contracts-cairo/4.x/udc
     */
    private static final String UDC_ADDRESS =
            "0x02ceed65a4bd731034c01113685c831b01c15d7d432f71afb1cf1634b53a2125";

    /** Selector of {@code UDC.deploy_contract(class_hash, salt, not_from_zero, calldata)}. */
    private static final BigInteger UDC_DEPLOY_SELECTOR = starknetKeccak("deploy_contract");

    /**
     * Starknet transaction type prefix: the ASCII bytes of "invoke" interpreted as a
     * big-endian integer (0x696e766f6b65) — per the Starknet transaction-hash
     * specification. Not a keccak selector.
     */
    private static final BigInteger INVOKE_PREFIX = new BigInteger("696e766f6b65", 16);

    /** Invoke v3 — the only version Starknet ≥ 0.14 sequencers accept. */
    private static final BigInteger INVOKE_VERSION = BigInteger.valueOf(3);

    /** One resource bound of an Invoke v3 transaction: name is "L1_GAS", "L2_GAS" or "L1_DATA". */
    record ResourceBound(String name, BigInteger maxAmount, BigInteger maxPricePerUnit) {

        /** SNIP-8 packing: {@code name << 192 | max_amount << 128 | max_price_per_unit}. */
        BigInteger toFelt() {
            BigInteger nameFelt = new BigInteger(1, name.getBytes(StandardCharsets.US_ASCII));
            return nameFelt.shiftLeft(128 + 64).add(maxAmount.shiftLeft(128)).add(maxPricePerUnit);
        }
    }

    /** Prefix of a DEPLOY_ACCOUNT transaction hash: the ASCII bytes of "deploy_account". */
    private static final BigInteger DEPLOY_ACCOUNT_PREFIX =
            new BigInteger(1, "deploy_account".getBytes(StandardCharsets.US_ASCII));

    /** Version 3 with the query bit: accepted by {@code starknet_estimateFee}, never executable. */
    static final BigInteger QUERY_VERSION = BigInteger.ONE.shiftLeft(128).add(INVOKE_VERSION);

    /** The three resource bounds of a version 3 transaction. */
    record FeeBounds(ResourceBound l1Gas, ResourceBound l2Gas, ResourceBound l1DataGas) {

        static final FeeBounds NONE = of(BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO,
                BigInteger.ZERO, BigInteger.ZERO);

        private static FeeBounds of(BigInteger l1, BigInteger l1Price, BigInteger l2, BigInteger l2Price,
                                    BigInteger data, BigInteger dataPrice) {
            return new FeeBounds(new ResourceBound("L1_GAS", l1, l1Price),
                    new ResourceBound("L2_GAS", l2, l2Price), new ResourceBound("L1_DATA", data, dataPrice));
        }

        /**
         * Bounds with 50 % headroom on every estimated amount and price. They are caps: the sequencer bills
         * what is consumed.
         */
        static FeeBounds fromEstimate(JsonNode estimate) {
            return of(headroom(estimate, "l1_gas_consumed"), headroom(estimate, "l1_gas_price"),
                    headroom(estimate, "l2_gas_consumed"), headroom(estimate, "l2_gas_price"),
                    headroom(estimate, "l1_data_gas_consumed"), headroom(estimate, "l1_data_gas_price"));
        }

        private static BigInteger headroom(JsonNode estimate, String field) {
            JsonNode value = estimate.path(field);
            if (value.isMissingNode()) {
                throw new IllegalStateException("starknet_estimateFee returned no " + field);
            }
            return parseHexFelt(value.asText()).multiply(BigInteger.valueOf(3)).add(BigInteger.ONE)
                    .shiftRight(1);
        }

        /** The most the transaction can cost, in fri. */
        BigInteger maxFee() {
            return java.util.stream.Stream.of(l1Gas, l2Gas, l1DataGas)
                    .map(b -> b.maxAmount().multiply(b.maxPricePerUnit()))
                    .reduce(BigInteger.ZERO, BigInteger::add);
        }
    }

    /** A version 3 transaction whose hash and JSON depend on the version and the fee bounds. */
    private interface UnsignedTransaction {
        BigInteger hash(BigInteger version, BigInteger chainId, FeeBounds bounds);

        /** The type-specific JSON members. */
        void describe(ObjectNode tx);

        String type();

        BigInteger nonce();
    }

    // ── Dependencies ─────────────────────────────────────────────────────────

    private final ChainConfigRepository chainConfigRepository;
    private final WalletSigner walletSigner;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String erc20ClassHash;
    private final String erc3525ClassHash;
    private final String accountClassHash;
    private final BigInteger maxFeeFri;
    private final ChainSubmissionExecutor submissions;
    private final ChainCryptoCapabilities capabilities;

    public StarknetTokenService(
            ChainConfigRepository chainConfigRepository,
            WalletSigner walletSigner,
            ObjectMapper objectMapper,
            @org.springframework.beans.factory.annotation.Value(
                    "${registerwerk.chains.starknet.erc20-class-hash:}") String erc20ClassHash,
            @org.springframework.beans.factory.annotation.Value(
                    "${registerwerk.chains.starknet.erc3525-class-hash:}") String erc3525ClassHash,
            @org.springframework.beans.factory.annotation.Value(
                    "${registerwerk.chains.starknet.account-class-hash:}") String accountClassHash,
            @org.springframework.beans.factory.annotation.Value(
                    "${registerwerk.chains.starknet.max-fee-fri:50000000000000000000}") BigInteger maxFeeFri,
            ChainSubmissionExecutor submissions,
            ChainCryptoCapabilities capabilities) {
        this.accountClassHash = accountClassHash;
        this.capabilities = capabilities;
        this.maxFeeFri = maxFeeFri;
        this.chainConfigRepository = chainConfigRepository;
        this.walletSigner = walletSigner;
        this.objectMapper = objectMapper;
        this.erc20ClassHash = erc20ClassHash;
        this.erc3525ClassHash = erc3525ClassHash;
        this.submissions = submissions;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();
    }

    /** Fails fast with a clear message when the Sierra class was never declared/configured. */
    static BigInteger requireClassHash(String hash, String contract, String property) {
        BigInteger value = hash == null || hash.isBlank() ? BigInteger.ZERO : parseHexFelt(hash.trim());
        if (value.signum() == 0) {
            throw new IllegalStateException("The Starknet " + contract + " class hash is not configured. Declare "
                    + "the class on the target network (docs/blockchains/starknet-stellar.md), then set "
                    + property + ".");
        }
        return value;
    }

    // ── Token creation ────────────────────────────────────────────────────────

    /**
     * Deploys a new Cairo ERC-20 contract on the specified Starknet network.
     *
     * <p>Calls {@code UDC.deploy_contract(class_hash, salt, not_from_zero = false, calldata)} where the
     * constructor calldata encodes the asset name, symbol, decimals, initial supply, and
     * the registry operator as the initial recipient.
     *
     * @param assetId      Registerwerk asset UUID (encoded in the contract name)
     * @param network      MAINNET or TESTNET (Sepolia)
     * @param ownerAddress felt252 account address that will own the minted supply
     * @return future resolving to the Starknet invoke transaction hash (0x-prefixed)
     */
    public CompletableFuture<StarknetDeployment> createCairoErc20(UUID assetId, Network network, String ownerAddress) {
        log.info("Creating Cairo ERC-20: assetId={}, network={}", assetId, network);

        return submitOnChain(network, chain -> {
            String rpcUrl = chain.getRpcUrl();

            ChainSigner signer = walletSigner.starknetSignerForChain(chain.getId(), WalletRole.DEPLOYER);
            String accountAddress = walletSigner.chainAddressForWallet(chain.getId(), WalletRole.DEPLOYER);

            BigInteger senderFelt = parseHexFelt(accountAddress);

            BigInteger nonce = fetchNonce(rpcUrl, accountAddress);

            // Build the UDC deploy_contract calldata
            BigInteger salt = generateSalt(assetId);
            UdcCallBuild udcCall = buildUdcCalldata(assetId, salt, ownerAddress);

            String txHashHex = submit(rpcUrl, signer,
                    invoke(senderFelt, accountAddress, udcCall.invokeCalldata(), nonce));
            String contractAddress = "0x" + udcCall.contractAddress().toString(16);
            log.info("Cairo ERC-20 deployment submitted: assetId={} txHash={} contractAddress={}",
                    assetId, txHashHex, contractAddress);
            return new StarknetDeployment(txHashHex, contractAddress);
        });
    }

    /**
     * Creates a Cairo ERC-3525 (Semi-Fungible Token) deployment on Starknet via UDC.
     *
     * <p>The ERC-3525 Cairo contract is the Carbonable implementation (Apache-2.0), compiled to Sierra
     * and declared under a fixed class hash. The class hash must be declared on the target network before
     * this method is called. Configure it via {@code registerwerk.chains.starknet.erc3525-class-hash}.
     *
     * <p>Like {@link #createCairoErc20}, this uses the UDC {@code deploy_contract} entry point with the
     * ERC-3525 class hash. The token is deployed with the registry wallet as the initial owner.
     *
     * @param assetId      Registerwerk asset UUID
     * @param network      MAINNET or TESTNET
     * @param ownerAddress felt252 address of the initial owner
     * @return future resolving to the UDC deployment transaction hash
     */
    public CompletableFuture<StarknetDeployment> createCairoErc3525(UUID assetId, Network network, String ownerAddress) {
        log.info("Creating Cairo ERC-3525 (SFT): assetId={}, network={}", assetId, network);

        return submitOnChain(network, chain -> {
            String rpcUrl = chain.getRpcUrl();

            ChainSigner signer = walletSigner.starknetSignerForChain(chain.getId(), WalletRole.DEPLOYER);
            String accountAddress = walletSigner.chainAddressForWallet(chain.getId(), WalletRole.DEPLOYER);

            BigInteger senderFelt = parseHexFelt(accountAddress);

            BigInteger nonce = fetchNonce(rpcUrl, accountAddress);

            // ERC-3525 calldata uses the same UDC pattern as ERC-20
            BigInteger salt = generateSalt(assetId);
            UdcCallBuild udcCall = buildErc3525UdcCalldata(assetId, salt, ownerAddress);

            String txHashHex = submit(rpcUrl, signer,
                    invoke(senderFelt, accountAddress, udcCall.invokeCalldata(), nonce));
            String contractAddress = "0x" + udcCall.contractAddress().toString(16);
            log.info("Cairo ERC-3525 deployment submitted: assetId={} txHash={} contractAddress={}",
                    assetId, txHashHex, contractAddress);
            return new StarknetDeployment(txHashHex, contractAddress);
        });
    }

    /** Sends one call from the operator account of the network's Starknet chain; used by tooling and tests. */
    public CompletableFuture<String> invoke(
            Network network, String contractAddress, String entryPointName, List<BigInteger> args) {
        return invokeContract(network, contractAddress, entryPointName, args);
    }

    // ── Core invoke helper ────────────────────────────────────────────────────

    /**
     * Package-accessible for {@link StarknetErc3525AdminService}.
     *
     * @param entryPointName the Cairo external function name (e.g. {@code pause_slot});
     *                       the selector is derived via starknet_keccak internally —
     *                       callers must never pass pre-hashed hex here
     */
    CompletableFuture<String> invokeContract(
            Network network, String contractAddress, String entryPointName, List<BigInteger> args) {
        return submitOnChain(network, chain -> {
            String rpcUrl = chain.getRpcUrl();

            ChainSigner signer = walletSigner.starknetSignerForChain(chain.getId(), WalletRole.TOKEN_AGENT);
            String accountAddress = walletSigner.chainAddressForWallet(chain.getId(), WalletRole.TOKEN_AGENT);
            BigInteger senderFelt = parseHexFelt(accountAddress);

            BigInteger nonce = fetchNonce(rpcUrl, accountAddress);

            // SNIP-6 (Cairo 1 account) single-call calldata:
            // [calls_len, to, selector, calldata_len, ...calldata]
            BigInteger contractFelt = parseHexFelt(contractAddress);
            BigInteger selectorFelt = starknetKeccak(entryPointName);
            List<BigInteger> calldata = new ArrayList<>();
            calldata.add(BigInteger.ONE);     // calls_len
            calldata.add(contractFelt);
            calldata.add(selectorFelt);
            calldata.add(BigInteger.valueOf(args.size()));
            calldata.addAll(args);

            return submit(rpcUrl, signer, invoke(senderFelt, accountAddress, calldata, nonce));
        });
    }

    private <T> CompletableFuture<T> submitOnChain(
            Network network, Function<ChainConfig, T> submission) {
        ChainConfig chain = resolveChainConfig(network);
        return CompletableFuture.supplyAsync(() -> submissions.execute(
                chain.getId(), () -> submission.apply(chain)));
    }

    // ── RPC helpers ───────────────────────────────────────────────────────────

    private BigInteger fetchNonce(String rpcUrl, String accountAddress) {
        try {
            ObjectNode req = buildRpcRequest("starknet_getNonce",
                    objectMapper.createArrayNode()
                            .add("pre_confirmed")
                            .add(accountAddress));
            JsonNode result = callRpc(rpcUrl, req);
            return parseHexFelt(result.asText());
        } catch (Exception e) {
            // Fail fast: submitting with a guessed nonce yields opaque sequencer
            // rejections; the RPC error is the actionable signal.
            throw new RuntimeException("Could not fetch Starknet nonce for "
                    + accountAddress + ": " + e.getMessage(), e);
        }
    }

    private BigInteger fetchChainId(String rpcUrl) {
        try {
            ObjectNode req = buildRpcRequest("starknet_chainId",
                    objectMapper.createArrayNode());
            JsonNode result = callRpc(rpcUrl, req);
            return parseHexFelt(result.asText());
        } catch (Exception e) {
            // Never guess: the chain id is part of the signed hash.
            throw new IllegalStateException("Could not fetch the Starknet chain id: " + e.getMessage(), e);
        }
    }

    // ── Operator account ──────────────────────────────────────────────────

    /** The default signer account of a Starknet chain and whether it exists on chain. */
    public record AccountStatus(String address, boolean deployed) {}

    public AccountStatus accountStatus(UUID chainConfigId) {
        ChainConfig chain = requireStarknetChain(chainConfigId);
        String address = walletSigner.chainAddressForWallet(chainConfigId, WalletRole.DEPLOYER);
        return new AccountStatus(address, isDeployed(chain.getRpcUrl(), address));
    }

    /**
     * Deploys the account of the chain's default wallet (DEPLOY_ACCOUNT, version 3). The account pays for its
     * own deployment, so its precomputed address must hold enough STRK first.
     *
     * @return the transaction hash and the account address
     */
    public CompletableFuture<StarknetDeployment> deployAccount(UUID chainConfigId) {
        ChainConfig chain = requireStarknetChain(chainConfigId);
        // The class hash is part of the chain's capability for the account model (so a different account class per
        // scheme is data); the deployment-wide property is the fallback for a chain whose capability records none.
        BigInteger classHash = requireClassHash(
                capabilities.accountClassHash(chain.getId(), STARKNET_ACCOUNT_MODEL).orElse(accountClassHash),
                "operator account", "the chain's Starknet account capability or registerwerk.chains.starknet.account-class-hash");
        return CompletableFuture.supplyAsync(() -> submissions.execute(chain.getId(), () -> {
            ChainSigner signer = walletSigner.starknetSignerForChain(chain.getId(), WalletRole.DEPLOYER);
            AccountDeployment deployment = accountDeployment(signer.algorithm(), signer.publicKey());
            BigInteger publicKey = deployment.salt();
            String address = walletSigner.chainAddressForWallet(chain.getId(), WalletRole.DEPLOYER);
            BigInteger addressFelt = computeUdcContractAddress(deployment.salt(), classHash,
                    deployment.constructorCalldata());
            if (!addressFelt.equals(parseHexFelt(address))) {
                throw new IllegalStateException("The wallet address " + address + " is not the address of this "
                        + "key with the configured account class hash: the wallet was created for another class.");
            }
            if (isDeployed(chain.getRpcUrl(), address)) {
                throw new InvalidStateTransitionException("The Starknet account " + address
                        + " is already deployed.");
            }
            List<BigInteger> constructorCalldata = deployment.constructorCalldata();
            String txHash = submit(chain.getRpcUrl(), signer, new UnsignedTransaction() {
                @Override
                public BigInteger hash(BigInteger version, BigInteger chainId, FeeBounds bounds) {
                    return computeDeployAccountV3Hash(version, addressFelt, constructorCalldata, classHash,
                            publicKey, chainId, BigInteger.ZERO, bounds);
                }

                @Override
                public void describe(ObjectNode tx) {
                    tx.put("class_hash", hex(classHash));
                    tx.put("contract_address_salt", hex(publicKey));
                    tx.set("constructor_calldata", feltArray(constructorCalldata));
                }

                @Override
                public String type() {
                    return "DEPLOY_ACCOUNT";
                }

                @Override
                public BigInteger nonce() {
                    return BigInteger.ZERO;
                }
            });
            return new StarknetDeployment(txHash, address);
        }));
    }

    static boolean isPrivateKey(BigInteger scalar) {
        return scalar.signum() > 0 && scalar.compareTo(N) < 0;
    }

    /** The STRK fee token, at the same address on Mainnet, Sepolia and starknet-devnet. */
    private static final String STRK_TOKEN_ADDRESS =
            "0x04718f5a0fc34cc1af16a1cdee98ffb20c31f5cd61d6ab07201858f4287c938d";

    /** The STRK balance of {@code address} in fri (10⁻¹⁸ STRK): what pays the account's fees. */
    public BigInteger strkBalanceFri(String rpcUrl, String address) {
        try {
            ObjectNode call = objectMapper.createObjectNode();
            call.put("contract_address", STRK_TOKEN_ADDRESS);
            call.put("entry_point_selector", hex(starknetKeccak("balanceOf")));
            call.set("calldata", feltArray(List.of(parseHexFelt(address))));
            JsonNode result = callRpc(rpcUrl, buildRpcRequest("starknet_call",
                    objectMapper.createArrayNode().add(call).add("pre_confirmed")));
            return parseHexFelt(result.path(0).asText()).add(parseHexFelt(result.path(1).asText()).shiftLeft(128));
        } catch (Exception e) {
            throw new IllegalStateException("Could not read the STRK balance of " + address + ": " + e.getMessage(), e);
        }
    }

    static BigInteger publicKey(BigInteger privateKey) {
        return ecMulBlinded(privateKey, new BigInteger[]{GX, GY})[0];
    }

    /** {@code operator_wallet.account_model} of a Starknet account, the key of its capability. */
    static final String STARKNET_ACCOUNT_MODEL = "STARKNET_ACCOUNT";

    /** What deploying an account takes besides its class: the address salt and the constructor arguments. */
    record AccountDeployment(BigInteger salt, List<BigInteger> constructorCalldata) { }

    /**
     * How a signature scheme's public key becomes the salt and constructor arguments of its account class. The
     * STARK-curve account takes one felt, the x-coordinate; another scheme's key is not one felt (a lattice public key
     * is kilobytes), so it has its own class with its own arguments and is added here together with that class's hash
     * in the chain's capability. Until then a wallet of such a scheme cannot be deployed, rather than deployed wrongly.
     */
    static AccountDeployment accountDeployment(AlgorithmId scheme, byte[] publicKey) {
        if (scheme != AlgorithmId.STARK_ECDSA) {
            throw new IllegalStateException("No Starknet account class is wired for " + scheme.id() + ": the backend "
                    + "does not know the constructor arguments of an account that verifies it");
        }
        BigInteger key = new BigInteger(1, publicKey);
        return new AccountDeployment(key, List.of(key));
    }

    /** The address of an OpenZeppelin account: salt and constructor argument are the public key. */
    static BigInteger accountAddress(BigInteger publicKey, BigInteger accountClassHash) {
        return computeUdcContractAddress(publicKey, accountClassHash, List.of(publicKey));
    }

    private boolean isDeployed(String rpcUrl, String address) {
        try {
            callRpc(rpcUrl, buildRpcRequest("starknet_getClassHashAt",
                    objectMapper.createArrayNode().add("pre_confirmed").add(address)));
            return true;
        } catch (StarknetRpcException e) {
            if (e.code() == StarknetRpcException.CONTRACT_NOT_FOUND) {
                return false;
            }
            throw new IllegalStateException("Could not read the Starknet account " + address + ": "
                    + e.getMessage(), e);
        } catch (Exception e) {
            throw new IllegalStateException("Could not read the Starknet account " + address + ": "
                    + e.getMessage(), e);
        }
    }

    // ── Transaction outcome ───────────────────────────────────────────────

    /**
     * Final only once accepted on L1. A reverted execution is a failure as soon as the sequencer accepted the
     * block; an unknown hash is still pending.
     */
    StarknetFinalityReader.Result transactionResult(UUID chainConfigId, String transactionHash) {
        String rpcUrl = requireStarknetChain(chainConfigId).getRpcUrl();
        try {
            JsonNode status = callRpc(rpcUrl, buildRpcRequest("starknet_getTransactionStatus",
                    objectMapper.createArrayNode().add(transactionHash)));
            String finality = status.path("finality_status").asString("");
            boolean accepted = "ACCEPTED_ON_L2".equals(finality) || "ACCEPTED_ON_L1".equals(finality);
            if ("REJECTED".equals(finality)) {
                return StarknetFinalityReader.Result.failed(null, null,
                        status.path("failure_reason").asString("rejected by the sequencer"));
            }
            if (!accepted) {
                return StarknetFinalityReader.Result.pending();
            }
            boolean reverted = "REVERTED".equals(status.path("execution_status").asString(""));
            if (!reverted && !"ACCEPTED_ON_L1".equals(finality)) {
                return StarknetFinalityReader.Result.included();
            }
            JsonNode receipt = callRpc(rpcUrl, buildRpcRequest("starknet_getTransactionReceipt",
                    objectMapper.createArrayNode().add(transactionHash)));
            Long blockNumber = receipt.has("block_number") ? receipt.path("block_number").asLong() : null;
            String blockHash = receipt.has("block_hash") ? receipt.path("block_hash").asString() : null;
            if (reverted) {
                return StarknetFinalityReader.Result.failed(blockNumber, blockHash,
                        receipt.path("revert_reason").asString("execution reverted"));
            }
            return blockNumber == null || blockHash == null ? StarknetFinalityReader.Result.included()
                    : StarknetFinalityReader.Result.finalized(blockNumber, blockHash);
        } catch (StarknetRpcException e) {
            if (e.code() == StarknetRpcException.TXN_HASH_NOT_FOUND) {
                return StarknetFinalityReader.Result.pending();
            }
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Unable to read Starknet transaction " + transactionHash, e);
        }
    }

    private ChainConfig requireStarknetChain(UUID chainConfigId) {
        return chainConfigRepository.findById(chainConfigId)
                .filter(ChainConfig::isEnabled)
                .filter(c -> c.getChainType() == ChainConfig.ChainType.STARKNET)
                .orElseThrow(() -> new IllegalStateException(
                        "Enabled Starknet chain config not found: " + chainConfigId));
    }

    // ── Estimate, sign, submit ────────────────────────────────────────────

    private UnsignedTransaction invoke(BigInteger sender, String senderAddress, List<BigInteger> calldata,
                                       BigInteger nonce) {
        return new UnsignedTransaction() {
            @Override
            public BigInteger hash(BigInteger version, BigInteger chainId, FeeBounds bounds) {
                return computeInvokeHash(version, sender, calldata, chainId, nonce, bounds);
            }

            @Override
            public void describe(ObjectNode tx) {
                tx.put("sender_address", senderAddress);
                tx.set("calldata", feltArray(calldata));
                tx.set("account_deployment_data", objectMapper.createArrayNode());
            }

            @Override
            public String type() {
                return "INVOKE";
            }

            @Override
            public BigInteger nonce() {
                return nonce;
            }
        };
    }

    /**
     * Estimates the fee with a signed query-version transaction, refuses bounds above
     * {@code registerwerk.chains.starknet.max-fee-fri}, then signs and sends the transaction.
     *
     * @return the transaction hash
     */
    private String submit(String rpcUrl, ChainSigner signer, UnsignedTransaction transaction) {
        BigInteger chainId = fetchChainId(rpcUrl);
        String type = transaction.type();
        FeeBounds bounds;
        try {
            ObjectNode query = signedJson(transaction, QUERY_VERSION, chainId, FeeBounds.NONE, signer);
            ArrayNode params = objectMapper.createArrayNode();
            params.add(objectMapper.createArrayNode().add(query));
            params.add(objectMapper.createArrayNode());
            params.add("pre_confirmed");
            bounds = FeeBounds.fromEstimate(
                    callRpc(rpcUrl, buildRpcRequest("starknet_estimateFee", params)).path(0));
        } catch (Exception e) {
            throw new IllegalStateException("Starknet fee estimation failed for " + type + ": " + e.getMessage(), e);
        }
        if (bounds.maxFee().compareTo(maxFeeFri) > 0) {
            throw new IllegalStateException("Starknet " + type + " could cost up to " + bounds.maxFee()
                    + " fri, above the configured ceiling of " + maxFeeFri
                    + " (registerwerk.chains.starknet.max-fee-fri); nothing was sent.");
        }
        try {
            ObjectNode signed = signedJson(transaction, INVOKE_VERSION, chainId, bounds, signer);
            String method = "DEPLOY_ACCOUNT".equals(type)
                    ? "starknet_addDeployAccountTransaction" : "starknet_addInvokeTransaction";
            JsonNode result = callRpc(rpcUrl, buildRpcRequest(method, objectMapper.createArrayNode().add(signed)));
            return result.path("transaction_hash").asText();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to submit the Starknet " + type + " transaction: "
                    + e.getMessage(), e);
        }
    }

    private ObjectNode signedJson(UnsignedTransaction transaction, BigInteger version, BigInteger chainId,
                                  FeeBounds bounds, ChainSigner signer) {
        byte[] rs = signer.sign(toBytes32(transaction.hash(version, chainId, bounds)));
        BigInteger[] signature = {new BigInteger(1, Arrays.copyOfRange(rs, 0, 32)),
                new BigInteger(1, Arrays.copyOfRange(rs, 32, 64))};
        ObjectNode tx = objectMapper.createObjectNode();
        tx.put("type", transaction.type());
        tx.put("version", hex(version));
        transaction.describe(tx);
        tx.put("nonce", hex(transaction.nonce()));
        tx.set("signature", feltArray(List.of(signature[0], signature[1])));
        ObjectNode resourceBounds = objectMapper.createObjectNode();
        resourceBounds.set("l1_gas", boundNode(bounds.l1Gas()));
        resourceBounds.set("l2_gas", boundNode(bounds.l2Gas()));
        resourceBounds.set("l1_data_gas", boundNode(bounds.l1DataGas()));
        tx.set("resource_bounds", resourceBounds);
        tx.put("tip", "0x0");
        tx.set("paymaster_data", objectMapper.createArrayNode());
        tx.put("nonce_data_availability_mode", "L1");
        tx.put("fee_data_availability_mode", "L1");
        return tx;
    }

    private ArrayNode feltArray(List<BigInteger> felts) {
        ArrayNode array = objectMapper.createArrayNode();
        felts.forEach(f -> array.add(hex(f)));
        return array;
    }

    private static String hex(BigInteger felt) {
        return "0x" + felt.toString(16);
    }

    private ObjectNode boundNode(ResourceBound bound) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("max_amount", hex(bound.maxAmount()));
        node.put("max_price_per_unit", hex(bound.maxPricePerUnit()));
        return node;
    }

    private JsonNode callRpc(String rpcUrl, ObjectNode request) throws Exception {
        String body = objectMapper.writeValueAsString(request);
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(rpcUrl))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(Duration.ofSeconds(60))
                .build();

        HttpResponse<String> response = httpClient.send(httpRequest,
                HttpResponse.BodyHandlers.ofString());

        JsonNode root = objectMapper.readTree(response.body());
        JsonNode error = root.path("error");
        if (!error.isMissingNode()) {
            throw new StarknetRpcException(error.path("code").asInt(), "Starknet RPC error: " + error);
        }
        return root.path("result");
    }

    private ObjectNode buildRpcRequest(String method, ArrayNode params) {
        ObjectNode req = objectMapper.createObjectNode();
        req.put("jsonrpc", "2.0");
        req.put("method", method);
        req.set("params", params);
        req.put("id", 1);
        return req;
    }

    // ── Calldata builders ─────────────────────────────────────────────────────

    /**
     * Bundles the SNIP-6 {@code __execute__} calldata for a UDC deploy call together with the
     * address the UDC will deploy to, so callers don't have to recompute
     * {@link #computeUdcContractAddress} a second time from scratch.
     */
    private record UdcCallBuild(List<BigInteger> invokeCalldata, BigInteger contractAddress) {}

    private UdcCallBuild buildUdcCalldata(UUID assetId, BigInteger salt, String ownerAddress) {
        BigInteger classHash = requireClassHash(erc20ClassHash, "EwpgERC20",
                "registerwerk.chains.starknet.erc20-class-hash");
        BigInteger ownerFelt = ownerAddress.isBlank() ? BigInteger.ZERO : parseHexFelt(ownerAddress);

        // Constructor of contracts/cairo EwpgERC20: (name: ByteArray, symbol: ByteArray,
        // registry: ContractAddress). Supply is zero at deployment — issuance happens
        // later through registry-gated mint with whitelist + cap enforcement.
        String name   = "Registerwerk Asset";
        String symbol = assetId.toString().substring(0, 8).toUpperCase();

        List<BigInteger> constructorCalldata = new ArrayList<>(byteArrayFelts(name));
        constructorCalldata.addAll(byteArrayFelts(symbol));
        constructorCalldata.add(ownerFelt);
        BigInteger contractAddress = computeUdcContractAddress(salt, classHash, constructorCalldata);

        log.info("Precomputed Starknet ERC-20 address for asset {}: 0x{}",
                assetId, contractAddress.toString(16));

        return new UdcCallBuild(wrapUdcCall(classHash, salt, constructorCalldata), contractAddress);
    }

    /**
     * Wraps a UDC {@code deploy_contract(class_hash, salt, not_from_zero = false, calldata)} call in
     * SNIP-6 (Cairo 1 account) {@code __execute__} calldata:
     * {@code [calls_len = 1, to = UDC, selector, calldata_len, ...udcArgs]}.
     */
    private static List<BigInteger> wrapUdcCall(
            BigInteger classHash, BigInteger salt, List<BigInteger> constructorCalldata) {
        BigInteger udcFelt = parseHexFelt(UDC_ADDRESS);
        BigInteger selectorFelt = UDC_DEPLOY_SELECTOR;

        List<BigInteger> udcArgs = new ArrayList<>();
        udcArgs.add(classHash);
        udcArgs.add(salt);
        udcArgs.add(BigInteger.ZERO);  // not_from_zero = false: the address does not depend on the deployer
        udcArgs.add(BigInteger.valueOf(constructorCalldata.size()));
        udcArgs.addAll(constructorCalldata);

        List<BigInteger> fullCalldata = new ArrayList<>();
        fullCalldata.add(BigInteger.ONE);   // calls_len
        fullCalldata.add(udcFelt);
        fullCalldata.add(selectorFelt);
        fullCalldata.add(BigInteger.valueOf(udcArgs.size()));
        fullCalldata.addAll(udcArgs);
        return fullCalldata;
    }

    /**
     * Builds UDC calldata for the Cairo ERC-3525 (SFT) constructor.
     *
     * <p>The EwpgERC3525 Cairo constructor takes
     * {@code (name: ByteArray, symbol: ByteArray, value_decimals: u8, registry_admin: ContractAddress,
     * asset_id: u256)}; u256 serializes as (low, high).
     */
    private UdcCallBuild buildErc3525UdcCalldata(UUID assetId, BigInteger salt, String ownerAddress) {
        BigInteger classHash = requireClassHash(erc3525ClassHash, "EwpgERC3525",
                "registerwerk.chains.starknet.erc3525-class-hash");
        BigInteger ownerFelt = ownerAddress.isBlank() ? BigInteger.ZERO : parseHexFelt(ownerAddress);

        String name   = "Registerwerk Bond";
        String symbol = "RWB" + assetId.toString().substring(0, 4).toUpperCase();
        BigInteger decimalsFelt = BigInteger.valueOf(ERC3525_VALUE_DECIMALS);

        // Encode assetId as a Cairo u256 (low: u128, high: u128): combine the UUID into one
        // unsigned 128-bit BigInteger, then split with the same mask convention
        // StarknetErc3525AdminService.slotFelts() uses elsewhere in this module.
        byte[] assetIdBytes = new byte[16];
        long hiLong = assetId.getMostSignificantBits();
        long loLong = assetId.getLeastSignificantBits();
        for (int i = 7; i >= 0; i--) { assetIdBytes[8 + i] = (byte) (loLong & 0xFF); loLong >>= 8; }
        for (int i = 7; i >= 0; i--) { assetIdBytes[i]     = (byte) (hiLong & 0xFF); hiLong >>= 8; }
        BigInteger assetIdValue = new BigInteger(1, assetIdBytes);
        BigInteger mask128 = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE);
        BigInteger assetIdLow  = assetIdValue.and(mask128);
        BigInteger assetIdHigh = assetIdValue.shiftRight(128).and(mask128);

        List<BigInteger> constructorCalldata = new ArrayList<>(byteArrayFelts(name));
        constructorCalldata.addAll(byteArrayFelts(symbol));
        constructorCalldata.addAll(List.of(decimalsFelt, ownerFelt, assetIdLow, assetIdHigh));
        BigInteger contractAddress = computeUdcContractAddress(salt, classHash, constructorCalldata);

        log.info("Precomputed Starknet ERC-3525 address for asset {}: 0x{}",
                assetId, contractAddress.toString(16));

        return new UdcCallBuild(wrapUdcCall(classHash, salt, constructorCalldata), contractAddress);
    }

    private BigInteger generateSalt(UUID assetId) {
        // Deterministic salt from the UUID — unique per asset, replayable
        byte[] uuidBytes = new byte[16];
        long hi = assetId.getMostSignificantBits();
        long lo = assetId.getLeastSignificantBits();
        for (int i = 7; i >= 0; i--) { uuidBytes[8 + i] = (byte)(lo & 0xFF); lo >>= 8; }
        for (int i = 7; i >= 0; i--) { uuidBytes[i]     = (byte)(hi & 0xFF); hi >>= 8; }
        return new BigInteger(1, uuidBytes).mod(N);
    }

    // ── Transaction hash (Invoke v3, SNIP-8) ─────────────────────────────────

    /**
     * Computes the Starknet Invoke v3 transaction hash per SNIP-8, with tip = 0, empty
     * paymaster / account-deployment data, and L1 data-availability for both nonce and fee
     * (the packed DA-modes felt is therefore 0). A sequencer recomputes exactly this hash
     * before verifying the signature — any deviation invalidates every transaction this
     * service submits. Package-visible so {@code StarknetInvokeV3HashTest} can pin it
     * against the starknet.py reference vector.
     */
    static BigInteger computeInvokeV3Hash(
            BigInteger senderAddress, List<BigInteger> calldata,
            BigInteger chainId, BigInteger nonce,
            ResourceBound l1Gas, ResourceBound l2Gas, ResourceBound l1DataGas) {
        return computeInvokeHash(INVOKE_VERSION, senderAddress, calldata, chainId, nonce,
                new FeeBounds(l1Gas, l2Gas, l1DataGas));
    }

    private static BigInteger feeFieldsHash(FeeBounds bounds) {
        BigInteger tip = BigInteger.ZERO;
        return StarkPoseidonHash.hashMany(List.of(
                tip, bounds.l1Gas().toFelt(), bounds.l2Gas().toFelt(), bounds.l1DataGas().toFelt()));
    }

    private static BigInteger computeInvokeHash(
            BigInteger version, BigInteger senderAddress, List<BigInteger> calldata,
            BigInteger chainId, BigInteger nonce, FeeBounds bounds) {

        BigInteger emptyHash = StarkPoseidonHash.hashMany(List.of()); // paymaster / deployment data

        return StarkPoseidonHash.hashMany(List.of(
                INVOKE_PREFIX,
                version,
                senderAddress,
                feeFieldsHash(bounds),
                emptyHash,          // paymaster_data
                chainId,
                nonce,
                BigInteger.ZERO,    // (nonce_da_mode << 32) | fee_da_mode — both L1 (0)
                emptyHash,          // account_deployment_data
                StarkPoseidonHash.hashMany(calldata)));
    }

    /** DEPLOY_ACCOUNT version 3 hash (SNIP-8), with tip 0, no paymaster and L1 data availability. */
    static BigInteger computeDeployAccountV3Hash(
            BigInteger version, BigInteger contractAddress, List<BigInteger> constructorCalldata,
            BigInteger classHash, BigInteger salt, BigInteger chainId, BigInteger nonce, FeeBounds bounds) {
        return StarkPoseidonHash.hashMany(List.of(
                DEPLOY_ACCOUNT_PREFIX,
                version,
                contractAddress,
                feeFieldsHash(bounds),
                StarkPoseidonHash.hashMany(List.of()), // paymaster_data
                chainId,
                nonce,
                BigInteger.ZERO,    // both data-availability modes L1
                StarkPoseidonHash.hashMany(constructorCalldata),
                classHash,
                salt));
    }

    // ── Deterministic contract address ────────────────────────────────────────

    /** Pedersen prefix felt: ASCII "STARKNET_CONTRACT_ADDRESS". */
    private static final BigInteger CONTRACT_ADDRESS_PREFIX =
            new BigInteger(1, "STARKNET_CONTRACT_ADDRESS".getBytes(StandardCharsets.US_ASCII));

    /** Contract addresses live below 2^251 − 256. */
    private static final BigInteger ADDR_BOUND =
            BigInteger.ONE.shiftLeft(251).subtract(BigInteger.valueOf(256));

    /**
     * Precomputes the address the UDC will deploy to ({@code compute_contract_address},
     * Pedersen-based in every protocol version). With {@code unique = false} the deployer
     * felt is 0, so the address depends only on (salt, classHash, constructor calldata) —
     * the Starknet equivalent of the CREATE2 precomputation {@code AssetTokenFactory}
     * does on EVM chains. Logged at deploy time so operators know the token address
     * before the transaction is even confirmed.
     */
    static BigInteger computeUdcContractAddress(
            BigInteger salt, BigInteger classHash, List<BigInteger> constructorCalldata) {
        return StarkPedersenHash.hashOnElements(List.of(
                CONTRACT_ADDRESS_PREFIX,
                BigInteger.ZERO,   // deployer (UDC unique = false → origin-independent)
                salt,
                classHash,
                StarkPedersenHash.hashOnElements(constructorCalldata)))
                .mod(ADDR_BOUND);
    }

    // ── STARK ECDSA ───────────────────────────────────────────────────────────

    /**
     * Signs a message hash with the STARK curve ECDSA algorithm.
     *
     * <p>Uses RFC 6979 deterministic k generation with SHA-256 to prevent nonce reuse.
     *
     * @param privKey 32-byte STARK curve private key scalar
     * @param msgHash field element to sign
     * @return [r, s] signature pair
     */
    public static BigInteger[] starkSign(BigInteger privKey, BigInteger msgHash) {
        BigInteger k = rfc6979Nonce(privKey, msgHash);
        return starkSignWithK(privKey, msgHash, k);
    }

    public static BigInteger[] starkSignWithK(BigInteger privKey, BigInteger msgHash, BigInteger k) {
        BigInteger[] kG = ecMulBlinded(k, new BigInteger[]{GX, GY});
        BigInteger r = kG[0].mod(N);
        if (r.equals(BigInteger.ZERO)) {
            throw new IllegalStateException("STARK ECDSA: r == 0; choose a different k");
        }
        // s = k^-1 (h + r·x), computed as (b·k)^-1 (b·h + b·r·x) for a random b, so that neither the
        // inversion nor the multiplication by the private key runs on the secret values themselves.
        BigInteger b = randomBelowN();
        BigInteger s = b.multiply(k).mod(N).modInverse(N)
                .multiply(b.multiply(msgHash).add(b.multiply(r).mod(N).multiply(privKey))).mod(N);
        if (s.equals(BigInteger.ZERO)) {
            throw new IllegalStateException("STARK ECDSA: s == 0; choose a different k");
        }
        return new BigInteger[]{r, s};
    }

    /**
     * RFC 6979 deterministic nonce generation.
     * Uses HMAC-SHA256 over the private key and message hash to produce a deterministic k.
     */
    private static BigInteger rfc6979Nonce(BigInteger privKey, BigInteger msgHash) {
        byte[] x = toBytes32(privKey);
        byte[] h1 = toBytes32(msgHash);

        byte[] V = new byte[32];
        java.util.Arrays.fill(V, (byte) 0x01);
        byte[] K = new byte[32];
        java.util.Arrays.fill(K, (byte) 0x00);

        K = hmacSha256(K, concat(V, new byte[]{0x00}, x, h1));
        V = hmacSha256(K, V);
        K = hmacSha256(K, concat(V, new byte[]{0x01}, x, h1));
        V = hmacSha256(K, V);

        for (int attempt = 0; attempt < 100; attempt++) {
            V = hmacSha256(K, V);
            BigInteger k = new BigInteger(1, V).mod(N);
            if (k.compareTo(BigInteger.ONE) >= 0 && k.compareTo(N) < 0) {
                return k;
            }
            K = hmacSha256(K, concat(V, new byte[]{0x00}));
            V = hmacSha256(K, V);
        }
        throw new IllegalStateException("RFC 6979: failed to generate valid k after 100 attempts");
    }

    // ── EC arithmetic (Weierstrass, affine coordinates) ───────────────────────

    public static BigInteger[] ecAdd(BigInteger[] p1, BigInteger[] p2) {
        if (p1 == null) return p2;
        if (p2 == null) return p1;
        if (p1[0].equals(p2[0])) {
            if (p1[1].equals(p2[1])) return ecDouble(p1);
            return null; // point at infinity
        }
        BigInteger lam = p2[1].subtract(p1[1])
                .multiply(p2[0].subtract(p1[0]).modInverse(P)).mod(P);
        BigInteger x = lam.pow(2).subtract(p1[0]).subtract(p2[0]).mod(P);
        BigInteger y = lam.multiply(p1[0].subtract(x)).subtract(p1[1]).mod(P);
        return new BigInteger[]{x.mod(P), y.mod(P)};
    }

    public static BigInteger[] ecDouble(BigInteger[] p) {
        if (p == null) return null;
        BigInteger lam = ALPHA.add(p[0].pow(2).multiply(BigInteger.valueOf(3)))
                .multiply(p[1].multiply(BigInteger.TWO).modInverse(P)).mod(P);
        BigInteger x = lam.pow(2).subtract(p[0].multiply(BigInteger.TWO)).mod(P);
        BigInteger y = lam.multiply(p[0].subtract(x)).subtract(p[1]).mod(P);
        return new BigInteger[]{x.mod(P), y.mod(P)};
    }

    public static BigInteger[] ecMul(BigInteger scalar, BigInteger[] point) {
        BigInteger[] result = null;
        BigInteger[] addend = point;
        scalar = scalar.mod(N);
        while (scalar.signum() > 0) {
            if (scalar.testBit(0)) {
                result = ecAdd(result, addend);
            }
            addend = ecDouble(addend);
            scalar = scalar.shiftRight(1);
        }
        return result;
    }

    /** Extra bits of the scalar blinding factor. */
    private static final int BLINDING_BITS = 64;
    private static final java.security.SecureRandom BLINDING_RANDOM = new java.security.SecureRandom();

    /**
     * {@code scalar·point} for a <em>secret</em> scalar in [1, N). The scalar is replaced by
     * {@code scalar + m·N} (random {@code m}, top bit set, so the same point and always the same bit length)
     * and processed with a Montgomery ladder, which does one addition and one doubling per bit whatever the
     * bit is. {@link BigInteger} arithmetic is still not constant-time; blinding is what keeps its timing from
     * following the secret.
     */
    static BigInteger[] ecMulBlinded(BigInteger scalar, BigInteger[] point) {
        BigInteger m = new BigInteger(BLINDING_BITS - 1, BLINDING_RANDOM).setBit(BLINDING_BITS - 1);
        BigInteger blinded = scalar.add(m.multiply(N));
        BigInteger[] r0 = point;
        BigInteger[] r1 = ecDouble(point);
        for (int bit = blinded.bitLength() - 2; bit >= 0; bit--) {
            if (blinded.testBit(bit)) {
                r0 = ecAdd(r0, r1);
                r1 = ecDouble(r1);
            } else {
                r1 = ecAdd(r0, r1);
                r0 = ecDouble(r0);
            }
        }
        return r0;
    }

    static BigInteger randomBelowN() {
        BigInteger value;
        do {
            value = new BigInteger(N.bitLength(), BLINDING_RANDOM);
        } while (value.signum() == 0 || value.compareTo(N) >= 0);
        return value;
    }

    // ── starknet_keccak ───────────────────────────────────────────────────────

    /**
     * starknet_keccak = keccak256(data) & ((1 << 250) − 1).
     * Used for computing function selectors and the "invoke" prefix felt252.
     */
    public static BigInteger starknetKeccak(String text) {
        return starknetKeccak(text.getBytes(StandardCharsets.UTF_8));
    }

    public static BigInteger starknetKeccak(byte[] data) {
        byte[] hash = keccak256(data);
        BigInteger result = new BigInteger(1, hash);
        return result.and(BigInteger.ONE.shiftLeft(250).subtract(BigInteger.ONE));
    }

    // ── Utilities ─────────────────────────────────────────────────────────────

    public static BigInteger parseHexFelt(String hex) {
        return de.makibytes.registerwerk.blockchain.api.StarknetFeltUtils.parseHexFelt(hex);
    }

    /**
     * Serde of a Cairo {@code ByteArray}: the number of full 31-byte words, those words, then the remaining
     * bytes as a pending word and their count.
     */
    static List<BigInteger> byteArrayFelts(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        int fullWords = bytes.length / 31;
        List<BigInteger> felts = new ArrayList<>(fullWords + 3);
        felts.add(BigInteger.valueOf(fullWords));
        for (int i = 0; i < fullWords; i++) {
            felts.add(new BigInteger(1, java.util.Arrays.copyOfRange(bytes, i * 31, (i + 1) * 31)));
        }
        int pending = bytes.length - fullWords * 31;
        felts.add(pending == 0 ? BigInteger.ZERO
                : new BigInteger(1, java.util.Arrays.copyOfRange(bytes, fullWords * 31, bytes.length)));
        felts.add(BigInteger.valueOf(pending));
        return felts;
    }

    private static BigInteger shortStringToFelt(String s) {
        String truncated = s.length() > 31 ? s.substring(0, 31) : s;
        return new BigInteger(1, truncated.getBytes(StandardCharsets.US_ASCII));
    }

    /** Package-accessible wrapper for {@link StarknetErc3525AdminService}. */
    BigInteger shortStringToFeltPublic(String s) {
        return shortStringToFelt(s);
    }

    private ChainConfig resolveChainConfig(Network network) {
        ChainConfig.NetworkType netType = network == Network.MAINNET
                ? ChainConfig.NetworkType.MAINNET
                : ChainConfig.NetworkType.TESTNET;
        return chainConfigRepository
                .findByChainTypeAndEnabledTrue(ChainConfig.ChainType.STARKNET).stream()
                .filter(c -> c.getNetworkType() == netType)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "No enabled Starknet chain config for " + network
                        + ". Add a Starknet node via the Operator Portal → Network Nodes."));
    }

    private static byte[] toBytes32(BigInteger value) {
        byte[] raw = value.toByteArray();
        if (raw.length == 32) return raw;
        byte[] out = new byte[32];
        if (raw.length < 32) {
            System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
        } else {
            // strip leading sign byte (BigInteger may add one)
            System.arraycopy(raw, raw.length - 32, out, 0, 32);
        }
        return out;
    }

    private static byte[] concat(byte[]... arrays) {
        int total = 0;
        for (byte[] a : arrays) total += a.length;
        byte[] result = new byte[total];
        int pos = 0;
        for (byte[] a : arrays) {
            System.arraycopy(a, 0, result, pos, a.length);
            pos += a.length;
        }
        return result;
    }

    private static byte[] hmacSha256(byte[] key, byte[] data) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    private static byte[] keccak256(byte[] data) {
        // Web3j's Hash.sha3 computes Keccak-256 (not SHA3-256)
        return org.web3j.crypto.Hash.sha3(data);
    }

}
