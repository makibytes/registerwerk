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

    // ── Solana ────────────────────────────────────────────────────────────────

    /**
     * Returns the Solana {@link Account} of the wallet that holds {@code role} on the given chain.
     */
    public Account solanaAccountForChain(UUID chainConfigId, WalletRole role) {
        UUID walletId = resolveWalletId(chainConfigId, role);
        return solanaCache.computeIfAbsent(walletId, id -> {
            OperatorWallet wallet = loadWallet(id);
            log.debug("Loading Solana account for wallet '{}' ({})", wallet.getName(), id);
            byte[] secretKey = walletStorage.loadRawKey(wallet.getKeystorePath());
            return new Account(secretKey);
        });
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

    // ── Starknet / Stellar (raw-bytes, same AES-GCM envelope as Solana) ──────

    /**
     * The STARK-curve private key (32 bytes) of the chain's default wallet, which must be a Starknet wallet:
     * another key type's bytes must never be used as a Starknet signing key.
     */
    public byte[] starknetPrivateKeyForChain(UUID chainConfigId, WalletRole role) {
        OperatorWallet wallet = loadWallet(resolveWalletId(chainConfigId, role));
        if (wallet.getType() != OperatorWallet.WalletType.STARKNET) {
            throw new IllegalStateException("The " + role + " wallet of chain " + chainConfigId + " is a "
                    + wallet.getType() + " wallet, not a STARKNET wallet. Set a Starknet wallet as the default.");
        }
        return rawPrivateKeyBytesForChain(chainConfigId, role);
    }

    /**
     * Returns the raw private key bytes of the wallet that holds {@code role} on the chain (Starknet and Stellar signing).
     * Decrypted from the AES-256-GCM keystore (same format as Solana wallets).
     *
     * <p>For Starknet this is the STARK curve scalar; for Stellar the Ed25519 seed.
     */
    public byte[] rawPrivateKeyBytesForChain(UUID chainConfigId, WalletRole role) {
        UUID walletId = resolveWalletId(chainConfigId, role);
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
    public String chainAddressForWallet(UUID chainConfigId, WalletRole role) {
        UUID walletId = resolveWalletId(chainConfigId, role);
        return addressCache.computeIfAbsent(walletId, id -> loadWallet(id).getAddress());
    }

    /** The Ed25519 seed (a copy the caller may wipe) of the chain's default wallet, which must be a Stellar wallet. */
    public byte[] stellarSeedForChain(UUID chainConfigId, WalletRole role) {
        OperatorWallet wallet = loadWallet(resolveWalletId(chainConfigId, role));
        if (wallet.getType() != OperatorWallet.WalletType.STELLAR) {
            throw new IllegalStateException("The " + role + " wallet of chain " + chainConfigId + " is a "
                    + wallet.getType() + " wallet, not a STELLAR wallet. Set a Stellar wallet as the default.");
        }
        return rawPrivateKeyBytesForChain(chainConfigId, role).clone();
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
