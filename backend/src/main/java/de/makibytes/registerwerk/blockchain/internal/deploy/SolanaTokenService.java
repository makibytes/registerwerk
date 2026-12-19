package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.wallet.api.ChainSigner;
import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.blockchain.api.EvmUtils;
import de.makibytes.registerwerk.blockchain.api.SolanaProperties;
import de.makibytes.registerwerk.blockchain.api.TokenDeploymentResult;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.RegisterUnits;
import de.makibytes.registerwerk.finality.api.ChainSubmissionExecutor;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import org.p2p.solanaj.core.Account;
import org.p2p.solanaj.core.AccountMeta;
import org.p2p.solanaj.core.PublicKey;
import org.p2p.solanaj.core.Transaction;
import org.p2p.solanaj.core.TransactionInstruction;
import org.p2p.solanaj.programs.SystemProgram;
import org.p2p.solanaj.rpc.RpcClient;
import org.p2p.solanaj.rpc.RpcException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Creates SPL token mints on Solana: classic SPL Token, or Token-2022 with one of the {@link SplExtensionSet}
 * presets. The registry wallet pays and is the mint, freeze and extension authority. Administration of a
 * deployed mint is {@code SolanaTokenAdminService}.
 */
@Service
public class SolanaTokenService {

    private static final Logger log = LoggerFactory.getLogger(SolanaTokenService.class);

    /** Decimals of every register mint: the register counts whole units. */
    public static final int REGISTER_UNIT_DECIMALS = RegisterUnits.WHOLE_UNIT_DECIMALS;

    private static final PublicKey MEMO_PROGRAM_ID = new PublicKey("MemoSq4gqABAXKb96qnH8TysNcWxMyWCqXgDLGmfcHr");
    /** Keeps the whole creation transaction below Solana's 1232-byte limit. */
    private static final int MAX_METADATA_NAME_BYTES = 64;

    private final BlockchainClientRegistry blockchainClientRegistry;
    private final WalletSigner walletSigner;
    private final ChainConfigRepository chainConfigRepository;
    private final SolanaProperties solanaProperties;
    private final ChainSubmissionExecutor submissions;
    private final AssetLookupPort assetLookupPort;

    public SolanaTokenService(BlockchainClientRegistry blockchainClientRegistry,
                              WalletSigner walletSigner,
                              ChainConfigRepository chainConfigRepository,
                              SolanaProperties solanaProperties,
                              ChainSubmissionExecutor submissions,
                              AssetLookupPort assetLookupPort) {
        this.blockchainClientRegistry = blockchainClientRegistry;
        this.walletSigner = walletSigner;
        this.chainConfigRepository = chainConfigRepository;
        this.solanaProperties = solanaProperties;
        this.submissions = submissions;
        this.assetLookupPort = assetLookupPort;
    }

    /** On-chain token metadata of a preset mint. */
    record Metadata(String name, String symbol, String uri) {}

    /** Creates a classic SPL Token mint. */
    public CompletableFuture<TokenDeploymentResult> createSplToken(UUID assetId, Network network, String ownerAddress) {
        return createMint(assetId, network, ownerAddress, Token2022.CLASSIC_PROGRAM_ID, SplExtensionSet.NONE,
                null, null);
    }

    /** Creates a Token-2022 mint without extensions. */
    public CompletableFuture<TokenDeploymentResult> createSplToken2022(
            UUID assetId, Network network, String ownerAddress) {
        return createSplToken2022(assetId, network, ownerAddress, SplExtensionSet.NONE);
    }

    /**
     * Creates a Token-2022 mint with an extension preset in one transaction: account, extensions,
     * InitializeMint2, then the token metadata.
     *
     * @param ownerAddress the intended mint authority; it must be the registry wallet, whose signature the
     *                     metadata initialisation needs
     */
    public CompletableFuture<TokenDeploymentResult> createSplToken2022(
            UUID assetId, Network network, String ownerAddress, SplExtensionSet preset) {
        // Everything that can be refused is checked before any account is created or RPC call made.
        byte[] auditorKey = preset == SplExtensionSet.CONFIDENTIAL ? requireAuditorElgamalKey() : null;
        Metadata metadata = preset.hasRegistryControls() ? metadataFor(assetId) : null;
        return createMint(assetId, network, ownerAddress, Token2022.PROGRAM_ID, preset, metadata, auditorKey);
    }

    private byte[] requireAuditorElgamalKey() {
        String hex = solanaProperties.getConfidentialTransferAuditorElgamalPubkey();
        String property = "registerwerk.chains.solana.confidential-transfer-auditor-elgamal-pubkey";
        if (hex == null || !hex.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalStateException("The confidential-transfer auditor ElGamal public key must be "
                    + "configured as 32 bytes of hex: generate the auditor key pair per operator policy, then set "
                    + property + ".");
        }
        return HexFormat.of().parseHex(hex);
    }

    private Metadata metadataFor(UUID assetId) {
        AssetLookupPort.AssetInfo asset = assetLookupPort.findById(assetId)
                .orElseThrow(() -> new EntityNotFoundException("Asset", assetId));
        String symbol = asset.isin() != null && !asset.isin().isBlank() ? asset.isin() : EvmUtils.tokenSymbol(asset);
        return new Metadata(truncateUtf8(asset.name(), MAX_METADATA_NAME_BYTES), symbol,
                "urn:registerwerk:asset:" + assetId);
    }

    /** Cuts at a code point boundary so the result is valid UTF-8 of at most {@code maxBytes} bytes. */
    static String truncateUtf8(String value, int maxBytes) {
        StringBuilder out = new StringBuilder();
        int used = 0;
        for (int codePoint : value.codePoints().toArray()) {
            String character = Character.toString(codePoint);
            used += character.getBytes(StandardCharsets.UTF_8).length;
            if (used > maxBytes) {
                break;
            }
            out.append(character);
        }
        return out.toString();
    }

    private CompletableFuture<TokenDeploymentResult> createMint(
            UUID assetId, Network network, String ownerAddress, PublicKey programId, SplExtensionSet preset,
            Metadata metadata, byte[] auditorKey) {
        log.info("Creating Solana mint: assetId={} network={} program={} preset={}",
                assetId, network, programId.toBase58(), preset);
        return submitOnChain(network, chainConfig -> {
            RpcClient client = blockchainClientRegistry.getSolanaClientByIdentifier(chainConfig.getIdentifier());
            ChainSigner payer = walletSigner.solanaSignerForChain(chainConfig.getId(), WalletRole.DEPLOYER);
            PublicKey payerKey = SolanaSigning.address(payer);
            if (ownerAddress != null && !ownerAddress.isBlank() && !ownerAddress.equals(payerKey.toBase58())) {
                throw new IllegalStateException("The Solana mint authority must be the registry wallet "
                        + payerKey.toBase58() + ", not " + ownerAddress);
            }
            Account mint = new Account();
            try {
                int rentLength = preset.mintAccountSize() + (metadata == null ? 0
                        : Token2022.tokenMetadataLength(metadata.name(), metadata.symbol(), metadata.uri()));
                long lamports = client.getApi().getMinimumBalanceForRentExemption(rentLength);

                Transaction transaction = new Transaction();
                mintInstructions(assetId, payerKey, mint.getPublicKey(), programId, preset,
                        metadata, auditorKey, lamports).forEach(transaction::addInstruction);
                String blockhash = client.getApi().getLatestBlockhash().getValue().getBlockhash();
                String signature = SolanaSigning.send(client.getApi(), transaction, payer, List.of(mint), blockhash);
                log.info("Solana mint created: assetId={} preset={} mint={} signature={}",
                        assetId, preset, mint.getPublicKey().toBase58(), signature);
                return new TokenDeploymentResult(signature, mint.getPublicKey().toBase58());
            } catch (RpcException e) {
                throw new IllegalStateException("Solana mint creation failed for assetId=" + assetId
                        + " preset=" + preset + ": " + e.getMessage(), e);
            }
        });
    }

    /** The creation transaction. Extension initialisations must precede InitializeMint2; metadata follows it. */
    static List<TransactionInstruction> mintInstructions(
            UUID assetId, PublicKey registry, PublicKey mint, PublicKey programId, SplExtensionSet preset,
            Metadata metadata, byte[] auditorKey, long lamports) {
        List<TransactionInstruction> instructions = new ArrayList<>();
        instructions.add(SystemProgram.createAccount(registry, mint, lamports, preset.mintAccountSize(), programId));
        switch (preset) {
            case BOND -> {
                instructions.add(Token2022.initializeMintCloseAuthority(mint, registry));
                instructions.add(Token2022.initializePermanentDelegate(mint, registry));
                instructions.add(Token2022.initializeDefaultAccountStateFrozen(mint));
                instructions.add(Token2022.initializePausableConfig(mint, registry));
                instructions.add(Token2022.initializeInterestBearingMint(mint, registry, (short) 0));
                instructions.add(Token2022.initializeMetadataPointer(mint, registry, mint));
            }
            case CONFIDENTIAL -> {
                instructions.add(Token2022.initializePermanentDelegate(mint, registry));
                instructions.add(Token2022.initializeDefaultAccountStateFrozen(mint));
                instructions.add(Token2022.initializePausableConfig(mint, registry));
                instructions.add(Token2022.initializeMetadataPointer(mint, registry, mint));
                // New confidential accounts need the registry's approval; nothing is auto-approved.
                instructions.add(Token2022.initializeConfidentialTransferMint(mint, registry, false, auditorKey));
            }
            case NONE -> { /* no extensions */ }
        }
        instructions.add(Token2022.initializeMint2(programId, mint, REGISTER_UNIT_DECIMALS, registry, registry));
        if (metadata != null) {
            instructions.add(Token2022.initializeTokenMetadata(
                    mint, registry, registry, metadata.name(), metadata.symbol(), metadata.uri()));
        }
        instructions.add(new TransactionInstruction(MEMO_PROGRAM_ID, List.of(new AccountMeta(registry, true, false)),
                ("registerwerk-asset:" + assetId).getBytes(StandardCharsets.UTF_8)));
        return instructions;
    }

    private <T> CompletableFuture<T> submitOnChain(Network network, Function<ChainConfig, T> submission) {
        ChainConfig chainConfig = chainConfigRepository
                .findByChainTypeAndEnabledTrue(ChainConfig.ChainType.SOLANA).stream()
                .filter(c -> c.getNetworkType().name().equals(network.name()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No enabled Solana " + network + " chain configuration."));
        return CompletableFuture.supplyAsync(() -> submissions.execute(
                chainConfig.getId(), () -> submission.apply(chainConfig)));
    }
}
