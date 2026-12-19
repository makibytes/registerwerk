package de.makibytes.registerwerk.chain.internal;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapability;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapability.Status;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapabilityRepository;
import de.makibytes.registerwerk.chain.events.ChainCapabilityChangedEvent;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Chain crypto capability registry")
class ChainCryptoCapabilityServiceTest {

    private final ChainCryptoCapabilityRepository repository = mock(ChainCryptoCapabilityRepository.class);
    private final ChainConfigRepository chains = mock(ChainConfigRepository.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final ChainCryptoCapabilityService service =
            new ChainCryptoCapabilityService(repository, chains, events, " 0x1234 ");
    private final List<ChainCryptoCapability> stored = new ArrayList<>();
    private final UUID actor = UUID.randomUUID();

    ChainCryptoCapabilityServiceTest() {
        when(repository.save(any(ChainCryptoCapability.class))).thenAnswer(inv -> {
            ChainCryptoCapability capability = inv.getArgument(0);
            if (!stored.contains(capability)) {
                stored.add(capability);
            }
            return capability;
        });
        when(repository.findByChainConfigIdAndAccountModelAndScheme(any(), any(), any())).thenAnswer(inv ->
                stored.stream().filter(c -> c.getChainConfigId().equals(inv.getArgument(0))
                        && c.getAccountModel().equals(inv.getArgument(1))
                        && c.getScheme().equals(inv.getArgument(2))).findFirst());
        when(repository.findByChainConfigIdOrderByAccountModelAscSchemeAsc(any())).thenAnswer(inv ->
                stored.stream().filter(c -> c.getChainConfigId().equals(inv.getArgument(0))).toList());
    }

    private ChainConfig chain(ChainConfig.ChainType type) {
        ChainConfig chain = new ChainConfig();
        ReflectionTestUtils.setField(chain, "id", UUID.randomUUID());
        chain.setChainType(type);
        chain.setIdentifier(type.name() + "_TESTNET");
        when(chains.findById(chain.getId())).thenReturn(Optional.of(chain));
        return chain;
    }

    private ChainCryptoCapability capability(ChainConfig chain, String model, AlgorithmId scheme, Status status) {
        ChainCryptoCapability capability = new ChainCryptoCapability(chain.getId(), model, scheme.id(), status, null, "n");
        ReflectionTestUtils.setField(capability, "id", UUID.randomUUID());
        stored.add(capability);
        when(repository.findById(capability.getId())).thenReturn(Optional.of(capability));
        return capability;
    }

    @Test
    @DisplayName("the defaults of a chain's type are added once, and the configured class hash seeds the Starknet account")
    void ensureDefaults() {
        ChainConfig starknet = chain(ChainConfig.ChainType.STARKNET);

        service.ensureDefaults(starknet);
        service.ensureDefaults(starknet);

        assertThat(stored).extracting(ChainCryptoCapability::getScheme).containsExactly("stark-ecdsa", "falcon-512");
        assertThat(stored.getFirst().getAccountClassHash()).isEqualTo("0x1234");
        assertThat(stored.get(1).getAccountClassHash()).isNull();
        assertThat(service.accountClassHash(starknet.getId(), "STARKNET_ACCOUNT")).contains("0x1234");
    }

    @Test
    @DisplayName("a recorded capability is never changed by the defaults")
    void ensureDefaultsKeepsWhatTheOperatorSet() {
        ChainConfig evm = chain(ChainConfig.ChainType.EVM);
        ChainCryptoCapability disabled = capability(evm, "EOA", AlgorithmId.ECDSA_SECP256K1, Status.DISABLED);

        service.ensureDefaults(evm);

        assertThat(disabled.getStatus()).isEqualTo(Status.DISABLED);
        assertThat(stored).filteredOn(c -> c.getAccountModel().equals("EOA")).hasSize(1);
        assertThat(stored).hasSize(5);
    }

    @Test
    @DisplayName("requireActive passes an ACTIVE pair, and seeds a chain the registry does not know yet")
    void requireActiveSelfHeals() {
        ChainConfig evm = chain(ChainConfig.ChainType.EVM);

        assertThatCode(() -> service.requireActive(evm.getId(), "EOA", AlgorithmId.ECDSA_SECP256K1))
                .doesNotThrowAnyException();
        assertThat(stored).isNotEmpty();
    }

    @Test
    @DisplayName("requireActive refuses a DISABLED, PLANNED or unknown pair and says why")
    void requireActiveRefuses() {
        ChainConfig evm = chain(ChainConfig.ChainType.EVM);
        capability(evm, "EOA", AlgorithmId.ECDSA_SECP256K1, Status.DISABLED);

        assertThatThrownBy(() -> service.requireActive(evm.getId(), "EOA", AlgorithmId.ECDSA_SECP256K1))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("DISABLED");
        assertThatThrownBy(() -> service.requireActive(evm.getId(), "SMART_ACCOUNT_4337", AlgorithmId.ML_DSA_65))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("PLANNED");
        assertThatThrownBy(() -> service.requireActive(evm.getId(), "EOA", AlgorithmId.ML_DSA_65))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("not in the capability registry");
    }

    @Test
    @DisplayName("only a pair with an adapter can be ACTIVE; the change is audited with the old and the new status")
    void update() {
        ChainConfig evm = chain(ChainConfig.ChainType.EVM);
        ChainCryptoCapability planned = capability(evm, "SMART_ACCOUNT_4337", AlgorithmId.ML_DSA_65, Status.PLANNED);
        ChainCryptoCapability eoa = capability(evm, "EOA", AlgorithmId.ECDSA_SECP256K1, Status.ACTIVE);

        assertThatThrownBy(() -> service.update(planned.getId(), Status.ACTIVE, null, null, actor, "REGISTRY_ADMIN"))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("no adapter");

        service.update(eoa.getId(), Status.DISABLED, null, "  switched off  ", actor, "REGISTRY_ADMIN");

        assertThat(eoa.getStatus()).isEqualTo(Status.DISABLED);
        assertThat(eoa.getNote()).isEqualTo("switched off");
        assertThat(eoa.getUpdatedBy()).isEqualTo(actor);
        ArgumentCaptor<ChainCapabilityChangedEvent> event = ArgumentCaptor.forClass(ChainCapabilityChangedEvent.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue().payload()).containsEntry("fromStatus", "ACTIVE").containsEntry("toStatus", "DISABLED")
                .containsEntry("accountClassHashChanged", false);
    }

    @Test
    @DisplayName("a class hash belongs to a Starknet account and must be a felt")
    void classHashIsValidated() {
        ChainConfig evm = chain(ChainConfig.ChainType.EVM);
        ChainCryptoCapability eoa = capability(evm, "EOA", AlgorithmId.ECDSA_SECP256K1, Status.ACTIVE);
        ChainConfig starknet = chain(ChainConfig.ChainType.STARKNET);
        ChainCryptoCapability account = capability(starknet, "STARKNET_ACCOUNT", AlgorithmId.STARK_ECDSA, Status.ACTIVE);

        assertThatThrownBy(() -> service.update(eoa.getId(), Status.ACTIVE, "0x1", null, actor, "R"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Only a Starknet account");
        assertThatThrownBy(() -> service.update(account.getId(), Status.ACTIVE, "1234", null, actor, "R"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("0x-prefixed");
        verify(events, never()).publishEvent(any(Object.class));

        service.update(account.getId(), Status.ACTIVE, " 0xabc ", "", actor, "R");

        assertThat(account.getAccountClassHash()).isEqualTo("0xabc");
        assertThat(account.getNote()).isNull();
        assertThat(service.accountClassHash(starknet.getId(), "STARKNET_ACCOUNT")).contains("0xabc");
        service.update(account.getId(), Status.DISABLED, "0xabc", null, actor, "R");
        assertThat(service.accountClassHash(starknet.getId(), "STARKNET_ACCOUNT"))
                .as("a switched-off capability configures nothing").isEmpty();
    }
}
