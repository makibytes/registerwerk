package de.makibytes.registerwerk.crypto.api;

import de.makibytes.registerwerk.shared.InvalidStateTransitionException;

/**
 * An operation needed an algorithm the operator declared {@link AlgorithmState#BROKEN}. It is a conflict (HTTP 409),
 * not a fault: nothing is wrong with the request, the registry has stopped trusting the algorithm.
 */
public class AlgorithmBrokenException extends InvalidStateTransitionException {

    private final AlgorithmId algorithm;

    public AlgorithmBrokenException(AlgorithmId algorithm, String use) {
        super(algorithm.id() + " is declared BROKEN, so " + use + " is refused. A registry administrator can open a "
                + "time-limited break-glass override with a second approver "
                + "(POST /api/v1/admin/crypto/algorithm-overrides), for example to freeze or pause tokens.");
        this.algorithm = algorithm;
    }

    public AlgorithmId algorithm() {
        return algorithm;
    }
}
