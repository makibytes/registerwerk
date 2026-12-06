package de.makibytes.registerwerk.travelrule.internal;

import de.makibytes.registerwerk.crypto.api.EnvelopeCipherFactory;
import de.makibytes.registerwerk.crypto.api.MacService;
import de.makibytes.registerwerk.MigratedDb;
import de.makibytes.registerwerk.travelrule.events.TravelRuleControlEvent;
import de.makibytes.registerwerk.wallet.api.KekProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** Wave 5b item 1: re-registering a peer must not reactivate a DISABLED one, and "rotated" must be truthful. */
@Testcontainers
@DisplayName("Travel Rule peer re-registration against real PostgreSQL")
class TravelRulePeerServiceIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    static JdbcTemplate jdbc;

    @BeforeAll
    static void migrate() {
        jdbc = MigratedDb.migrate(postgres).jdbc();
    }

    private final KekProvider kek = new KekProvider() {
        public String name() { return "test"; }
        public byte[] wrap(byte[] d) { return d.clone(); }
        public byte[] unwrap(byte[] d) { return d.clone(); }
    };

    @Test
    void reRegisteringRotatesTheKeyButKeepsADisabledPeerDisabledUntilExplicitEnable() {
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        TravelRulePeerService service = new TravelRulePeerService(jdbc, EnvelopeCipherFactory.defaults(), kek, MacService.defaults(), events,
                new TravelRuleProperties(), Clock.systemUTC());
        UUID actor = UUID.randomUUID();
        UUID approver = UUID.randomUUID();

        TravelRulePeerService.CreatedPeer first = service.register("did:example:p1", "P1", null, actor, "REGISTRY_ADMIN", approver);
        assertThat(first.peer().status()).isEqualTo("ACTIVE");
        service.disable("did:example:p1", actor, "REGISTRY_ADMIN", approver);

        TravelRulePeerService.CreatedPeer second = service.register("did:example:p1", "P1", null, actor, "REGISTRY_ADMIN", approver);

        assertThat(second.peer().status()).as("re-registration must not reactivate").isEqualTo("DISABLED");
        assertThat(second.hmacKey()).isNotEqualTo(first.hmacKey());
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(events, org.mockito.Mockito.atLeastOnce()).publishEvent(captor.capture());
        var created = captor.getAllValues().stream().filter(TravelRuleControlEvent.class::isInstance)
                .map(TravelRuleControlEvent.class::cast)
                .filter(e -> TravelRuleControlEvent.PEER_CREATED.equals(e.eventType())).toList();
        assertThat(created).hasSize(2);
        assertThat(created.get(0).payload().get("rotated")).as("first registration is not a rotation").isEqualTo(false);
        assertThat(created.get(1).payload().get("rotated")).isEqualTo(true);

        service.enable("did:example:p1", actor, "REGISTRY_ADMIN", approver);
        assertThat(service.list().stream().filter(p -> p.vaspId().equals("did:example:p1")).findFirst().orElseThrow()
                .status()).isEqualTo("ACTIVE");
    }

    private TravelRulePeerService service(TravelRuleProperties properties) {
        return new TravelRulePeerService(jdbc, EnvelopeCipherFactory.defaults(), kek, MacService.defaults(),
                mock(ApplicationEventPublisher.class), properties, Clock.systemUTC());
    }

    private static String signed(String key, String peer, byte[] body) {
        String t = Long.toString(java.time.Instant.now().getEpochSecond());
        return t + " " + TravelRulePeerService.sign(key, t, peer, body);
    }

    @Test
    @DisplayName("a rotation keeps the previous key verifying for the overlap, and disabling the peer ends it")
    void rotationOverlap() {
        TravelRulePeerService service = service(new TravelRuleProperties());
        UUID actor = UUID.randomUUID();
        UUID approver = UUID.randomUUID();
        byte[] body = "{\"x\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        TravelRulePeerService.CreatedPeer first = service.register("did:example:ov", "OV", null, actor, "REGISTRY_ADMIN", approver);
        assertThat(first.previousKeyValidUntil()).as("a first registration has nothing to overlap").isNull();
        TravelRulePeerService.CreatedPeer second = service.register("did:example:ov", "OV", null, actor, "REGISTRY_ADMIN", approver);
        assertThat(second.previousKeyValidUntil()).isAfter(java.time.Instant.now().plusSeconds(3600));

        for (String key : new String[] {second.hmacKey(), first.hmacKey()}) {
            String[] ts = signed(key, "did:example:ov", body).split(" ");
            assertThat(service.authenticate("did:example:ov", ts[0], "v1=" + ts[1], body)).isEqualTo("did:example:ov");
        }
        String[] stranger = signed("another-key", "did:example:ov", body).split(" ");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.authenticate("did:example:ov", stranger[0], stranger[1], body))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        service.disable("did:example:ov", actor, "REGISTRY_ADMIN", approver);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM travel_rule_peer WHERE vasp_id = 'did:example:ov' "
                + "AND hmac_key_previous_ciphertext IS NULL AND previous_key_valid_until IS NULL", Long.class)).isEqualTo(1L);
    }

    @Test
    @DisplayName("immediate rotation, an overlap of 0 and an expired overlap all stop the previous key")
    void noOverlap() {
        UUID actor = UUID.randomUUID();
        UUID approver = UUID.randomUUID();
        byte[] body = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        TravelRulePeerService service = service(new TravelRuleProperties());

        TravelRulePeerService.CreatedPeer first = service.register("did:example:im", "IM", null, actor, "REGISTRY_ADMIN", approver);
        TravelRulePeerService.CreatedPeer second = service.register("did:example:im", "IM", null, true, actor, "REGISTRY_ADMIN", approver);
        assertThat(second.previousKeyValidUntil()).isNull();
        String[] old = signed(first.hmacKey(), "did:example:im", body).split(" ");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.authenticate("did:example:im", old[0], old[1], body))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        TravelRuleProperties none = new TravelRuleProperties();
        none.setKeyRotationOverlapSeconds(0);
        TravelRulePeerService strict = service(none);
        TravelRulePeerService.CreatedPeer a = strict.register("did:example:zero", "Z", null, actor, "REGISTRY_ADMIN", approver);
        assertThat(strict.register("did:example:zero", "Z", null, actor, "REGISTRY_ADMIN", approver).previousKeyValidUntil()).isNull();
        String[] zeroOld = signed(a.hmacKey(), "did:example:zero", body).split(" ");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> strict.authenticate("did:example:zero", zeroOld[0], zeroOld[1], body))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        // an overlap that has run out
        TravelRulePeerService.CreatedPeer b = service.register("did:example:late", "L", null, actor, "REGISTRY_ADMIN", approver);
        service.register("did:example:late", "L", null, actor, "REGISTRY_ADMIN", approver);
        jdbc.update("UPDATE travel_rule_peer SET previous_key_valid_until = now() - interval '1 minute' WHERE vasp_id = 'did:example:late'");
        String[] late = signed(b.hmacKey(), "did:example:late", body).split(" ");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.authenticate("did:example:late", late[0], late[1], body))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }
}
