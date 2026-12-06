package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.api.AuditableEvent;
import de.makibytes.registerwerk.crypto.events.CryptoKeyChangedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DisplayName("Crypto key events reach the audit trail through the audit-side adapter")
class CryptoKeyAuditAdapterTest {

    @Test
    @DisplayName("a key change becomes an auditable event carrying actor, approver and details")
    void adaptsTheEvent() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        UUID key = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID approver = UUID.randomUUID();

        new CryptoKeyAuditAdapter(publisher).on(new CryptoKeyChangedEvent(key, "COMPROMISED", actor, "REGISTRY_ADMIN",
                Map.of("reason", "advisory"), approver));

        ArgumentCaptor<Object> captured = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(captured.capture());
        AuditableEvent audit = (AuditableEvent) captured.getValue();
        assertThat(audit.eventType()).isEqualTo("CRYPTO_KEY_COMPROMISED");
        assertThat(audit.subjectType()).isEqualTo("CryptoKey");
        assertThat(audit.subjectId()).isEqualTo(key);
        assertThat(audit.actorId()).isEqualTo(actor);
        assertThat(audit.actorRole()).isEqualTo("REGISTRY_ADMIN");
        assertThat(audit.payload()).containsEntry("reason", "advisory");
        assertThat(audit.dualControlApproverId()).isEqualTo(approver);
    }
}
