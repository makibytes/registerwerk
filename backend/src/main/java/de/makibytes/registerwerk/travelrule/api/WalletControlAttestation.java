package de.makibytes.registerwerk.travelrule.api;

import java.util.UUID;

/**
 * Records that the operator has verified a holder controls a self-hosted wallet (TFR Art. 14(5)) from evidence gathered
 * elsewhere, so a later transfer to that wallet is not refused for lack of it.
 */
public interface WalletControlAttestation {

    /** @param approverId the second approver; an attestation is refused without one */
    void attestControl(UUID legalEntityId, String wallet, String evidenceNote, UUID actorId, String actorRole,
                       UUID approverId);
}
