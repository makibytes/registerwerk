package de.makibytes.registerwerk.connection.web.dto;

import de.makibytes.registerwerk.connection.internal.ConnectionRequestService.Connection;
import de.makibytes.registerwerk.connection.internal.ConnectionRequestService.Party;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class ConnectionDtos {

    private ConnectionDtos() {
    }

    /** Exactly one of the two. A request body rather than a query string, so that addresses stay out of access logs. */
    public record LookupRequest(@Size(max = 30) String entityNumber, @Size(max = 320) String email) {}

    public record CreateRequest(@NotNull UUID targetEntityId) {}

    public record SidesResponse(boolean canRequest, boolean canAnswer) {}

    /** All that one side learns about the other. */
    public record PartyResponse(UUID entityId, String entityNumber, String name) {
        public static PartyResponse from(Party party) {
            return new PartyResponse(party.entityId(), party.entityNumber(), party.name());
        }
    }

    public record ConnectionResponse(UUID id, String status, PartyResponse requester, PartyResponse target,
                                     Instant requestedAt, Instant decidedAt) {
        public static ConnectionResponse from(Connection connection) {
            return new ConnectionResponse(connection.request().getId(), connection.request().getStatus().name(),
                    PartyResponse.from(connection.requester()), PartyResponse.from(connection.target()),
                    connection.request().getRequestedAt(), connection.request().getDecidedAt());
        }
    }
}
