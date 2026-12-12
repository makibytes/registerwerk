package de.makibytes.registerwerk.wallet.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.OperatorWallet.WalletType;
import de.makibytes.registerwerk.wallet.api.OperatorWalletRepository;
import de.makibytes.registerwerk.wallet.api.WalletKey;
import de.makibytes.registerwerk.wallet.api.WalletKeyRepository;
import de.makibytes.registerwerk.wallet.events.WalletKeyRegisteredEvent;
import de.makibytes.registerwerk.wallet.events.WalletKeyRetiredEvent;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The keys of operator wallets: the primary key every wallet is created with, and the recovery and cosigner keys an
 * operator records beside it. A recorded key names its algorithm, where its private key lives and what it is for;
 * it takes no part in signing until a chain's account model uses it.
 */
@Service
@Transactional
public class WalletKeyService {

    private static final Logger log = LoggerFactory.getLogger(WalletKeyService.class);

    /** The longest public key accepted: ML-DSA-87 is 2,592 bytes, so this leaves room for every scheme listed. */
    static final int MAX_PUBLIC_KEY_BYTES = 8192;

    private final WalletKeyRepository keys;
    private final OperatorWalletRepository wallets;
    private final CryptoPolicy policy;
    private final ApplicationEventPublisher events;

    public WalletKeyService(WalletKeyRepository keys, OperatorWalletRepository wallets, CryptoPolicy policy,
                            ApplicationEventPublisher events) {
        this.keys = keys;
        this.wallets = wallets;
        this.policy = policy;
        this.events = events;
    }

    /** The signature scheme of the key a wallet of {@code type} is created with, or null when it holds no key. */
    public static AlgorithmId primaryAlgorithm(WalletType type) {
        return switch (type) {
            case EVM -> AlgorithmId.ECDSA_SECP256K1;
            case STARKNET -> AlgorithmId.STARK_ECDSA;
            case SOLANA, STELLAR -> AlgorithmId.ED25519;
            case CANTON -> null;
        };
    }

    /**
     * Records the primary key of a wallet that was just created, mirroring the custody the wallet itself states.
     * A Canton party has none: its participant holds the keys.
     */
    public void recordPrimary(OperatorWallet wallet, byte[] publicKey) {
        AlgorithmId algorithm = primaryAlgorithm(wallet.getType());
        if (algorithm == null) {
            return;
        }
        WalletKey key = new WalletKey();
        key.setWalletId(wallet.getId());
        key.setKeyType(algorithm.id());
        key.setCustody(WalletKey.Custody.of(wallet.getCustodyType()));
        key.setKeyRef(wallet.getKeystorePath() != null ? wallet.getKeystorePath() : wallet.getKeyReference());
        key.setPublicKey(publicKey);
        key.setRole(WalletKey.Role.PRIMARY);
        key.setCreatedBy(wallet.getCreatedBy());
        keys.save(key);
    }

    @Transactional(readOnly = true)
    public List<WalletKey> list(UUID walletId) {
        requireWallet(walletId);
        return keys.findByWalletIdOrderByCreatedAtAsc(walletId);
    }

    /** The keys of several wallets in one query, for a list view. */
    @Transactional(readOnly = true)
    public Map<UUID, List<WalletKey>> byWallet(Collection<UUID> walletIds) {
        Map<UUID, List<WalletKey>> result = new HashMap<>();
        if (walletIds.isEmpty()) {
            return result;
        }
        for (WalletKey key : keys.findByWalletIdIn(walletIds)) {
            result.computeIfAbsent(key.getWalletId(), id -> new java.util.ArrayList<>()).add(key);
        }
        result.values().forEach(list -> list.sort(java.util.Comparator.comparing(WalletKey::getCreatedAt)));
        return result;
    }

    /** What the crypto policy says about a key's algorithm; null when the id is not one this build knows. */
    @Transactional(readOnly = true)
    public AlgorithmState stateOf(WalletKey key) {
        AlgorithmId algorithm = key.algorithm();
        return algorithm == null ? null : policy.state(algorithm);
    }

    /**
     * Records a recovery or cosigner key. Nothing is generated: a key held in an HSM or KMS is named by its
     * reference, a key held elsewhere (a cold recovery key) by its public key.
     */
    public WalletKey register(UUID walletId, String keyType, WalletKey.Custody custody, String keyRef,
                              String publicKeyHex, WalletKey.Role role, UUID actorId, String actorRole,
                              UUID dualControlApproverId) {
        OperatorWallet wallet = requireWallet(walletId);
        if (wallet.getType() == WalletType.CANTON) {
            throw new IllegalArgumentException("A Canton party has no keys of its own: its participant holds them");
        }
        if (role == WalletKey.Role.PRIMARY) {
            throw new IllegalArgumentException("The primary key is the one the wallet was created with; "
                    + "record a RECOVERY or COSIGNER key");
        }
        AlgorithmId algorithm = AlgorithmId.byId(keyType)
                .orElseThrow(() -> new IllegalArgumentException("Unknown algorithm '" + keyType + "'"));
        if (algorithm.kind() != AlgorithmId.Kind.SIGNATURE) {
            throw new IllegalArgumentException(algorithm.id() + " is not a signature algorithm");
        }
        if (!policy.state(algorithm).canProduce()) {
            throw new IllegalArgumentException(algorithm.id() + " is declared broken; a new key cannot use it");
        }
        if (custody == WalletKey.Custody.SOFTWARE || custody == WalletKey.Custody.PARTICIPANT) {
            throw new IllegalArgumentException("Only keys held in an HSM, a KMS or elsewhere are recorded here; "
                    + "software keys are created with the wallet");
        }
        String reference = keyRef == null || keyRef.isBlank() ? null : keyRef.strip();
        if (custody != WalletKey.Custody.EXTERNAL && reference == null) {
            throw new IllegalArgumentException(custody + " custody needs the key reference");
        }
        byte[] publicKey = parsePublicKey(publicKeyHex);
        if (custody == WalletKey.Custody.EXTERNAL && publicKey == null) {
            throw new IllegalArgumentException("A key held elsewhere is identified by its public key");
        }

        WalletKey key = new WalletKey();
        key.setWalletId(walletId);
        key.setKeyType(algorithm.id());
        key.setCustody(custody);
        key.setKeyRef(reference);
        key.setPublicKey(publicKey);
        key.setRole(role);
        key.setCreatedBy(actorId);
        WalletKey saved = keys.save(key);
        events.publishEvent(new WalletKeyRegisteredEvent(walletId, saved.getId(), algorithm.id(), custody.name(),
                role.name(), actorId, actorRole, dualControlApproverId));
        log.info("Recorded {} {} key {} for wallet '{}'", role, algorithm.id(), saved.getId(), wallet.getName());
        return saved;
    }

    /**
     * Takes a recorded key out of service. The primary key signs for the wallet and is never retired here: moving
     * its roles to another wallet and deleting the wallet is the path for that.
     */
    public WalletKey retire(UUID walletId, UUID keyId, boolean compromised, UUID actorId, String actorRole,
                            UUID dualControlApproverId) {
        requireWallet(walletId);
        WalletKey key = keys.findById(keyId)
                .filter(k -> k.getWalletId().equals(walletId))
                .orElseThrow(() -> new EntityNotFoundException("WalletKey", keyId));
        if (key.getRole() == WalletKey.Role.PRIMARY) {
            throw new IllegalArgumentException("The primary key signs for the wallet. Hand its roles to another "
                    + "wallet and delete this one instead");
        }
        key.retire(compromised ? WalletKey.State.COMPROMISED : WalletKey.State.RETIRED, Instant.now());
        WalletKey saved = keys.save(key);
        events.publishEvent(new WalletKeyRetiredEvent(walletId, keyId, key.getKeyType(), saved.getState().name(),
                actorId, actorRole, dualControlApproverId));
        log.warn("Wallet key {} of wallet {} is now {}", keyId, walletId, saved.getState());
        return saved;
    }

    private OperatorWallet requireWallet(UUID walletId) {
        return wallets.findById(walletId).orElseThrow(() -> new EntityNotFoundException("OperatorWallet", walletId));
    }

    private static byte[] parsePublicKey(String hex) {
        if (hex == null || hex.isBlank()) {
            return null;
        }
        String clean = hex.strip();
        if (clean.startsWith("0x") || clean.startsWith("0X")) {
            clean = clean.substring(2);
        }
        byte[] bytes;
        try {
            bytes = HexFormat.of().parseHex(clean);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("The public key is not hexadecimal");
        }
        if (bytes.length == 0 || bytes.length > MAX_PUBLIC_KEY_BYTES) {
            throw new IllegalArgumentException("The public key must be 1 to " + MAX_PUBLIC_KEY_BYTES + " bytes");
        }
        return bytes;
    }
}
