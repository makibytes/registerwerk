package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverride;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrideRepository;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrides;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.events.AlgorithmOverrideChangedEvent;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional
class AlgorithmOverrideService implements AlgorithmOverrides {

    private final AlgorithmOverrideRepository repository;
    private final CryptoPolicy policy;
    private final CryptoProperties properties;
    private final ApplicationEventPublisher events;

    AlgorithmOverrideService(AlgorithmOverrideRepository repository, CryptoPolicy policy, CryptoProperties properties,
                             ApplicationEventPublisher events) {
        this.repository = repository;
        this.policy = policy;
        this.properties = properties;
        this.events = events;
    }

    @Override
    public AlgorithmOverride grant(AlgorithmId algorithm, String reason, Integer minutes, UUID actorId,
                                   String actorRole, UUID approverId) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A break-glass override needs a reason");
        }
        if (policy.state(algorithm) != AlgorithmState.BROKEN) {
            throw new InvalidStateTransitionException(algorithm.id() + " is not declared BROKEN: there is nothing to "
                    + "override (it is " + policy.state(algorithm) + ")");
        }
        CryptoProperties.BreakGlass limits = properties.getBreakGlass();
        int wanted = minutes != null ? minutes : limits.getDefaultMinutes();
        if (wanted < 1 || wanted > limits.getMaxMinutes()) {
            throw new IllegalArgumentException("minutes must be between 1 and " + limits.getMaxMinutes()
                    + " (registerwerk.crypto.break-glass.max-minutes)");
        }
        Instant now = Instant.now();
        repository.findByAlgorithmAndRevokedAtIsNull(algorithm.id()).ifPresent(existing -> {
            if (existing.isOpenAt(now)) {
                throw new InvalidStateTransitionException("A break-glass override for " + algorithm.id()
                        + " is already open until " + existing.getExpiresAt() + "; revoke it first");
            }
            // A window that ran out is closed for the record, so that the unique index lets the next one in.
            existing.revoke(actorId, now);
            repository.saveAndFlush(existing);
        });
        AlgorithmOverride saved = repository.saveAndFlush(new AlgorithmOverride(algorithm, reason.strip(), actorId,
                approverId, now.plus(Duration.ofMinutes(wanted))));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("algorithm", algorithm.id());
        details.put("reason", saved.getReason());
        details.put("expiresAt", saved.getExpiresAt().toString());
        events.publishEvent(new AlgorithmOverrideChangedEvent(saved.getId(), "GRANTED", actorId, actorRole, details,
                approverId));
        return saved;
    }

    @Override
    public AlgorithmOverride revoke(UUID id, UUID actorId, String actorRole) {
        AlgorithmOverride override = repository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("AlgorithmOverride", id));
        Instant now = Instant.now();
        if (!override.isOpenAt(now)) {
            throw new InvalidStateTransitionException("The break-glass override for " + override.getAlgorithm()
                    + " is no longer open");
        }
        override.revoke(actorId, now);
        AlgorithmOverride saved = repository.saveAndFlush(override);
        events.publishEvent(new AlgorithmOverrideChangedEvent(saved.getId(), "REVOKED", actorId, actorRole,
                new LinkedHashMap<>(Map.of("algorithm", saved.getAlgorithm())), null));
        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    public List<AlgorithmOverride> open() {
        return repository.findByRevokedAtIsNullAndExpiresAtAfterOrderByGrantedAtDesc(Instant.now());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AlgorithmOverride> openFor(AlgorithmId algorithm) {
        Instant now = Instant.now();
        return repository.findByAlgorithmAndRevokedAtIsNull(algorithm.id()).filter(o -> o.isOpenAt(now));
    }

    @Override
    @Transactional(readOnly = true)
    public List<AlgorithmOverride> history() {
        return repository.findTop50ByOrderByGrantedAtDesc();
    }
}
