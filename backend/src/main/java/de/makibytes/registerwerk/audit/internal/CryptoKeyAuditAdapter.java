package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.api.AuditableEvent;
import de.makibytes.registerwerk.crypto.events.CryptoKeyChangedEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Writes the life of the crypto key registry into the audit trail. The crypto module cannot implement
 * {@link AuditableEvent} itself: audit depends on crypto (it signs with it), so crypto must not depend on audit.
 */
@Component
class CryptoKeyAuditAdapter {

    private final ApplicationEventPublisher events;

    CryptoKeyAuditAdapter(ApplicationEventPublisher events) {
        this.events = events;
    }

    @EventListener
    void on(CryptoKeyChangedEvent event) {
        events.publishEvent(new CryptoKeyAudit(event));
    }

    private record CryptoKeyAudit(CryptoKeyChangedEvent source) implements AuditableEvent {

        @Override
        public String eventType() { return "CRYPTO_KEY_" + source.action(); }

        @Override
        public String subjectType() { return "CryptoKey"; }

        @Override
        public UUID subjectId() { return source.keyId(); }

        @Override
        public UUID actorId() { return source.actorId(); }

        @Override
        public String actorRole() { return source.actorRole(); }

        @Override
        public Map<String, Object> payload() { return new LinkedHashMap<>(source.details()); }

        @Override
        public UUID dualControlApproverId() { return source.approverId(); }
    }
}
