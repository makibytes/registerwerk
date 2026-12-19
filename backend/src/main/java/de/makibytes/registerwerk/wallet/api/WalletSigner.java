package de.makibytes.registerwerk.wallet.api;

import de.makibytes.registerwerk.wallet.api.EvmSigner;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.WalletChainDefault;
import de.makibytes.registerwerk.wallet.api.OperatorWalletRepository;
import de.makibytes.registerwerk.wallet.api.WalletChainDefaultRepository;
import de.makibytes.registerwerk.wallet.api.WalletStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import de.makibytes.registerwerk.wallet.internal.SoftwareEvmSigner;
import de.makibytes.registerwerk.wallet.internal.Pkcs11EvmSigner;
import de.makibytes.registerwerk.wallet.internal.Pkcs11HsmService;
import de.makibytes.registerwerk.wallet.internal.KmsSignerService;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmUseGate;
import de.makibytes.registerwerk.crypto.api.CustodyKeys;
import de.makibytes.registerwerk.wallet.internal.GuardedChainSigner;
import de.makibytes.registerwerk.wallet.internal.GuardedEvmSigner;
import de.makibytes.registerwerk.wallet.internal.CustodyEd25519Signer;
import de.makibytes.registerwerk.wallet.internal.SoftwareEd25519Signer;
import de.makibytes.registerwerk.wallet.internal.SoftwareStarkSigner;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Provides signing credentials for the wallet that holds a {@link WalletRole} on a chain.
 *
 * <p>Every caller names the role it needs (deployer, token agent, claim issuer, ...), so the chain's wallets can be
 * set per role and a role that has none fails closed instead of borrowing another role's key.
 *
 * <p>Credentials are cached per wallet ID to avoid re-decrypting keystore files
 * on every transaction. The cache is invalidated by {@link #evict(UUID)} whenever
 * a wallet is deleted or its keystore is overwritten.
 */
@Component
public class WalletSigner {

    private static final Logger log = LoggerFactory.getLogger(WalletSigner.class);

    private final WalletChainDefaultRepository defaultRepository;
    private final OperatorWalletRepository walletRepository;
    private final WalletStorage walletStorage;
    private final Pkcs11HsmService pkcs11HsmService;
    private final KmsSignerService kmsSignerService;
    private final StarknetAccountKeys starknetCurve;
    private final CustodyKeys custodyKeys;
    private final AlgorithmUseGate gate;

    private final WalletKeyRepository keyRepository;

    private final ConcurrentHashMap<UUID, EvmSigner>      evmCache      = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, EvmSigner>      feePayerCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, ChainSigner>   chainCache    = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, String>         addressCache  = new ConcurrentHashMap<>();

    public WalletSigner(
            WalletChainDefaultRepository defaultRepository,
            OperatorWalletRepository walletRepository,
            WalletStorage walletStorage,
            Pkcs11HsmService pkcs11HsmService,
            KmsSignerService kmsSignerService,
            StarknetAccountKeys starknetCurve,
            CustodyKeys custodyKeys,
            AlgorithmUseGate gate,
            WalletKeyRepository keyRepository) {
        this.keyRepository     = keyRepository;
        this.defaultRepository = defaultRepository;
        this.walletRepository  = walletRepository;
        this.walletStorage     = walletStorage;
        this.pkcs11HsmService  = pkcs11HsmService;
        this.kmsSignerService  = kmsSignerService;
        this.starknetCurve     = starknetCurve;
        this.custodyKeys       = custodyKeys;
        this.gate              = gate;
    }

    // ── EVM ───────────────────────────────────────────────────────────────────

    /**
     * Returns the signing credentials of the EVM wallet that holds {@code role} on the given chain.
     *
     * @throws IllegalStateException if no wallet holds the role on this chain
     */
    public EvmSigner evmSignerForChain(UUID chainConfigId, WalletRole role) {
        return evmSigner(resolveWalletId(chainConfigId, role), false);
    }

    /** The signer of {@code role} on the chain, or empty when no wallet holds the role there. */
    public Optional<EvmSigner> evmSignerForChainIfSet(UUID chainConfigId, WalletRole role) {
        return defaultRepository.findByChainConfigIdAndRole(chainConfigId, role)
                .map(d -> evmSigner(d.getWallet().getId(), false));
    }

    /**
     * Returns the signer of one specific EVM wallet, whatever its custody (software keystore, PKCS#11 or cloud
     * KMS), independent of any chain default. For purposes that have a key of their own and must stay apart from
     * the operator's deployment key, such as the paymaster voucher signer.
     *
     * @throws IllegalStateException if the wallet is not an EVM wallet: another key type's bytes must never be
     *                               used as an EVM signing key
     */
    public EvmSigner evmSignerForWallet(UUID walletId) {
        return evmSigner(walletId, true);
    }

    /**
     * The signer on the chain whose address is {@code address}, whichever role it holds. For work that continues
     * what an address already did, such as replacing a transaction that is stuck in the mempool: it must be signed
     * by the sender, not by whoever holds a role now.
     *
     * @throws IllegalStateException if no wallet that holds a role on the chain has that address
     */
    public EvmSigner evmSignerForAddress(UUID chainConfigId, String address) {
        return defaultRepository.findByChainConfigId(chainConfigId).stream()
                .filter(d -> d.getWallet().getAddress().equalsIgnoreCase(address))
                .findFirst()
                .map(d -> evmSigner(d.getWallet().getId(), false))
                .orElseThrow(() -> new IllegalStateException("No wallet that holds a role on chain " + chainConfigId
                        + " has the address " + address));
    }

    /**
     * Every signer handed out passes through the emergency switch ({@link AlgorithmUseGate}): while the wallet's
     * algorithm is declared BROKEN it refuses to sign, unless a break-glass window is open.
     */
    private EvmSigner evmSigner(UUID walletId, boolean requireEvmType) {
        return evmCache.computeIfAbsent(walletId, id -> {
            EvmSigner opened = openEvmSigner(id, requireEvmType);
            // A smart account signer asks the switch itself, per leg.
            return opened instanceof SmartAccountSigner ? opened : new GuardedEvmSigner(opened, gate);
        });
    }

    /**
     * The externally owned account that sends a smart account's operations on the chain and pays their gas: the
     * {@link WalletRole#GAS_PAYER} wallet. It is not gated by the emergency switch, because what it sends is
     * authorised by the account's own signers, not by this key; with secp256k1 declared BROKEN the registry account
     * could otherwise not act. Use it for nothing else.
     */
    public EvmSigner evmFeePayer(UUID chainConfigId) {
        UUID walletId = resolveWalletId(chainConfigId, WalletRole.GAS_PAYER);
        return feePayerCache.computeIfAbsent(walletId, id -> {
            EvmSigner opened = openEvmSigner(id, true);
            if (opened instanceof SmartAccountSigner) {
                throw new IllegalStateException("The GAS_PAYER wallet of chain " + chainConfigId
                        + " is a smart account; gas is paid by an externally owned account");
            }
            return opened;
        });
    }

    /**
     * The signer of one smart account wallet, from the keys recorded for it. Not cached: for checks before the wallet
     * signs anything.
     */
    public SmartAccountSigner smartAccountSigner(UUID walletId) {
        return openSmartAccount(loadWallet(walletId));
    }

    private SmartAccountSigner openSmartAccount(OperatorWallet wallet) {
        WalletKey primary = keyRepository
                .findByWalletIdAndRoleAndState(wallet.getId(), WalletKey.Role.PRIMARY, WalletKey.State.ACTIVE)
                .orElseThrow(() -> new IllegalStateException("Smart account wallet " + wallet.getId()
                        + " has no active primary key"));
        List<WalletKey> cosigners = keyRepository.findByWalletIdOrderByCreatedAtAsc(wallet.getId()).stream()
                .filter(k -> k.getRole() == WalletKey.Role.COSIGNER && k.getState() == WalletKey.State.ACTIVE
                        && k.algorithm() == SmartAccountSigner.PQ_ALGORITHM)
                .toList();
        if (cosigners.size() != 1 || primary.getPublicKey() == null || primary.getPublicKey().length != 20
                || cosigners.getFirst().getPublicKey() == null) {
            throw new IllegalStateException("Smart account wallet " + wallet.getId() + " needs one active "
                    + SmartAccountSigner.PQ_ALGORITHM.id() + " cosigner key and a primary signer address");
        }
        WalletKey cosigner = cosigners.getFirst();
        String ecdsaAddress = org.web3j.crypto.Keys.toChecksumAddress(
                org.web3j.utils.Numeric.toHexString(primary.getPublicKey()));
        EvmSigner ecdsa = switch (primary.getCustody()) {
            case PKCS11 -> new Pkcs11EvmSigner(pkcs11HsmService, primary.getKeyRef(), ecdsaAddress);
            case KMS -> kmsSignerService.signerFor(primary.getKeyRef(), ecdsaAddress);
            default -> throw new IllegalStateException("The keys of a smart account live in an HSM or a KMS");
        };
        String provider = cosigner.getCustody() == WalletKey.Custody.PKCS11
                ? CustodyKeys.PKCS11 : CustodyKeys.kmsProviderOf(cosigner.getKeyRef());
        return new SmartAccountSigner(wallet.getAddress(), ecdsa,
                custodyKeys.open(provider, SmartAccountSigner.PQ_ALGORITHM, cosigner.getKeyRef()),
                cosigner.getPublicKey(), gate);
    }

    private EvmSigner openEvmSigner(UUID id, boolean requireEvmType) {
        OperatorWallet wallet = loadWallet(id);
        if (requireEvmType && wallet.getType() != OperatorWallet.WalletType.EVM) {
            throw new IllegalStateException("Wallet " + id + " is a " + wallet.getType()
                    + " wallet, not an EVM wallet; it cannot sign for an EVM purpose.");
        }
        log.debug("Loading {} EVM signer for wallet '{}' ({})", wallet.getCustodyType(), wallet.getName(), id);
        if (wallet.getAccountModel() == AccountModel.SMART_ACCOUNT_4337) {
            return openSmartAccount(wallet);
        }
        if (wallet.getCustodyType() == OperatorWallet.CustodyType.PKCS11) {
            return new Pkcs11EvmSigner(pkcs11HsmService, wallet.getKeyReference(), wallet.getAddress());
        }
        if (wallet.getCustodyType() == OperatorWallet.CustodyType.KMS) {
            return kmsSignerService.signerFor(wallet.getKeyReference(), wallet.getAddress());
        }
        return new SoftwareEvmSigner(walletStorage.loadEvm(wallet.getKeystorePath()));
    }

    /**
     * Returns the signer of {@code role} on any EVM chain that has one.
     * Used for chain-agnostic operations (e.g. ERC-3643 claim signing).
     *
     * @throws IllegalStateException if no EVM chain has a wallet for the role
     */
    public EvmSigner evmSignerForAnyEvm(WalletRole role) {
        List<WalletChainDefault> defaults = defaultRepository.findEvmDefaults(role);
        if (defaults.isEmpty()) {
            throw new IllegalStateException(
                    "No EVM wallet holds the " + role + " role on any chain. Please add a wallet and set it as "
                    + "default for at least one EVM chain via the Operator Portal → Wallets.");
        }
        return evmSigner(defaults.get(0).getWallet().getId(), false);
    }

    // ── Solana, Stellar and Starknet ──────────────────────────────────────────

    /** The signer of the Solana wallet that holds {@code role} on the chain (Ed25519). */
    public ChainSigner solanaSignerForChain(UUID chainConfigId, WalletRole role) {
        return chainSigner(chainConfigId, role, OperatorWallet.WalletType.SOLANA);
    }

    /** The signer of the Stellar wallet that holds {@code role} on the chain (Ed25519). */
    public ChainSigner stellarSignerForChain(UUID chainConfigId, WalletRole role) {
        return chainSigner(chainConfigId, role, OperatorWallet.WalletType.STELLAR);
    }

    /** The signer of the Starknet wallet that holds {@code role} on the chain (STARK-curve ECDSA). */
    public ChainSigner starknetSignerForChain(UUID chainConfigId, WalletRole role) {
        return chainSigner(chainConfigId, role, OperatorWallet.WalletType.STARKNET);
    }

    /**
     * The signer of the wallet that holds {@code role}, which must be a wallet of the {@code expected} type: another
     * key type's bytes must never be used as a signing key. The key is decrypted once and kept per wallet; callers
     * only ever see the signing operation.
     */
    private ChainSigner chainSigner(UUID chainConfigId, WalletRole role, OperatorWallet.WalletType expected) {
        OperatorWallet wallet = loadWallet(resolveWalletId(chainConfigId, role));
        if (wallet.getType() != expected) {
            throw new IllegalStateException("The " + role + " wallet of chain " + chainConfigId + " is a "
                    + wallet.getType() + " wallet, not a " + expected + " wallet. Set a " + expected
                    + " wallet as the default.");
        }
        return chainCache.computeIfAbsent(wallet.getId(),
                id -> new GuardedChainSigner(openChainSigner(wallet, expected), gate));
    }

    private ChainSigner openChainSigner(OperatorWallet wallet, OperatorWallet.WalletType expected) {
        if (expected != OperatorWallet.WalletType.STARKNET
                && wallet.getCustodyType() != OperatorWallet.CustodyType.SOFTWARE) {
            return custodyEd25519(wallet);
        }
        if (wallet.getCustodyType() != OperatorWallet.CustodyType.SOFTWARE) {
            throw new IllegalStateException("The " + expected + " wallet '" + wallet.getName() + "' has "
                    + wallet.getCustodyType() + " custody, which is not available for " + expected + " keys");
        }
        log.debug("Loading {} signer for wallet '{}' ({})", expected, wallet.getName(), wallet.getId());
        byte[] keystoreBytes = walletStorage.loadRawKey(wallet.getKeystorePath());
        try {
            return expected == OperatorWallet.WalletType.STARKNET
                    ? new SoftwareStarkSigner(keystoreBytes, starknetCurve)
                    : new SoftwareEd25519Signer(keystoreBytes);
        } finally {
            java.util.Arrays.fill(keystoreBytes, (byte) 0);
        }
    }

    /** An Ed25519 wallet whose key lives in a PKCS#11 token or a cloud KMS; its public key is in its address. */
    private ChainSigner custodyEd25519(OperatorWallet wallet) {
        byte[] publicKey = wallet.getType() == OperatorWallet.WalletType.SOLANA
                ? new org.p2p.solanaj.core.PublicKey(wallet.getAddress()).toByteArray()
                : org.stellar.sdk.KeyPair.fromAccountId(wallet.getAddress()).getPublicKey();
        String provider = wallet.getCustodyType() == OperatorWallet.CustodyType.PKCS11
                ? CustodyKeys.PKCS11 : CustodyKeys.kmsProviderOf(wallet.getKeyReference());
        log.debug("Opening {} Ed25519 key for wallet '{}'", provider, wallet.getName());
        return new CustodyEd25519Signer(
                custodyKeys.open(provider, AlgorithmId.ED25519, wallet.getKeyReference()), publicKey,
                wallet.getCustodyType());
    }

    // ── Canton ────────────────────────────────────────────────────────────────

    /** The party of the wallet that holds {@code role} on the chain, which must be a Canton wallet. */
    public String cantonPartyForChain(UUID chainConfigId, WalletRole role) {
        OperatorWallet wallet = loadWallet(resolveWalletId(chainConfigId, role));
        if (wallet.getType() != OperatorWallet.WalletType.CANTON) {
            throw new IllegalStateException("The " + role + " wallet of chain " + chainConfigId + " is a "
                    + wallet.getType() + " wallet, not a CANTON party. Set a Canton wallet as the default.");
        }
        return wallet.getAddress();
    }

    /**
     * Returns the on-chain address stored in the wallet metadata.
     * For Starknet: hex account address (0x-prefixed felt252).
     * For Stellar: StrKey G-address (base32 + CRC16 checksum).
     */
    public String chainAddressForWallet(UUID chainConfigId, WalletRole role) {
        UUID walletId = resolveWalletId(chainConfigId, role);
        return addressCache.computeIfAbsent(walletId, id -> loadWallet(id).getAddress());
    }

    // ── Cache management ──────────────────────────────────────────────────────

    /** Removes cached credentials for the given wallet, forcing a reload on next use. */
    public void evict(UUID walletId) {
        evmCache.remove(walletId);
        feePayerCache.remove(walletId);
        chainCache.remove(walletId);
        addressCache.remove(walletId);
        log.debug("Evicted cached credentials for wallet {}", walletId);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private UUID resolveWalletId(UUID chainConfigId, WalletRole role) {
        return defaultRepository.findByChainConfigIdAndRole(chainConfigId, role)
                .map(d -> d.getWallet().getId())
                .orElseThrow(() -> new IllegalStateException(
                        "No wallet holds the " + role + " role on chain " + chainConfigId +
                        ". Please set a default wallet via the Operator Portal → Wallets."));
    }

    private OperatorWallet loadWallet(UUID walletId) {
        return walletRepository.findById(walletId)
                .orElseThrow(() -> new EntityNotFoundException("OperatorWallet", walletId));
    }
}
