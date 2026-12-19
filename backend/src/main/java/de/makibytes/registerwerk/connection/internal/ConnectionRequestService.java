package de.makibytes.registerwerk.connection.internal;

import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.connection.api.ConnectionGate;
import de.makibytes.registerwerk.connection.events.ConnectionRequestEvent;
import de.makibytes.registerwerk.customer.api.EntityStatus;
import de.makibytes.registerwerk.customer.api.EntityType;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The connection between an issuer and an investor:
 * {@code REQUESTED -> ACCEPTED | DECLINED | WITHDRAWN}, {@code ACCEPTED -> REVOKED}. Both sides stay single legal
 * entities with their own accounts; a connection only records that they agreed to deal with each other.
 */
@Service
public class ConnectionRequestService implements ConnectionGate {

    private static final List<ConnectionStatus> OPEN = List.of(ConnectionStatus.REQUESTED, ConnectionStatus.ACCEPTED);
    private static final List<ConnectionStatus> REFUSED = List.of(ConnectionStatus.DECLINED, ConnectionStatus.REVOKED);
    private static final String NOT_FOUND = "No investor was found for that identifier.";

    private final ConnectionRequestRepository requests;
    private final ConnectionLookupLimiter lookups;
    private final LegalEntityRepository entities;
    private final AppUserRepository users;
    private final ApplicationEventPublisher events;
    private final Duration cooldown;

    ConnectionRequestService(ConnectionRequestRepository requests, ConnectionLookupLimiter lookups,
                             LegalEntityRepository entities, AppUserRepository users,
                             ApplicationEventPublisher events,
                             @Value("${registerwerk.connection.cooldown-days:30}") long cooldownDays) {
        this.requests = requests;
        this.lookups = lookups;
        this.entities = entities;
        this.users = users;
        this.events = events;
        this.cooldown = Duration.ofDays(cooldownDays);
    }

    /** What the other side of a connection may see of an entity. */
    public record Party(UUID entityId, String entityNumber, String name) {
        static Party of(LegalEntity entity) {
            return new Party(entity.getId(), entity.getEntityNumber(), entity.getCurrentName());
        }
    }

    public record Connection(ConnectionRequest request, Party requester, Party target) {}

    /**
     * Finds an investor by exactly one identifier. "No such investor" and "not an investor that can be asked" answer
     * the same way. Deliberately not transactional, see {@link ConnectionLookupLimiter#count}.
     */
    public Party lookup(UUID requesterEntityId, String entityNumber, String email) {
        requireActive(requesterEntityId, EntityType.ISSUER);
        boolean byNumber = entityNumber != null && !entityNumber.isBlank();
        boolean byEmail = email != null && !email.isBlank();
        if (byNumber == byEmail) {
            throw new IllegalArgumentException("Give either the entity number or a registered e-mail address.");
        }
        lookups.count(requesterEntityId);
        Optional<LegalEntity> found = byNumber
                ? entities.findByEntityNumber(entityNumber.trim())
                : users.findByEmailIgnoreCase(email.trim())
                        .filter(AppUser::isEnabled)
                        .map(AppUser::getLegalEntityId)
                        .flatMap(entities::findById);
        LegalEntity target = found.filter(e -> isActive(e, EntityType.INVESTOR))
                .orElseThrow(() -> new EntityNotFoundException(NOT_FOUND));
        lookups.remember(requesterEntityId, target.getId());
        return Party.of(target);
    }

    @Transactional
    public Connection request(UUID requesterEntityId, UUID targetEntityId, UUID actorId, String actorRole) {
        requireActive(requesterEntityId, EntityType.ISSUER);
        if (!lookups.wasFound(requesterEntityId, targetEntityId)
                || entities.findById(targetEntityId).filter(e -> isActive(e, EntityType.INVESTOR)).isEmpty()) {
            throw new EntityNotFoundException(NOT_FOUND);
        }
        if (requests.existsByRequesterEntityIdAndTargetEntityIdAndStatusIn(requesterEntityId, targetEntityId, OPEN)) {
            throw new InvalidStateTransitionException("A connection with this investor is already requested or accepted.");
        }
        requests.findFirstByRequesterEntityIdAndTargetEntityIdAndStatusInAndDecidedByEntityIdAndDecidedAtAfterOrderByDecidedAtDesc(
                        requesterEntityId, targetEntityId, REFUSED, targetEntityId, Instant.now().minus(cooldown))
                .ifPresent(refused -> {
                    throw new InvalidStateTransitionException("This investor turned the connection down. It can be asked "
                            + "again from " + refused.getDecidedAt().plus(cooldown).atZone(ZoneOffset.UTC).toLocalDate() + ".");
                });
        ConnectionRequest saved = requests.saveAndFlush(
                new ConnectionRequest(requesterEntityId, targetEntityId, actorId));
        publish(saved, actorId, actorRole);
        return withParties(saved);
    }

    @Transactional
    public Connection accept(UUID id, UUID entityId, UUID actorId, String actorRole) {
        ConnectionRequest request = asTarget(id, entityId);
        requireActive(entityId, EntityType.INVESTOR);
        return decide(request, ConnectionStatus.REQUESTED, ConnectionStatus.ACCEPTED, entityId, actorId, actorRole);
    }

    @Transactional
    public Connection decline(UUID id, UUID entityId, UUID actorId, String actorRole) {
        return decide(asTarget(id, entityId), ConnectionStatus.REQUESTED, ConnectionStatus.DECLINED,
                entityId, actorId, actorRole);
    }

    @Transactional
    public Connection withdraw(UUID id, UUID entityId, UUID actorId, String actorRole) {
        ConnectionRequest request = get(id);
        if (!request.getRequesterEntityId().equals(entityId)) {
            throw notFound(id);
        }
        return decide(request, ConnectionStatus.REQUESTED, ConnectionStatus.WITHDRAWN, entityId, actorId, actorRole);
    }

    @Transactional
    public Connection revoke(UUID id, UUID entityId, UUID actorId, String actorRole) {
        ConnectionRequest request = get(id);
        if (!request.getRequesterEntityId().equals(entityId) && !request.getTargetEntityId().equals(entityId)) {
            throw notFound(id);
        }
        return decide(request, ConnectionStatus.ACCEPTED, ConnectionStatus.REVOKED, entityId, actorId, actorRole);
    }

    @Transactional(readOnly = true)
    public List<Connection> outgoing(UUID entityId) {
        return withParties(requests.findByRequesterEntityIdOrderByRequestedAtDesc(entityId));
    }

    @Transactional(readOnly = true)
    public List<Connection> incoming(UUID entityId) {
        return withParties(requests.findByTargetEntityIdOrderByRequestedAtDesc(entityId));
    }

    @Transactional(readOnly = true)
    public Page<Connection> all(Pageable pageable) {
        Page<ConnectionRequest> page = requests.findAllByOrderByRequestedAtDesc(pageable);
        Map<UUID, Party> parties = parties(page.getContent());
        return page.map(r -> connection(r, parties));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isAccepted(UUID issuerEntityId, UUID investorEntityId) {
        if (issuerEntityId == null || investorEntityId == null) {
            return false;
        }
        return requests.existsByRequesterEntityIdAndTargetEntityIdAndStatusIn(
                        issuerEntityId, investorEntityId, List.of(ConnectionStatus.ACCEPTED))
                && entities.findById(issuerEntityId).filter(e -> isActive(e, EntityType.ISSUER)).isPresent()
                && entities.findById(investorEntityId).filter(e -> isActive(e, EntityType.INVESTOR)).isPresent();
    }

    private static boolean isActive(LegalEntity entity, EntityType type) {
        return entity.getType() == type && entity.getStatus() == EntityStatus.ACTIVE;
    }

    private void requireActive(UUID entityId, EntityType type) {
        if (entityId == null || entities.findById(entityId).filter(e -> isActive(e, type)).isEmpty()) {
            throw new AccessDeniedException("Only an active " + type.name().toLowerCase(java.util.Locale.ROOT)
                    + " can do this.");
        }
    }

    private ConnectionRequest get(UUID id) {
        return requests.findById(id).orElseThrow(() -> notFound(id));
    }

    private ConnectionRequest asTarget(UUID id, UUID entityId) {
        ConnectionRequest request = get(id);
        if (!request.getTargetEntityId().equals(entityId)) {
            throw notFound(id);
        }
        return request;
    }

    /** Somebody else's request answers like one that does not exist. */
    private static EntityNotFoundException notFound(UUID id) {
        return new EntityNotFoundException("ConnectionRequest", id);
    }

    private Connection decide(ConnectionRequest request, ConnectionStatus from, ConnectionStatus to,
                              UUID entityId, UUID actorId, String actorRole) {
        if (request.getStatus() != from) {
            throw new InvalidStateTransitionException(
                    "A " + request.getStatus() + " connection cannot become " + to + ".");
        }
        request.decide(to, actorId, entityId);
        ConnectionRequest saved = requests.saveAndFlush(request);
        publish(saved, actorId, actorRole);
        return withParties(saved);
    }

    private void publish(ConnectionRequest request, UUID actorId, String actorRole) {
        events.publishEvent(new ConnectionRequestEvent(request.getId(), request.getStatus().name(), actorId, actorRole,
                Map.of("requesterEntityId", request.getRequesterEntityId(),
                        "targetEntityId", request.getTargetEntityId())));
    }

    private Connection withParties(ConnectionRequest request) {
        return connection(request, parties(List.of(request)));
    }

    private List<Connection> withParties(List<ConnectionRequest> found) {
        Map<UUID, Party> parties = parties(found);
        return found.stream().map(r -> connection(r, parties)).toList();
    }

    private Map<UUID, Party> parties(Collection<ConnectionRequest> found) {
        List<UUID> ids = found.stream()
                .flatMap(r -> Stream.of(r.getRequesterEntityId(), r.getTargetEntityId())).distinct().toList();
        return entities.findAllById(ids).stream().map(Party::of)
                .collect(Collectors.toMap(Party::entityId, Function.identity()));
    }

    private static Connection connection(ConnectionRequest request, Map<UUID, Party> parties) {
        return new Connection(request, parties.get(request.getRequesterEntityId()),
                parties.get(request.getTargetEntityId()));
    }
}
