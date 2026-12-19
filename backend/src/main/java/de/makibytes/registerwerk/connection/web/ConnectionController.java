package de.makibytes.registerwerk.connection.web;

import de.makibytes.registerwerk.connection.internal.ConnectionRequestService;
import de.makibytes.registerwerk.connection.web.dto.ConnectionDtos.ConnectionResponse;
import de.makibytes.registerwerk.connection.web.dto.ConnectionDtos.CreateRequest;
import de.makibytes.registerwerk.connection.web.dto.ConnectionDtos.LookupRequest;
import de.makibytes.registerwerk.connection.web.dto.ConnectionDtos.PartyResponse;
import de.makibytes.registerwerk.connection.web.dto.ConnectionDtos.SidesResponse;
import de.makibytes.registerwerk.shared.SecurityUtils;
import de.makibytes.registerwerk.shared.api.PageResponse;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Connections between issuers and investors on the primary market. The caller's entity always comes from the token. */
@RestController
@RequestMapping("/api/v1")
public class ConnectionController {

    private final ConnectionRequestService service;
    private final ConnectionAccessChecker access;

    public ConnectionController(ConnectionRequestService service, ConnectionAccessChecker access) {
        this.service = service;
        this.access = access;
    }

    /** Which side the caller may act for; the portal shows that side. */
    @GetMapping("/connections/side")
    @PreAuthorize("isAuthenticated()")
    public SidesResponse side(Authentication auth) {
        return new SidesResponse(access.canRequest(auth), access.canAnswer(auth));
    }

    // ── Issuer side ──────────────────────────────────────────────────────────

    @PostMapping("/connections/lookup")
    @PreAuthorize("@connectionAccessChecker.canRequest(authentication)")
    public PartyResponse lookup(@RequestBody @Valid LookupRequest request, Authentication auth) {
        return PartyResponse.from(
                service.lookup(SecurityUtils.extractEntityId(auth), request.entityNumber(), request.email()));
    }

    @PostMapping("/connections")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("@connectionAccessChecker.canRequest(authentication)")
    public ConnectionResponse request(@RequestBody @Valid CreateRequest request, Authentication auth) {
        return ConnectionResponse.from(service.request(SecurityUtils.extractEntityId(auth), request.targetEntityId(),
                SecurityUtils.extractUserId(auth), role(auth, "ISSUER")));
    }

    @GetMapping("/connections/outgoing")
    @PreAuthorize("@connectionAccessChecker.canRequest(authentication)")
    public List<ConnectionResponse> outgoing(Authentication auth) {
        return service.outgoing(SecurityUtils.extractEntityId(auth)).stream().map(ConnectionResponse::from).toList();
    }

    @PostMapping("/connections/{id}/withdraw")
    @PreAuthorize("@connectionAccessChecker.canRequest(authentication)")
    public ConnectionResponse withdraw(@PathVariable UUID id, Authentication auth) {
        return ConnectionResponse.from(service.withdraw(id, SecurityUtils.extractEntityId(auth),
                SecurityUtils.extractUserId(auth), role(auth, "ISSUER")));
    }

    // ── Investor side ────────────────────────────────────────────────────────

    @GetMapping("/connections/incoming")
    @PreAuthorize("@connectionAccessChecker.canAnswer(authentication)")
    public List<ConnectionResponse> incoming(Authentication auth) {
        return service.incoming(SecurityUtils.extractEntityId(auth)).stream().map(ConnectionResponse::from).toList();
    }

    @PostMapping("/connections/{id}/accept")
    @PreAuthorize("@connectionAccessChecker.canAnswer(authentication)")
    public ConnectionResponse accept(@PathVariable UUID id, Authentication auth) {
        return ConnectionResponse.from(service.accept(id, SecurityUtils.extractEntityId(auth),
                SecurityUtils.extractUserId(auth), role(auth, "INVESTOR")));
    }

    @PostMapping("/connections/{id}/decline")
    @PreAuthorize("@connectionAccessChecker.canAnswer(authentication)")
    public ConnectionResponse decline(@PathVariable UUID id, Authentication auth) {
        return ConnectionResponse.from(service.decline(id, SecurityUtils.extractEntityId(auth),
                SecurityUtils.extractUserId(auth), role(auth, "INVESTOR")));
    }

    // ── Either side ──────────────────────────────────────────────────────────

    @PostMapping("/connections/{id}/revoke")
    @PreAuthorize("@connectionAccessChecker.canRequest(authentication) or @connectionAccessChecker.canAnswer(authentication)")
    public ConnectionResponse revoke(@PathVariable UUID id, Authentication auth) {
        return ConnectionResponse.from(service.revoke(id, SecurityUtils.extractEntityId(auth),
                SecurityUtils.extractUserId(auth), role(auth, "COMPANY_ADMIN")));
    }

    // ── Operator ─────────────────────────────────────────────────────────────

    @GetMapping("/admin/connections")
    @PreAuthorize("hasRole('REGISTRY_ADMIN')")
    public PageResponse<ConnectionResponse> all(Pageable pageable) {
        return PageResponse.of(service.all(pageable).map(ConnectionResponse::from));
    }

    private static String role(Authentication auth, String fallback) {
        return SecurityUtils.primaryRole(auth, fallback);
    }
}
