package de.makibytes.registerwerk.registertransfer.web;

import de.makibytes.registerwerk.registertransfer.internal.RegisterDivergenceMonitor;
import de.makibytes.registerwerk.shared.SecurityUtils;
import de.makibytes.registerwerk.stepup.api.RequiresStepUp;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Cases of on-chain movements the registry did not submit. */
@RestController
@RequestMapping("/api/v1/register-divergences")
@PreAuthorize("hasAnyRole('REGISTRY_ADMIN','COMPLIANCE_OFFICER','AUDIT')")
public class RegisterDivergenceController {

    private final RegisterDivergenceMonitor monitor;
    private final KeyMigrationViews views;

    RegisterDivergenceController(RegisterDivergenceMonitor monitor, KeyMigrationViews views) {
        this.monitor = monitor;
        this.views = views;
    }

    @GetMapping
    public List<KeyMigrationDtos.DivergenceView> list() {
        return monitor.list().stream().map(views::view).toList();
    }

    /** Closes a case. A paused token stays paused: unpausing is its own action with a second approver. */
    @PostMapping("/{id}/resolve")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN','COMPLIANCE_OFFICER')")
    @RequiresStepUp(reason = "REGISTER_DIVERGENCE_RESOLVE")
    public KeyMigrationDtos.DivergenceView resolve(@PathVariable UUID id,
                                                   @RequestBody @Valid KeyMigrationDtos.ResolveRequest request,
                                                   Authentication auth) {
        return views.view(monitor.resolve(id, request.resolution(), SecurityUtils.extractUserId(auth),
                SecurityUtils.primaryRole(auth, "COMPLIANCE_OFFICER")));
    }
}
