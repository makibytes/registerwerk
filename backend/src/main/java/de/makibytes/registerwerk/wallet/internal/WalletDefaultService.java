package de.makibytes.registerwerk.wallet.internal;

import java.util.EnumSet;
import java.util.Collections;
import de.makibytes.registerwerk.wallet.api.AccountModel;
import de.makibytes.registerwerk.wallet.api.SmartAccountInspector;
import de.makibytes.registerwerk.wallet.api.SmartAccountSigner;
import de.makibytes.registerwerk.wallet.events.WalletDefaultChangedEvent;
import org.springframework.context.ApplicationEventPublisher;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.wallet.api.WalletKey;
import de.makibytes.registerwerk.wallet.api.WalletKeyRepository;
import de.makibytes.registerwerk.wallet.api.CantonParties;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.WalletChainDefault;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.wallet.api.OperatorWalletRepository;
import de.makibytes.registerwerk.wallet.api.WalletChainDefaultRepository;
import de.makibytes.registerwerk.wallet.api.WalletRole;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Manages the {@code wallet_chain_default} table: which wallet holds each role on a chain.
 */
@Service
@Transactional
public class WalletDefaultService {

    private static final Logger log = LoggerFactory.getLogger(WalletDefaultService.class);

    private final WalletChainDefaultRepository defaultRepository;
    private final OperatorWalletRepository     walletRepository;
    private final ChainConfigRepository        chainConfigRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final WalletSigner                 walletSigner;
    private final CantonParties                cantonParties;
    private final WalletProperties             properties;
    private final ChainCryptoCapabilities      capabilities;
    private final WalletKeyRepository          keyRepository;
    private final SmartAccountInspector        smartAccounts;

    private static final Set<WalletRole> SMART_ACCOUNT_ROLES = Collections.unmodifiableSet(EnumSet.of(
            WalletRole.TOKEN_ADMIN, WalletRole.TOKEN_AGENT, WalletRole.CLAIM_ISSUER, WalletRole.ECOSYSTEM_OPERATOR));

    public WalletDefaultService(
            WalletChainDefaultRepository defaultRepository,
            OperatorWalletRepository walletRepository,
            ChainConfigRepository chainConfigRepository,
            ApplicationEventPublisher eventPublisher,
            WalletSigner walletSigner,
            CantonParties cantonParties,
            WalletProperties properties,
            ChainCryptoCapabilities capabilities,
            WalletKeyRepository keyRepository,
            SmartAccountInspector smartAccounts) {
        this.smartAccounts         = smartAccounts;
        this.cantonParties         = cantonParties;
        this.defaultRepository     = defaultRepository;
        this.walletRepository      = walletRepository;
        this.chainConfigRepository = chainConfigRepository;
        this.eventPublisher        = eventPublisher;
        this.walletSigner          = walletSigner;
        this.properties            = properties;
        this.capabilities          = capabilities;
        this.keyRepository         = keyRepository;
    }

    @Transactional(readOnly = true)
    public List<WalletChainDefault> listAll() {
        return defaultRepository.findAllWithAssociations();
    }

    /**
     * Sets {@code walletId} as the default of {@code role} on {@code chainConfigId}; without a role, as the default
     * of every role the chain has apart from the voucher signer (what "this wallet signs for the chain" meant when
     * one key held them all).
     *
     * <p>Validates that the wallet type signs on the chain's type ({@code WalletType.forChain}) and that the role
     * exists on the chain. Unless {@code registerwerk.wallet.registry-roles-may-differ} is on, the deployer, the token
     * owner and the token agent move together: the deployed contracts bind them to one registry address.
     *
     * @return the defaults that now point at the wallet, one per role set
     */
    public List<WalletChainDefault> setDefault(
            UUID chainConfigId, UUID walletId, WalletRole role, UUID actorId, String actorRole,
            UUID dualControlApproverId) {
        ChainConfig chain = chainConfigRepository.findById(chainConfigId)
                .orElseThrow(() -> new EntityNotFoundException("ChainConfig", chainConfigId));
        OperatorWallet wallet = walletRepository.findById(walletId)
                .orElseThrow(() -> new EntityNotFoundException("OperatorWallet", walletId));

        OperatorWallet.WalletType requiredType = OperatorWallet.WalletType.forChain(chain.getChainType());
        if (wallet.getType() != requiredType) {
            throw new IllegalArgumentException(
                    "Wallet type mismatch: chain requires " + requiredType +
                    " but wallet '" + wallet.getName() + "' is " + wallet.getType());
        }

        if (requiredType == OperatorWallet.WalletType.CANTON
                && !cantonParties.isHosted(chainConfigId, wallet.getAddress())) {
            throw new IllegalArgumentException("The participant of chain '" + chain.getIdentifier()
                    + "' does not host the party of wallet '" + wallet.getName() + "'");
        }

        requireActiveCapability(chain, wallet);
        if (wallet.getAccountModel() == AccountModel.SMART_ACCOUNT_4337) {
            requireSmartAccountUsable(chain, wallet, role);
        }

        List<WalletRole> roles = rolesToSet(chain, role);

        List<WalletChainDefault> saved = new ArrayList<>();
        Set<UUID> previousWallets = new LinkedHashSet<>();
        for (WalletRole each : roles) {
            WalletChainDefault record = defaultRepository.findByChainConfigIdAndRole(chainConfigId, each)
                    .orElseGet(() -> {
                        WalletChainDefault d = new WalletChainDefault();
                        d.setChain(chain);
                        d.setRole(each);
                        return d;
                    });
            if (record.getWallet() != null) {
                previousWallets.add(record.getWallet().getId());
            }
            record.setWallet(wallet);
            record.setUpdatedBy(actorId);
            saved.add(defaultRepository.save(record));
        }

        // Evict old wallets from the signer cache so the next call reloads from the new default
        previousWallets.stream().filter(id -> !id.equals(walletId)).forEach(walletSigner::evict);

        eventPublisher.publishEvent(new WalletDefaultChangedEvent(
                walletId, actorId, actorRole, chainConfigId, roles, dualControlApproverId));
        log.info("Set default wallet for chain '{}' roles {} → '{}' ({})",
                chain.getIdentifier(), roles, wallet.getName(), walletId);
        return saved;
    }

    /**
     * The chain must have an ACTIVE capability for the wallet's account model with its primary key's algorithm: the
     * capability registry is how an operator switches a scheme off on a chain, and how a scheme a chain does not
     * support yet stays out of the defaults. A Canton party has no key of ours, so there is nothing to check.
     */
    private void requireActiveCapability(ChainConfig chain, OperatorWallet wallet) {
        // A smart account is named by the scheme that sets it apart: its post-quantum signer.
        if (wallet.getAccountModel() == AccountModel.SMART_ACCOUNT_4337) {
            capabilities.requireActive(chain.getId(), wallet.getAccountModel().name(), SmartAccountSigner.PQ_ALGORITHM);
            return;
        }
        keyRepository.findByWalletIdAndRoleAndState(wallet.getId(), WalletKey.Role.PRIMARY, WalletKey.State.ACTIVE)
                .flatMap(key -> AlgorithmId.byId(key.getKeyType()))
                .ifPresent(scheme -> capabilities.requireActive(chain.getId(), wallet.getAccountModel().name(), scheme));
    }

    /**
     * A smart account holds authority only: it cannot deploy contracts, sign vouchers or pay gas. It can take a role
     * on the chain it is deployed on, once an externally owned account is there to send its operations and the chain
     * confirms that the recorded keys control it.
     */
    private void requireSmartAccountUsable(ChainConfig chain, OperatorWallet wallet, WalletRole role) {
        if (role == null || !SMART_ACCOUNT_ROLES.contains(role)) {
            throw new IllegalArgumentException("A smart account takes one role at a time, one of "
                    + SMART_ACCOUNT_ROLES);
        }
        if (!chain.getId().equals(wallet.getAccountChainConfigId())) {
            throw new IllegalArgumentException("Smart account wallet '" + wallet.getName()
                    + "' was attached for another chain than " + chain.getIdentifier());
        }
        boolean gasPayerIsEoa = defaultRepository
                .findByChainConfigIdAndRole(chain.getId(), WalletRole.GAS_PAYER)
                .map(d -> d.getWallet().getAccountModel() == AccountModel.EOA)
                .orElse(false);
        if (!gasPayerIsEoa) {
            throw new IllegalArgumentException("Set an externally owned account as " + WalletRole.GAS_PAYER + " of "
                    + chain.getIdentifier() + " first: it sends the smart account's operations");
        }
        byte[] recoveryKey = keyRepository
                .findByWalletIdAndRoleAndState(wallet.getId(), WalletKey.Role.RECOVERY, WalletKey.State.ACTIVE)
                .map(WalletKey::getPublicKey)
                .orElse(null);
        smartAccounts.requireControlled(chain.getId(), walletSigner.smartAccountSigner(wallet.getId()), recoveryKey);
    }

    private List<WalletRole> rolesToSet(ChainConfig chain, WalletRole role) {
        if (role == null) {
            return WalletRole.authorityRolesOn(chain.getChainType());
        }
        if (!role.appliesTo(chain.getChainType())) {
            throw new IllegalArgumentException("Role " + role + " does not exist on " + chain.getChainType()
                    + " chain '" + chain.getIdentifier() + "'");
        }
        if (WalletRole.REGISTRY_BOUND.contains(role) && !properties.isRegistryRolesMayDiffer()) {
            throw new IllegalArgumentException(WalletRole.REGISTRY_BOUND + " are bound to one registry address by the "
                    + "deployed contracts, so one wallet must hold all three on chain '" + chain.getIdentifier()
                    + "'. Set the wallet without a role, or enable registerwerk.wallet.registry-roles-may-differ "
                    + "for contracts deployed with the roles apart.");
        }
        return List.of(role);
    }

    /**
     * P4C-5: fresh-install bootstrap ONLY. The first wallet ever created is promoted to default for
     * chains without one; once {@code wallet_bootstrap_marker} exists (any wallet was ever created,
     * even if deleted since) this is a no-op, so an imported or generated key can never silently
     * become a signer — default switching always goes through {@link #setDefault} (4-eyes + event).
     */
    public void bootstrapDefaultIfFirstWalletEver(OperatorWallet wallet) {
        if (walletRepository.bootstrapCompleted()) {
            log.info("Wallet '{}' created; not auto-promoted (bootstrap already completed) — set the "
                    + "chain default explicitly with 4-eyes.", wallet.getName());
            return;
        }
        walletRepository.markBootstrapCompleted();
        autoPromoteIfFirstOfType(wallet);
    }

    /**
     * Promotes {@code wallet} as the default of every role, on all chains of its type that have no default for
     * that role yet. Only reachable through {@link #bootstrapDefaultIfFirstWalletEver}.
     */
    void autoPromoteIfFirstOfType(OperatorWallet wallet) {
        ChainConfig.ChainType targetType = wallet.getType().primaryChainType();

        List<ChainConfig> chains = chainConfigRepository.findByChainTypeAndEnabledTrue(targetType);
        for (ChainConfig chain : chains) {
            // A Canton party exists on the participant it was registered on, not on every Canton chain.
            if (wallet.getType() == OperatorWallet.WalletType.CANTON
                    && !chain.getIdentifier().equals(wallet.getKeyReference())) {
                continue;
            }
            for (WalletRole role : WalletRole.authorityRolesOn(chain.getChainType())) {
                if (defaultRepository.findByChainConfigIdAndRole(chain.getId(), role).isEmpty()) {
                    WalletChainDefault d = new WalletChainDefault();
                    d.setChain(chain);
                    d.setRole(role);
                    d.setWallet(wallet);
                    defaultRepository.save(d);
                    log.info("Bootstrap: promoted wallet '{}' as {} default for chain '{}'",
                            wallet.getName(), role, chain.getIdentifier());
                }
            }
        }
    }

    @Transactional(readOnly = true)
    public List<UUID> findDefaultChainIds(UUID walletId) {
        return defaultRepository.findByWallet_Id(walletId).stream()
                .map(WalletChainDefault::getChainConfigId).distinct().toList();
    }

    /**
     * Removes all chain defaults pointing to this wallet.
     * Called before deleting a wallet to satisfy the FK RESTRICT.
     */
    public void removeDefaultsForWallet(UUID walletId) {
        List<WalletChainDefault> defaults = defaultRepository.findByWallet_Id(walletId);
        if (!defaults.isEmpty()) {
            defaultRepository.deleteAll(defaults);
            walletSigner.evict(walletId);
        }
    }
}
