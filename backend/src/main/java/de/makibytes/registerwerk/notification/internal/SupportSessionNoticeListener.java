package de.makibytes.registerwerk.notification.internal;

import de.makibytes.registerwerk.admin.events.AdminImpersonationStartedEvent;
import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import de.makibytes.registerwerk.auth.api.ImpersonationMode;
import de.makibytes.registerwerk.shared.RegisterClock;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Tells a company that the registry's staff opened a session in its name: its administrators, or everybody if it
 * has none. The reason given for the session is deliberately left out, because it may describe an investigation.
 */
@Component
class SupportSessionNoticeListener {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMMM yyyy, HH:mm z", Locale.ENGLISH);

    private final AppUserRepository users;
    private final EmailService emailService;
    private final RegisterClock clock;

    SupportSessionNoticeListener(AppUserRepository users, EmailService emailService, RegisterClock clock) {
        this.users = users;
        this.emailService = emailService;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(AdminImpersonationStartedEvent event) {
        Object company = event.payload().get("targetEntityId");
        if (company == null) {
            return;
        }
        List<AppUser> enabled = users
                .findByLegalEntityIdOrderByFullNameAscEmailAsc(UUID.fromString(company.toString())).stream()
                .filter(AppUser::isEnabled)
                .toList();
        List<AppUser> admins = enabled.stream()
                .filter(user -> user.getRoles().contains(AppUserRole.COMPANY_ADMIN))
                .toList();
        Map<String, Object> model = Map.of(
                "company", String.valueOf(event.payload().getOrDefault("targetEntityName", "your company")),
                "readOnly", ImpersonationMode.READ_ONLY.name().equals(event.payload().get("mode")),
                "endsAt", TIME.format(Instant.parse(String.valueOf(event.payload().get("expiresAt")))
                        .atZone(clock.registerZone())));
        RuntimeException failure = null;
        for (AppUser user : admins.isEmpty() ? enabled : admins) {
            try {
                emailService.sendHtmlOrThrow(user.getEmail(), "Registerwerk: a support session for your company",
                        "email/support-session", model);
            } catch (RuntimeException ex) {
                failure = failure == null ? ex : failure;
            }
        }
        if (failure != null) {
            throw failure; // the company must hear of it: leave the publication incomplete so it is retried
        }
    }
}
