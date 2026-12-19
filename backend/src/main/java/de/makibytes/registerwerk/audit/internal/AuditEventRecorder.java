package de.makibytes.registerwerk.audit.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;


/**
 * Persists audit entries. {@code @ApplicationModuleListener} = async + after-commit + REQUIRES_NEW;
 * a failure leaves the event publication incomplete, which {@code AuditResubmissionJob} retries
 * periodically (and dead-letters after repeated failures). Time and security context come from
 * {@link AuditRecord}, fixed at publish by {@link AuditEventCapture}.
 */
@Component
class AuditEventRecorder {

    private static final Logger log = LoggerFactory.getLogger(AuditEventRecorder.class);

    private final AuditEventRepository repository;
    private final AuditChainAppender chainAppender;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final io.micrometer.core.instrument.Counter duplicates;

    AuditEventRecorder(AuditEventRepository repository, AuditChainAppender chainAppender,
                       org.springframework.jdbc.core.JdbcTemplate jdbc,
                       io.micrometer.core.instrument.MeterRegistry registry) {
        this.jdbc = jdbc;
        this.duplicates = io.micrometer.core.instrument.Counter.builder("registerwerk_audit_duplicate_suppressed_total")
                .description("Audit records skipped because their recordId was already appended").register(registry);
        this.repository = repository;
        this.chainAppender = chainAppender;
    }

    @ApplicationModuleListener
    void on(AuditRecord record) {
        // 7A-05: claim the record id BEFORE the append, in this transaction. The chain-tip row lock
        // serialises appends, and a rollback undoes both. A record without an id cannot be de-duplicated.
        if (record.recordId() != null) {
            int claimed = jdbc.update(
                    "INSERT INTO audit_event_record_id (record_id) VALUES (?) ON CONFLICT (record_id) DO NOTHING",
                    record.recordId());
            if (claimed == 0) {
                duplicates.increment();
                log.info("Audit record {} already appended; duplicate delivery suppressed (type={})",
                        record.recordId(), record.eventType());
                return;
            }
        }
        AuditEvent ae = AuditEvent.fromRecord(record);
        chainAppender.append(ae);
        repository.save(ae);
        if (record.recordId() != null && ae.getSequenceNo() != null) {
            jdbc.update("UPDATE audit_event_record_id SET sequence_no = ? WHERE record_id = ?",
                    ae.getSequenceNo(), record.recordId());
        }
        log.debug("Recorded audit event: type={}, subject={}/{}, seq={}",
                ae.getEventType(), ae.getSubjectType(), ae.getSubjectId(), ae.getSequenceNo());
    }
}
