package de.makibytes.registerwerk.erc3643.internal;

import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetHolderRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.erc3643.api.Erc3643IdentityRegistry;
import de.makibytes.registerwerk.erc3643.api.Erc3643IdentityRegistryRepository;
import de.makibytes.registerwerk.erc3643.api.Erc3643Suite;
import de.makibytes.registerwerk.erc3643.api.Erc3643SuiteRepository;
import de.makibytes.registerwerk.erc3643.api.IdentityRegistrationRequest;
import de.makibytes.registerwerk.erc3643.api.IdentityRegistrationRequest.Status;
import de.makibytes.registerwerk.erc3643.api.IdentityRegistrationRequestRepository;
import de.makibytes.registerwerk.erc3643.api.OnchainIdentity;
import de.makibytes.registerwerk.erc3643.api.OnchainIdentityRepository;
import de.makibytes.registerwerk.erc3643.events.IdentityRegistrationRequestEvent;
import de.makibytes.registerwerk.erc3643.events.InvestorRegisteredEvent;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Requests from companies to have a wallet entered in a token's identity registry.
 *
 * <p>Filing changes nothing on chain. The operator answers by registering the wallet through the
 * ordinary four-eyes action, which closes the request, or by rejecting it with a reason.
 */
@Service
@Transactional
public class IdentityRegistrationRequestService {

    /** Keeps one company from flooding the operator's queue and mailbox. */
    static final int MAX_OPEN_PER_ENTITY = 20;

    /**
     * A company that does not hold the asset yet may ask while the asset can be subscribed: the
     * wallet has to be registered before a token can reach it.
     */
    static final Set<String> SUBSCRIBABLE_STATUSES = Set.of("APPROVED", "ISSUED");

    private final IdentityRegistrationRequestRepository requests;
    private final AssetDeploymentRepository deployments;
    private final AssetLookupPort assets;
    private final AssetHolderRepository holders;
    private final Erc3643SuiteRepository suites;
    private final Erc3643IdentityRegistryRepository registry;
    private final OnchainIdentityRepository identities;
    private final ApplicationEventPublisher events;

    IdentityRegistrationRequestService(IdentityRegistrationRequestRepository requests,
                                       AssetDeploymentRepository deployments,
                                       AssetLookupPort assets,
                                       AssetHolderRepository holders,
                                       Erc3643SuiteRepository suites,
                                       Erc3643IdentityRegistryRepository registry,
                                       OnchainIdentityRepository identities,
                                       ApplicationEventPublisher events) {
        this.requests = requests;
        this.deployments = deployments;
        this.assets = assets;
        this.holders = holders;
        this.suites = suites;
        this.registry = registry;
        this.identities = identities;
        this.events = events;
    }

    public IdentityRegistrationRequest submit(UUID entityId, UUID userId, String actorRole, UUID assetId,
                                              UUID deploymentId, String walletAddress, String note) {
        requireCompany(entityId);
        AssetDeployment deployment = requireDeployment(assetId, deploymentId);
        AssetLookupPort.AssetInfo asset = assets.findById(assetId)
                .orElseThrow(() -> new EntityNotFoundException("Asset", assetId));
        if (asset.tokenStandard() != TokenStandard.ERC3643) {
            throw new IllegalArgumentException("Only ERC-3643 tokens have an identity registry");
        }
        if (deployment.getDeploymentStatus() != AssetDeployment.DeploymentStatus.CONFIRMED) {
            throw new InvalidStateTransitionException("The token is not deployed yet");
        }
        if (!SUBSCRIBABLE_STATUSES.contains(asset.status())
                && !holders.existsActiveByAssetIdAndInvestorId(assetId, entityId)) {
            throw new AccessDeniedException("Your company neither holds this asset nor can subscribe to it");
        }

        String wallet = walletAddress.toLowerCase(Locale.ROOT);
        boolean registered = suites.findByAssetDeploymentId(deploymentId)
                .flatMap(suite -> registry.findBySuiteIdAndWalletAddressAndRemovedAtIsNull(suite.getId(), wallet))
                .isPresent();
        if (registered) {
            throw new InvalidStateTransitionException("This wallet is already in the identity registry");
        }
        if (requests.existsByEntityIdAndDeploymentIdAndWalletAddressAndStatus(
                entityId, deploymentId, wallet, Status.OPEN)) {
            throw new InvalidStateTransitionException("A request for this wallet is already waiting for the operator");
        }
        if (requests.countByEntityIdAndStatus(entityId, Status.OPEN) >= MAX_OPEN_PER_ENTITY) {
            throw new InvalidStateTransitionException(
                    "Your company already has " + MAX_OPEN_PER_ENTITY + " requests waiting for the operator");
        }

        String trimmedNote = note == null || note.isBlank() ? null : note.strip();
        IdentityRegistrationRequest saved = requests.save(new IdentityRegistrationRequest(
                entityId, assetId, deploymentId, wallet, trimmedNote, userId));
        publish(IdentityRegistrationRequestEvent.REQUESTED, saved, userId, actorRole);
        return saved;
    }

    public IdentityRegistrationRequest reject(UUID requestId, String reason, UUID actorId, String actorRole) {
        IdentityRegistrationRequest request = requests.findById(requestId)
                .orElseThrow(() -> new EntityNotFoundException("IdentityRegistrationRequest", requestId));
        if (request.getStatus() != Status.OPEN) {
            throw new InvalidStateTransitionException("This request has already been answered");
        }
        request.decide(Status.REJECTED, actorId, reason.strip());
        IdentityRegistrationRequest saved = requests.save(request);
        publish(IdentityRegistrationRequestEvent.REJECTED, saved, actorId, actorRole);
        return saved;
    }

    /** Registering the wallet, from whichever screen, answers the company's open request for it. */
    @EventListener
    void on(InvestorRegisteredEvent event) {
        suites.findById(event.suiteId()).ifPresent(suite -> {
            String wallet = String.valueOf(event.payload().get("walletAddress")).toLowerCase(Locale.ROOT);
            String entity = String.valueOf(event.payload().get("legalEntityId"));
            requests.findByDeploymentIdAndWalletAddressAndStatus(suite.getAssetDeploymentId(), wallet, Status.OPEN)
                    .stream()
                    .filter(request -> request.getEntityId().toString().equals(entity))
                    .forEach(request -> {
                        request.decide(Status.REGISTERED, event.actorId(), null);
                        requests.save(request);
                        publish(IdentityRegistrationRequestEvent.FULFILLED, request, event.actorId(), event.actorRole());
                    });
        });
    }

    /**
     * Puts the request back in the queue when its registration did not happen after all (the
     * transaction failed or was reorganised away), so the company is not left waiting unseen.
     */
    void reopenFor(Erc3643IdentityRegistry entry) {
        UUID deploymentId = suites.findById(entry.getSuiteId()).map(Erc3643Suite::getAssetDeploymentId).orElse(null);
        UUID entityId = identities.findById(entry.getOnchainIdentityId())
                .map(OnchainIdentity::getLegalEntityId).orElse(null);
        if (deploymentId == null || entityId == null
                || requests.existsByEntityIdAndDeploymentIdAndWalletAddressAndStatus(
                        entityId, deploymentId, entry.getWalletAddress(), Status.OPEN)) {
            return;
        }
        requests.findByDeploymentIdAndWalletAddressAndStatus(deploymentId, entry.getWalletAddress(), Status.REGISTERED)
                .stream()
                .filter(request -> request.getEntityId().equals(entityId))
                .max(java.util.Comparator.comparing(IdentityRegistrationRequest::getRequestedAt))
                .ifPresent(request -> {
                    request.reopen();
                    requests.save(request);
                    publish(IdentityRegistrationRequestEvent.REOPENED, request, null, "SYSTEM");
                });
    }

    @Transactional(readOnly = true)
    public List<IdentityRegistrationRequest> ownRequests(UUID entityId) {
        requireCompany(entityId);
        return requests.findByEntityIdOrderByRequestedAtDesc(entityId);
    }

    /** What one company may know about one deployment's identity registry: its own wallets and requests. */
    @Transactional(readOnly = true)
    public OwnStatus ownStatus(UUID entityId, UUID assetId, UUID deploymentId) {
        requireCompany(entityId);
        requireDeployment(assetId, deploymentId);
        Set<UUID> ownIdentities = identities.findByLegalEntityId(entityId).stream()
                .map(OnchainIdentity::getId).collect(Collectors.toSet());
        var suite = suites.findByAssetDeploymentId(deploymentId);
        List<Erc3643IdentityRegistry> registrations = suite
                .map(s -> registry.findBySuiteIdAndRemovedAtIsNull(s.getId()).stream()
                        .filter(entry -> ownIdentities.contains(entry.getOnchainIdentityId()))
                        .toList())
                .orElse(List.of());
        return new OwnStatus(suite.isPresent(), registrations,
                requests.findByEntityIdAndDeploymentIdOrderByRequestedAtDesc(entityId, deploymentId));
    }

    @Transactional(readOnly = true)
    public Page<IdentityRegistrationRequest> byStatus(Status status, Pageable pageable) {
        return requests.findByStatus(status, pageable);
    }

    /** @param registryKnown whether the register records an identity registry for the deployment */
    public record OwnStatus(boolean registryKnown,
                            List<Erc3643IdentityRegistry> registrations,
                            List<IdentityRegistrationRequest> requests) {}

    private static void requireCompany(UUID entityId) {
        if (entityId == null) {
            throw new AccessDeniedException("Only a company account has wallet registrations");
        }
    }

    private AssetDeployment requireDeployment(UUID assetId, UUID deploymentId) {
        return deployments.findById(deploymentId)
                .filter(d -> assetId.equals(d.getAssetId()))
                .orElseThrow(() -> new EntityNotFoundException("AssetDeployment", deploymentId));
    }

    private void publish(String type, IdentityRegistrationRequest request, UUID actorId, String actorRole) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("entityId", request.getEntityId().toString());
        details.put("assetId", request.getAssetId().toString());
        details.put("deploymentId", request.getDeploymentId().toString());
        details.put("walletAddress", request.getWalletAddress());
        if (request.getDecisionReason() != null) {
            details.put("reason", request.getDecisionReason());
        }
        events.publishEvent(new IdentityRegistrationRequestEvent(type, request.getId(), actorId, actorRole, details));
    }
}
