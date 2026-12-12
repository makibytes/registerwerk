package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.PurposePolicy;

import java.util.ArrayList;
import java.util.List;

/** Judges a {@link CryptoPolicy}: what must stop start-up, and what is only worth a warning. */
final class CryptoPolicyValidator {

    enum Severity { ERROR, WARNING }

    record Finding(Severity severity, CryptoPurpose purpose, String message) {
        @Override
        public String toString() {
            return purpose.id() + ": " + message;
        }
    }

    private CryptoPolicyValidator() {
    }

    static List<Finding> validate(CryptoPolicy policy, boolean production) {
        List<Finding> findings = new ArrayList<>();
        for (CryptoPurpose purpose : CryptoPurpose.values()) {
            PurposePolicy p = policy.purpose(purpose);
            for (AlgorithmId algorithm : p.produce()) {
                AlgorithmState state = policy.state(algorithm);
                if (state == AlgorithmState.BROKEN && purpose.algorithmDictatedByChain()) {
                    // Refusing to start would take the emergency switch away: no setting can replace the algorithm.
                    findings.add(new Finding(Severity.WARNING, purpose, "the chain dictates " + algorithm
                            + ", which is declared BROKEN: signing with it is refused unless a break-glass window is open"));
                } else if (state == AlgorithmState.BROKEN) {
                    findings.add(new Finding(Severity.ERROR, purpose, "new artefacts would be made with " + algorithm
                            + ", which is declared BROKEN; change registerwerk.crypto.purposes." + purpose.id()
                            + ".produce"));
                } else if (state == AlgorithmState.DEPRECATED) {
                    findings.add(new Finding(Severity.WARNING, purpose, "new artefacts are made with " + algorithm
                            + ", which is DEPRECATED"));
                }
            }
            if (purpose.kind() == AlgorithmId.Kind.SIGNATURE) {
                signatureFindings(policy, production, purpose, p, findings);
            }
        }
        return List.copyOf(findings);
    }

    private static void signatureFindings(CryptoPolicy policy, boolean production, CryptoPurpose purpose,
                                          PurposePolicy p, List<Finding> findings) {
        long unbrokenPq = p.produce().stream()
                .filter(AlgorithmId::quantumResistant)
                .filter(a -> policy.state(a) != AlgorithmState.BROKEN)
                .count();
        if (unbrokenPq < p.minUnbrokenPostQuantumLegs()) {
            findings.add(new Finding(Severity.ERROR, purpose, "the produce suite " + p.produce() + " has " + unbrokenPq
                    + " unbroken quantum-resistant leg(s) but min-unbroken-pq-legs is "
                    + p.minUnbrokenPostQuantumLegs() + ", so nothing it signs could count as evidence"));
        }
        if (production && purpose.postQuantumRequiredInProduction()) {
            if (unbrokenPq < 1) {
                findings.add(new Finding(Severity.ERROR, purpose, "production mode requires a quantum-resistant "
                        + "signature leg for long-lived evidence; the produce suite is " + p.produce()));
            }
            if (p.minUnbrokenPostQuantumLegs() < 1) {
                findings.add(new Finding(Severity.ERROR, purpose, "production mode requires "
                        + "min-unbroken-pq-legs of at least 1 for long-lived evidence"));
            }
        }
        for (List<AlgorithmId> suite : p.accept()) {
            long pq = suite.stream().filter(AlgorithmId::quantumResistant).count();
            if (pq < p.minUnbrokenPostQuantumLegs()) {
                findings.add(new Finding(Severity.WARNING, purpose, "the accepted suite " + suite
                        + " can verify but never counts as evidence under min-unbroken-pq-legs="
                        + p.minUnbrokenPostQuantumLegs()));
            }
        }
    }
}
