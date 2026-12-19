package de.makibytes.registerwerk.wallet.api;

import java.util.UUID;

/**
 * Parties on the Canton participant of a chain. Implemented by the blockchain module, which owns the Ledger
 * API client. A Canton operator wallet is such a party: the participant holds its keys, so Registerwerk
 * stores no key material for it.
 */
public interface CantonParties {

    /** Allocates a new party hosted on the chain's participant and returns its party id. */
    String allocate(UUID chainConfigId, String partyIdHint);

    /** Whether the chain's participant hosts {@code partyId} itself. */
    boolean isHosted(UUID chainConfigId, String partyId);
}
