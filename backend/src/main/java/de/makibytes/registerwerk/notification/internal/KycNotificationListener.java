package de.makibytes.registerwerk.notification.internal;

import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.kyc.events.KycApprovedEvent;
import de.makibytes.registerwerk.kyc.events.KycExpiringEvent;
import de.makibytes.registerwerk.kyc.events.KycRejectedEvent;
import de.makibytes.registerwerk.kyc.events.KycRejectionCategory;
import de.makibytes.registerwerk.notification.api.EmailPort;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * Notifies an entity's company admins by email on KYC approval/rejection/expiry — previously
 * none of these fired any email; {@code kyc-approved.html} existed but was never referenced from
 * any code path.
 */
@Component
class KycNotificationListener {

    private final EmailPort emailPort;
    private final AppUserRepository appUserRepository;
    private final LegalEntityRepository legalEntityRepository;

    KycNotificationListener(EmailPort emailPort, AppUserRepository appUserRepository,
                             LegalEntityRepository legalEntityRepository) {
        this.emailPort = emailPort;
        this.appUserRepository = appUserRepository;
        this.legalEntityRepository = legalEntityRepository;
    }

    @ApplicationModuleListener
    void on(KycApprovedEvent event) {
        String entityName = entityName(event.entityId());
        Object expiryDate = event.payload().get("expiryDate");
        notifyCompanyAdmins(event.entityId(), "Registerwerk: KYC verification approved", "email/kyc-approved", Map.of(
                "entityName", entityName,
                "expiryDate", expiryDate != null ? expiryDate : ""
        ));
    }

    @ApplicationModuleListener
    void on(KycRejectedEvent event) {
        String entityName = entityName(event.entityId());
        // Tipping-off (GwG s.47): the e-mail carries only the fixed customer-facing category, never
        // the operator's free-text internal reason.
        Object reasonCode = event.payload().get("reasonCode");
        notifyCompanyAdmins(event.entityId(), "Registerwerk: KYC verification rejected", "email/kyc-rejected", Map.of(
                "entityName", entityName,
                "reasonCode", reasonCode != null ? reasonCode.toString() : KycRejectionCategory.CONTACT_SUPPORT.name()
        ));
    }

    @ApplicationModuleListener
    void on(KycExpiringEvent event) {
        String entityName = entityName(event.entityId());
        boolean expired = "EXPIRED".equals(String.valueOf(event.payload().get("reason")));
        notifyCompanyAdmins(event.entityId(),
                expired ? "Registerwerk: KYC verification expired" : "Registerwerk: KYC verification expiring soon",
                "email/kyc-expiring", Map.of("entityName", entityName, "expired", expired));
    }

    private String entityName(UUID entityId) {
        return legalEntityRepository.findById(entityId).map(e -> e.getCurrentName()).orElse("your company");
    }

    private void notifyCompanyAdmins(UUID entityId, String subject, String template, Map<String, Object> baseVars) {
        RuntimeException[] failure = new RuntimeException[1];
        appUserRepository.findByLegalEntityIdOrderByFullNameAscEmailAsc(entityId).stream()
                .filter(user -> user.getRoles().contains(AppUserRole.COMPANY_ADMIN))
                .forEach(admin -> {
                    Map<String, Object> vars = new java.util.HashMap<>(baseVars);
                    vars.put("adminName", admin.getFullName() != null ? admin.getFullName() : admin.getEmail());
                    try {
                        emailPort.sendHtmlOrThrow(admin.getEmail(), subject, template, vars);
                    } catch (RuntimeException ex) {
                        failure[0] = failure[0] == null ? ex : failure[0];
                    }
                });
        if (failure[0] != null) {
            throw failure[0]; // 7A-04: leave the publication incomplete so it is retried
        }
    }
}
