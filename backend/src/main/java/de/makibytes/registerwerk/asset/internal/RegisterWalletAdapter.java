package de.makibytes.registerwerk.asset.internal;

import de.makibytes.registerwerk.asset.api.RegisterWalletPort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

/** {@link RegisterWalletPort} on the register's own rules ({@link HolderService}). */
@Component
@Transactional
class RegisterWalletAdapter implements RegisterWalletPort {

    private final HolderService holders;

    RegisterWalletAdapter(HolderService holders) {
        this.holders = holders;
    }

    @Override
    public UUID openSuccessorEntry(UUID assetId, UUID investorId, String newWallet, UUID actorId, String actorRole,
                                   UUID correlationId) {
        return holders.ensureMappingRow(assetId, investorId, newWallet, actorId, actorRole, correlationId).getId();
    }

    @Override
    public void changeWallet(UUID holderId, UUID successorHolderId, String newWallet, BigDecimal nominalAmount,
                             String reference, UUID approverId, UUID actorId, String actorRole, UUID correlationId) {
        holders.changeWallet(holderId, successorHolderId, newWallet, nominalAmount,
                new HolderInstruction(InstructingParty.HOLDER, reference, approverId, null),
                actorId, actorRole, correlationId);
    }

    @Override
    public void closeSuccessorEntry(UUID assetId, UUID successorHolderId, UUID actorId, String actorRole) {
        holders.removeHolder(assetId, successorHolderId, actorId, actorRole);
    }
}
