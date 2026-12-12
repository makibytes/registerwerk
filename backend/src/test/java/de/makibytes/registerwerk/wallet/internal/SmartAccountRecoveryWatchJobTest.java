package de.makibytes.registerwerk.wallet.internal;

import de.makibytes.registerwerk.wallet.api.AccountModel;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.OperatorWalletRepository;
import de.makibytes.registerwerk.wallet.api.SmartAccountOperations;
import de.makibytes.registerwerk.wallet.api.SmartAccountRecovery;
import de.makibytes.registerwerk.wallet.events.SmartAccountRecoveryEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.web3j.utils.Numeric;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("Watch for proposed recoveries of registry smart accounts")
class SmartAccountRecoveryWatchJobTest {

    private static final byte[] RECORDED = Numeric.hexStringToByteArray("0x" + "ab".repeat(32));

    private final OperatorWalletRepository wallets = mock(OperatorWalletRepository.class);
    private final WalletKeyService keys = mock(WalletKeyService.class);
    private final SmartAccountOperations operations = mock(SmartAccountOperations.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private SmartAccountRecoveryWatchJob job;
    private final UUID chain = UUID.randomUUID();
    private OperatorWallet wallet;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ObjectProvider<SmartAccountOperations> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(operations);
        job = new SmartAccountRecoveryWatchJob(wallets, keys, provider, events,
                mock(PlatformTransactionManager.class), registry);
        wallet = new OperatorWallet();
        ReflectionTestUtils.setField(wallet, "id", UUID.randomUUID());
        wallet.setAccountModel(AccountModel.SMART_ACCOUNT_4337);
        wallet.setAccountChainConfigId(chain);
        wallet.setAddress("0x1111111111111111111111111111111111111111");
        OperatorWallet ordinary = new OperatorWallet();
        ordinary.setAccountModel(AccountModel.EOA);
        when(wallets.findAll()).thenReturn(List.of(wallet, ordinary));
        when(keys.recoveryPublicKey(wallet.getId())).thenReturn(RECORDED);
    }

    private static SmartAccountRecovery state(String publicKey, String proposed) {
        return new SmartAccountRecovery(publicKey == null ? null : "0x" + "11".repeat(20) + publicKey.substring(2),
                publicKey, 604_800, proposed, proposed == null ? null : Instant.parse("2027-01-01T00:00:00Z"));
    }

    private double gauge(String name) {
        return registry.get("registerwerk_smart_account_recovery_" + name).gauge().value();
    }

    @Test
    @DisplayName("an account with its recorded key and no proposal is quiet, and the pass is timestamped")
    void quiet() {
        when(operations.recovery(chain, wallet.getAddress()))
                .thenReturn(state(Numeric.toHexString(RECORDED), null));

        job.watch();

        assertThat(gauge("proposed")).isZero();
        assertThat(gauge("unexpected_key")).isZero();
        assertThat(gauge("checked_timestamp_seconds")).isPositive();
        verifyNoInteractions(events);
    }

    @Test
    @DisplayName("a proposed recovery raises the gauge every pass and is written to the audit log once")
    void proposed() {
        when(operations.recovery(chain, wallet.getAddress()))
                .thenReturn(state(Numeric.toHexString(RECORDED), "0x" + "22".repeat(32)));

        job.watch();
        job.watch();

        assertThat(gauge("proposed")).isEqualTo(1);
        ArgumentCaptor<SmartAccountRecoveryEvent> event = ArgumentCaptor.forClass(SmartAccountRecoveryEvent.class);
        verify(events, times(1)).publishEvent(event.capture());
        assertThat(event.getValue().eventType()).isEqualTo("SMART_ACCOUNT_RECOVERY_DETECTED");
        assertThat(event.getValue().actorRole()).isEqualTo("SYSTEM");
    }

    @Test
    @DisplayName("a recovery key the registry did not record is reported")
    void unexpectedKey() {
        when(operations.recovery(chain, wallet.getAddress())).thenReturn(state("0x" + "ff".repeat(32), null));

        job.watch();

        assertThat(gauge("unexpected_key")).isEqualTo(1);
        verify(events).publishEvent(any(SmartAccountRecoveryEvent.class));
    }

    @Test
    @DisplayName("a pass that cannot read an account keeps the earlier finding and does not count as a check")
    void unreadable() {
        when(operations.recovery(chain, wallet.getAddress()))
                .thenReturn(state(Numeric.toHexString(RECORDED), "0x" + "22".repeat(32)))
                .thenThrow(new IllegalStateException("node down"));
        job.watch();
        double checked = gauge("checked_timestamp_seconds");
        ReflectionTestUtils.setField(job, "checkedAt", new java.util.concurrent.atomic.AtomicLong((long) checked));

        job.watch();

        assertThat(gauge("proposed")).isEqualTo(1);
        assertThat(gauge("checked_timestamp_seconds")).isEqualTo(checked);
    }
}
