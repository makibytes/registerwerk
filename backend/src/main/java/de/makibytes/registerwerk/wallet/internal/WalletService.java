package de.makibytes.registerwerk.wallet.internal;

import org.springframework.beans.factory.ObjectProvider;
import de.makibytes.registerwerk.wallet.events.SmartAccountKeysRotatedEvent;
import de.makibytes.registerwerk.wallet.events.SmartAccountRecoveryEvent;
import de.makibytes.registerwerk.wallet.api.SmartAccountOperations;
import de.makibytes.registerwerk.wallet.api.SmartAccountRecovery;
import de.makibytes.registerwerk.wallet.api.SmartAccountSigner;
import de.makibytes.registerwerk.wallet.api.SmartAccountInspector;
import de.makibytes.registerwerk.wallet.api.EvmSigner;
import de.makibytes.registerwerk.wallet.api.AccountModel;
import de.makibytes.registerwerk.crypto.api.AlgorithmUseGate;
import de.makibytes.registerwerk.wallet.events.WalletGeneratedEvent;
import de.makibytes.registerwerk.wallet.events.WalletImportedRawEvent;
import de.makibytes.registerwerk.wallet.events.WalletImportedKeystoreEvent;
import de.makibytes.registerwerk.wallet.events.WalletExportedKeystoreEvent;
import de.makibytes.registerwerk.wallet.events.WalletExportedRawEvent;
import de.makibytes.registerwerk.wallet.events.WalletRenamedEvent;
import de.makibytes.registerwerk.wallet.events.WalletDeletedEvent;
import de.makibytes.registerwerk.wallet.events.WalletKekRotatedEvent;
import org.springframework.context.ApplicationEventPublisher;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CustodyKeys;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.wallet.api.CantonParties;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.OperatorWallet.WalletType;
import de.makibytes.registerwerk.wallet.api.OperatorWalletRepository;
import de.makibytes.registerwerk.wallet.api.StarknetAccountKeys;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import de.makibytes.registerwerk.wallet.api.WalletStorage;
import de.makibytes.registerwerk.wallet.api.WalletManagement;
import de.makibytes.registerwerk.wallet.api.WalletUsagePort;
import de.makibytes.registerwerk.wallet.events.WalletRestoredEvent;
import org.p2p.solanaj.core.Account;
import org.stellar.sdk.KeyPair;
import org.stellar.sdk.StrKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.web3j.crypto.ECKeyPair;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.Keys;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Business logic for operator wallet lifecycle: generate, import, export, rename, delete.
 *
 * <p>All operations that touch key material go through {@link WalletStorage}. No private-key
 * bytes pass through this class — only references (wallet IDs, file paths).
 */
@Service
@Transactional
public class WalletService implements WalletManagement {

    private static final Logger log = LoggerFactory.getLogger(WalletService.class);

    private final OperatorWalletRepository walletRepository;
    private final WalletStorage            walletStorage;
    private final WalletDefaultService     defaultService;
    private final WalletSigner             walletSigner;
    private final Pkcs11HsmService         pkcs11HsmService;
    private final KmsSignerService         kmsSignerService;
    private final ApplicationEventPublisher eventPublisher;
    private final WalletUsagePort          usagePort;
    private final StarknetAccountKeys      starknetKeys;
    private final CantonParties            cantonParties;
    private final ChainConfigRepository    chainConfigRepository;
    private final WalletKeyService         walletKeys;
    private final CustodyKeys              custodyKeys;
    private final SmartAccountInspector    smartAccounts;
    private final AlgorithmUseGate         algorithmGate;
    private final ObjectProvider<SmartAccountOperations> accountOperations;

    public WalletService(
            OperatorWalletRepository walletRepository,
            WalletStorage walletStorage,
            WalletDefaultService defaultService,
            WalletSigner walletSigner,
            Pkcs11HsmService pkcs11HsmService,
            KmsSignerService kmsSignerService,
            ApplicationEventPublisher eventPublisher,
            WalletUsagePort usagePort,
            StarknetAccountKeys starknetKeys,
            CantonParties cantonParties,
            ChainConfigRepository chainConfigRepository,
            WalletKeyService walletKeys,
            CustodyKeys custodyKeys,
            SmartAccountInspector smartAccounts,
            AlgorithmUseGate algorithmGate,
            ObjectProvider<SmartAccountOperations> accountOperations) {
        this.accountOperations  = accountOperations;
        this.smartAccounts      = smartAccounts;
        this.algorithmGate      = algorithmGate;
        this.custodyKeys        = custodyKeys;
        this.walletKeys         = walletKeys;
        this.cantonParties      = cantonParties;
        this.chainConfigRepository = chainConfigRepository;
        this.starknetKeys       = starknetKeys;
        this.usagePort          = usagePort;
        this.walletRepository   = walletRepository;
        this.walletStorage      = walletStorage;
        this.defaultService     = defaultService;
        this.walletSigner       = walletSigner;
        this.pkcs11HsmService   = pkcs11HsmService;
        this.kmsSignerService   = kmsSignerService;
        this.eventPublisher = eventPublisher;
    }

    @Transactional(readOnly = true)
    public List<OperatorWallet> listAll() {
        return walletRepository.findAll();
    }

    @Transactional(readOnly = true)
    public OperatorWallet getById(UUID id) {
        return walletRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("OperatorWallet", id));
    }

    // ── Generate ──────────────────────────────────────────────────────────────

    /**
     * Generates a fresh secp256k1, ed25519 or STARK-curve keypair, stores it encrypted, and returns
     * the new wallet metadata.
     *
     * @param name wallet display name (must be unique)
     * @param type EVM, SOLANA, STARKNET or STELLAR
     */
    public OperatorWallet generate(String name, WalletType type, UUID actorId, String actorRole) {
        requireUniqueName(name);
        UUID id = UUID.randomUUID();
        String address;
        String relativePath;
        byte[] publicKey = null;

        if (type == WalletType.EVM) {
            ECKeyPair pair = generateEcKeyPair();
            address = Keys.toChecksumAddress(Keys.getAddress(pair));
            publicKey = evmPublicKey(pair);
            relativePath = walletStorage.storeEvm(id, pair);
        } else if (type == WalletType.STARKNET) {
            StarknetAccountKeys.Key key = starknetKeys.generate();
            address = key.accountAddress();
            relativePath = walletStorage.storeRawKey(id, key.privateKey());
        } else if (type == WalletType.STELLAR) {
            byte[] seed = new byte[32];
            new java.security.SecureRandom().nextBytes(seed);
            KeyPair pair = KeyPair.fromSecretSeed(seed);
            address = pair.getAccountId();
            publicKey = pair.getPublicKey();
            relativePath = walletStorage.storeRawKey(id, seed);
        } else {
            requireSolana(type);
            Account account = new Account();
            address = account.getPublicKey().toBase58();
            publicKey = account.getPublicKey().toByteArray();
            relativePath = walletStorage.storeRawKey(id, account.getSecretKey());
        }

        OperatorWallet wallet = persist(id, name, type, address, relativePath, publicKey);
        defaultService.bootstrapDefaultIfFirstWalletEver(wallet);

        eventPublisher.publishEvent(new WalletGeneratedEvent(wallet.getId(), actorId, actorRole));
        log.info("Generated {} wallet '{}': address={}", type, name, address);
        return wallet;
    }

    // ── Import raw ────────────────────────────────────────────────────────────

    public OperatorWallet importRaw(String name, WalletType type, String privateKeyHex, UUID actorId, String actorRole) {
        requireUniqueName(name);
        UUID id = UUID.randomUUID();
        String address;
        String relativePath;
        byte[] publicKey = null;

        if (type == WalletType.EVM) {
            String hex = privateKeyHex.startsWith("0x") ? privateKeyHex.substring(2) : privateKeyHex;
            ECKeyPair pair = ECKeyPair.create(new java.math.BigInteger(hex, 16));
            address = Keys.toChecksumAddress(Keys.getAddress(pair));
            publicKey = evmPublicKey(pair);
            relativePath = walletStorage.importEvmRaw(id, privateKeyHex);
        } else if (type == WalletType.STARKNET) {
            StarknetAccountKeys.Key key = starknetKeys.fromPrivateKey(privateKeyHex);
            address = key.accountAddress();
            relativePath = walletStorage.storeRawKey(id, key.privateKey());
        } else if (type == WalletType.STELLAR) {
            byte[] seed = stellarSeed(privateKeyHex);
            KeyPair pair = KeyPair.fromSecretSeed(seed);
            address = pair.getAccountId();
            publicKey = pair.getPublicKey();
            relativePath = walletStorage.storeRawKey(id, seed);
        } else {
            requireSolana(type);
            String hex = privateKeyHex.startsWith("0x") ? privateKeyHex.substring(2) : privateKeyHex;
            byte[] keyBytes = java.util.HexFormat.of().parseHex(hex);
            Account account = new Account(keyBytes);
            address = account.getPublicKey().toBase58();
            publicKey = account.getPublicKey().toByteArray();
            relativePath = walletStorage.storeRawKey(id, keyBytes);
        }

        OperatorWallet wallet = persist(id, name, type, address, relativePath, publicKey);
        defaultService.bootstrapDefaultIfFirstWalletEver(wallet);

        eventPublisher.publishEvent(new WalletImportedRawEvent(wallet.getId(), actorId, actorRole));
        log.info("Imported raw {} key as wallet '{}': address={}", type, name, address);
        return wallet;
    }

    // ── Import keystore ───────────────────────────────────────────────────────

    /**
     * Imports a Web3 Secret Storage v3 keystore JSON (EVM only) supplied by the operator.
     * The file is decrypted with {@code userPassword}, then re-encrypted under the master KEK.
     */
    public OperatorWallet importKeystore(String name, String keystoreJson, String userPassword, UUID actorId, String actorRole) {
        requireUniqueName(name);
        UUID id = UUID.randomUUID();
        String relativePath = walletStorage.importEvmKeystore(id, keystoreJson, userPassword);

        Credentials credentials = walletStorage.loadEvm(relativePath);
        String address = credentials.getAddress();

        OperatorWallet wallet = persist(id, name, WalletType.EVM, address, relativePath,
                evmPublicKey(credentials.getEcKeyPair()));
        defaultService.bootstrapDefaultIfFirstWalletEver(wallet);

        eventPublisher.publishEvent(new WalletImportedKeystoreEvent(wallet.getId(), actorId, actorRole));
        log.info("Imported keystore as wallet '{}': address={}", name, address);
        return wallet;
    }

    /** Registers an EVM key which already exists in the instance's configured PKCS#11 token. */
    @Override
    public OperatorWallet attachHsm(String name, String keyAlias, String address,
                                    UUID actorId, String actorRole) {
        requireUniqueName(name);
        if (!pkcs11HsmService.isEnabled()) {
            throw new IllegalStateException("PKCS#11 HSM support is not enabled for this instance");
        }
        // A challenge proves that the alias really controls the supplied address before it can
        // become a chain default. No transaction or private-key export is involved.
        Pkcs11EvmSigner signer = new Pkcs11EvmSigner(pkcs11HsmService, keyAlias, address);
        signer.signDigest(org.web3j.crypto.Hash.sha3(
                ("registerwerk-hsm-enrollment:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        OperatorWallet wallet = new OperatorWallet();
        wallet.setName(name);
        wallet.setType(WalletType.EVM);
        wallet.setAddress(org.web3j.crypto.Keys.toChecksumAddress(address));
        wallet.setCustodyType(OperatorWallet.CustodyType.PKCS11);
        wallet.setKeyReference(keyAlias);
        wallet.setCreatedBy(actorId);
        OperatorWallet saved = walletRepository.save(wallet);
        walletKeys.recordPrimary(saved, null);
        defaultService.bootstrapDefaultIfFirstWalletEver(saved);
        eventPublisher.publishEvent(new WalletGeneratedEvent(saved.getId(), actorId, actorRole));
        return saved;
    }

    /**
     * Registers an existing cloud-KMS secp256k1 key (T7-05). The address is derived from the KMS public
     * key (a supplied address must match), and one challenge signature proves the identity may sign
     * before the key can become a chain default. Nothing is exported or stored besides the reference.
     */
    @Override
    public OperatorWallet attachKms(String name, String keyReference, String expectedAddress,
                                    UUID actorId, String actorRole) {
        requireUniqueName(name);
        if (!kmsSignerService.isEnabled()) {
            throw new IllegalStateException(
                    "Cloud-KMS signing is not enabled for this instance (registerwerk.wallet.signer=kms)");
        }
        if (!kmsSignerService.isValidKeyReference(keyReference)) {
            throw new IllegalArgumentException("'" + keyReference + "' is not a valid key reference for KMS provider '"
                    + kmsSignerService.provider() + "'");
        }
        KmsEvmSigner signer = kmsSignerService.signerFor(keyReference.trim(), expectedAddress);
        signer.signDigest(org.web3j.crypto.Hash.sha3(
                ("registerwerk-kms-enrollment:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        OperatorWallet wallet = new OperatorWallet();
        wallet.setName(name);
        wallet.setType(WalletType.EVM);
        wallet.setAddress(signer.address());
        wallet.setCustodyType(OperatorWallet.CustodyType.KMS);
        wallet.setKeyReference(keyReference.trim());
        wallet.setCreatedBy(actorId);
        OperatorWallet saved = walletRepository.save(wallet);
        walletKeys.recordPrimary(saved, null);
        defaultService.bootstrapDefaultIfFirstWalletEver(saved);
        eventPublisher.publishEvent(new WalletGeneratedEvent(saved.getId(), actorId, actorRole));
        log.info("Attached KMS key as wallet '{}': address={}", name, saved.getAddress());
        return saved;
    }

    /**
     * Registers an existing non-exportable Ed25519 key of a PKCS#11 token or a cloud KMS as a Solana or Stellar wallet.
     * The address is derived from the public key (reported by a cloud KMS, supplied for a PKCS#11 token, where a
     * supplied key and a reported one must agree), and one challenge signature proves the key signs for it before the
     * wallet can become a chain default. Only the reference is stored.
     */
    @Override
    public OperatorWallet attachKey(String name, WalletType type, OperatorWallet.CustodyType custody,
                                    String keyReference, String publicKeyHex, UUID actorId, String actorRole) {
        requireUniqueName(name);
        if (type != WalletType.SOLANA && type != WalletType.STELLAR) {
            throw new IllegalArgumentException("Only Solana and Stellar wallets keep an Ed25519 key in an HSM or KMS; "
                    + "EVM keys are attached with attach-hsm or attach-kms, and Starknet's STARK curve is "
                    + "implemented by no HSM or KMS");
        }
        if (custody != OperatorWallet.CustodyType.PKCS11 && custody != OperatorWallet.CustodyType.KMS) {
            throw new IllegalArgumentException("The custody of an attached key is PKCS11 or KMS, not " + custody);
        }
        String reference = keyReference == null ? "" : keyReference.trim();
        if (reference.isEmpty()) {
            throw new IllegalArgumentException("A key reference is required");
        }
        String provider = custody == OperatorWallet.CustodyType.PKCS11
                ? CustodyKeys.PKCS11 : CustodyKeys.kmsProviderOf(reference);
        if (!custodyKeys.available(provider)) {
            throw new IllegalStateException(provider + " custody is not configured for this instance (see the "
                    + "crypto module's key custody settings)");
        }
        byte[] publicKey = rawPublicKey(AlgorithmId.ED25519,
                custodyKeys.publicKey(provider, AlgorithmId.ED25519, reference).orElse(null), publicKeyHex);

        SigningKey key = custodyKeys.open(provider, AlgorithmId.ED25519, reference);
        byte[] challenge = ("registerwerk-wallet-enrollment:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] signature = key.sign(challenge);
        if (signature.length != 64 || !new org.p2p.solanaj.utils.TweetNaclFast.Signature(publicKey, new byte[64])
                .detached_verify(challenge, signature)) {
            throw new IllegalArgumentException("The key " + reference + " did not sign for the public key given: it "
                    + "is not the key of that public key");
        }

        OperatorWallet wallet = new OperatorWallet();
        wallet.setName(name);
        wallet.setType(type);
        wallet.setAddress(type == WalletType.SOLANA
                ? new org.p2p.solanaj.core.PublicKey(publicKey).toBase58()
                : KeyPair.fromPublicKey(publicKey).getAccountId());
        wallet.setCustodyType(custody);
        wallet.setKeyReference(reference);
        wallet.setCreatedBy(actorId);
        OperatorWallet saved = walletRepository.save(wallet);
        walletKeys.recordPrimary(saved, publicKey);
        defaultService.bootstrapDefaultIfFirstWalletEver(saved);
        eventPublisher.publishEvent(new WalletGeneratedEvent(saved.getId(), actorId, actorRole));
        log.info("Attached {} Ed25519 key as {} wallet '{}': address={}", custody, type, name, saved.getAddress());
        return saved;
    }

    // ── Registry smart accounts ───────────────────────────────────────────────

    @Override
    public OperatorWallet attachSmartAccount(String name, UUID chainConfigId, String accountAddress,
                                             OperatorWallet.CustodyType custody, SmartAccountKeys keys,
                                             String recoveryPublicKeyHex, UUID actorId, String actorRole) {
        requireUniqueName(name);
        ChainConfig chain = chainConfigRepository.findById(chainConfigId)
                .orElseThrow(() -> new EntityNotFoundException("ChainConfig", chainConfigId));
        if (chain.getChainType() != ChainConfig.ChainType.EVM) {
            throw new IllegalArgumentException("A registry smart account lives on an EVM chain, not on "
                    + chain.getIdentifier());
        }
        String account = org.web3j.crypto.Keys.toChecksumAddress(accountAddress);
        SmartAccountKeyPair pair = openSmartAccountKeys(name, custody, keys);
        SmartAccountSigner signer = new SmartAccountSigner(account, pair.ecdsa(), pair.pq(), pair.pqPublicKey(),
                algorithmGate);
        byte[] recoveryPublicKey = parseRecoveryPublicKey(recoveryPublicKeyHex);
        smartAccounts.requireControlled(chainConfigId, signer, recoveryPublicKey);
        accountOperations.getObject().proveOperable(chainConfigId, signer);

        OperatorWallet wallet = new OperatorWallet();
        wallet.setName(name);
        wallet.setType(WalletType.EVM);
        wallet.setAccountModel(AccountModel.SMART_ACCOUNT_4337);
        wallet.setAccountChainConfigId(chainConfigId);
        wallet.setAddress(account);
        wallet.setCustodyType(custody);
        wallet.setKeyReference(keys.ecdsaKeyReference().trim());
        wallet.setCreatedBy(actorId);
        OperatorWallet saved = walletRepository.save(wallet);
        walletKeys.recordSmartAccountKeys(saved,
                org.web3j.utils.Numeric.hexStringToByteArray(pair.ecdsa().address()),
                keys.pqKeyReference().trim(), pair.pqPublicKey());
        walletKeys.recordRecoveryKey(saved, recoveryPublicKey);
        // Never a default by itself: who holds a role is always an explicit, four-eyes decision.
        eventPublisher.publishEvent(new WalletGeneratedEvent(saved.getId(), actorId, actorRole));
        log.info("Attached registry smart account {} on {} as wallet '{}'", account, chain.getIdentifier(), name);
        return saved;
    }

    @Override
    public OperatorWallet rotateSmartAccountKeys(UUID walletId, OperatorWallet.CustodyType custody,
                                                 SmartAccountKeys keys, UUID actorId, String actorRole,
                                                 UUID dualControlApproverId) {
        OperatorWallet wallet = requireSmartAccount(walletId);
        SmartAccountSigner current = walletSigner.smartAccountSigner(walletId);
        SmartAccountKeyPair pair = openSmartAccountKeys(wallet.getName(), custody, keys);
        SmartAccountSigner next = replacementSigner(wallet, pair);

        String txHash = accountOperations.getObject().rotate(wallet.getAccountChainConfigId(), current, next);

        // The chain has changed: from here the wallet must name the new keys.
        OperatorWallet saved = useSmartAccountKeys(wallet, custody, keys, pair);
        eventPublisher.publishEvent(new SmartAccountKeysRotatedEvent(walletId, saved.getAddress(), txHash,
                pair.ecdsa().address(), org.web3j.utils.Numeric.toHexString(pair.pqPublicKey()),
                actorId, actorRole, dualControlApproverId));
        log.warn("Registry smart account {} now requires other keys (tx {})", saved.getAddress(), txHash);
        return saved;
    }

    // ── Recovery of a registry smart account ──────────────────────────────────

    /** The delay bounds the account contract enforces. */
    private static final long MIN_RECOVERY_DELAY_SECONDS = 24 * 3600;
    private static final long MAX_RECOVERY_DELAY_SECONDS = 180L * 24 * 3600;

    /** An SLH-DSA-SHA2-128s signature. */
    private static final int RECOVERY_SIGNATURE_BYTES = 7856;

    @Override
    @Transactional(readOnly = true)
    public SmartAccountRecovery smartAccountRecovery(UUID walletId) {
        OperatorWallet wallet = requireSmartAccount(walletId);
        return accountOperations.getObject().recovery(wallet.getAccountChainConfigId(), wallet.getAddress());
    }

    @Override
    @Transactional(readOnly = true)
    public String smartAccountRecoveryKeyDigest(UUID walletId, String recoveryPublicKey, long delaySeconds) {
        OperatorWallet wallet = requireSmartAccount(walletId);
        byte[] publicKey = parseRecoveryPublicKey(recoveryPublicKey);
        if (publicKey == null) {
            throw new IllegalArgumentException("Removing the recovery key needs no signature of a new one");
        }
        requireRecoveryDelay(delaySeconds);
        return accountOperations.getObject().recoveryKeyDigest(wallet.getAccountChainConfigId(), wallet.getAddress(),
                publicKey, delaySeconds);
    }

    @Override
    public OperatorWallet setSmartAccountRecoveryKey(UUID walletId, String recoveryPublicKey, long delaySeconds,
                                                     String proofHex, UUID actorId, String actorRole,
                                                     UUID dualControlApproverId) {
        OperatorWallet wallet = requireSmartAccount(walletId);
        byte[] publicKey = parseRecoveryPublicKey(recoveryPublicKey);
        byte[] proof = null;
        if (publicKey != null) {
            requireRecoveryDelay(delaySeconds);
            proof = parseRecoverySignature(proofHex);
        } else if (delaySeconds != 0) {
            throw new IllegalArgumentException("Without a recovery key there is no delay");
        }
        String txHash = accountOperations.getObject().setRecoveryKey(wallet.getAccountChainConfigId(),
                walletSigner.smartAccountSigner(walletId), publicKey, delaySeconds, proof);
        walletKeys.recordRecoveryKey(wallet, publicKey);
        publishRecovery(wallet, publicKey == null ? "KEY_REMOVED" : "KEY_SET", txHash,
                publicKey == null ? Map.of() : Map.of(
                        "recoveryPublicKey", org.web3j.utils.Numeric.toHexString(publicKey),
                        "delaySeconds", delaySeconds),
                actorId, actorRole, dualControlApproverId);
        return wallet;
    }

    @Override
    @Transactional(readOnly = true)
    public String smartAccountRecoveryDigest(UUID walletId, OperatorWallet.CustodyType custody,
                                             SmartAccountKeys keys) {
        OperatorWallet wallet = requireSmartAccount(walletId);
        return accountOperations.getObject().recoveryDigest(wallet.getAccountChainConfigId(),
                replacementSigner(wallet, openSmartAccountKeys(wallet.getName(), custody, keys)));
    }

    @Override
    public OperatorWallet proposeSmartAccountRecovery(UUID walletId, OperatorWallet.CustodyType custody,
                                                      SmartAccountKeys keys, String recoverySignatureHex,
                                                      UUID actorId, String actorRole, UUID dualControlApproverId) {
        OperatorWallet wallet = requireSmartAccount(walletId);
        SmartAccountKeyPair pair = openSmartAccountKeys(wallet.getName(), custody, keys);
        // The current keys are deliberately not opened: losing them is why a recovery happens.
        String txHash = accountOperations.getObject().proposeRecovery(wallet.getAccountChainConfigId(),
                replacementSigner(wallet, pair), parseRecoverySignature(recoverySignatureHex));
        publishRecovery(wallet, "PROPOSED", txHash, newKeys(pair), actorId, actorRole, dualControlApproverId);
        log.warn("A recovery of registry smart account {} is proposed (tx {})", wallet.getAddress(), txHash);
        return wallet;
    }

    @Override
    public OperatorWallet executeSmartAccountRecovery(UUID walletId, OperatorWallet.CustodyType custody,
                                                      SmartAccountKeys keys, UUID actorId, String actorRole,
                                                      UUID dualControlApproverId) {
        OperatorWallet wallet = requireSmartAccount(walletId);
        SmartAccountKeyPair pair = openSmartAccountKeys(wallet.getName(), custody, keys);
        String txHash = accountOperations.getObject().executeRecovery(wallet.getAccountChainConfigId(),
                replacementSigner(wallet, pair));

        // The chain has changed: from here the wallet must name the new keys.
        OperatorWallet saved = useSmartAccountKeys(wallet, custody, keys, pair);
        publishRecovery(saved, "EXECUTED", txHash, newKeys(pair), actorId, actorRole, dualControlApproverId);
        log.warn("Registry smart account {} was recovered to new keys (tx {})", saved.getAddress(), txHash);
        return saved;
    }

    @Override
    public OperatorWallet cancelSmartAccountRecovery(UUID walletId, UUID actorId, String actorRole) {
        OperatorWallet wallet = requireSmartAccount(walletId);
        String txHash = accountOperations.getObject().cancelRecovery(wallet.getAccountChainConfigId(),
                walletSigner.smartAccountSigner(walletId));
        publishRecovery(wallet, "CANCELLED", txHash, Map.of(), actorId, actorRole, null);
        return wallet;
    }

    private OperatorWallet requireSmartAccount(UUID walletId) {
        OperatorWallet wallet = getById(walletId);
        if (wallet.getAccountModel() != AccountModel.SMART_ACCOUNT_4337) {
            throw new IllegalArgumentException("Wallet '" + wallet.getName() + "' is not a smart account");
        }
        return wallet;
    }

    private SmartAccountSigner replacementSigner(OperatorWallet wallet, SmartAccountKeyPair pair) {
        return new SmartAccountSigner(wallet.getAddress(), pair.ecdsa(), pair.pq(), pair.pqPublicKey(),
                algorithmGate);
    }

    private OperatorWallet useSmartAccountKeys(OperatorWallet wallet, OperatorWallet.CustodyType custody,
                                               SmartAccountKeys keys, SmartAccountKeyPair pair) {
        wallet.setCustodyType(custody);
        wallet.setKeyReference(keys.ecdsaKeyReference().trim());
        OperatorWallet saved = walletRepository.save(wallet);
        walletKeys.replaceSmartAccountKeys(saved,
                org.web3j.utils.Numeric.hexStringToByteArray(pair.ecdsa().address()),
                keys.pqKeyReference().trim(), pair.pqPublicKey());
        walletSigner.evict(wallet.getId());
        return saved;
    }

    private static Map<String, Object> newKeys(SmartAccountKeyPair pair) {
        return Map.of("ecdsaSigner", pair.ecdsa().address(),
                "pqPublicKey", org.web3j.utils.Numeric.toHexString(pair.pqPublicKey()));
    }

    private void publishRecovery(OperatorWallet wallet, String action, String txHash, Map<String, Object> details,
                                 UUID actorId, String actorRole, UUID dualControlApproverId) {
        eventPublisher.publishEvent(new SmartAccountRecoveryEvent(wallet.getId(), wallet.getAddress(), action,
                txHash, details, actorId, actorRole, dualControlApproverId));
    }

    private static byte[] parseRecoveryPublicKey(String hex) {
        return hex == null || hex.isBlank() ? null : rawPublicKey(SmartAccountSigner.PQ_ALGORITHM, null, hex);
    }

    private static void requireRecoveryDelay(long delaySeconds) {
        if (delaySeconds < MIN_RECOVERY_DELAY_SECONDS || delaySeconds > MAX_RECOVERY_DELAY_SECONDS) {
            throw new IllegalArgumentException("The recovery delay is between 1 and 180 days (in seconds)");
        }
    }

    private static byte[] parseRecoverySignature(String hex) {
        byte[] signature;
        try {
            signature = java.util.HexFormat.of().parseHex(
                    hex == null ? "" : hex.trim().replaceFirst("^0[xX]", ""));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("The recovery key's signature is hexadecimal");
        }
        if (signature.length != RECOVERY_SIGNATURE_BYTES) {
            throw new IllegalArgumentException("The recovery key's SLH-DSA-SHA2-128s signature is "
                    + RECOVERY_SIGNATURE_BYTES + " bytes, not " + signature.length);
        }
        return signature;
    }

    private record SmartAccountKeyPair(EvmSigner ecdsa, SigningKey pq, byte[] pqPublicKey) {
    }

    private SmartAccountKeyPair openSmartAccountKeys(String name, OperatorWallet.CustodyType custody,
                                                     SmartAccountKeys keys) {
        if (custody != OperatorWallet.CustodyType.PKCS11 && custody != OperatorWallet.CustodyType.KMS) {
            throw new IllegalArgumentException("The keys of a smart account live in an HSM or a KMS, not " + custody);
        }
        String ecdsaReference = requireReference(keys.ecdsaKeyReference());
        String pqReference = requireReference(keys.pqKeyReference());

        EvmSigner ecdsa;
        if (custody == OperatorWallet.CustodyType.PKCS11) {
            if (!pkcs11HsmService.isEnabled()) {
                throw new IllegalStateException("PKCS#11 HSM support is not enabled for this instance");
            }
            ecdsa = new Pkcs11EvmSigner(pkcs11HsmService, ecdsaReference, keys.ecdsaAddress());
        } else {
            if (!kmsSignerService.isEnabled() || !kmsSignerService.isValidKeyReference(ecdsaReference)) {
                throw new IllegalArgumentException("'" + ecdsaReference + "' is not a secp256k1 key of an enabled "
                        + "cloud KMS");
            }
            ecdsa = kmsSignerService.signerFor(ecdsaReference, keys.ecdsaAddress());
        }

        String provider = custody == OperatorWallet.CustodyType.PKCS11
                ? CustodyKeys.PKCS11 : CustodyKeys.kmsProviderOf(pqReference);
        AlgorithmId algorithm = SmartAccountSigner.PQ_ALGORITHM;
        if (!custodyKeys.available(provider)) {
            throw new IllegalStateException(provider + " custody is not configured for this instance (see the "
                    + "crypto module's key custody settings)");
        }
        byte[] publicKey = rawPublicKey(algorithm,
                custodyKeys.publicKey(provider, algorithm, pqReference).orElse(null), keys.pqPublicKeyHex());
        log.debug("Opening the keys of smart account wallet '{}'", name);
        return new SmartAccountKeyPair(ecdsa, custodyKeys.open(provider, algorithm, pqReference), publicKey);
    }

    private static String requireReference(String reference) {
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("A key reference is required");
        }
        return reference.trim();
    }

    /**
     * The raw 32-byte key of an Ed25519 or SLH-DSA-SHA2-128s key: from the custody's SubjectPublicKeyInfo when it
     * reports one, else from the request.
     */
    private static byte[] rawPublicKey(AlgorithmId algorithm, byte[] reportedSpki, String suppliedHex) {
        byte[] reported = null;
        if (reportedSpki != null) {
            reported = org.bouncycastle.asn1.x509.SubjectPublicKeyInfo.getInstance(reportedSpki)
                    .getPublicKeyData().getBytes();
        }
        byte[] supplied = null;
        if (suppliedHex != null && !suppliedHex.isBlank()) {
            try {
                supplied = java.util.HexFormat.of().parseHex(suppliedHex.trim().replaceFirst("^0[xX]", ""));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("The public key is 32 bytes in hexadecimal");
            }
        }
        if (reported == null && supplied == null) {
            throw new IllegalArgumentException("The " + algorithm.id() + " public key (32 bytes, hexadecimal) is "
                    + "required: this custody cannot report it");
        }
        byte[] publicKey = reported != null ? reported : supplied;
        if (publicKey.length != 32 || (supplied != null && !java.util.Arrays.equals(publicKey, supplied))) {
            throw new IllegalArgumentException(publicKey.length != 32
                    ? "An " + algorithm.id() + " public key is 32 bytes, not " + publicKey.length
                    : "The public key given is not the public key the custody reports for that key");
        }
        return publicKey;
    }

    // ── Canton ────────────────────────────────────────────────────────────────

    /**
     * Registers a Canton party as an operator wallet. Without {@code partyId} a new party is allocated on the
     * chain's participant; a given one must already be hosted there, so a wallet can never name a party the
     * participant cannot sign for.
     */
    public OperatorWallet registerCantonParty(String name, UUID chainConfigId, String partyId,
                                              UUID actorId, String actorRole) {
        requireUniqueName(name);
        ChainConfig chain = cantonChain(chainConfigId);
        boolean allocate = partyId == null || partyId.isBlank();
        String party = allocate ? cantonParties.allocate(chain.getId(), partyHint(name)) : partyId.strip();
        if (!allocate && !cantonParties.isHosted(chain.getId(), party)) {
            throw new IllegalArgumentException("The participant of chain '" + chain.getIdentifier()
                    + "' does not host the party " + party);
        }
        OperatorWallet wallet = new OperatorWallet();
        wallet.setName(name);
        wallet.setType(WalletType.CANTON);
        wallet.setAddress(party);
        wallet.setCustodyType(OperatorWallet.CustodyType.PARTICIPANT);
        wallet.setKeyReference(chain.getIdentifier());
        wallet.setCreatedBy(actorId);
        OperatorWallet saved = walletRepository.save(wallet);
        walletKeys.recordPrimary(saved, null);
        defaultService.bootstrapDefaultIfFirstWalletEver(saved);
        eventPublisher.publishEvent(new WalletGeneratedEvent(saved.getId(), actorId, actorRole));
        log.info("Registered Canton party {} as wallet '{}' on {}", party, name, chain.getIdentifier());
        return saved;
    }

    private ChainConfig cantonChain(UUID chainConfigId) {
        List<ChainConfig> enabled =
                chainConfigRepository.findByChainTypeAndEnabledTrue(ChainConfig.ChainType.CANTON);
        if (chainConfigId != null) {
            return enabled.stream().filter(c -> c.getId().equals(chainConfigId)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "No enabled Canton chain with id " + chainConfigId));
        }
        if (enabled.size() != 1) {
            throw new IllegalArgumentException("Choose the Canton chain: " + enabled.size() + " are enabled "
                    + enabled.stream().map(ChainConfig::getIdentifier).toList());
        }
        return enabled.getFirst();
    }

    /** Canton party id hints allow letters, digits, {@code :-_} and spaces. */
    private static String partyHint(String name) {
        String hint = name.replaceAll("[^A-Za-z0-9_-]+", "-");
        return hint.substring(0, Math.min(hint.length(), 100));
    }

    // ── Export ────────────────────────────────────────────────────────────────

    /**
     * Exports the wallet as a Web3 Secret Storage v3 JSON encrypted with {@code exportPassword}.
     * Returns the JSON string; controller writes it as a file download.
     */
    public String exportKeystore(UUID walletId, String exportPassword, UUID actorId, String actorRole) {
        OperatorWallet wallet = getById(walletId);
        if (wallet.getCustodyType().isOpaque()) {
            throw new UnsupportedOperationException("HSM/KMS keys are non-exportable");
        }
        if (wallet.getType() != WalletType.EVM) {
            throw new UnsupportedOperationException("Keystore export is only supported for EVM wallets");
        }
        String json = walletStorage.exportEvmKeystore(wallet.getKeystorePath(), exportPassword);
        eventPublisher.publishEvent(new WalletExportedKeystoreEvent(walletId, actorId, actorRole));
        log.info("Exported keystore for wallet '{}'", wallet.getName());
        return json;
    }

    /**
     * Returns the raw private key hex. This is a dangerous operation; caller must
     * gate it behind an explicit confirmation and the result is audit-logged.
     */
    public String exportRaw(UUID walletId, UUID actorId, String actorRole) {
        OperatorWallet wallet = getById(walletId);
        if (wallet.getCustodyType().isOpaque()) {
            throw new UnsupportedOperationException("HSM/KMS keys are non-exportable");
        }
        String raw = wallet.getType() == WalletType.EVM
                ? walletStorage.exportEvmRaw(wallet.getKeystorePath())
                : java.util.HexFormat.of().formatHex(walletStorage.loadRawKey(wallet.getKeystorePath()));

        eventPublisher.publishEvent(new WalletExportedRawEvent(walletId, actorId, actorRole));
        log.warn("RAW private key exported for wallet '{}' ({})", wallet.getName(), walletId);
        return raw;
    }

    // ── Rename ────────────────────────────────────────────────────────────────

    public OperatorWallet rename(UUID walletId, String newName, UUID actorId, String actorRole) {
        OperatorWallet wallet = getById(walletId);
        String oldName = wallet.getName();
        requireUniqueName(newName);
        wallet.setName(newName);
        OperatorWallet saved = walletRepository.save(wallet);
        eventPublisher.publishEvent(new WalletRenamedEvent(walletId, actorId, actorRole));
        return saved;
    }

    // ── Delete (soft, P4C-5) ──────────────────────────────────────────────────

    /**
     * Soft-deletes a wallet: the row is tombstoned and its encrypted key material is KEPT until
     * {@code registerwerk.wallet.retention-days} have passed ({@link WalletPurgeJob}), so the
     * address stays visible for forensics and the deletion is reversible via {@link #restore}.
     *
     * <p>Refused while (1) the wallet is the default signer of any chain, or (2) its address ever
     * signed a chain transaction (it may be deployer / registry / claim-issuer key with on-chain
     * authority; no on-chain handover tooling exists yet — see the signer-rotation runbook).
     * Rotation: create + approve the new wallet, grant it on chain, switch the default with
     * {@code setDefault} (4-eyes), revoke the old key on chain, then delete.
     */
    public void delete(UUID walletId, UUID actorId, String actorRole, UUID dualControlApproverId) {
        OperatorWallet wallet = getById(walletId);
        if (!defaultService.findDefaultChainIds(walletId).isEmpty()) {
            throw new de.makibytes.registerwerk.shared.InvalidStateTransitionException(
                    "Wallet '" + wallet.getName() + "' is the default signer of a chain — switch the default "
                    + "(4-eyes) before deleting it.");
        }
        if (usagePort.hasSignedOnChain(wallet.getAddress())) {
            throw new de.makibytes.registerwerk.shared.InvalidStateTransitionException(
                    "Wallet '" + wallet.getName() + "' (" + wallet.getAddress() + ") has signed chain transactions and "
                    + "may hold on-chain authority (deployer/registry/claim-issuer key). Hand the authority over and "
                    + "revoke the key on chain first (signer-rotation runbook); deletion is refused.");
        }
        walletSigner.evict(walletId);
        walletRepository.softDelete(walletId, actorId, dualControlApproverId);
        eventPublisher.publishEvent(new WalletDeletedEvent(walletId, actorId, actorRole,
                dualControlApproverId, wallet.getAddress(), wallet.getName()));
        log.info("Soft-deleted wallet '{}' ({}); key material retained until purge", wallet.getName(), walletId);
    }

    /** Reverses a soft delete within the retention window (key material is still stored). */
    public OperatorWallet restore(UUID walletId, UUID actorId, String actorRole, UUID dualControlApproverId) {
        OperatorWallet tomb = walletRepository.findDeletedById(walletId)
                .orElseThrow(() -> new EntityNotFoundException("Deleted OperatorWallet", walletId));
        String original = tomb.getName().replaceFirst("#deleted-[0-9a-f]{8}$", "");
        String name = walletRepository.findByName(original).isPresent() ? original + "#restored-" + walletId.toString().substring(0, 8) : original;
        walletRepository.restore(walletId, name);
        eventPublisher.publishEvent(new WalletRestoredEvent(walletId, actorId, actorRole, dualControlApproverId));
        log.info("Restored wallet {} as '{}'", walletId, name);
        return getById(walletId);
    }

    /** Destroys key material and removes the row of tombstones older than the retention window. */
    public int purgeExpired(java.time.Instant cutoff) {
        int purged = 0;
        for (OperatorWallet tomb : walletRepository.findDeletedBefore(cutoff)) {
            // DB row first, key material only AFTER the delete commits and only when the DELETE hit a row:
            // a rollback, or a restore that won the race (purge returns 0), can never leave a live wallet
            // row whose keystore is already destroyed.
            int deleted = walletRepository.purge(tomb.getId());
            if (deleted > 0 && tomb.getCustodyType() == OperatorWallet.CustodyType.SOFTWARE
                    && tomb.getKeystorePath() != null) {
                String keystorePath = tomb.getKeystorePath();
                runAfterCommit(() -> walletStorage.delete(keystorePath));
            }
            purged += deleted;
            if (deleted > 0) {
                log.info("Purged wallet {} ({}) after retention", tomb.getId(), tomb.getAddress());
            }
        }
        return purged;
    }

    private static void runAfterCommit(Runnable action) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            action.run();
                        }
                    });
        } else {
            action.run();
        }
    }

    // ── KEK rotation ──────────────────────────────────────────────────────────

    /**
     * Re-wraps a single wallet's DEK under whatever KEK version {@link WalletStorage}'s
     * provider currently resolves to. Intended for deliberate rotation (e.g. after a suspected
     * KEK compromise), not routine key-version bumps a KMS already handles transparently.
     *
     * @return true if a DEK was re-wrapped, false for a wallet whose keys the application does not hold
     */
    public boolean rotateKek(UUID walletId, UUID actorId, String actorRole) {
        OperatorWallet wallet = getById(walletId);
        if (wallet.getCustodyType().isOpaque()) {
            return false;
        }
        walletStorage.rewrapDek(wallet.getKeystorePath());
        eventPublisher.publishEvent(new WalletKekRotatedEvent(walletId, actorId, actorRole, true));
        log.info("KEK rotation for wallet '{}' ({}): rewrapped", wallet.getName(), walletId);
        return true;
    }

    /**
     * Rotates every wallet's DEK in one pass — the bulk counterpart to {@link #rotateKek},
     * for an operator responding to a suspected KEK compromise across the whole fleet.
     *
     * @return the IDs of wallets that were rewrapped (excludes HSM, KMS and participant custody)
     */
    public List<UUID> rotateAllKeks(UUID actorId, String actorRole) {
        List<UUID> rotatedIds = new java.util.ArrayList<>();
        for (OperatorWallet wallet : walletRepository.findAll()) {
            if (rotateKek(wallet.getId(), actorId, actorRole)) {
                rotatedIds.add(wallet.getId());
            }
        }
        return rotatedIds;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void requireUniqueName(String name) {
        walletRepository.findByName(name).ifPresent(w -> {
            throw new IllegalArgumentException("A wallet named '" + name + "' already exists");
        });
    }

    /** A Stellar secret seed as its StrKey ({@code S…}) or as 64 hex characters. */
    private static byte[] stellarSeed(String secret) {
        String value = secret.trim();
        try {
            if (value.startsWith("S")) {
                return StrKey.decodeEd25519SecretSeed(value.toCharArray());
            }
            String hex = value.startsWith("0x") ? value.substring(2) : value;
            if (hex.length() == 64) {
                return java.util.HexFormat.of().parseHex(hex);
            }
        } catch (IllegalArgumentException invalid) {
            // refused below, without echoing the secret
        }
        throw new IllegalArgumentException("A Stellar secret is an S… secret seed or 64 hex characters");
    }

    private static void requireSolana(WalletType type) {
        if (type != WalletType.SOLANA) {
            throw new IllegalArgumentException("Wallets of type " + type + " cannot be created here");
        }
    }

    private OperatorWallet persist(UUID id, String name, WalletType type,
                                   String address, String keystorePath, byte[] publicKey) {
        OperatorWallet w = new OperatorWallet();
        w.setName(name);
        w.setType(type);
        w.setAddress(address);
        w.setKeystorePath(keystorePath);
        OperatorWallet saved = walletRepository.save(w);
        walletKeys.recordPrimary(saved, publicKey);
        return saved;
    }

    /** A secp256k1 public key as the 64 bytes (x then y) Ethereum hashes into an address. */
    private static byte[] evmPublicKey(ECKeyPair pair) {
        return org.web3j.utils.Numeric.toBytesPadded(pair.getPublicKey(), 64);
    }

    private static ECKeyPair generateEcKeyPair() {
        try {
            return Keys.createEcKeyPair();
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate EVM keypair", e);
        }
    }
}
