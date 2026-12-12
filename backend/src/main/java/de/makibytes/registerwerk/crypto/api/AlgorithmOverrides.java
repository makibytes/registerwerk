package de.makibytes.registerwerk.crypto.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Break-glass windows for algorithms declared BROKEN. While one is open, {@link AlgorithmUseGate} lets signatures of
 * that algorithm through, so that protective operations (freezing, pausing) stay possible while the algorithm is
 * distrusted. Callers are responsible for step-up and the second approver.
 */
public interface AlgorithmOverrides {

    /**
     * Opens a window for an algorithm that is currently BROKEN.
     *
     * @param minutes how long the window stays open; null takes {@code registerwerk.crypto.break-glass.default-minutes}.
     *                Capped by {@code max-minutes}: a longer request is refused, not shortened.
     * @throws de.makibytes.registerwerk.shared.InvalidStateTransitionException if the algorithm is not BROKEN, or a
     *         window for it is already open
     */
    AlgorithmOverride grant(AlgorithmId algorithm, String reason, Integer minutes, UUID actorId, String actorRole,
                            UUID approverId);

    /** Closes a window early. */
    AlgorithmOverride revoke(UUID id, UUID actorId, String actorRole);

    /** The windows that are open now. */
    List<AlgorithmOverride> open();

    Optional<AlgorithmOverride> openFor(AlgorithmId algorithm);

    /** The latest windows, open or not, newest first. */
    List<AlgorithmOverride> history();
}
