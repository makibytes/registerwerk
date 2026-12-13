package de.makibytes.registerwerk.registertransfer.web;

import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigration;
import de.makibytes.registerwerk.registertransfer.internal.HolderKeyMigrationService;
import de.makibytes.registerwerk.shared.SecurityUtils;
import de.makibytes.registerwerk.stepup.api.RequiresStepUp;
import de.makibytes.registerwerk.stepup.api.StepUpAttributes;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * The operator's side of a holder key migration: check the holder's identity, freeze the old wallet, and, with a second
 * approver, move the positions to the new one.
 */
@RestController
@RequestMapping("/api/v1/holder-key-migrations")
@PreAuthorize("hasRole('REGISTRY_ADMIN')")
public class HolderKeyMigrationController {

    private final HolderKeyMigrationService service;
    private final KeyMigrationViews views;

    HolderKeyMigrationController(HolderKeyMigrationService service, KeyMigrationViews views) {
        this.service = service;
        this.views = views;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN','COMPLIANCE_OFFICER','AUDIT')")
    public List<KeyMigrationDtos.MigrationView> list() {
        return service.list().stream().map(m -> views.view(m, true)).toList();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN','COMPLIANCE_OFFICER','AUDIT')")
    public KeyMigrationDtos.MigrationView get(@PathVariable UUID id) {
        return views.view(service.get(id), true);
    }

    /** Files a migration for a holder who cannot file it themselves. */
    @PostMapping
    public ResponseEntity<KeyMigrationDtos.MigrationView> request(
            @RequestBody @Valid KeyMigrationDtos.OperatorRequest request, Authentication auth) {
        HolderKeyMigration created = service.request(new HolderKeyMigrationService.Request(request.legalEntityId(),
                        request.oldWalletAddress(), request.newWalletAddress(), request.reason(), request.signature()),
                false, SecurityUtils.extractUserId(auth), role(auth));
        return ResponseEntity.status(201).body(views.view(created, true));
    }

    @PostMapping("/{id}/identity")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN','COMPLIANCE_OFFICER')")
    @RequiresStepUp(reason = "HOLDER_KEY_MIGRATION_IDENTITY")
    public KeyMigrationDtos.MigrationView verifyIdentity(
            @PathVariable UUID id, @RequestBody @Valid KeyMigrationDtos.IdentityRequest request, Authentication auth) {
        return views.view(service.verifyIdentity(id, request.method(), request.evidence(),
                SecurityUtils.extractUserId(auth), role(auth)), true);
    }

    /** Freezing needs no second approver, like every freeze: it moves nothing and is the fast protective step. */
    @PostMapping("/{id}/freeze")
    public KeyMigrationDtos.MigrationView freeze(@PathVariable UUID id, Authentication auth) {
        return views.view(service.freeze(id, SecurityUtils.extractUserId(auth), role(auth)), true);
    }

    @PostMapping("/{id}/execute")
    @RequiresStepUp(requireSecondApprover = true, reason = "HOLDER_KEY_MIGRATION")
    public KeyMigrationDtos.MigrationView execute(
            @PathVariable UUID id,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId,
            Authentication auth) {
        return views.view(service.execute(id, SecurityUtils.extractUserId(auth), role(auth), approverId), true);
    }

    /** Records a transfer made with the standard's own tools, where the registry cannot force it itself. */
    @PostMapping("/{id}/items/{itemId}/transfer")
    @RequiresStepUp(requireSecondApprover = true, reason = "HOLDER_KEY_MIGRATION")
    public KeyMigrationDtos.MigrationView recordTransfer(
            @PathVariable UUID id, @PathVariable UUID itemId,
            @RequestBody @Valid KeyMigrationDtos.RecordTransferRequest request,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId,
            Authentication auth) {
        return views.view(service.recordTransfer(id, itemId, request.txHash(), request.statement(),
                SecurityUtils.extractUserId(auth), role(auth), approverId), true);
    }

    /** Looks at the chain now instead of waiting for the job. */
    @PostMapping("/{id}/refresh")
    public KeyMigrationDtos.MigrationView refresh(@PathVariable UUID id) {
        return views.view(service.progress(id), true);
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN','COMPLIANCE_OFFICER')")
    @RequiresStepUp(reason = "HOLDER_KEY_MIGRATION_REJECT")
    public KeyMigrationDtos.MigrationView reject(
            @PathVariable UUID id, @RequestBody @Valid KeyMigrationDtos.ReasonRequest request, Authentication auth) {
        return views.view(service.close(id, request.reason(), false, null, SecurityUtils.extractUserId(auth),
                role(auth)), true);
    }

    private static String role(Authentication auth) {
        return SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN");
    }
}
