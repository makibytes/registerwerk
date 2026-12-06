package de.makibytes.registerwerk.wallet.api;

import de.makibytes.registerwerk.wallet.api.EvmSigner;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.WalletChainDefault;
import de.makibytes.registerwerk.wallet.api.OperatorWalletRepository;
import de.makibytes.registerwerk.wallet.api.WalletChainDefaultRepository;
import de.makibytes.registerwerk.wallet.api.WalletStorage;
import org.p2p.solanaj.core.Account;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import de.makibytes.registerwerk.wallet.internal.SoftwareEvmSigner;
import de.makibytes.registerwerk.wallet.internal.Pkcs11EvmSigner;
import de.makibytes.registerwerk.wallet.internal.Pkcs11HsmService;
import de.makibytes.registerwerk.wallet.internal.KmsSignerService;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Provides signing credentials for the active default wallet of each chain.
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

    private final ConcurrentHashMap<UUID, EvmSigner>      evmCache      = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Account>        solanaCache   = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, byte[]>         rawBytesCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, String>         addressCache  = new ConcurrentHashMap<>();

    public WalletSigner(
            WalletChainDefaultRepository defaultRepository,
            OperatorWalletRepository walletRepository,
            WalletStorage walletStorage,
            Pkcs11HsmService pkcs11HsmService,
            KmsSignerService kmsSignerService) {
        this.defaultRepository = defaultRepository;
        this.walletRepository  = walletRepository;
        this.walletStorage     = walletStorage;
        this.pkcs11HsmService  = pkcs11HsmService;
        this.kmsSignerService  = kmsSignerService;
    }

    // ── EVM ───────────────────────────────────────────────────────────────────

    /**
     * Returns the signing credentials for the default EVM wallet of the given chain.
     *
     * @throws IllegalStateException if no default wallet is set for this chain
     */
    public EvmSigner evmSignerForChain(UUID chainConfigId) {
        return evmSigner(resolveWalletId(chainConfigId), false);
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

    private EvmSigner evmSigner(UUID walletId, boolean requireEvmType) {
        return evmCache.computeIfAbsent(walletId, id -> {
            OperatorWallet wallet = loadWallet(id);
            if (requireEvmType && wallet.getType() != OperatorWallet.WalletType.EVM) {
                throw new IllegalStateException("Wallet " + id + " is a " + wallet.getType()
                        + " wallet, not an EVM wallet; it cannot sign for an EVM purpose.");
            }
            log.debug("Loading {} EVM signer for wallet '{}' ({})", wallet.getCustodyType(), wallet.getName(), id);
            if (wallet.getCustodyType() == OperatorWallet.CustodyType.PKCS11) {
                return new Pkcs11EvmSigner(pkcs11HsmService, wallet.getKeyReference(), wallet.getAddress());
            }
            if (wallet.getCustodyType() == OperatorWallet.CustodyType.KMS) {
                return kmsSignerService.signerFor(wallet.getKeyReference(), wallet.getAddress());
            }
            return new SoftwareEvmSigner(walletStorage.loadEvm(wallet.getKeystorePath()));
        });
    }

    /**
     * Returns signing credentials from any configured EVM default wallet.
     * Used for chain-agnostic operations (e.g. ERC-3643 claim signing).
     *
     * @throws IllegalStateException if no EVM wallet defaults are configured
     */
    public EvmSigner evmSignerForAnyEvm() {
        List<WalletChainDefault> defaults = defaultRepository.findAllEvmDefaults();
        if (defaults.isEmpty()) {
            throw new IllegalStateException(
                    "No EVM wallet default is configured. Please add a wallet and set it as default " +
                    "for at least one EVM chain via the Operator Portal → Wallets.");
        }
        return evmSignerForChain(defaults.get(0).getChainConfigId());
    }

    // ── Solana ────────────────────────────────────────────────────────────────

    /**
     * Returns the Solana {@link Account} for the default wallet of the given chain.
     */
    public Account solanaAccountForChain(UUID chainConfigId) {
        UUID walletId = resolveWalletId(chainConfigId);
        return solanaCache.computeIfAbsent(walletId, id -> {
            OperatorWallet wallet = loadWallet(id);
            log.debug("Loading Solana account for wallet '{}' ({})", wallet.getName(), id);
            byte[] secretKey = walletStorage.loadRawKey(wallet.getKeystorePath());
            return new Account(secretKey);
        });
    }

    // ── Canton ────────────────────────────────────────────────────────────────

    /** The party of the chain's default wallet, which must be a Canton wallet. */
    public String cantonPartyForChain(UUID chainConfigId) {
        OperatorWallet wallet = loadWallet(resolveWalletId(chainConfigId));
        if (wallet.getType() != OperatorWallet.WalletType.CANTON) {
            throw new IllegalStateException("The default wallet of chain " + chainConfigId + " is a "
                    + wallet.getType() + " wallet, not a CANTON party. Set a Canton wallet as the default.");
        }
        return wallet.getAddress();
    }

    // ── Starknet / Stellar (raw-bytes, same AES-GCM envelope as Solana) ──────

    /**
     * The STARK-curve private key (32 bytes) of the chain's default wallet, which must be a Starknet wallet:
     * another key type's bytes must never be used as a Starknet signing key.
     */
    public byte[] starknetPrivateKeyForChain(UUID chainConfigId) {
        OperatorWallet wallet = loadWallet(resolveWalletId(chainConfigId));
        if (wallet.getType() != OperatorWallet.WalletType.STARKNET) {
            throw new IllegalStateException("The default wallet of chain " + chainConfigId + " is a "
                    + wallet.getType() + " wallet, not a STARKNET wallet. Set a Starknet wallet as the default.");
        }
        return rawPrivateKeyBytesForChain(chainConfigId);
    }

    /**
     * Returns the raw private key bytes of the chain's default wallet (Starknet and Stellar signing).
     * Decrypted from the AES-256-GCM keystore (same format as Solana wallets).
     *
     * <p>For Starknet this is the STARK curve scalar; for Stellar the Ed25519 seed.
     */
    public byte[] rawPrivateKeyBytesForChain(UUID chainConfigId) {
        UUID walletId = resolveWalletId(chainConfigId);
        return rawBytesCache.computeIfAbsent(walletId, id -> {
            OperatorWallet wallet = loadWallet(id);
            log.debug("Loading raw private key for wallet '{}' ({})", wallet.getName(), id);
            return walletStorage.loadRawKey(wallet.getKeystorePath());
        });
    }

    /**
     * Returns the on-chain address stored in the wallet metadata.
     * For Starknet: hex account address (0x-prefixed felt252).
     * For Stellar: StrKey G-address (base32 + CRC16 checksum).
     */
    public String chainAddressForWallet(UUID chainConfigId) {
        UUID walletId = resolveWalletId(chainConfigId);
        return addressCache.computeIfAbsent(walletId, id -> loadWallet(id).getAddress());
    }

    /** The Ed25519 seed (a copy the caller may wipe) of the chain's default wallet, which must be a Stellar wallet. */
    public byte[] stellarSeedForChain(UUID chainConfigId) {
        OperatorWallet wallet = loadWallet(resolveWalletId(chainConfigId));
        if (wallet.getType() != OperatorWallet.WalletType.STELLAR) {
            throw new IllegalStateException("The default wallet of chain " + chainConfigId + " is a "
                    + wallet.getType() + " wallet, not a STELLAR wallet. Set a Stellar wallet as the default.");
        }
        return rawPrivateKeyBytesForChain(chainConfigId).clone();
    }

    // ── Cache management ──────────────────────────────────────────────────────

    /** Removes cached credentials for the given wallet, forcing a reload on next use. */
    public void evict(UUID walletId) {
        evmCache.remove(walletId);
        solanaCache.remove(walletId);
        rawBytesCache.remove(walletId);
        addressCache.remove(walletId);
        log.debug("Evicted cached credentials for wallet {}", walletId);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private UUID resolveWalletId(UUID chainConfigId) {
        return defaultRepository.findByChainConfigId(chainConfigId)
                .map(d -> d.getWallet().getId())
                .orElseThrow(() -> new IllegalStateException(
                        "No default wallet is configured for chain " + chainConfigId +
                        ". Please set a default wallet via the Operator Portal → Wallets."));
    }

    private OperatorWallet loadWallet(UUID walletId) {
        return walletRepository.findById(walletId)
                .orElseThrow(() -> new EntityNotFoundException("OperatorWallet", walletId));
    }
}
