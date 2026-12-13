package de.makibytes.registerwerk.registertransfer.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.blockchain.api.BlockchainTransactionService;
import de.makibytes.registerwerk.blockchain.api.TokenAdminPort;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.crypto.api.AlgorithmBrokenException;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.erc3643.api.Erc3643HolderWalletPort;
import de.makibytes.registerwerk.indexer.api.TokenTransfer;
import de.makibytes.registerwerk.indexer.api.TokenTransferRepository;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigration;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigrationItemRepository;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigrationRepository;
import de.makibytes.registerwerk.registertransfer.api.RegisterDivergenceCase;
import de.makibytes.registerwerk.registertransfer.api.RegisterDivergenceCaseRepository;
import de.makibytes.registerwerk.registertransfer.api.RegisterDivergenceWatch;
import de.makibytes.registerwerk.registertransfer.api.RegisterDivergenceWatchRepository;
import de.makibytes.registerwerk.registertransfer.events.RegisterDivergenceEvent;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Looks for on-chain movements the registry did not submit, where they cannot be taken for the holder's own will:
 * out of a wallet that is being replaced because its key is in doubt, and anywhere on a chain whose holder signature
 * scheme is declared broken. Each one opens a case and, unless switched off, pauses the token.
 *
 * <p>While the scheme is trusted a holder's own transfer is ordinary business and nothing is reported.
 */
@Component
public class RegisterDivergenceMonitor {

    private static final Logger log = LoggerFactory.getLogger(RegisterDivergenceMonitor.class);
    private static final UUID SYSTEM_ACTOR = new UUID(0, 0);

    private final RegisterDivergenceCaseRepository cases;
    private final RegisterDivergenceWatchRepository watches;
    private final HolderKeyMigrationRepository migrations;
    private final HolderKeyMigrationItemRepository items;
    private final AssetDeploymentRepository deployments;
    private final AssetRepository assets;
    private final TokenTransferRepository transfers;
    private final BlockchainTransactionService transactions;
    private final CryptoPolicy policy;
    private final TokenAdminPort tokens;
    private final Erc3643HolderWalletPort suites;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final boolean autoPause;
    private final Duration lookback;

    RegisterDivergenceMonitor(RegisterDivergenceCaseRepository cases, RegisterDivergenceWatchRepository watches,
                              HolderKeyMigrationRepository migrations, HolderKeyMigrationItemRepository items,
                              AssetDeploymentRepository deployments, AssetRepository assets,
                              TokenTransferRepository transfers, BlockchainTransactionService transactions,
                              CryptoPolicy policy, TokenAdminPort tokens, Erc3643HolderWalletPort suites,
                              ApplicationEventPublisher events, PlatformTransactionManager transactionManager,
                              Clock clock, MeterRegistry meters,
                              @Value("${registerwerk.register.divergence.auto-pause:true}") boolean autoPause,
                              @Value("${registerwerk.register.divergence.lookback:P7D}") Duration lookback) {
        this.cases = cases;
        this.watches = watches;
        this.migrations = migrations;
        this.items = items;
        this.deployments = deployments;
        this.assets = assets;
        this.transfers = transfers;
        this.transactions = transactions;
        this.policy = policy;
        this.tokens = tokens;
        this.suites = suites;
        this.events = events;
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.autoPause = autoPause;
        this.lookback = lookback;
        Gauge.builder("registerwerk_register_divergence_open_cases",
                        cases, repository -> repository.countByStatus(RegisterDivergenceCase.Status.OPEN))
                .description("Open cases of on-chain movements the registry did not submit")
                .register(meters);
    }

    /** One place to look: a deployment, optionally only movements out of one wallet. */
    private record Watched(AssetDeployment deployment, String fromWallet, Instant since,
                           RegisterDivergenceCase.DetectionReason reason, UUID migrationId) {}

    /** @return the number of cases opened */
    public int scan() {
        int opened = 0;
        Set<String> expected = expectedRoutes();
        for (Watched watched : watched()) {
            Instant oldest = clock.instant().minus(lookback);
            Instant since = watched.since().isAfter(oldest) ? watched.since() : oldest;
            for (TokenTransfer transfer : transfers.findFinalizedMovementsSince(watched.deployment().getId(), since)) {
                if (!expected.contains(route(transfer.getFromAddress(), transfer.getToAddress()))
                        && isForeign(watched, transfer)) {
                    opened += open(watched, transfer) ? 1 : 0;
                }
            }
        }
        return opened;
    }

    /**
     * From a replaced wallet to the new one, once the holder's identity is checked: that is where the register wants the
     * units, however they were moved. Before the check the route is not trusted: anybody could have asked for it.
     */
    private Set<String> expectedRoutes() {
        return migrations.findByStatusInOrderByRequestedAtDesc(List.of(HolderKeyMigration.Status.VERIFIED,
                        HolderKeyMigration.Status.IN_PROGRESS, HolderKeyMigration.Status.COMPLETED)).stream()
                .map(m -> route(m.getOldWalletAddress(), m.getNewWalletAddress()))
                .collect(Collectors.toSet());
    }

    private static String route(String from, String to) {
        return String.valueOf(from).toLowerCase(Locale.ROOT) + ">" + String.valueOf(to).toLowerCase(Locale.ROOT);
    }

    private boolean isForeign(Watched watched, TokenTransfer transfer) {
        String from = transfer.getFromAddress();
        if (from == null || from.isBlank() || from.replace("0x", "").chars().allMatch(c -> c == '0')) {
            return false;
        }
        if (watched.fromWallet() != null && !watched.fromWallet().equalsIgnoreCase(from)) {
            return false;
        }
        return !transactions.isRegistrySubmitted(transfer.getTxHash())
                && !cases.isKnown(watched.deployment().getId(), transfer.getTxHash(), logIndex(transfer), from);
    }

    private List<Watched> watched() {
        List<Watched> watched = new ArrayList<>();
        for (HolderKeyMigration migration : migrations.findByStatusInOrderByRequestedAtDesc(HolderKeyMigration.OPEN)) {
            items.findByMigrationId(migration.getId()).stream()
                    .filter(item -> item.getDeploymentId() != null)
                    .forEach(item -> deployments.findById(item.getDeploymentId()).ifPresent(deployment ->
                            watched.add(new Watched(deployment, migration.getOldWalletAddress(),
                                    migration.getRequestedAt(), RegisterDivergenceCase.DetectionReason.MIGRATING_WALLET,
                                    migration.getId()))));
        }
        Instant evm = watchSince(AlgorithmId.ECDSA_SECP256K1);
        Instant ed25519 = watchSince(AlgorithmId.ED25519);
        Instant stark = watchSince(AlgorithmId.STARK_ECDSA);
        if (evm == null && ed25519 == null && stark == null) {
            return watched;
        }
        for (AssetDeployment deployment : deployments.findAll()) {
            Instant since = switch (deployment.getChain()) {
                case SOLANA, STELLAR, CANTON -> ed25519;
                case STARKNET -> stark;
                default -> evm;
            };
            if (since != null) {
                watched.add(new Watched(deployment, null, since,
                        RegisterDivergenceCase.DetectionReason.BROKEN_SCHEME, null));
            }
        }
        return watched;
    }

    /** Since when movements signed with {@code algorithm} are suspect; null while it is trusted. */
    private Instant watchSince(AlgorithmId algorithm) {
        boolean broken = policy.state(algorithm) == AlgorithmState.BROKEN;
        return tx.execute(status -> {
            var watch = watches.findById(algorithm.id());
            if (!broken) {
                watch.ifPresent(watches::delete);
                return null;
            }
            return watch.orElseGet(() -> watches.save(new RegisterDivergenceWatch(algorithm.id(), clock.instant())))
                    .getSince();
        });
    }

    private boolean open(Watched watched, TokenTransfer transfer) {
        AssetDeployment deployment = watched.deployment();
        boolean alreadyOpen = cases.existsByDeploymentIdAndStatus(deployment.getId(),
                RegisterDivergenceCase.Status.OPEN);

        RegisterDivergenceCase divergence = new RegisterDivergenceCase();
        divergence.setDeploymentId(deployment.getId());
        divergence.setAssetId(deployment.getAssetId());
        divergence.setTxHash(transfer.getTxHash());
        divergence.setLogIndex(logIndex(transfer));
        divergence.setFromAddress(transfer.getFromAddress());
        divergence.setToAddress(transfer.getToAddress());
        divergence.setAmount(transfer.getAmount());
        divergence.setOccurredAt(transfer.getOccurredAt());
        divergence.setDetectionReason(watched.reason());
        divergence.setMigrationId(watched.migrationId());
        RegisterDivergenceCase saved;
        try {
            saved = tx.execute(status -> {
                RegisterDivergenceCase stored = cases.saveAndFlush(divergence);
                events.publishEvent(new RegisterDivergenceEvent(stored.getId(), false, SYSTEM_ACTOR, "SYSTEM", Map.of(
                        "deploymentId", deployment.getId().toString(), "txHash", stored.getTxHash(),
                        "from", stored.getFromAddress(), "reason", stored.getDetectionReason().name())));
                return stored;
            });
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            return false; // another replica recorded the same transfer first
        }
        log.error("Register divergence: transaction {} moved units of asset {} out of {} without the registry ({})",
                saved.getTxHash(), saved.getAssetId(), saved.getFromAddress(), saved.getDetectionReason());
        saved.setPauseOutcome(alreadyOpen ? "Paused, or not, with the earlier case of this token" : pause(deployment));
        tx.executeWithoutResult(status -> cases.save(saved));
        return true;
    }

    private String pause(AssetDeployment deployment) {
        if (!autoPause) {
            return "Automatic pause is switched off";
        }
        TokenStandard standard = assets.findById(deployment.getAssetId()).map(Asset::getTokenStandard).orElse(null);
        boolean evm = deployment.getChain() != Chain.SOLANA && deployment.getChain() != Chain.STARKNET
                && deployment.getChain() != Chain.STELLAR && deployment.getChain() != Chain.CANTON;
        try {
            if (evm && standard == TokenStandard.ERC3643) {
                return "Pause submitted: " + suites.pause(deployment.getId(), SYSTEM_ACTOR, "SYSTEM");
            }
            if (evm && (standard == TokenStandard.ERC20 || standard == TokenStandard.ERC721
                    || standard == TokenStandard.ERC1155)) {
                return "Pause submitted: " + tokens.pause(deployment.getId(), SYSTEM_ACTOR, "SYSTEM");
            }
            return "No automatic pause for " + standard + " on " + deployment.getChain() + ": pause it yourself";
        } catch (AlgorithmBrokenException e) {
            // Deliberate: signing with a broken algorithm is a person's decision, taken by opening a break-glass window.
            return "Not paused: the registry does not sign with a broken algorithm. Open a break-glass window and "
                    + "pause the token yourself";
        } catch (RuntimeException e) {
            log.error("Automatic pause of deployment {} failed: {}", deployment.getId(), e.getMessage());
            String message = "Pause failed, pause it yourself: " + e.getMessage();
            return message.length() <= 500 ? message : message.substring(0, 500);
        }
    }

    private static int logIndex(TokenTransfer transfer) {
        return transfer.getLogIndex() == null ? -1 : transfer.getLogIndex();
    }

    // ── Operator side ────────────────────────────────────────────────────────

    public List<RegisterDivergenceCase> list() {
        return cases.findAllByOrderByOpenedAtDesc();
    }

    public RegisterDivergenceCase resolve(UUID id, String resolution, UUID actorId, String actorRole) {
        if (resolution == null || resolution.isBlank()) {
            throw new IllegalArgumentException("Say what was found and done");
        }
        return tx.execute(status -> {
            RegisterDivergenceCase divergence = cases.findById(id)
                    .orElseThrow(() -> new EntityNotFoundException("RegisterDivergenceCase", id));
            if (divergence.getStatus() == RegisterDivergenceCase.Status.RESOLVED) {
                throw new InvalidStateTransitionException("This case is resolved already");
            }
            divergence.setStatus(RegisterDivergenceCase.Status.RESOLVED);
            divergence.setResolution(resolution.trim());
            divergence.setResolvedBy(actorId);
            divergence.setResolvedAt(clock.instant());
            events.publishEvent(new RegisterDivergenceEvent(id, true, actorId, actorRole,
                    Map.of("resolution", resolution.trim())));
            return cases.save(divergence);
        });
    }
}
