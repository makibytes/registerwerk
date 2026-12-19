package de.makibytes.registerwerk.registertransfer.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.api.AssetTokenAdminGrant;
import de.makibytes.registerwerk.asset.api.AssetTokenAdminGrantRepository;
import de.makibytes.registerwerk.asset.api.OpenSubscriptionOrdersPort;
import de.makibytes.registerwerk.asset.api.RegisterWalletPort;
import de.makibytes.registerwerk.blockchain.api.BlockchainTransactionService;
import de.makibytes.registerwerk.blockchain.api.TokenAdminPort;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetHolder;
import de.makibytes.registerwerk.deployment.api.AssetHolderRepository;
import de.makibytes.registerwerk.deployment.api.HolderKind;
import de.makibytes.registerwerk.deployment.api.IndexedTransferLookup;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.erc3643.api.Erc3643HolderWalletPort;
import de.makibytes.registerwerk.finality.api.FinalityLevel;
import de.makibytes.registerwerk.indexer.api.IndexingCoverage;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import de.makibytes.registerwerk.kyc.api.HolderBlockGate;
import de.makibytes.registerwerk.kyc.api.OutboundDestinationGate;
import de.makibytes.registerwerk.lending.api.LendingPositionRepository;
import de.makibytes.registerwerk.lending.api.LendingPositionStatus;
import de.makibytes.registerwerk.lending.api.LendingSupplyPositionRepository;
import de.makibytes.registerwerk.orgidentity.api.OrgMemberWalletRepository;
import de.makibytes.registerwerk.orgidentity.api.WalletSignatureVerifier;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigration;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigration.Status;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigrationItem;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigrationItemRepository;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigrationRepository;
import de.makibytes.registerwerk.registertransfer.events.HolderKeyMigrationEvent;
import de.makibytes.registerwerk.registertransfer.events.HolderKeyMigrationEvent.Action;
import de.makibytes.registerwerk.shared.AddressNormalizer;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import de.makibytes.registerwerk.travelrule.api.WalletControlAttestation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Moves a holder's positions from a wallet whose key can no longer be trusted to a new one.
 *
 * <p>The order matters. A temporary register entry admits the new wallet, so that the destination gate, the Travel
 * Rule and the holder sync accept it; the units move on chain by forced transfer; only when the indexed chain shows
 * them at the new wallet does the original register entry take the new address, keeping its identity, reference,
 * rights and restrictions. The holder is proven by an identity check, never by the old key.
 *
 * <p>Chain submissions run outside any surrounding transaction and each result is written at once: a later failure
 * must not roll back the record of a transfer that has been sent.
 */
@Service
public class HolderKeyMigrationService {

    private static final Logger log = LoggerFactory.getLogger(HolderKeyMigrationService.class);

    private static final Pattern EVM = Pattern.compile("0x[0-9a-fA-F]{40}");
    private static final Pattern STARKNET = Pattern.compile("0x[0-9a-fA-F]{41,64}");
    private static final Pattern STELLAR = Pattern.compile("G[A-Z2-7]{55}");
    private static final Pattern SOLANA = Pattern.compile("[1-9A-HJ-NP-Za-km-z]{32,44}");

    /** What a holder or operator asks for. {@code signature} is the new wallet's personal_sign, or null. */
    public record Request(UUID legalEntityId, String oldWalletAddress, String newWalletAddress, String reason,
                          String signature) {}

    private final HolderKeyMigrationRepository migrations;
    private final HolderKeyMigrationItemRepository items;
    private final AssetHolderRepository holders;
    private final AssetDeploymentRepository deployments;
    private final AssetRepository assets;
    private final HolderBlockGate holderBlocks;
    private final OutboundDestinationGate destinations;
    private final OpenSubscriptionOrdersPort subscriptions;
    private final WalletSignatureVerifier signatures;
    private final RegisterWalletPort register;
    private final TokenAdminPort tokens;
    private final Erc3643HolderWalletPort suites;
    private final BlockchainTransactionService transactions;
    private final IndexedTransferLookup balances;
    private final IndexingCoverage coverage;
    private final TokenTransferRepository transfers;
    private final WalletControlAttestation attestations;
    private final OrgMemberWalletRepository memberWallets;
    private final AssetTokenAdminGrantRepository adminGrants;
    private final ChainConfigRepository chains;
    private final LendingPositionRepository borrowings;
    private final LendingSupplyPositionRepository supplies;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;

    HolderKeyMigrationService(HolderKeyMigrationRepository migrations, HolderKeyMigrationItemRepository items,
                              AssetHolderRepository holders, AssetDeploymentRepository deployments,
                              AssetRepository assets, HolderBlockGate holderBlocks,
                              OutboundDestinationGate destinations, OpenSubscriptionOrdersPort subscriptions,
                              WalletSignatureVerifier signatures, RegisterWalletPort register, TokenAdminPort tokens,
                              Erc3643HolderWalletPort suites, BlockchainTransactionService transactions,
                              IndexedTransferLookup balances, IndexingCoverage coverage,
                              TokenTransferRepository transfers, WalletControlAttestation attestations,
                              OrgMemberWalletRepository memberWallets, AssetTokenAdminGrantRepository adminGrants,
                              ChainConfigRepository chains, LendingPositionRepository borrowings,
                              LendingSupplyPositionRepository supplies, ApplicationEventPublisher events,
                              PlatformTransactionManager transactionManager) {
        this.migrations = migrations;
        this.items = items;
        this.holders = holders;
        this.deployments = deployments;
        this.assets = assets;
        this.holderBlocks = holderBlocks;
        this.destinations = destinations;
        this.subscriptions = subscriptions;
        this.signatures = signatures;
        this.register = register;
        this.tokens = tokens;
        this.suites = suites;
        this.transactions = transactions;
        this.balances = balances;
        this.coverage = coverage;
        this.transfers = transfers;
        this.attestations = attestations;
        this.memberWallets = memberWallets;
        this.adminGrants = adminGrants;
        this.chains = chains;
        this.borrowings = borrowings;
        this.supplies = supplies;
        this.events = events;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** The text the holder signs with the new wallet. */
    public static String signingMessage(UUID legalEntityId, String oldWallet, String newWallet) {
        return "Registerwerk holder key migration\nholder: " + legalEntityId
                + "\nfrom wallet: " + wallet(oldWallet) + "\nto wallet: " + wallet(newWallet);
    }

    // ── Queries ──────────────────────────────────────────────────────────────

    public HolderKeyMigration get(UUID id) {
        return migrations.findById(id).orElseThrow(() -> new EntityNotFoundException("HolderKeyMigration", id));
    }

    public List<HolderKeyMigration> list() {
        return migrations.findAllByOrderByRequestedAtDesc();
    }

    public List<HolderKeyMigration> listForHolder(UUID legalEntityId) {
        return migrations.findByLegalEntityIdOrderByRequestedAtDesc(legalEntityId);
    }

    public List<HolderKeyMigrationItem> itemsOf(UUID migrationId) {
        return items.findByMigrationId(migrationId);
    }

    /** The holder's own register entries that can be moved. */
    public List<AssetHolder> entriesOf(UUID legalEntityId, List<AssetHolder> candidates) {
        return candidates.stream()
                .filter(h -> h.getRemovedAt() == null && h.getInvestorId().equals(legalEntityId)
                        && h.getHolderKind() == HolderKind.INVESTOR)
                .toList();
    }

    /**
     * What the old wallet can still do besides holding units, which a migration does not move: its key keeps these
     * rights until somebody removes them.
     */
    public List<String> stillHeldBy(HolderKeyMigration migration) {
        String old = migration.getOldWalletAddress();
        List<String> found = new ArrayList<>();
        memberWallets.findActiveByLegalEntityId(migration.getLegalEntityId()).stream()
                .filter(w -> old.equalsIgnoreCase(w.getWalletAddress()))
                .forEach(w -> found.add("The old wallet is still bound to the organisation on "
                        + chains.findById(w.getChainConfigId()).map(ChainConfig::getDisplayName).orElse("a chain")
                        + ": remove that binding, or its key keeps the organisation's permissions there."));
        adminGrants.findByEntityIdAndStatus(migration.getLegalEntityId(), AssetTokenAdminGrant.Status.ACTIVE).stream()
                .filter(g -> old.equalsIgnoreCase(g.getWalletAddress()))
                .forEach(g -> found.add("The old wallet still has a token administrator grant: revoke it."));
        if (!borrowings.findByWalletAddressIgnoreCaseAndStatus(old, LendingPositionStatus.OPEN).isEmpty()
                || supplies.findByWalletAddressIgnoreCase(old).stream()
                        .anyMatch(s -> s.getCurrentClaim() != null && s.getCurrentClaim().signum() > 0)) {
            found.add("The old wallet has an open lending position, which only its key can close: it does not move.");
        }
        return found;
    }

    // ── Request ──────────────────────────────────────────────────────────────

    public HolderKeyMigration request(Request request, boolean filedByHolder, UUID actorId, String actorRole) {
        return tx.execute(status -> {
            String old = wallet(request.oldWalletAddress());
            String next = wallet(request.newWalletAddress());
            if (old.equalsIgnoreCase(next)) {
                throw new IllegalArgumentException("The new wallet must differ from the old one");
            }
            if (!family(old).equals(family(next))) {
                throw new IllegalArgumentException("The new wallet must be an address of the same kind of chain as "
                        + "the old one");
            }
            if (request.reason() == null || request.reason().isBlank()) {
                throw new IllegalArgumentException("A reason is required");
            }
            UUID entity = request.legalEntityId();
            List<AssetHolder> entries = entriesOf(entity, holders.findByWalletAddressIn(List.of(old)));
            if (entries.isEmpty()) {
                throw new IllegalArgumentException("No register entry of this holder names the wallet " + old);
            }
            requireUsableTarget(entity, next, entries);
            if (migrations.existsOpenFor(List.of(old.toLowerCase(Locale.ROOT), next.toLowerCase(Locale.ROOT)),
                    HolderKeyMigration.OPEN)) {
                throw new InvalidStateTransitionException("A key migration for one of these wallets is already open");
            }
            requireNotBlocked(entity, old, next);
            for (AssetHolder entry : entries) {
                boolean open = subscriptions.openOrders(entry.getAssetId()).stream()
                        .anyMatch(o -> o.walletAddress() != null && (o.walletAddress().equalsIgnoreCase(old)
                                || o.walletAddress().equalsIgnoreCase(next)));
                if (open) {
                    throw new InvalidStateTransitionException("A subscription order for one of these wallets is still "
                            + "open; settle or cancel it first, or it would mint to the old wallet");
                }
            }

            HolderKeyMigration migration = new HolderKeyMigration();
            migration.setLegalEntityId(entity);
            migration.setOldWalletAddress(old);
            migration.setNewWalletAddress(next);
            migration.setReason(request.reason().trim());
            migration.setRequestedBy(actorId);
            migration.setRequestedByRole(actorRole);
            migration.setNewWalletProof(checkProof(request, old, next, entries, filedByHolder));
            HolderKeyMigration saved = migrations.save(migration);
            entries.forEach(entry -> addItems(saved, entry));
            publish(saved, Action.REQUESTED, actorId, actorRole, null, Map.of(
                    "legalEntityId", entity.toString(), "from", old, "to", next,
                    "entries", String.valueOf(entries.size()), "proof", saved.getNewWalletProof().name()));
            return saved;
        });
    }

    private void requireUsableTarget(UUID entity, String next, List<AssetHolder> entries) {
        List<AssetHolder> atTarget = holders.findByWalletAddressIn(List.of(next)).stream()
                .filter(h -> h.getRemovedAt() == null).toList();
        if (atTarget.stream().anyMatch(h -> !h.getInvestorId().equals(entity))) {
            throw new InvalidStateTransitionException("The new wallet is registered to another holder");
        }
        var assetsHeld = entries.stream().map(AssetHolder::getAssetId).collect(Collectors.toSet());
        if (atTarget.stream().anyMatch(h -> assetsHeld.contains(h.getAssetId()))) {
            throw new InvalidStateTransitionException("The new wallet already has a register entry on one of these "
                    + "assets; use a wallet that is not in the register yet");
        }
    }

    private HolderKeyMigration.NewWalletProof checkProof(Request request, String old, String next,
                                                          List<AssetHolder> entries, boolean filedByHolder) {
        UUID chain = EVM.matcher(next).matches() ? evmChainOf(entries) : null;
        boolean signed = request.signature() != null && !request.signature().isBlank();
        if (chain == null) {
            return HolderKeyMigration.NewWalletProof.NONE;
        }
        if (!signed) {
            if (filedByHolder) {
                throw new IllegalArgumentException("Sign the message with the new wallet to show that you control it");
            }
            return HolderKeyMigration.NewWalletProof.NONE;
        }
        signatures.verifyPersonalSign(chain, signingMessage(request.legalEntityId(), old, next),
                request.signature().trim(), next);
        return HolderKeyMigration.NewWalletProof.SIGNATURE;
    }

    private UUID evmChainOf(List<AssetHolder> entries) {
        return entries.stream()
                .flatMap(entry -> deploymentsFor(entry.getAssetId(), entry.getWalletAddress()).stream())
                .map(AssetDeployment::getChainConfigId)
                .filter(java.util.Objects::nonNull)
                .findFirst().orElse(null);
    }

    private void addItems(HolderKeyMigration migration, AssetHolder entry) {
        List<AssetDeployment> onChain = deploymentsFor(entry.getAssetId(), migration.getOldWalletAddress());
        if (onChain.isEmpty()) {
            items.save(item(migration, entry, null, HolderKeyMigrationItem.Mode.REGISTER, entry.getNominalAmount()));
            return;
        }
        TokenStandard standard = standardOf(entry.getAssetId());
        for (AssetDeployment deployment : onChain) {
            HolderKeyMigrationItem.Mode mode = automatic(deployment.getChain(), standard)
                    ? HolderKeyMigrationItem.Mode.TRANSFER : HolderKeyMigrationItem.Mode.MANUAL;
            items.save(item(migration, entry, deployment.getId(), mode,
                    balances.finalizedBalance(deployment.getId(), migration.getOldWalletAddress())));
        }
    }

    private static HolderKeyMigrationItem item(HolderKeyMigration migration, AssetHolder entry, UUID deploymentId,
                                               HolderKeyMigrationItem.Mode mode, BigDecimal amount) {
        HolderKeyMigrationItem item = new HolderKeyMigrationItem();
        item.setMigrationId(migration.getId());
        item.setAssetId(entry.getAssetId());
        item.setHolderId(entry.getId());
        item.setDeploymentId(deploymentId);
        item.setMode(mode);
        item.setAmount(amount);
        return item;
    }

    // ── Identity check, freeze, refusal ──────────────────────────────────────

    public HolderKeyMigration verifyIdentity(UUID id, HolderKeyMigration.IdentityMethod method, String evidence,
                                             UUID actorId, String actorRole) {
        return tx.execute(status -> {
            HolderKeyMigration migration = require(id, Status.REQUESTED);
            if (method == null || evidence == null || evidence.isBlank()) {
                throw new IllegalArgumentException("Name how the holder was identified and where the evidence is");
            }
            if (actorId != null && actorId.equals(migration.getRequestedBy())) {
                throw new InvalidStateTransitionException("The identity check must not be done by the person who "
                        + "filed the request");
            }
            requireNotBlocked(migration.getLegalEntityId(), migration.getOldWalletAddress(),
                    migration.getNewWalletAddress());
            migration.setIdentityMethod(method);
            migration.setIdentityEvidence(evidence.trim());
            migration.setIdentityVerifiedBy(actorId);
            migration.setIdentityVerifiedAt(Instant.now());
            migration.setStatus(Status.VERIFIED);
            publish(migration, Action.IDENTITY_VERIFIED, actorId, actorRole, null, Map.of("method", method.name()));
            return migrations.save(migration);
        });
    }

    /** Freezes the old wallet on every chain it holds something, so that its key can move nothing any more. */
    public HolderKeyMigration freeze(UUID id, UUID actorId, String actorRole) {
        HolderKeyMigration migration = require(id, Status.REQUESTED, Status.VERIFIED, Status.IN_PROGRESS);
        int sent = 0;
        for (HolderKeyMigrationItem item : items.findByMigrationId(id)) {
            boolean pending = item.getStatus() == HolderKeyMigrationItem.Status.PENDING
                    || item.getStatus() == HolderKeyMigrationItem.Status.PREPARING;
            if (item.getDeploymentId() == null || item.getFreezeTxId() != null || !pending) {
                continue;
            }
            try {
                UUID freeze = standardOf(item.getAssetId()) == TokenStandard.ERC3643
                        ? suites.freeze(item.getDeploymentId(), migration.getOldWalletAddress(), actorId, actorRole)
                        : tokens.freezeAddress(item.getDeploymentId(), migration.getOldWalletAddress(),
                                reference(migration), "eWpG §24 correction", actorId, actorRole);
                item.setFreezeTxId(freeze);
                item.setNote(null);
                sent++;
            } catch (RuntimeException e) {
                log.warn("Freezing the old wallet of key migration {} on deployment {} failed: {}",
                        id, item.getDeploymentId(), e.getMessage());
                item.setNote(note("Not frozen: " + e.getMessage()));
            }
            save(item);
        }
        int frozen = sent;
        inTransaction(() -> publish(migration, Action.FROZEN, actorId, actorRole, null,
                Map.of("transactions", String.valueOf(frozen))));
        return get(id);
    }

    /** Refuses (operator) or withdraws (holder) a migration that has not moved anything yet. */
    public HolderKeyMigration close(UUID id, String reason, boolean byHolder, UUID holderEntityId, UUID actorId,
                                    String actorRole) {
        return tx.execute(status -> {
            HolderKeyMigration migration = byHolder
                    ? require(id, Status.REQUESTED)
                    : require(id, Status.REQUESTED, Status.VERIFIED, Status.IN_PROGRESS);
            if (byHolder && !migration.getLegalEntityId().equals(holderEntityId)) {
                throw new EntityNotFoundException("HolderKeyMigration", id);
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("A reason is required");
            }
            List<HolderKeyMigrationItem> own = items.findByMigrationId(id);
            boolean moved = own.stream().anyMatch(i -> i.getStatus() == HolderKeyMigrationItem.Status.SUBMITTED
                    || i.getStatus() == HolderKeyMigrationItem.Status.CONFIRMED
                    || i.getStatus() == HolderKeyMigrationItem.Status.DONE);
            if (moved) {
                throw new InvalidStateTransitionException("Units have already been sent to the new wallet; this "
                        + "migration can only be completed");
            }
            own.stream().filter(i -> i.getSuccessorHolderId() != null)
                    .collect(Collectors.toMap(HolderKeyMigrationItem::getSuccessorHolderId,
                            HolderKeyMigrationItem::getAssetId, (a, b) -> a))
                    .forEach((successor, asset) -> register.closeSuccessorEntry(asset, successor, actorId, actorRole));
            migration.setStatus(byHolder ? Status.CANCELLED : Status.REJECTED);
            migration.setClosedReason(reason.trim());
            publish(migration, byHolder ? Action.CANCELLED : Action.REJECTED, actorId, actorRole, null,
                    Map.of("reason", reason.trim()));
            return migrations.save(migration);
        });
    }

    // ── Execution (four eyes) ────────────────────────────────────────────────

    /**
     * Sends what is due: admits the new wallet and forces the transfers. Safe to call again: it skips what is on its
     * way and repeats what failed, and on ERC-3643 it needs a second call once the new wallet is registered.
     */
    public HolderKeyMigration execute(UUID id, UUID actorId, String actorRole, UUID approverId) {
        HolderKeyMigration migration = require(id, Status.VERIFIED, Status.IN_PROGRESS);
        requireNotBlocked(migration.getLegalEntityId(), migration.getOldWalletAddress(),
                migration.getNewWalletAddress());
        if (migration.getStatus() == Status.VERIFIED) {
            migration = tx.execute(status -> {
                HolderKeyMigration current = require(id, Status.VERIFIED);
                current.setStatus(Status.IN_PROGRESS);
                current.setApprovedBy(actorId);
                current.setSecondApproverId(approverId);
                current.setApprovedAt(Instant.now());
                publish(current, Action.APPROVED, actorId, actorRole, approverId, Map.of());
                return migrations.save(current);
            });
        }
        Map<UUID, List<HolderKeyMigrationItem>> byEntry = items.findByMigrationId(id).stream()
                .collect(Collectors.groupingBy(HolderKeyMigrationItem::getHolderId, LinkedHashMap::new,
                        Collectors.toList()));
        boolean attested = false;
        for (List<HolderKeyMigrationItem> entry : byEntry.values()) {
            if (entry.stream().allMatch(i -> i.getStatus() == HolderKeyMigrationItem.Status.DONE)) {
                continue;
            }
            if (entry.getFirst().getMode() == HolderKeyMigrationItem.Mode.REGISTER) {
                moveRegisterOnly(migration, entry.getFirst(), actorId, actorRole, approverId);
                continue;
            }
            boolean admitted = entry.getFirst().getSuccessorHolderId() != null;
            if (!admit(migration, entry, actorId, actorRole)) {
                continue;
            }
            if (!admitted && !attested) {
                attested = attest(migration, actorId, actorRole, approverId);
            }
            for (HolderKeyMigrationItem item : entry) {
                submit(migration, item, actorId, actorRole, approverId);
            }
        }
        return progress(id);
    }

    /** Opens the temporary entry for the new wallet and checks that it may receive units. */
    private boolean admit(HolderKeyMigration migration, List<HolderKeyMigrationItem> entry, UUID actorId,
                          String actorRole) {
        if (entry.getFirst().getSuccessorHolderId() != null) {
            return true;
        }
        try {
            inTransaction(() -> {
                UUID assetId = entry.getFirst().getAssetId();
                UUID successor = register.openSuccessorEntry(assetId, migration.getLegalEntityId(),
                        migration.getNewWalletAddress(), actorId, actorRole, migration.getId());
                destinations.require(assetId, migration.getNewWalletAddress(), "holder key migration");
                entry.forEach(item -> {
                    item.setSuccessorHolderId(successor);
                    item.setNote(null);
                    items.save(item);
                });
            });
            return true;
        } catch (RuntimeException e) {
            entry.forEach(item -> {
                item.setSuccessorHolderId(null);
                item.setNote(note("New wallet refused: " + e.getMessage()));
                save(item);
            });
            return false;
        }
    }

    /** Records that the operator has verified the holder controls the new wallet (TFR Art. 14(5)). */
    private boolean attest(HolderKeyMigration migration, UUID actorId, String actorRole, UUID approverId) {
        if (approverId == null) {
            return false; // bootstrap: a single administrator; the Travel Rule gate then asks for a proof itself
        }
        try {
            attestations.attestControl(migration.getLegalEntityId(), migration.getNewWalletAddress(),
                    reference(migration) + ": identity check " + migration.getIdentityMethod(), actorId, actorRole,
                    approverId);
            return true;
        } catch (RuntimeException e) {
            log.warn("Wallet-control attestation for key migration {} failed: {}", migration.getId(), e.getMessage());
            return false;
        }
    }

    private void moveRegisterOnly(HolderKeyMigration migration, HolderKeyMigrationItem item, UUID actorId,
                                  String actorRole, UUID approverId) {
        try {
            inTransaction(() -> {
                UUID successor = register.openSuccessorEntry(item.getAssetId(), migration.getLegalEntityId(),
                        migration.getNewWalletAddress(), actorId, actorRole, migration.getId());
                destinations.require(item.getAssetId(), migration.getNewWalletAddress(), "holder key migration");
                register.closeSuccessorEntry(item.getAssetId(), successor, actorId, actorRole);
                register.changeWallet(item.getHolderId(), null, migration.getNewWalletAddress(), null,
                        reference(migration), approverId, actorId, actorRole, migration.getId());
                item.setStatus(HolderKeyMigrationItem.Status.DONE);
                item.setNote(null);
                items.save(item);
                publish(migration, Action.ENTRY_MOVED, actorId, actorRole, approverId,
                        Map.of("assetId", item.getAssetId().toString()));
            });
        } catch (RuntimeException e) {
            item.setStatus(HolderKeyMigrationItem.Status.PENDING);
            item.setNote(note("Register entry not moved: " + e.getMessage()));
            save(item);
        }
    }

    private void submit(HolderKeyMigration migration, HolderKeyMigrationItem item, UUID actorId, String actorRole,
                        UUID approverId) {
        if (item.getMode() != HolderKeyMigrationItem.Mode.TRANSFER) {
            return;
        }
        HolderKeyMigrationItem.Status from = item.getStatus();
        if (from == HolderKeyMigrationItem.Status.CONFIRMED || from == HolderKeyMigrationItem.Status.DONE) {
            return;
        }
        if (from == HolderKeyMigrationItem.Status.SUBMITTED && !failed(item)) {
            return;
        }
        AssetDeployment deployment;
        BigDecimal amount;
        UUID transfer;
        try {
            deployment = deployment(item.getDeploymentId());
            IndexingCoverage.Coverage indexed = coverage.evaluate(deployment);
            if (!indexed.covered()) {
                item.setNote(note("Not sent: the deployment is not indexed (" + indexed.reason()
                        + "), so the register cannot tell what the old wallet holds"));
                save(item);
                return;
            }
            amount = balances.finalizedBalance(deployment.getId(), migration.getOldWalletAddress());
            item.setAmount(amount);
            if (amount.signum() <= 0) {
                item.setStatus(HolderKeyMigrationItem.Status.CONFIRMED);
                item.setNote("Nothing to move on this deployment");
                save(item);
                return;
            }
            boolean trex = standardOf(item.getAssetId()) == TokenStandard.ERC3643;
            if (trex && !suites.ensureRegistered(deployment.getId(), migration.getNewWalletAddress(),
                    migration.getLegalEntityId(), actorId, actorRole)) {
                item.setStatus(HolderKeyMigrationItem.Status.PREPARING);
                item.setNote("Registering the new wallet in the identity registry; execute again once it is confirmed");
                save(item);
                return;
            }
            if (!claim(item, from)) {
                return;
            }
            if (trex) {
                transfer = suites.forcedTransfer(deployment.getId(), migration.getOldWalletAddress(),
                        migration.getNewWalletAddress(), amount, reference(migration), actorId, actorRole);
            } else {
                tokens.whitelist(deployment.getId(), migration.getNewWalletAddress(), actorId, actorRole);
                transfer = tokens.forcedTransfer(deployment.getId(), migration.getOldWalletAddress(),
                        migration.getNewWalletAddress(), amount.toBigIntegerExact(), reference(migration), actorId,
                        actorRole);
            }
        } catch (RuntimeException e) {
            log.warn("Forced transfer for key migration {} on deployment {} was not sent: {}",
                    migration.getId(), item.getDeploymentId(), e.getMessage());
            item.setStatus(HolderKeyMigrationItem.Status.PENDING);
            item.setTransferTxId(null);
            item.setNote(note("Transfer not sent: " + e.getMessage()));
            save(item);
            return;
        }
        // Sent. A failure from here on must not put the item back to PENDING, or it would be sent a second time.
        item.setStatus(HolderKeyMigrationItem.Status.SUBMITTED);
        item.setTransferTxId(transfer);
        item.setTxHash(transactions.outcomeOf(transfer).map(BlockchainTransactionService.Outcome::txHash)
                .orElse(null));
        item.setNote(null);
        save(item);
        String deploymentId = deployment.getId().toString();
        String moved = amount.toPlainString();
        inTransaction(() -> publish(migration, Action.TRANSFER_SUBMITTED, actorId, actorRole, approverId,
                Map.of("assetId", item.getAssetId().toString(), "deploymentId", deploymentId, "amount", moved)));
    }

    private boolean claim(HolderKeyMigrationItem item, HolderKeyMigrationItem.Status from) {
        return Boolean.TRUE.equals(tx.execute(status -> items.claim(item.getId(), from) == 1));
    }

    private boolean failed(HolderKeyMigrationItem item) {
        return item.getTransferTxId() != null && transactions.outcomeOf(item.getTransferTxId())
                .map(BlockchainTransactionService.Outcome::failed).orElse(false);
    }

    /**
     * Records a transfer the operator made with the standard's own tools. It must be a finalized transfer from the old
     * to the new wallet; on a chain that is not indexed, the operator's statement stands in for it.
     */
    public HolderKeyMigration recordTransfer(UUID id, UUID itemId, String txHash, String statement, UUID actorId,
                                             String actorRole, UUID approverId) {
        HolderKeyMigration migration = require(id, Status.IN_PROGRESS);
        HolderKeyMigrationItem item = items.findById(itemId)
                .filter(i -> i.getMigrationId().equals(id))
                .orElseThrow(() -> new EntityNotFoundException("HolderKeyMigrationItem", itemId));
        if (item.getDeploymentId() == null || item.getSuccessorHolderId() == null
                || item.getStatus() == HolderKeyMigrationItem.Status.CONFIRMED
                || item.getStatus() == HolderKeyMigrationItem.Status.DONE) {
            throw new InvalidStateTransitionException("There is no transfer to record for this position");
        }
        AssetDeployment deployment = deployment(item.getDeploymentId());
        List<TokenTransfer> found = txHash == null || txHash.isBlank() ? List.of()
                : transfers.findByTxHashIgnoreCaseAndFinalityStatus(txHash.trim(), FinalityLevel.FINALIZED).stream()
                        .filter(t -> deployment.getId().equals(t.getDeploymentId())
                                && migration.getOldWalletAddress().equalsIgnoreCase(t.getFromAddress())
                                && migration.getNewWalletAddress().equalsIgnoreCase(t.getToAddress()))
                        .toList();
        boolean unobservable = !observable(deployment.getChain());
        if (found.isEmpty() && !(unobservable && statement != null && !statement.isBlank())) {
            throw new IllegalArgumentException(unobservable
                    ? "Holder transfers on this chain cannot be observed: state how the transfer was verified"
                    : "No finalized transfer from the old to the new wallet is indexed for that transaction");
        }
        item.setStatus(HolderKeyMigrationItem.Status.CONFIRMED);
        item.setTxHash(txHash == null || txHash.isBlank() ? null : txHash.trim());
        item.setNote(statement == null || statement.isBlank() ? null : note(statement.trim()));
        save(item);
        inTransaction(() -> publish(migration, Action.TRANSFER_RECORDED, actorId, actorRole, approverId,
                Map.of("assetId", item.getAssetId().toString(), "deploymentId", deployment.getId().toString(),
                        "txHash", String.valueOf(item.getTxHash()), "verifiedBy",
                        found.isEmpty() ? "operator statement" : "indexed transfer")));
        return progress(id);
    }

    // ── Completion ───────────────────────────────────────────────────────────

    /** Confirms transfers the indexed chain now shows, moves the register entries and completes what is done. */
    public HolderKeyMigration progress(UUID id) {
        HolderKeyMigration migration = get(id);
        if (migration.getStatus() != Status.IN_PROGRESS) {
            return migration;
        }
        items.findByMigrationId(id).stream()
                .filter(i -> i.getStatus() == HolderKeyMigrationItem.Status.SUBMITTED)
                .forEach(item -> confirm(migration, item));

        Map<UUID, List<HolderKeyMigrationItem>> byEntry = items.findByMigrationId(id).stream()
                .collect(Collectors.groupingBy(HolderKeyMigrationItem::getHolderId, LinkedHashMap::new,
                        Collectors.toList()));
        byEntry.values().stream()
                .filter(entry -> entry.stream()
                        .allMatch(i -> i.getStatus() == HolderKeyMigrationItem.Status.CONFIRMED))
                .forEach(entry -> moveEntry(migration, entry));

        return tx.execute(status -> {
            HolderKeyMigration current = get(id);
            if (current.getStatus() == Status.IN_PROGRESS && items.findByMigrationId(id).stream()
                    .allMatch(i -> i.getStatus() == HolderKeyMigrationItem.Status.DONE)) {
                current.setStatus(Status.COMPLETED);
                current.setCompletedAt(Instant.now());
                publish(current, Action.COMPLETED, current.getApprovedBy(), "REGISTRY_ADMIN",
                        current.getSecondApproverId(), Map.of("from", current.getOldWalletAddress(),
                                "to", current.getNewWalletAddress()));
                return migrations.save(current);
            }
            return current;
        });
    }

    private void confirm(HolderKeyMigration migration, HolderKeyMigrationItem item) {
        if (failed(item)) {
            item.setNote("The transfer failed on chain; execute again");
            save(item);
            return;
        }
        AssetDeployment deployment = deployment(item.getDeploymentId());
        if (!coverage.evaluate(deployment).covered()) {
            return;
        }
        BigDecimal left = balances.finalizedBalance(deployment.getId(), migration.getOldWalletAddress());
        BigDecimal arrived = balances.finalizedBalance(deployment.getId(), migration.getNewWalletAddress());
        if (left.signum() == 0 && arrived.compareTo(item.getAmount()) >= 0) {
            item.setStatus(HolderKeyMigrationItem.Status.CONFIRMED);
            item.setNote(null);
            save(item);
        }
    }

    private void moveEntry(HolderKeyMigration migration, List<HolderKeyMigrationItem> entry) {
        HolderKeyMigrationItem first = entry.getFirst();
        // The chain's balance replaces the register's only where the chain showed units at the old wallet and can be
        // observed. Otherwise the register's own figure stands: nothing minted yet, or a statement-verified transfer.
        boolean fromChain = entry.stream().map(HolderKeyMigrationItem::getAmount)
                        .reduce(BigDecimal.ZERO, BigDecimal::add).signum() > 0
                && entry.stream().map(i -> deployment(i.getDeploymentId()))
                        .allMatch(d -> observable(d.getChain()) && coverage.evaluate(d).covered());
        BigDecimal nominal = fromChain
                ? entry.stream().map(i -> balances.finalizedBalance(i.getDeploymentId(),
                        migration.getNewWalletAddress())).reduce(BigDecimal.ZERO, BigDecimal::add)
                : null;
        UUID actor = migration.getApprovedBy();
        try {
            inTransaction(() -> {
                register.changeWallet(first.getHolderId(), first.getSuccessorHolderId(),
                        migration.getNewWalletAddress(), nominal, reference(migration),
                        migration.getSecondApproverId(), actor, "REGISTRY_ADMIN", migration.getId());
                entry.forEach(item -> {
                    item.setStatus(HolderKeyMigrationItem.Status.DONE);
                    items.save(item);
                });
                publish(migration, Action.ENTRY_MOVED, actor, "REGISTRY_ADMIN", migration.getSecondApproverId(),
                        Map.of("assetId", first.getAssetId().toString()));
            });
        } catch (RuntimeException e) {
            log.warn("Register entry of key migration {} not moved: {}", migration.getId(), e.getMessage());
            entry.forEach(item -> {
                item.setStatus(HolderKeyMigrationItem.Status.CONFIRMED);
                item.setNote(note("Register entry not moved: " + e.getMessage()));
                save(item);
            });
            return;
        }
        entry.forEach(item -> retireOldWallet(migration, item));
    }

    /** Takes the old wallet off the token's whitelist or identity registry: nothing can be sent to it any more. */
    private void retireOldWallet(HolderKeyMigration migration, HolderKeyMigrationItem item) {
        if (item.getDeploymentId() == null || item.getMode() != HolderKeyMigrationItem.Mode.TRANSFER) {
            return;
        }
        try {
            if (standardOf(item.getAssetId()) == TokenStandard.ERC3643) {
                suites.deregister(item.getDeploymentId(), migration.getOldWalletAddress(), migration.getApprovedBy(),
                        "REGISTRY_ADMIN");
            } else {
                tokens.unwhitelist(item.getDeploymentId(), migration.getOldWalletAddress(), migration.getApprovedBy(),
                        "REGISTRY_ADMIN");
            }
        } catch (RuntimeException e) {
            log.warn("The old wallet of key migration {} is still admitted on deployment {}: {}",
                    migration.getId(), item.getDeploymentId(), e.getMessage());
            item.setNote(note("Remove the old wallet from the whitelist yourself: " + e.getMessage()));
            save(item);
        }
    }

    /** Runs {@link #progress} for every migration that is under way. */
    public void progressAll() {
        migrations.findByStatusInOrderByRequestedAtDesc(List.of(Status.IN_PROGRESS)).forEach(migration -> {
            try {
                progress(migration.getId());
            } catch (RuntimeException e) {
                log.warn("Key migration {} could not progress: {}", migration.getId(), e.getMessage());
            }
        });
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private HolderKeyMigration require(UUID id, Status... allowed) {
        HolderKeyMigration migration = get(id);
        for (Status status : allowed) {
            if (migration.getStatus() == status) {
                return migration;
            }
        }
        throw new InvalidStateTransitionException("This key migration is " + migration.getStatus());
    }

    private void requireNotBlocked(UUID entity, String old, String next) {
        if (holderBlocks.isBlocked(entity, old) || holderBlocks.isBlocked(entity, next)) {
            throw new InvalidStateTransitionException("The holder or one of the wallets is under an active §16 eWpG "
                    + "Sperrvermerk; a key migration must not move a blocked position");
        }
    }

    private static String wallet(String address) {
        if (address == null || address.isBlank()) {
            throw new IllegalArgumentException("Both wallet addresses are required");
        }
        String trimmed = address.trim();
        AddressNormalizer.requireValidChecksum(trimmed);
        return AddressNormalizer.normalize(trimmed);
    }

    private static String family(String wallet) {
        if (EVM.matcher(wallet).matches()) {
            return "EVM";
        }
        if (STARKNET.matcher(wallet).matches()) {
            return "STARKNET";
        }
        if (STELLAR.matcher(wallet).matches()) {
            return "STELLAR";
        }
        return SOLANA.matcher(wallet).matches() ? "SOLANA" : "OTHER";
    }

    /** The deployments of an asset on which the wallet can hold units. */
    private List<AssetDeployment> deploymentsFor(UUID assetId, String wallet) {
        List<AssetDeployment> found = new ArrayList<>();
        for (AssetDeployment deployment : deployments.findByAssetId(assetId)) {
            if (deployment.getDeploymentStatus() == AssetDeployment.DeploymentStatus.FAILED
                    || deployment.getContractAddress() == null || deployment.getContractAddress().isBlank()) {
                continue;
            }
            String chainFamily = switch (deployment.getChain()) {
                case STARKNET -> "STARKNET";
                case STELLAR -> "STELLAR";
                case SOLANA -> "SOLANA";
                case CANTON -> "OTHER";
                default -> "EVM";
            };
            if (chainFamily.equals(family(wallet))) {
                found.add(deployment);
            }
        }
        return found;
    }

    /** Where the registry can force the transfer itself, by one call that takes an amount. */
    static boolean automatic(Chain chain, TokenStandard standard) {
        return switch (chain) {
            case STARKNET -> standard == TokenStandard.STARKNET_ERC20;
            // Holder transfers cannot be observed on Stellar, so the register could never confirm one it sent.
            case SOLANA, STELLAR, CANTON -> false;
            default -> standard == TokenStandard.ERC20 || standard == TokenStandard.ERC3643;
        };
    }

    /** Whether the indexer can see a transfer between two holders on this chain at all. */
    private static boolean observable(Chain chain) {
        return chain != Chain.SOLANA && chain != Chain.STELLAR;
    }

    private TokenStandard standardOf(UUID assetId) {
        return assets.findById(assetId).map(Asset::getTokenStandard)
                .orElseThrow(() -> new EntityNotFoundException("Asset", assetId));
    }

    private AssetDeployment deployment(UUID id) {
        return deployments.findById(id).orElseThrow(() -> new EntityNotFoundException("AssetDeployment", id));
    }

    /** What goes on chain and into the register: the migration, never anything about the person. */
    private static String reference(HolderKeyMigration migration) {
        return "Registerwerk holder key migration " + migration.getId();
    }

    private static String note(String text) {
        return text.length() <= 1000 ? text : text.substring(0, 1000);
    }

    private void save(HolderKeyMigrationItem item) {
        tx.executeWithoutResult(status -> items.save(item));
    }

    private void inTransaction(Runnable work) {
        tx.executeWithoutResult(status -> work.run());
    }

    private void publish(HolderKeyMigration migration, Action action, UUID actorId, String actorRole,
                         UUID approverId, Map<String, Object> details) {
        events.publishEvent(new HolderKeyMigrationEvent(migration.getId(), action, actorId, actorRole, details,
                approverId));
    }
}
