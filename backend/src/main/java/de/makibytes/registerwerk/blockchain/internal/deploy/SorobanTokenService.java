package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.wallet.api.ChainSigner;
import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.blockchain.api.EvmUtils;
import de.makibytes.registerwerk.blockchain.api.NativeTransactionOutcome;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.finality.api.ChainSubmissionExecutor;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.stellar.sdk.Address;
import org.stellar.sdk.KeyPair;
import org.stellar.sdk.SorobanServer;
import org.stellar.sdk.Transaction;
import org.stellar.sdk.TransactionBuilder;
import org.stellar.sdk.TransactionBuilderAccount;
import org.stellar.sdk.operations.InvokeHostFunctionOperation;
import org.stellar.sdk.requests.sorobanrpc.GetLedgersRequest;
import org.stellar.sdk.requests.sorobanrpc.GetLedgersRequest.PaginationOptions;
import org.stellar.sdk.responses.sorobanrpc.GetTransactionResponse;
import org.stellar.sdk.responses.sorobanrpc.SendTransactionResponse;
import org.stellar.sdk.responses.sorobanrpc.SimulateTransactionResponse;
import org.stellar.sdk.scval.Scv;
import org.stellar.sdk.xdr.LedgerEntry;
import org.stellar.sdk.xdr.LedgerEntryType;
import org.stellar.sdk.xdr.LedgerKey;
import org.stellar.sdk.xdr.SCVal;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;

/**
 * The Soroban token of {@code contracts/soroban} on Stellar, through Stellar RPC: deployment of the token with
 * its allowlist verifier and compliance contract, contract calls signed by the registry account, and reads.
 *
 * <p>The three contract codes are uploaded once per network ({@code stellar contract upload}); their WASM
 * hashes are configuration. Stellar has no probabilistic finality: a transaction of a closed ledger is final.
 */
@Service
public class SorobanTokenService {

    private static final Logger log = LoggerFactory.getLogger(SorobanTokenService.class);

    /** How long a submitted transaction is awaited; it expires after {@link #VALIDITY_SECONDS}. */
    private static final Duration CONFIRMATION_TIMEOUT = Duration.ofSeconds(60);
    private static final long VALIDITY_SECONDS = 45;
    private static final int MAX_NAME_BYTES = 32;

    private final ChainConfigRepository chainConfigRepository;
    private final WalletSigner walletSigner;
    private final ChainSubmissionExecutor submissions;
    private final AssetLookupPort assetLookupPort;
    private final String tokenWasmHash;
    private final String allowlistWasmHash;
    private final String complianceWasmHash;
    private final long maxFeeStroops;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, SorobanServer> servers = new ConcurrentHashMap<>();

    public SorobanTokenService(
            ChainConfigRepository chainConfigRepository,
            WalletSigner walletSigner,
            ChainSubmissionExecutor submissions,
            AssetLookupPort assetLookupPort,
            @Value("${registerwerk.chains.stellar.token-wasm-hash:}") String tokenWasmHash,
            @Value("${registerwerk.chains.stellar.allowlist-wasm-hash:}") String allowlistWasmHash,
            @Value("${registerwerk.chains.stellar.compliance-wasm-hash:}") String complianceWasmHash,
            @Value("${registerwerk.chains.stellar.max-fee-stroops:500000000}") long maxFeeStroops) {
        this.chainConfigRepository = chainConfigRepository;
        this.walletSigner = walletSigner;
        this.submissions = submissions;
        this.assetLookupPort = assetLookupPort;
        this.tokenWasmHash = tokenWasmHash;
        this.allowlistWasmHash = allowlistWasmHash;
        this.complianceWasmHash = complianceWasmHash;
        this.maxFeeStroops = maxFeeStroops;
    }

    /** {@code txHash} is the last transaction: its success implies the whole deployment. */
    public record SorobanDeployment(String txHash, String contractAddress) {}

    private record Session(SorobanServer server, org.stellar.sdk.Network passphrase, ChainSigner signer) {
        /** The account's public identity: it holds no secret, the signer signs. */
        KeyPair registry() {
            return StellarSigning.account(signer);
        }
    }

    private record Submitted(String txHash, SCVal result) {}

    // ── Deployment ────────────────────────────────────────────────────────

    /**
     * Deploys the compliance contract, the allowlist verifier and the token (0 decimals), then binds the token
     * to the compliance contract. The registry account is admin and manager of all three.
     */
    public CompletableFuture<SorobanDeployment> createToken(UUID assetId, Network network, String ownerAddress) {
        // Refused before any network call or transaction.
        byte[] tokenCode = requireWasmHash(tokenWasmHash, "token", "token-wasm-hash");
        byte[] allowlistCode = requireWasmHash(allowlistWasmHash, "identity allowlist", "allowlist-wasm-hash");
        byte[] complianceCode = requireWasmHash(complianceWasmHash, "compliance", "compliance-wasm-hash");
        AssetLookupPort.AssetInfo asset = assetLookupPort.findById(assetId)
                .orElseThrow(() -> new EntityNotFoundException("Asset", assetId));
        String name = SolanaTokenService.truncateUtf8(asset.name(), MAX_NAME_BYTES);
        String symbol = asset.isin() != null && !asset.isin().isBlank() ? asset.isin() : EvmUtils.tokenSymbol(asset);

        return onChain(resolveChain(network), WalletRole.DEPLOYER, session -> {
            String registry = session.registry().getAccountId();
            if (ownerAddress != null && !ownerAddress.isBlank() && !ownerAddress.equals(registry)) {
                throw new IllegalStateException("The Soroban token admin must be the registry account " + registry
                        + ", not " + ownerAddress);
            }
            SCVal admin = Scv.toAddress(registry);
            String compliance = create(session, complianceCode, List.of(admin)).contractId();
            String allowlist = create(session, allowlistCode, List.of(admin)).contractId();
            String token = create(session, tokenCode, List.of(utf8(name), utf8(symbol), admin,
                    Scv.toAddress(compliance), Scv.toAddress(allowlist))).contractId();
            Submitted bound = submit(session, invocation(compliance, "bind_token",
                    List.of(Scv.toAddress(token), admin)));
            log.info("Soroban token deployed: assetId={} token={} compliance={} allowlist={} tx={}",
                    assetId, token, compliance, allowlist, bound.txHash());
            return new SorobanDeployment(bound.txHash(), token);
        });
    }

    /** Calls a contract function as the registry account and waits for the ledger. */
    public CompletableFuture<String> invoke(Network network, String contractId, String function, List<SCVal> args) {
        return onChain(resolveChain(network), WalletRole.TOKEN_AGENT,
                session -> submit(session, invocation(contractId, function, args)).txHash());
    }

    /** The registry account that signs and is the admin and manager of the tokens it deployed. */
    public String registryAccount(Network network) {
        return session(resolveChain(network), WalletRole.TOKEN_AGENT).registry().getAccountId();
    }

    /** Evaluates a read-only contract function; nothing is submitted. */
    public SCVal read(Network network, String contractId, String function, List<SCVal> args) {
        ChainConfig chain = resolveChain(network);
        Session session = session(chain, WalletRole.TOKEN_AGENT);
        try {
            SimulateTransactionResponse simulation = session.server()
                    .simulateTransaction(build(session, invocation(contractId, function, args)));
            requireSimulated(simulation, function);
            return simulation.getResults().getFirst().parseXdr();
        } catch (IOException e) {
            throw new IllegalStateException("Could not read " + function + " of " + contractId + ": "
                    + e.getMessage(), e);
        }
    }

    // ── Outcomes and balances ─────────────────────────────────────────────

    /** Stellar ledgers are final: success or failure of a transaction in a closed ledger does not change. */
    public NativeTransactionOutcome transactionOutcome(UUID chainConfigId, String txHash) {
        SorobanServer server = server(requireStellarChain(chainConfigId).getRpcUrl());
        try {
            GetTransactionResponse response = server.getTransaction(txHash);
            return switch (response.getStatus()) {
                case NOT_FOUND -> NativeTransactionOutcome.pending();
                case FAILED -> NativeTransactionOutcome.failed(response.getLedger(), null,
                        "transaction failed: " + response.parseResultXdr().getResult().getDiscriminant());
                case SUCCESS -> NativeTransactionOutcome.finalized(response.getLedger(),
                        ledgerHash(server, response.getLedger()));
            };
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read Stellar transaction " + txHash + ": " + e.getMessage(), e);
        }
    }

    private static String ledgerHash(SorobanServer server, long sequence) throws IOException {
        return server.getLedgers(GetLedgersRequest.builder().startLedger(sequence)
                        .pagination(PaginationOptions.builder().limit(1L).build()).build())
                .getLedgers().getFirst().getHash();
    }

    /** The XLM balance in stroops (10⁻⁷ XLM); zero for an account that does not exist yet. */
    public BigInteger xlmBalanceStroops(String rpcUrl, String address) {
        try {
            LedgerKey key = LedgerKey.builder().discriminant(LedgerEntryType.ACCOUNT)
                    .account(LedgerKey.LedgerKeyAccount.builder()
                            .accountID(KeyPair.fromAccountId(address).getXdrAccountId()).build())
                    .build();
            var entries = server(rpcUrl).getLedgerEntries(List.of(key)).getEntries();
            if (entries == null || entries.isEmpty()) {
                return BigInteger.ZERO;
            }
            LedgerEntry.LedgerEntryData data = LedgerEntry.LedgerEntryData.fromXdrBase64(entries.getFirst().getXdr());
            return BigInteger.valueOf(data.getAccount().getBalance().getInt64());
        } catch (IOException e) {
            throw new IllegalStateException("Could not read the Stellar account " + address + ": " + e.getMessage(), e);
        }
    }

    // ── Submission ────────────────────────────────────────────────────────

    private record Created(String txHash, String contractId) {}

    private Created create(Session session, byte[] wasmHash, List<SCVal> constructorArgs) {
        byte[] salt = new byte[32];
        random.nextBytes(salt);
        Submitted submitted = submit(session, InvokeHostFunctionOperation.createContractOperationBuilder(
                wasmHash, new Address(session.registry().getAccountId()), constructorArgs, salt).build());
        return new Created(submitted.txHash(), Scv.fromAddress(submitted.result()).toString());
    }

    private static InvokeHostFunctionOperation invocation(String contractId, String function, List<SCVal> args) {
        return InvokeHostFunctionOperation.invokeContractFunctionOperationBuilder(contractId, function, args).build();
    }

    private Transaction build(Session session, InvokeHostFunctionOperation operation) throws IOException {
        TransactionBuilderAccount account = session.server().getAccount(session.registry().getAccountId());
        return new TransactionBuilder(account, session.passphrase())
                .setBaseFee(Transaction.MIN_BASE_FEE)
                .setTimeout(VALIDITY_SECONDS)
                .addOperation(operation)
                .build();
    }

    private static void requireSimulated(SimulateTransactionResponse simulation, String what) {
        if (simulation.getError() != null) {
            throw new IllegalStateException("Stellar refused " + what + " in simulation: " + simulation.getError());
        }
    }

    /**
     * Simulates (footprint, resources and authorisation), refuses a fee above
     * {@code registerwerk.chains.stellar.max-fee-stroops}, signs, sends and waits for the ledger. The result is
     * the simulated return value, which for a contract creation is the new contract's address.
     */
    private Submitted submit(Session session, InvokeHostFunctionOperation operation) {
        try {
            Transaction unsigned = build(session, operation);
            SimulateTransactionResponse simulation = session.server().simulateTransaction(unsigned);
            requireSimulated(simulation, "the transaction");
            Transaction prepared = session.server().prepareTransaction(unsigned, simulation);
            if (prepared.getFee() > maxFeeStroops) {
                throw new IllegalStateException("The Stellar transaction could cost up to " + prepared.getFee()
                        + " stroops, above the configured ceiling of " + maxFeeStroops
                        + " (registerwerk.chains.stellar.max-fee-stroops); nothing was sent.");
            }
            StellarSigning.sign(prepared, session.signer());
            SendTransactionResponse sent = session.server().sendTransaction(prepared);
            if (sent.getStatus() != SendTransactionResponse.SendTransactionStatus.PENDING) {
                throw new IllegalStateException("Stellar did not accept the transaction: " + sent.getStatus()
                        + (sent.getErrorResultXdr() == null ? "" : " "
                        + sent.parseErrorResultXdr().getResult().getDiscriminant()));
            }
            awaitSuccess(session.server(), sent.getHash());
            return new Submitted(sent.getHash(), simulation.getResults().getFirst().parseXdr());
        } catch (IOException e) {
            throw new IllegalStateException("Stellar transaction failed: " + e.getMessage(), e);
        }
    }

    private static void awaitSuccess(SorobanServer server, String txHash) throws IOException {
        long deadline = System.nanoTime() + CONFIRMATION_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            GetTransactionResponse response = server.getTransaction(txHash);
            switch (response.getStatus()) {
                case SUCCESS -> {
                    return;
                }
                case FAILED -> throw new IllegalStateException("Stellar transaction " + txHash + " failed: "
                        + response.parseResultXdr().getResult().getDiscriminant());
                case NOT_FOUND -> LockSupport.parkNanos(Duration.ofMillis(500).toNanos());
            }
        }
        throw new IllegalStateException("Stellar transaction " + txHash + " was not in a ledger within "
                + CONFIRMATION_TIMEOUT.toSeconds() + "s");
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    static byte[] requireWasmHash(String hash, String contract, String property) {
        if (hash == null || !hash.trim().matches("[0-9a-fA-F]{64}")) {
            throw new IllegalStateException("The Soroban " + contract + " WASM hash is not configured. Upload "
                    + "contracts/soroban to the network (docs/blockchains/starknet-stellar.md), then set "
                    + "registerwerk.chains.stellar." + property + ".");
        }
        return HexFormat.of().parseHex(hash.trim());
    }

    private static SCVal utf8(String value) {
        return Scv.toString(value.getBytes(StandardCharsets.UTF_8));
    }

    private <T> CompletableFuture<T> onChain(ChainConfig chain, WalletRole role, Function<Session, T> operation) {
        return CompletableFuture.supplyAsync(() -> submissions.execute(
                chain.getId(), () -> operation.apply(session(chain, role))));
    }

    private Session session(ChainConfig chain, WalletRole role) {
        SorobanServer server = server(chain.getRpcUrl());
        try {
            return new Session(server, passphraseOf(server, chain),
                    walletSigner.stellarSignerForChain(chain.getId(), role));
        } catch (IOException e) {
            throw new IllegalStateException("Could not reach Stellar RPC of chain " + chain.getIdentifier()
                    + ": " + e.getMessage(), e);
        }
    }

    /**
     * The node's network passphrase, which is part of every signature. A chain marked testnet must not sign
     * for the public network, and a mainnet chain must be the public network.
     */
    private static org.stellar.sdk.Network passphraseOf(SorobanServer server, ChainConfig chain) throws IOException {
        String passphrase = server.getNetwork().getPassphrase();
        boolean publicNetwork = org.stellar.sdk.Network.PUBLIC.getNetworkPassphrase().equals(passphrase);
        boolean mainnetChain = chain.getNetworkType() == ChainConfig.NetworkType.MAINNET;
        if (publicNetwork != mainnetChain) {
            throw new IllegalStateException("Chain " + chain.getIdentifier() + " is " + chain.getNetworkType()
                    + " but its RPC node serves the network \"" + passphrase + "\"");
        }
        return new org.stellar.sdk.Network(passphrase);
    }

    private SorobanServer server(String rpcUrl) {
        return servers.computeIfAbsent(rpcUrl, SorobanServer::new);
    }

    private ChainConfig resolveChain(Network network) {
        return chainConfigRepository.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.STELLAR).stream()
                .filter(c -> c.getNetworkType().name().equals(network.name()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No enabled Stellar " + network + " chain configuration."));
    }

    private ChainConfig requireStellarChain(UUID chainConfigId) {
        return chainConfigRepository.findById(chainConfigId)
                .filter(ChainConfig::isEnabled)
                .filter(c -> c.getChainType() == ChainConfig.ChainType.STELLAR)
                .orElseThrow(() -> new IllegalStateException(
                        "Enabled Stellar chain config not found: " + chainConfigId));
    }
}
