package de.makibytes.registerwerk.wallet.internal;

import de.makibytes.registerwerk.wallet.api.AccountModel;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.OperatorWalletRepository;
import de.makibytes.registerwerk.wallet.api.SmartAccountOperations;
import de.makibytes.registerwerk.wallet.api.SmartAccountRecovery;
import de.makibytes.registerwerk.wallet.events.SmartAccountRecoveryEvent;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.web3j.utils.Numeric;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Looks at every registry smart account for a proposed recovery, and for a recovery key the registry did not record.
 * The account's delay protects it only if somebody notices a proposal within it.
 *
 * <p>Alert on {@code registerwerk_smart_account_recovery_proposed} and {@code ..._unexpected_key} above 0, and on
 * {@code ..._checked_timestamp_seconds} going stale: it moves only when every account could be read.
 *
 * <p>Deliberately without a scheduler lock: it only reads, and each replica's gauges have to be true, or one that last
 * held the lock would keep reporting a proposal that was refused since. A proposal is therefore written to the audit
 * log once per replica.
 */
@Component
class SmartAccountRecoveryWatchJob {

    private static final Logger log = LoggerFactory.getLogger(SmartAccountRecoveryWatchJob.class);

    private final OperatorWalletRepository wallets;
    private final WalletKeyService keys;
    private final ObjectProvider<SmartAccountOperations> operations;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;
    private final Clock clock = Clock.systemUTC();

    private final AtomicLong proposed = new AtomicLong();
    private final AtomicLong unexpectedKeys = new AtomicLong();
    private final AtomicLong checkedAt = new AtomicLong();
    /** What was already written to the audit log, so that a standing finding is recorded once. */
    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    SmartAccountRecoveryWatchJob(OperatorWalletRepository wallets, WalletKeyService keys,
                                 ObjectProvider<SmartAccountOperations> operations, ApplicationEventPublisher events,
                                 PlatformTransactionManager transactionManager, MeterRegistry registry) {
        this.wallets = wallets;
        this.keys = keys;
        this.operations = operations;
        this.events = events;
        this.transaction = new TransactionTemplate(transactionManager);
        Gauge.builder("registerwerk_smart_account_recovery_proposed", proposed, AtomicLong::get)
                .description("Registry smart accounts on which a recovery is proposed").register(registry);
        Gauge.builder("registerwerk_smart_account_recovery_unexpected_key", unexpectedKeys, AtomicLong::get)
                .description("Registry smart accounts whose recovery key is not the recorded one").register(registry);
        Gauge.builder("registerwerk_smart_account_recovery_checked_timestamp_seconds", checkedAt, AtomicLong::get)
                .description("When every registry smart account was last checked for recoveries").register(registry);
    }

    @Scheduled(fixedDelayString = "${registerwerk.smart-account.recovery-watch-interval:PT5M}",
            initialDelayString = "PT1M")
    void watch() {
        long found = 0;
        long unexpected = 0;
        boolean complete = true;
        for (OperatorWallet wallet : wallets.findAll()) {
            if (wallet.getAccountModel() != AccountModel.SMART_ACCOUNT_4337) {
                continue;
            }
            try {
                SmartAccountRecovery state = operations.getObject()
                        .recovery(wallet.getAccountChainConfigId(), wallet.getAddress());
                if (state.proposed()) {
                    found++;
                    log.error("A recovery of registry smart account {} is proposed; it can be executed from {}. "
                            + "Unless you started it, cancel it now and replace the recovery key.",
                            wallet.getAddress(), state.dueAt());
                    report(wallet, "DETECTED", state.proposedSignersHash(), Map.of(
                            "signersHash", state.proposedSignersHash(), "dueAt", String.valueOf(state.dueAt())));
                }
                if (!isRecordedKey(state, keys.recoveryPublicKey(wallet.getId()))) {
                    unexpected++;
                    log.error("The recovery key of registry smart account {} is not the recorded one",
                            wallet.getAddress());
                    Map<String, Object> details = new HashMap<>();
                    details.put("onChainRecoveryKey", String.valueOf(state.recoveryKey()));
                    report(wallet, "UNEXPECTED_KEY", String.valueOf(state.recoveryKey()), details);
                }
            } catch (RuntimeException e) {
                complete = false;
                log.warn("Cannot read the recovery state of registry smart account {}: {}",
                        wallet.getAddress(), e.getMessage());
            }
        }
        // A partial pass must not make a finding disappear.
        proposed.set(complete ? found : Math.max(found, proposed.get()));
        unexpectedKeys.set(complete ? unexpected : Math.max(unexpected, unexpectedKeys.get()));
        if (complete) {
            checkedAt.set(clock.instant().getEpochSecond());
        }
    }

    /** No recorded key means no key on chain; a recorded one means exactly it, behind the configured verifier. */
    private static boolean isRecordedKey(SmartAccountRecovery state, byte[] recorded) {
        if (recorded == null) {
            return state.recoveryKey() == null;
        }
        return Numeric.toHexString(recorded).equalsIgnoreCase(state.recoveryPublicKey());
    }

    private void report(OperatorWallet wallet, String action, String finding, Map<String, Object> details) {
        String once = wallet.getId() + "/" + action + "/" + finding;
        if (reported.contains(once)) {
            return;
        }
        transaction.executeWithoutResult(status -> events.publishEvent(new SmartAccountRecoveryEvent(
                wallet.getId(), wallet.getAddress(), action, null, details, null, "SYSTEM", null)));
        reported.add(once);
    }
}
