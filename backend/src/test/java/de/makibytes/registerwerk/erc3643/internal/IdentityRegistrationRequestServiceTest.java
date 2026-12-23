package de.makibytes.registerwerk.erc3643.internal;

import de.makibytes.registerwerk.erc3643.api.Erc3643IdentityRegistry;
import de.makibytes.registerwerk.erc3643.api.Erc3643Suite;
import de.makibytes.registerwerk.erc3643.api.Erc3643SuiteRepository;
import de.makibytes.registerwerk.erc3643.api.IdentityRegistrationRequest;
import de.makibytes.registerwerk.erc3643.api.IdentityRegistrationRequest.Status;
import de.makibytes.registerwerk.erc3643.api.IdentityRegistrationRequestRepository;
import de.makibytes.registerwerk.erc3643.api.OnchainIdentity;
import de.makibytes.registerwerk.erc3643.api.OnchainIdentityRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("IdentityRegistrationRequestService — a registration that did not happen")
class IdentityRegistrationRequestServiceTest {

    @Mock private IdentityRegistrationRequestRepository requests;
    @Mock private Erc3643SuiteRepository suites;
    @Mock private OnchainIdentityRepository identities;
    @Mock private ApplicationEventPublisher events;
    @Mock private de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository deployments;
    @Mock private de.makibytes.registerwerk.deployment.api.AssetLookupPort assets;
    @Mock private de.makibytes.registerwerk.deployment.api.AssetHolderRepository holders;
    @Mock private de.makibytes.registerwerk.erc3643.api.Erc3643IdentityRegistryRepository registry;

    @InjectMocks private IdentityRegistrationRequestService service;

    private final UUID suiteId = UUID.randomUUID();
    private final UUID deploymentId = UUID.randomUUID();
    private final UUID identityId = UUID.randomUUID();
    private final UUID entityId = UUID.randomUUID();
    private final String wallet = "0x" + "ab".repeat(20);
    private Erc3643IdentityRegistry entry;

    @BeforeEach
    void setUp() {
        entry = new Erc3643IdentityRegistry();
        entry.setSuiteId(suiteId);
        entry.setOnchainIdentityId(identityId);
        entry.setWalletAddress(wallet);
        Erc3643Suite suite = new Erc3643Suite();
        suite.setAssetDeploymentId(deploymentId);
        OnchainIdentity identity = new OnchainIdentity();
        identity.setLegalEntityId(entityId);
        when(suites.findById(suiteId)).thenReturn(Optional.of(suite));
        when(identities.findById(identityId)).thenReturn(Optional.of(identity));
    }

    private IdentityRegistrationRequest registered(UUID company, Instant requestedAt) {
        IdentityRegistrationRequest request = new IdentityRegistrationRequest(
                company, UUID.randomUUID(), deploymentId, wallet, null, UUID.randomUUID());
        ReflectionTestUtils.setField(request, "requestedAt", requestedAt);
        request.decide(Status.REGISTERED, UUID.randomUUID(), null);
        return request;
    }

    @Test
    @DisplayName("reopens the company's newest answered request, and no other company's")
    void reopensTheNewestOwnRequest() {
        IdentityRegistrationRequest old = registered(entityId, Instant.parse("2026-01-01T00:00:00Z"));
        IdentityRegistrationRequest latest = registered(entityId, Instant.parse("2026-06-01T00:00:00Z"));
        IdentityRegistrationRequest foreign = registered(UUID.randomUUID(), Instant.parse("2026-09-01T00:00:00Z"));
        when(requests.findByDeploymentIdAndWalletAddressAndStatus(deploymentId, wallet, Status.REGISTERED))
                .thenReturn(List.of(old, latest, foreign));

        service.reopenFor(entry);

        assertThat(latest.getStatus()).isEqualTo(Status.OPEN);
        assertThat(latest.getDecidedAt()).isNull();
        assertThat(old.getStatus()).isEqualTo(Status.REGISTERED);
        assertThat(foreign.getStatus()).isEqualTo(Status.REGISTERED);
        verify(requests).save(latest);
    }

    @Test
    @DisplayName("does nothing while the company already has an open request for the wallet")
    void leavesAnOpenRequestAlone() {
        when(requests.existsByEntityIdAndDeploymentIdAndWalletAddressAndStatus(
                entityId, deploymentId, wallet, Status.OPEN)).thenReturn(true);

        service.reopenFor(entry);

        verify(requests, never()).save(any());
    }
}
