package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.api.AuditableEvent;
import de.makibytes.registerwerk.crypto.events.AlgorithmOverrideChangedEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Writes break-glass windows into the audit trail: who opened one, why, with whom, and when it was closed. */
@Component
class AlgorithmOverrideAuditAdapter {

    private final ApplicationEventPublisher events;

    AlgorithmOverrideAuditAdapter(ApplicationEventPublisher events) {
        this.events = events;
    }

    @EventListener
    void on(AlgorithmOverrideChangedEvent event) {
        events.publishEvent(new OverrideAudit(event));
    }

    private record OverrideAudit(AlgorithmOverrideChangedEvent source) implements AuditableEvent {

        @Override
        public String eventType() { return "CRYPTO_ALGORITHM_OVERRIDE_" + source.action(); }

        @Override
        public String subjectType() { return "AlgorithmOverride"; }

        @Override
        public UUID subjectId() { return source.overrideId(); }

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
