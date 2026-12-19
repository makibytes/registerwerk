package de.makibytes.registerwerk.registertransfer.web;

import de.makibytes.registerwerk.deployment.api.AssetHolder;
import de.makibytes.registerwerk.deployment.api.AssetHolderRepository;
import de.makibytes.registerwerk.registertransfer.api.HolderKeyMigration;
import de.makibytes.registerwerk.registertransfer.internal.HolderKeyMigrationService;
import de.makibytes.registerwerk.shared.SecurityUtils;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The holder's side of a key migration: ask to move the positions of one of their wallets to a new one, and follow the
 * request. Nothing moves until the operator has checked the holder's identity and two operators have approved.
 */
@RestController
@RequestMapping("/api/v1/me/key-migrations")
@PreAuthorize("hasAnyRole('COMPANY_ADMIN','INVESTOR')")
public class MeKeyMigrationController {

    private final HolderKeyMigrationService service;
    private final KeyMigrationViews views;
    private final AssetHolderRepository holders;

    MeKeyMigrationController(HolderKeyMigrationService service, KeyMigrationViews views,
                             AssetHolderRepository holders) {
        this.service = service;
        this.views = views;
        this.holders = holders;
    }

    @GetMapping
    public List<KeyMigrationDtos.MigrationView> mine(Authentication auth) {
        return service.listForHolder(entity(auth)).stream().map(m -> views.view(m, false)).toList();
    }

    /** The holder's register wallets and what they hold. */
    @GetMapping("/wallets")
    public List<KeyMigrationDtos.WalletPositions> wallets(Authentication auth) {
        UUID entity = entity(auth);
        Map<String, List<KeyMigrationDtos.Position>> byWallet = new LinkedHashMap<>();
        for (AssetHolder entry : service.entriesOf(entity, holders.findActiveByInvestorId(entity))) {
            byWallet.computeIfAbsent(entry.getWalletAddress(), wallet -> new java.util.ArrayList<>())
                    .add(new KeyMigrationDtos.Position(entry.getAssetId(), views.assetName(entry.getAssetId()), null,
                            entry.getNominalAmount()));
        }
        return byWallet.entrySet().stream()
                .map(e -> new KeyMigrationDtos.WalletPositions(e.getKey(), e.getValue())).toList();
    }

    @PostMapping("/message")
    public KeyMigrationDtos.MessageResponse message(@RequestBody @Valid KeyMigrationDtos.MessageRequest request,
                                                    Authentication auth) {
        return new KeyMigrationDtos.MessageResponse(HolderKeyMigrationService.signingMessage(entity(auth),
                request.oldWalletAddress(), request.newWalletAddress()));
    }

    @PostMapping
    public ResponseEntity<KeyMigrationDtos.MigrationView> request(
            @RequestBody @Valid KeyMigrationDtos.HolderRequest request, Authentication auth) {
        HolderKeyMigration created = service.request(new HolderKeyMigrationService.Request(entity(auth),
                        request.oldWalletAddress(), request.newWalletAddress(), request.reason(), request.signature()),
                true, SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "INVESTOR"));
        return ResponseEntity.status(201).body(views.view(created, false));
    }

    @PostMapping("/{id}/cancel")
    public KeyMigrationDtos.MigrationView cancel(@PathVariable UUID id,
                                                 @RequestBody @Valid KeyMigrationDtos.ReasonRequest request,
                                                 Authentication auth) {
        return views.view(service.close(id, request.reason(), true, entity(auth), SecurityUtils.extractUserId(auth),
                SecurityUtils.primaryRole(auth, "INVESTOR")), false);
    }

    private static UUID entity(Authentication auth) {
        UUID entity = SecurityUtils.extractEntityId(auth);
        if (entity == null) {
            throw new AccessDeniedException("Sign in for a company to see its key migrations");
        }
        return entity;
    }
}
