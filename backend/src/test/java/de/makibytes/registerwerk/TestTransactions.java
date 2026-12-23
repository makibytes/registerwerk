package de.makibytes.registerwerk;

import de.makibytes.registerwerk.shared.IsolatedTransactionExecutor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Transactions without a database, so that a unit test sees whether an event is published inside one. It matters
 * because an after-commit listener is silently skipped for an event published outside a transaction.
 */
public final class TestTransactions extends AbstractPlatformTransactionManager {

    public static IsolatedTransactionExecutor executor() {
        return new IsolatedTransactionExecutor(new TestTransactions());
    }

    /** Records, for every published event, whether a transaction was active. */
    public static final class Publisher implements ApplicationEventPublisher {
        public final List<Object> events = new ArrayList<>();
        public final List<Boolean> inTransaction = new ArrayList<>();

        @Override
        public void publishEvent(Object event) {
            events.add(event);
            inTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
        }
    }

    @Override
    protected Object doGetTransaction() {
        return new Object();
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
        // nothing to open
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
        // nothing to commit
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
        // nothing to roll back
    }
}
