package de.makibytes.registerwerk.notification.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.events.SubscriptionOrderSubmittedEvent;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Tells an issuer that an investor has placed a subscription order. The e-mail does not name the investor. */
@Component
class SubscriptionOrderAlertListener {

    private final AppUserRepository users;
    private final AssetRepository assets;
    private final EmailService emailService;

    SubscriptionOrderAlertListener(AppUserRepository users, AssetRepository assets, EmailService emailService) {
        this.users = users;
        this.assets = assets;
        this.emailService = emailService;
    }

    @ApplicationModuleListener
    void on(SubscriptionOrderSubmittedEvent event) {
        Object assetRef = event.payload().get("assetId");
        Asset asset = assetRef == null ? null : assets.findById(UUID.fromString(assetRef.toString())).orElse(null);
        if (asset == null || asset.getIssuerId() == null) {
            return;
        }
        Map<String, Object> model = Map.of(
                "asset", asset.getName(),
                "units", new BigDecimal(String.valueOf(event.payload().get("requestedAmount")))
                        .stripTrailingZeros().toPlainString());
        List<AppUser> recipients = users.findByLegalEntityIdOrderByFullNameAscEmailAsc(asset.getIssuerId()).stream()
                .filter(AppUser::isEnabled)
                .filter(user -> user.getRoles().contains(AppUserRole.ISSUER)
                        || user.getRoles().contains(AppUserRole.COMPANY_ADMIN))
                .toList();
        RuntimeException failure = null;
        for (AppUser user : recipients) {
            try {
                emailService.sendHtmlOrThrow(user.getEmail(), "Registerwerk: a new subscription order",
                        "email/subscription-order", model);
            } catch (RuntimeException ex) {
                failure = failure == null ? ex : failure;
            }
        }
        if (failure != null) {
            throw failure; // leave the publication incomplete so it is retried
        }
    }
}
