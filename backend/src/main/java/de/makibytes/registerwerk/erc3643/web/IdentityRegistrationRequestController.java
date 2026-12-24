package de.makibytes.registerwerk.erc3643.web;

import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.erc3643.api.IdentityRegistrationRequest;
import de.makibytes.registerwerk.erc3643.internal.IdentityRegistrationRequestService;
import de.makibytes.registerwerk.erc3643.web.dto.FileIdentityRegistrationRequest;
import de.makibytes.registerwerk.erc3643.web.dto.IdentityRegistrationRequestResponse;
import de.makibytes.registerwerk.erc3643.web.dto.OwnIdentityStatusResponse;
import de.makibytes.registerwerk.erc3643.web.dto.RejectIdentityRegistrationRequest;
import de.makibytes.registerwerk.shared.api.PageResponse;
import de.makibytes.registerwerk.shared.SecurityUtils;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Companies ask for a wallet to be entered in a token's identity registry ({@code /me/...}); the
 * operator sees the queue and rejects, or registers through {@link Erc3643Controller}.
 */
@RestController
@RequestMapping("/api/v1")
public class IdentityRegistrationRequestController {

    private final IdentityRegistrationRequestService service;
    private final IdentityRegistryEntryMapper entryMapper;
    private final LegalEntityRepository entities;
    private final AssetLookupPort assets;
    private final AssetDeploymentRepository deployments;

    IdentityRegistrationRequestController(IdentityRegistrationRequestService service,
                                          IdentityRegistryEntryMapper entryMapper,
                                          LegalEntityRepository entities,
                                          AssetLookupPort assets,
                                          AssetDeploymentRepository deployments) {
        this.service = service;
        this.entryMapper = entryMapper;
        this.entities = entities;
        this.assets = assets;
        this.deployments = deployments;
    }

    @PostMapping("/me/identity-registration-requests")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<IdentityRegistrationRequestResponse> file(
            @Valid @RequestBody FileIdentityRegistrationRequest body, Authentication auth) {
        IdentityRegistrationRequest request = service.submit(
                SecurityUtils.extractEntityId(auth), SecurityUtils.extractUserId(auth),
                SecurityUtils.primaryRole(auth, "CUSTOMER"),
                body.assetId(), body.deploymentId(), body.walletAddress(), body.note());
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(request));
    }

    @GetMapping("/me/identity-registration-requests")
    @PreAuthorize("isAuthenticated()")
    public List<IdentityRegistrationRequestResponse> own(Authentication auth) {
        return service.ownRequests(SecurityUtils.extractEntityId(auth)).stream().map(this::toResponse).toList();
    }

    @GetMapping("/me/identity-status")
    @PreAuthorize("isAuthenticated()")
    public OwnIdentityStatusResponse ownStatus(@RequestParam UUID assetId,
                                               @RequestParam UUID deploymentId,
                                               Authentication auth) {
        var status = service.ownStatus(SecurityUtils.extractEntityId(auth), assetId, deploymentId);
        return new OwnIdentityStatusResponse(
                status.registryKnown(),
                status.registrations().stream().map(entryMapper::toResponse).toList(),
                status.requests().stream().map(this::toResponse).toList());
    }

    @GetMapping("/identity-registration-requests")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN','COMPLIANCE_OFFICER','AUDIT')")
    public PageResponse<IdentityRegistrationRequestResponse> queue(
            @RequestParam(defaultValue = "OPEN") IdentityRegistrationRequest.Status status,
            @PageableDefault(size = 20, sort = "requestedAt") Pageable pageable) {
        return PageResponse.of(service.byStatus(status, pageable).map(this::toResponse));
    }

    @PostMapping("/identity-registration-requests/{id}/reject")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN','COMPLIANCE_OFFICER')")
    public IdentityRegistrationRequestResponse reject(@PathVariable UUID id,
                                                      @Valid @RequestBody RejectIdentityRegistrationRequest body,
                                                      Authentication auth) {
        return toResponse(service.reject(id, body.reason(), SecurityUtils.extractUserId(auth),
                SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN")));
    }

    private IdentityRegistrationRequestResponse toResponse(IdentityRegistrationRequest r) {
        var entity = entities.findById(r.getEntityId()).orElse(null);
        var asset = assets.findById(r.getAssetId()).orElse(null);
        var deployment = deployments.findById(r.getDeploymentId()).orElse(null);
        return new IdentityRegistrationRequestResponse(
                r.getId(),
                r.getEntityId(), entity != null ? entity.getCurrentName() : null,
                r.getAssetId(), asset != null ? asset.name() : null, asset != null ? asset.assetNumber() : null,
                r.getDeploymentId(),
                deployment != null ? deployment.getChain().name() : null,
                deployment != null ? deployment.getNetwork().name() : null,
                deployment != null ? deployment.getChainConfigId() : null,
                r.getWalletAddress(), r.getNote(), r.getStatus().name(),
                r.getRequestedAt(), r.getDecidedAt(), r.getDecisionReason());
    }
}
