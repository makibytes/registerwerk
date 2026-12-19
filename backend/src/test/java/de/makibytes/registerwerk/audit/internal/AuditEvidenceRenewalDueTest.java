package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static de.makibytes.registerwerk.audit.internal.AuditEvidenceRenewalService.Reason.POLICY;
import static de.makibytes.registerwerk.audit.internal.AuditEvidenceRenewalService.Reason.SCHEDULED;
import static de.makibytes.registerwerk.audit.internal.AuditEvidenceRenewalService.due;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Evidence renewal: when one is due")
class AuditEvidenceRenewalDueTest {

    private static final List<AlgorithmId> SUITE = List.of(AlgorithmId.ED25519, AlgorithmId.ML_DSA_65);
    private static final Duration MONTH = Duration.ofDays(30);
    private static final Instant NOW = Instant.parse("2026-12-08T00:25:00Z");

    private static Optional<AuditEvidenceRenewals.Stored> last(Instant at, String hash, List<AlgorithmId> suite) {
        List<CompositeSignature.Leg> legs = suite.stream()
                .map(a -> new CompositeSignature.Leg(a, "audit-anchor-" + a.id(), new byte[] {1, 2, 3})).toList();
        byte[] sig = new CompositeSignature(CryptoPurpose.AUDIT_ANCHOR, legs).encode();
        return Optional.of(new AuditEvidenceRenewals.Stored(1, at, "SCHEDULED", hash, List.of(), 5L, new byte[48],
                new byte[48], sig, null));
    }

    @Test
    @DisplayName("the first renewal, and one older than the interval, are due as scheduled")
    void scheduled() {
        assertThat(due(Optional.empty(), NOW, MONTH, SUITE, AlgorithmId.SHA_384)).isEqualTo(SCHEDULED);
        assertThat(due(last(NOW.minus(MONTH), "sha384", SUITE), NOW, MONTH, SUITE, AlgorithmId.SHA_384)).isEqualTo(SCHEDULED);
        assertThat(due(last(NOW.minus(Duration.ofDays(29)), "sha384", SUITE), NOW, MONTH, SUITE, AlgorithmId.SHA_384)).isNull();
    }

    @Test
    @DisplayName("a policy that signs anchors with another suite, or hashes with another algorithm, makes one due at once")
    void policyChange() {
        Optional<AuditEvidenceRenewals.Stored> yesterday = last(NOW.minus(Duration.ofDays(1)), "sha384", SUITE);

        assertThat(due(yesterday, NOW, MONTH, List.of(AlgorithmId.ML_DSA_65, AlgorithmId.SLH_DSA_SHA2_128S),
                AlgorithmId.SHA_384)).isEqualTo(POLICY);
        assertThat(due(yesterday, NOW, MONTH, SUITE, AlgorithmId.SHA_512)).isEqualTo(POLICY);
        assertThat(due(yesterday, NOW, MONTH, SUITE, AlgorithmId.SHA_384)).isNull();
    }
}
