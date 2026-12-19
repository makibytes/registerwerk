package de.makibytes.registerwerk.connection.api;

import java.util.UUID;

/**
 * Whether an issuer and an investor have agreed to do business on the primary market. Fails closed: anything but an
 * accepted connection between two active entities is "no".
 */
public interface ConnectionGate {

    boolean isAccepted(UUID issuerEntityId, UUID investorEntityId);
}
