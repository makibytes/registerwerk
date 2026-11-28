package de.makibytes.registerwerk.blockchain.internal;

import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.blockchain.api.EvmUtils;
import de.makibytes.registerwerk.blockchain.internal.deploy.SplExtensionSet;
import de.makibytes.registerwerk.blockchain.internal.deploy.Token2022;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.RegisterUnits;
import de.makibytes.registerwerk.finality.api.ChainSubmissionExecutor;
import de.makibytes.registerwerk.kyc.api.HolderBlockGate;
import de.makibytes.registerwerk.shared.ComplianceGateException;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.RegisterFreeze;
import de.makibytes.registerwerk.travelrule.api.TravelRuleGate;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import org.p2p.solanaj.core.Account;
import org.p2p.solanaj.core.PublicKey;
import org.p2p.solanaj.core.Transaction;
import org.p2p.solanaj.core.TransactionInstruction;
import org.p2p.solanaj.rpc.RpcClient;
import org.p2p.solanaj.rpc.RpcException;
import org.p2p.solanaj.rpc.types.AccountInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Registry-operator controls of a deployed Solana mint. The registry wallet is the freeze authority of every
 * mint and, on the {@code BOND} and {@code CONFIDENTIAL} presets, also the pause authority and permanent
 * delegate (eWpG §24 Berichtigung, §26 Einziehung without the holder's cooperation).
 *
 * <p>The permanent delegate reaches only the <em>public</em> balance. A confidential balance
 * ({@code SPL_2022_CONFIDENTIAL}) can only be moved with proofs from the holder's ElGamal secret key; the
 * registry can freeze such an account but cannot transfer or cancel what it holds confidentially.
 *
 * <p>The accounts named in a request are read from the chain first: they must belong to this mint, and the
 * gates run against their <em>actual</em> owners.
 */
@Service
@Transactional
public class SolanaTokenAdminService {

    private static final Logger log = LoggerFactory.getLogger(SolanaTokenAdminService.class);

    private static final int DECIMALS = RegisterUnits.WHOLE_UNIT_DECIMALS;
    /** Length of a token account without extensions; Token-2022 accounts are at least this long. */
    private static final int TOKEN_ACCOUNT_LENGTH = 165;
    private static final int STATE_OFFSET = 108;
    private static final byte STATE_FROZEN = 2;

    private final AssetDeploymentRepository deploymentRepository;
    private final BlockchainClientRegistry clientRegistry;
    private final WalletSigner walletSigner;
    private final ChainConfigRepository chainConfigRepository;
    private final ChainSubmissionExecutor submissions;
    private final AssetLookupPort assetLookupPort;
    private final HolderBlockGate holderBlockGate;
    private final TravelRuleGate travelRuleGate;

    public SolanaTokenAdminService(
            AssetDeploymentRepository deploymentRepository,
            BlockchainClientRegistry clientRegistry,
            WalletSigner walletSigner,
            ChainConfigRepository chainConfigRepository,
            ChainSubmissionExecutor submissions,
            AssetLookupPort assetLookupPort,
            HolderBlockGate holderBlockGate,
            TravelRuleGate travelRuleGate) {
        this.deploymentRepository = deploymentRepository;
        this.clientRegistry = clientRegistry;
        this.walletSigner = walletSigner;
        this.chainConfigRepository = chainConfigRepository;
        this.submissions = submissions;
        this.assetLookupPort = assetLookupPort;
        this.holderBlockGate = holderBlockGate;
        this.travelRuleGate = travelRuleGate;
    }

    /** What the chain says about a token account of this mint. */
    public record TokenAccountState(String address, String owner, BigInteger publicBalance, boolean frozen) {}

    private record Target(AssetDeployment deployment, AssetLookupPort.AssetInfo asset, PublicKey mint,
                          PublicKey program, SplExtensionSet preset) {}

    private record Session(RpcClient client, Account registry) {}

    // ── Corrections via the permanent delegate ────────────────────────────────

    /**
     * eWpG §24 Berichtigung: moves {@code amount} out of the source account's public balance without the
     * holder. A frozen account is thawed and frozen again within the same transaction.
     *
     * @param toOwnerWallet the wallet the caller screened; it must own {@code toTokenAccount}
     */
    public String permanentDelegateTransfer(UUID deploymentId, String fromTokenAccount, String toTokenAccount,
                                            String toOwnerWallet, BigInteger amount) {
        Target target = requireTarget(deploymentId);
        requireRegistryControls(target);
        requireRegisterOpen(target, "permanentDelegateTransfer");
        log.info("SPL forced transfer: deployment={} from={} to={} amount={}",
                deploymentId, fromTokenAccount, toTokenAccount, amount);
        return onChain(target, session -> {
            TokenAccountState source = readTokenAccount(session, target, fromTokenAccount);
            TokenAccountState destination = readTokenAccount(session, target, toTokenAccount);
            requireOwner(destination, toOwnerWallet);
            requireNotBlocked(source.owner());
            requireNotBlocked(destination.owner());
            travelRuleGate.enforceOutbound(new TravelRuleGate.TransferContext(
                    target.deployment().getAssetId(), source.owner(), destination.owner(), new BigDecimal(amount),
                    EvmUtils.tokenSymbol(target.asset().name()), target.mint().toBase58()));
            PublicKey registry = session.registry().getPublicKey();
            return send(session, whileThawed(target, registry, List.of(source, destination),
                    Token2022.transferChecked(target.program(), key(fromTokenAccount), target.mint(),
                            key(toTokenAccount), registry, amount, DECIMALS)));
        });
    }

    /** eWpG §26 Einziehung: burns from the account's public balance without the holder. */
    public String permanentDelegateBurn(UUID deploymentId, String tokenAccount, BigInteger amount) {
        Target target = requireTarget(deploymentId);
        requireRegistryControls(target);
        requireRegisterOpen(target, "permanentDelegateBurn");
        log.info("SPL forced burn: deployment={} account={} amount={}", deploymentId, tokenAccount, amount);
        return onChain(target, session -> {
            TokenAccountState account = readTokenAccount(session, target, tokenAccount);
            PublicKey registry = session.registry().getPublicKey();
            return send(session, whileThawed(target, registry, List.of(account),
                    Token2022.burnChecked(target.program(), key(tokenAccount), target.mint(), registry,
                            amount, DECIMALS)));
        });
    }

    // ── Freeze, thaw, pause ───────────────────────────────────────────────────

    public String freezeTokenAccount(UUID deploymentId, String tokenAccount) {
        Target target = requireTarget(deploymentId);
        return onChain(target, session -> {
            readTokenAccount(session, target, tokenAccount);
            return send(session, List.of(Token2022.freezeAccount(target.program(), key(tokenAccount),
                    target.mint(), session.registry().getPublicKey())));
        });
    }

    /**
     * Thaws a token account. On a frozen-by-default mint this is how a holder is admitted, and it also lifts
     * a freeze, so the caller screens the owner returned by {@link #describeTokenAccount} first.
     *
     * @param screenedOwner the owner that was screened; it must still own the account
     */
    public String thawTokenAccount(UUID deploymentId, String tokenAccount, String screenedOwner) {
        Target target = requireTarget(deploymentId);
        return onChain(target, session -> {
            requireOwner(readTokenAccount(session, target, tokenAccount), screenedOwner);
            // No manual release under an active Sperrvermerk, as for EVM unfreeze (T3-16).
            requireNotBlocked(screenedOwner);
            return send(session, List.of(Token2022.thawAccount(target.program(), key(tokenAccount),
                    target.mint(), session.registry().getPublicKey())));
        });
    }

    public TokenAccountState describeTokenAccount(UUID deploymentId, String tokenAccount) {
        Target target = requireTarget(deploymentId);
        return onChain(target, session -> readTokenAccount(session, target, tokenAccount));
    }

    /** Pauses every transfer, mint and burn of the token, including the registry's own corrections. */
    public String pause(UUID deploymentId) {
        Target target = requireTarget(deploymentId);
        requireRegistryControls(target);
        return onChain(target, session -> send(session,
                List.of(Token2022.pause(target.mint(), session.registry().getPublicKey()))));
    }

    public String resume(UUID deploymentId) {
        Target target = requireTarget(deploymentId);
        requireRegistryControls(target);
        return onChain(target, session -> send(session,
                List.of(Token2022.resume(target.mint(), session.registry().getPublicKey()))));
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private Target requireTarget(UUID deploymentId) {
        AssetDeployment deployment = deploymentRepository.findById(deploymentId)
                .orElseThrow(() -> new EntityNotFoundException("AssetDeployment", deploymentId));
        if (deployment.getContractAddress() == null) {
            throw new IllegalStateException("SPL mint not yet deployed: deploymentId=" + deploymentId);
        }
        AssetLookupPort.AssetInfo asset = assetLookupPort.findById(deployment.getAssetId())
                .orElseThrow(() -> new EntityNotFoundException("Asset", deployment.getAssetId()));
        SplExtensionSet preset = SplExtensionSet.forStandard(asset.tokenStandard());
        PublicKey program = asset.tokenStandard() == de.makibytes.registerwerk.deployment.api.TokenStandard.SPL
                ? Token2022.CLASSIC_PROGRAM_ID : Token2022.PROGRAM_ID;
        return new Target(deployment, asset, key(deployment.getContractAddress()), program, preset);
    }

    private static void requireRegistryControls(Target target) {
        if (!target.preset().hasRegistryControls()) {
            throw new IllegalArgumentException(target.asset().tokenStandard() + " mints have no permanent delegate "
                    + "or pause authority: only freeze and thaw are available.");
        }
    }

    /** Register freeze (transfer handover in progress): no holding-changing admin operation. */
    private static void requireRegisterOpen(Target target, String operation) {
        RegisterFreeze.requireOpen(target.asset().status(), target.asset().id(), operation);
    }

    private void requireNotBlocked(String wallet) {
        if (holderBlockGate.isBlocked(null, wallet)) {
            throw new ComplianceGateException("Wallet " + wallet + " is subject to an active §16 eWpG "
                    + "Sperrvermerk (legal block) — operation refused.");
        }
    }

    private static void requireOwner(TokenAccountState account, String expectedOwner) {
        if (!account.owner().equals(expectedOwner)) {
            throw new ComplianceGateException("Token account " + account.address() + " belongs to "
                    + account.owner() + ", not to " + expectedOwner + " — operation refused.");
        }
    }

    private <T> T onChain(Target target, Function<Session, T> operation) {
        UUID chainConfigId = target.deployment().getChainConfigId();
        if (chainConfigId == null) {
            throw new IllegalStateException(
                    "Solana deployment is missing chainConfigId: " + target.deployment().getId());
        }
        return submissions.execute(chainConfigId, () -> {
            ChainConfig chain = chainConfigRepository.findById(chainConfigId)
                    .filter(ChainConfig::isEnabled)
                    .filter(c -> c.getChainType() == ChainConfig.ChainType.SOLANA)
                    .orElseThrow(() -> new IllegalStateException(
                            "Enabled Solana chain config not found: " + chainConfigId));
            return operation.apply(new Session(clientRegistry.getSolanaClientByIdentifier(chain.getIdentifier()),
                    walletSigner.solanaAccountForChain(chain.getId())));
        });
    }

    /** Thaws the frozen accounts among {@code accounts} around {@code operation} and freezes them again. */
    static List<TransactionInstruction> whileThawed(PublicKey program, PublicKey mint, PublicKey freezeAuthority,
                                                    List<TokenAccountState> accounts,
                                                    TransactionInstruction operation) {
        List<TokenAccountState> frozen = accounts.stream().filter(TokenAccountState::frozen).distinct().toList();
        List<TransactionInstruction> instructions = new ArrayList<>();
        frozen.forEach(a -> instructions.add(Token2022.thawAccount(program, key(a.address()), mint, freezeAuthority)));
        instructions.add(operation);
        frozen.forEach(a -> instructions.add(Token2022.freezeAccount(program, key(a.address()), mint, freezeAuthority)));
        return instructions;
    }

    private static List<TransactionInstruction> whileThawed(Target target, PublicKey freezeAuthority,
            List<TokenAccountState> accounts, TransactionInstruction operation) {
        return whileThawed(target.program(), target.mint(), freezeAuthority, accounts, operation);
    }

    private static TokenAccountState readTokenAccount(Session session, Target target, String address) {
        AccountInfo info;
        try {
            info = session.client().getApi().getAccountInfo(key(address),
                    Map.of("commitment", "confirmed", "encoding", "base64"));
        } catch (RpcException e) {
            throw new IllegalStateException("Could not read Solana account " + address + ": " + e.getMessage(), e);
        }
        if (info == null || info.getValue() == null) {
            throw new IllegalArgumentException("There is no Solana account " + address);
        }
        if (!target.program().toBase58().equals(info.getValue().getOwner())) {
            throw new IllegalArgumentException(address + " is not a token account of the mint's token program");
        }
        return parseTokenAccount(address, info.getDecodedData(), target.mint());
    }

    /** SPL token account layout: mint (32), owner (32), amount (u64 LE), …, state at offset 108. */
    static TokenAccountState parseTokenAccount(String address, byte[] data, PublicKey expectedMint) {
        if (data == null || data.length < TOKEN_ACCOUNT_LENGTH || data[STATE_OFFSET] == 0) {
            throw new IllegalArgumentException(address + " is not an initialised token account");
        }
        if (!Arrays.equals(data, 0, 32, expectedMint.toByteArray(), 0, 32)) {
            throw new IllegalArgumentException(address + " is a token account of a different mint");
        }
        PublicKey owner = new PublicKey(Arrays.copyOfRange(data, 32, 64));
        long amount = ByteBuffer.wrap(data, 64, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
        return new TokenAccountState(address, owner.toBase58(),
                new BigInteger(Long.toUnsignedString(amount)), data[STATE_OFFSET] == STATE_FROZEN);
    }

    private static PublicKey key(String address) {
        return new PublicKey(address);
    }

    private static String send(Session session, List<TransactionInstruction> instructions) {
        try {
            Transaction transaction = new Transaction();
            instructions.forEach(transaction::addInstruction);
            String blockhash = session.client().getApi().getLatestBlockhash().getValue().getBlockhash();
            return session.client().getApi()
                    .sendTransaction(transaction, List.of(session.registry()), blockhash);
        } catch (RpcException e) {
            throw new IllegalStateException("Solana admin transaction failed: " + e.getMessage(), e);
        }
    }
}
