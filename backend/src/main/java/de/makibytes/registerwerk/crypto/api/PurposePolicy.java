package de.makibytes.registerwerk.crypto.api;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The algorithms for one purpose.
 *
 * <p>A <em>suite</em> is the set of algorithms that together protect one artefact: one for a digest, MAC or cipher;
 * for a signature one or more, all of which must verify (a composite). {@code produce} is the suite new artefacts are
 * made with; {@code accept} lists every suite a verifier takes, so data written under yesterday's policy keeps
 * verifying after the policy moves on.
 *
 * @param minUnbrokenPostQuantumLegs signatures only: how many quantum-resistant legs that are not {@code BROKEN} a
 *                                   signature needs to count as evidence
 */
public record PurposePolicy(CryptoPurpose purpose, List<AlgorithmId> produce, List<List<AlgorithmId>> accept,
                            int minUnbrokenPostQuantumLegs) {

    public static final int MAX_LEGS = 8;

    public PurposePolicy {
        produce = List.copyOf(produce);
        accept = accept.stream().map(List::copyOf).toList();
        validateSuite(purpose, produce, "produce");
        if (accept.isEmpty()) {
            throw new IllegalArgumentException(purpose + ": accept must list at least one suite");
        }
        for (List<AlgorithmId> suite : accept) {
            validateSuite(purpose, suite, "accept");
        }
        final List<AlgorithmId> producedSuite = produce;
        if (accept.stream().noneMatch(suite -> sameSet(suite, producedSuite))) {
            throw new IllegalArgumentException(purpose + ": the produce suite " + produce
                    + " must also be an accepted suite, or new artefacts would not verify");
        }
        if (minUnbrokenPostQuantumLegs < 0) {
            throw new IllegalArgumentException(purpose + ": min-unbroken-pq-legs must not be negative");
        }
        if (purpose.kind() != AlgorithmId.Kind.SIGNATURE && minUnbrokenPostQuantumLegs != 0) {
            throw new IllegalArgumentException(purpose + ": min-unbroken-pq-legs applies to signatures only");
        }
    }

    private static void validateSuite(CryptoPurpose purpose, List<AlgorithmId> suite, String what) {
        if (suite.isEmpty() || suite.size() > MAX_LEGS) {
            throw new IllegalArgumentException(purpose + ": " + what + " needs 1 to " + MAX_LEGS + " algorithms");
        }
        if (new HashSet<>(suite).size() != suite.size()) {
            throw new IllegalArgumentException(purpose + ": " + what + " lists an algorithm twice: " + suite);
        }
        for (AlgorithmId algorithm : suite) {
            if (algorithm.kind() != purpose.kind()) {
                throw new IllegalArgumentException(purpose + " needs " + purpose.kind() + " algorithms, but "
                        + what + " names " + algorithm + " (" + algorithm.kind() + ")");
            }
        }
        if (purpose.kind() != AlgorithmId.Kind.SIGNATURE && suite.size() != 1) {
            throw new IllegalArgumentException(purpose + ": " + what + " takes exactly one " + purpose.kind()
                    + " algorithm per suite, got " + suite);
        }
    }

    /** True when {@code suite} is one of the accepted suites, whatever the order. */
    public boolean accepts(List<AlgorithmId> suite) {
        return accept.stream().anyMatch(candidate -> sameSet(candidate, suite));
    }

    private static boolean sameSet(List<AlgorithmId> a, List<AlgorithmId> b) {
        Set<AlgorithmId> left = new HashSet<>(a);
        return left.size() == a.size() && b.size() == a.size() && left.equals(new HashSet<>(b));
    }
}
