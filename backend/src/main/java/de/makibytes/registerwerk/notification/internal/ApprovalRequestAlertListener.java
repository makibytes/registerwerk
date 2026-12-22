package de.makibytes.registerwerk.notification.internal;

import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import de.makibytes.registerwerk.stepup.events.ApprovalRequestEvent;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Tells everybody who may approve that a request is waiting. Best effort: a request lives for minutes, so an
 * e-mail that is retried later would only mislead.
 */
@Component
class ApprovalRequestAlertListener {

    private final AppUserRepository users;
    private final EmailService emailService;

    ApprovalRequestAlertListener(AppUserRepository users, EmailService emailService) {
        this.users = users;
        this.emailService = emailService;
    }

    @ApplicationModuleListener
    void on(ApprovalRequestEvent event) {
        if (!"CREATED".equals(event.outcome())) {
            return;
        }
        Map<String, Object> model = Map.of(
                "action", event.reason().toLowerCase(Locale.ROOT).replace('_', ' '),
                "requester", users.findById(event.requesterId()).map(ApprovalRequestAlertListener::name)
                        .orElse("A colleague"));
        Map<UUID, AppUser> approvers = new LinkedHashMap<>();
        Stream.of(AppUserRole.REGISTRY_ADMIN, AppUserRole.COMPLIANCE_OFFICER)
                .flatMap(role -> users.findEnabledWithRole(role).stream())
                .filter(user -> !user.getId().equals(event.requesterId()))
                .forEach(user -> approvers.put(user.getId(), user));
        approvers.values().forEach(user -> emailService.sendHtml(user.getEmail(),
                "Registerwerk: an approval is waiting", "email/approval-request", model));
    }

    private static String name(AppUser user) {
        return user.getFullName() != null ? user.getFullName() : user.getEmail();
    }
}
