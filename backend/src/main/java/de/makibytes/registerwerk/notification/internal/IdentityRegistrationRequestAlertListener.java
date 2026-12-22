package de.makibytes.registerwerk.notification.internal;

import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.erc3643.events.IdentityRegistrationRequestEvent;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Tells the registry administrators that a company is waiting to have a wallet registered. */
@Component
class IdentityRegistrationRequestAlertListener {

    private final AppUserRepository users;
    private final EmailService emailService;
    private final LegalEntityRepository entities;
    private final AssetLookupPort assets;

    IdentityRegistrationRequestAlertListener(AppUserRepository users, EmailService emailService,
                                             LegalEntityRepository entities, AssetLookupPort assets) {
        this.users = users;
        this.emailService = emailService;
        this.entities = entities;
        this.assets = assets;
    }

    @ApplicationModuleListener
    void on(IdentityRegistrationRequestEvent event) {
        // A reopened request is news too: its registration did not happen after all.
        if (!IdentityRegistrationRequestEvent.REQUESTED.equals(event.eventType())
                && !IdentityRegistrationRequestEvent.REOPENED.equals(event.eventType())) {
            return;
        }
        Map<String, Object> model = Map.of(
                "company", id(event, "entityId").flatMap(entities::findById)
                        .map(entity -> entity.getCurrentName()).orElse("a company"),
                "asset", id(event, "assetId").flatMap(assets::findById)
                        .map(AssetLookupPort.AssetInfo::name).orElse("an asset"),
                "walletAddress", String.valueOf(event.payload().getOrDefault("walletAddress", "")));
        RuntimeException failure = null;
        for (var user : users.findEnabledWithRole(AppUserRole.REGISTRY_ADMIN)) {
            try {
                emailService.sendHtmlOrThrow(user.getEmail(), "Registerwerk: a wallet registration is waiting",
                        "email/identity-registration-request", model);
            } catch (RuntimeException ex) {
                failure = failure == null ? ex : failure;
            }
        }
        if (failure != null) {
            throw failure; // leave the publication incomplete so it is retried
        }
    }

    private static Optional<UUID> id(IdentityRegistrationRequestEvent event, String key) {
        Object value = event.payload().get(key);
        return value == null ? Optional.empty() : Optional.of(UUID.fromString(value.toString()));
    }
}
