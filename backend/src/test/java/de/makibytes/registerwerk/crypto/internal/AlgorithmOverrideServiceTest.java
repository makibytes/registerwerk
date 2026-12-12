package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverride;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrideRepository;
import de.makibytes.registerwerk.crypto.events.AlgorithmOverrideChangedEvent;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Break-glass overrides for algorithms declared BROKEN")
class AlgorithmOverrideServiceTest {

    private final AlgorithmOverrideRepository repository = mock(AlgorithmOverrideRepository.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final CryptoProperties properties = new CryptoProperties();
    private final UUID actor = UUID.randomUUID();
    private final UUID approver = UUID.randomUUID();

    private AlgorithmOverrideService service(String... brokenIds) {
        for (String id : brokenIds) {
            properties.getAlgorithmStates().put(id, "BROKEN");
        }
        when(repository.saveAndFlush(any(AlgorithmOverride.class))).thenAnswer(inv -> inv.getArgument(0));
        return new AlgorithmOverrideService(repository, new ConfiguredCryptoPolicy(properties), properties, events);
    }

    @Test
    @DisplayName("a window for a BROKEN algorithm lasts the default time, is attributed, and is audited with the approver")
    void grant() {
        AlgorithmOverride saved = service("ecdsa-secp256k1")
                .grant(AlgorithmId.ECDSA_SECP256K1, "  freeze the bond tokens  ", null, actor, "REGISTRY_ADMIN", approver);

        assertThat(saved.getAlgorithm()).isEqualTo("ecdsa-secp256k1");
        assertThat(saved.getReason()).isEqualTo("freeze the bond tokens");
        assertThat(saved.getGrantedBy()).isEqualTo(actor);
        assertThat(saved.getApprovedBy()).isEqualTo(approver);
        assertThat(Duration.between(Instant.now(), saved.getExpiresAt()).toMinutes()).isBetween(58L, 60L);
        ArgumentCaptor<AlgorithmOverrideChangedEvent> event = ArgumentCaptor.forClass(AlgorithmOverrideChangedEvent.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue().action()).isEqualTo("GRANTED");
        assertThat(event.getValue().approverId()).isEqualTo(approver);
        assertThat(event.getValue().details()).containsEntry("algorithm", "ecdsa-secp256k1");
    }

    @Test
    @DisplayName("there is nothing to override for an algorithm that is not BROKEN")
    void refusesAnAlgorithmThatIsNotBroken() {
        assertThatThrownBy(() -> service("ed25519").grant(AlgorithmId.ECDSA_SECP256K1, "x", null, actor, "R", approver))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("not declared BROKEN");
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("a reason is mandatory and the window is bounded by the configured maximum")
    void validatesTheRequest() {
        AlgorithmOverrideService service = service("ecdsa-secp256k1");
        assertThatThrownBy(() -> service.grant(AlgorithmId.ECDSA_SECP256K1, "  ", 10, actor, "R", approver))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("reason");
        assertThatThrownBy(() -> service.grant(AlgorithmId.ECDSA_SECP256K1, "x", 0, actor, "R", approver))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("between 1 and 1440");
        assertThatThrownBy(() -> service.grant(AlgorithmId.ECDSA_SECP256K1, "x", 1441, actor, "R", approver))
                .isInstanceOf(IllegalArgumentException.class);
        properties.getBreakGlass().setMaxMinutes(15);
        assertThatThrownBy(() -> service.grant(AlgorithmId.ECDSA_SECP256K1, "x", 16, actor, "R", approver))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("between 1 and 15");
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("a second window while one is open is refused; one that ran out is closed and replaced")
    void oneWindowPerAlgorithm() {
        AlgorithmOverrideService service = service("ecdsa-secp256k1");
        AlgorithmOverride open = new AlgorithmOverride(AlgorithmId.ECDSA_SECP256K1, "r", actor, null,
                Instant.now().plusSeconds(600));
        when(repository.findByAlgorithmAndRevokedAtIsNull("ecdsa-secp256k1")).thenReturn(Optional.of(open));
        assertThatThrownBy(() -> service.grant(AlgorithmId.ECDSA_SECP256K1, "again", 5, actor, "R", approver))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("already open");

        AlgorithmOverride expired = new AlgorithmOverride(AlgorithmId.ECDSA_SECP256K1, "r", actor, null,
                Instant.now().minusSeconds(5));
        when(repository.findByAlgorithmAndRevokedAtIsNull("ecdsa-secp256k1")).thenReturn(Optional.of(expired));
        AlgorithmOverride next = service.grant(AlgorithmId.ECDSA_SECP256K1, "again", 5, actor, "R", approver);

        assertThat(expired.getRevokedAt()).as("the old window is closed so the unique index lets the new one in").isNotNull();
        assertThat(next.isOpenAt(Instant.now())).isTrue();
    }

    @Test
    @DisplayName("revoking closes the window and is audited; a closed or unknown window cannot be revoked")
    void revoke() {
        AlgorithmOverrideService service = service("ecdsa-secp256k1");
        AlgorithmOverride open = new AlgorithmOverride(AlgorithmId.ECDSA_SECP256K1, "r", actor, null,
                Instant.now().plusSeconds(600));
        UUID id = UUID.randomUUID();
        when(repository.findById(id)).thenReturn(Optional.of(open));

        AlgorithmOverride closed = service.revoke(id, actor, "REGISTRY_ADMIN");

        assertThat(closed.getRevokedAt()).isNotNull();
        assertThat(closed.getRevokedBy()).isEqualTo(actor);
        ArgumentCaptor<AlgorithmOverrideChangedEvent> event = ArgumentCaptor.forClass(AlgorithmOverrideChangedEvent.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue().action()).isEqualTo("REVOKED");

        assertThatThrownBy(() -> service.revoke(id, actor, "REGISTRY_ADMIN"))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("no longer open");
        UUID unknown = UUID.randomUUID();
        when(repository.findById(unknown)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.revoke(unknown, actor, "R")).isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    @DisplayName("openFor only reports a window that has not run out")
    void openFor() {
        AlgorithmOverrideService service = service("ecdsa-secp256k1");
        when(repository.findByAlgorithmAndRevokedAtIsNull("ecdsa-secp256k1")).thenReturn(Optional.of(
                new AlgorithmOverride(AlgorithmId.ECDSA_SECP256K1, "r", actor, null, Instant.now().minusSeconds(1))));
        assertThat(service.openFor(AlgorithmId.ECDSA_SECP256K1)).isEmpty();
        when(repository.findByAlgorithmAndRevokedAtIsNull("ecdsa-secp256k1")).thenReturn(Optional.of(
                new AlgorithmOverride(AlgorithmId.ECDSA_SECP256K1, "r", actor, null, Instant.now().plusSeconds(60))));
        assertThat(service.openFor(AlgorithmId.ECDSA_SECP256K1)).isPresent();
    }
}
