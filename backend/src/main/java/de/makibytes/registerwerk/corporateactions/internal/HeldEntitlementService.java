package de.makibytes.registerwerk.corporateactions.internal;

import de.makibytes.registerwerk.asset.events.HeldRedemptionPaidEvent;
import de.makibytes.registerwerk.corporateactions.api.CorporateAction;
import de.makibytes.registerwerk.corporateactions.api.CorporateActionEntry;
import de.makibytes.registerwerk.corporateactions.api.CorporateActionEntryRepository;
import de.makibytes.registerwerk.corporateactions.api.CorporateActionHeldEntitlementPaidEvent;
import de.makibytes.registerwerk.corporateactions.api.CorporateActionRepository;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.kyc.api.PartyEligibilityGate;
import de.makibytes.registerwerk.shared.ComplianceGateException;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Pays an entitlement that settlement held back because the holder failed the party-eligibility gate
 * ({@link CorporateActionEntry.PayoutStatus#HELD_BLOCKED}), once the holder passes it again. The amount is the one
 * computed at the record date and covered by both sign-offs; the operator records the payment they made.
 * Nominee-pool entitlements ({@code HELD_LOOK_THROUGH}) are not handled here: who is entitled is still open.
 */
@Service
public class HeldEntitlementService {

    /** One unpaid held entitlement; {@code stillBlockedBy} is empty when it can be paid now. */
    public record HeldEntitlement(UUID entryId, UUID corporateActionId, CorporateAction.ActionType actionType,
                                  UUID investorId, String investorName, String walletAddress, BigDecimal amount,
                                  String currency, String heldReason, List<String> stillBlockedBy) {
    }

    private final CorporateActionRepository actions;
    private final CorporateActionEntryRepository entries;
    private final PartyEligibilityGate partyGate;
    private final RegisterFreshnessGate registerGate;
    private final LegalEntityRepository entities;
    private final ApplicationEventPublisher events;

    HeldEntitlementService(CorporateActionRepository actions, CorporateActionEntryRepository entries,
                           PartyEligibilityGate partyGate, RegisterFreshnessGate registerGate,
                           LegalEntityRepository entities, ApplicationEventPublisher events) {
        this.actions = actions;
        this.entries = entries;
        this.partyGate = partyGate;
        this.registerGate = registerGate;
        this.entities = entities;
        this.events = events;
    }

    /** The asset's held entitlements that are still unpaid, on settled actions. */
    @Transactional(readOnly = true)
    public List<HeldEntitlement> heldFor(UUID assetId) {
        List<HeldEntitlement> held = new ArrayList<>();
        for (CorporateAction action : actions.findByAssetIdAndStatus(assetId, CorporateAction.Status.SETTLED)) {
            for (CorporateActionEntry entry : entries.findByCorporateActionId(action.getId())) {
                if (!isUnpaidHold(entry)) {
                    continue;
                }
                held.add(new HeldEntitlement(entry.getId(), action.getId(), action.getActionType(),
                        entry.getInvestorId(), nameOf(entry.getInvestorId()), entry.getWalletAddress(),
                        entry.getEntitlementAmount(), action.getCurrency(), entry.getHeldReason(),
                        partyGate.check(entry.getInvestorId(), entry.getWalletAddress())));
            }
        }
        return held;
    }

    /** Records that the held entitlement has been paid. Refused while the holder still fails the gate. */
    @Transactional
    public void recordPayment(UUID corporateActionId, UUID entryId, String reference, UUID actorId, String actorRole) {
        CorporateAction action = actions.findById(corporateActionId)
                .orElseThrow(() -> new EntityNotFoundException("CorporateAction", corporateActionId));
        CorporateActionEntry entry = entries.findByIdForUpdate(entryId)
                .filter(e -> corporateActionId.equals(e.getCorporateActionId()))
                .orElseThrow(() -> new EntityNotFoundException("CorporateActionEntry", entryId));
        if (action.getStatus() != CorporateAction.Status.SETTLED) {
            throw new InvalidStateTransitionException("Corporate action " + corporateActionId + " is "
                    + action.getStatus() + ": a held entitlement is paid after the action has settled.");
        }
        if (!isUnpaidHold(entry)) {
            throw new InvalidStateTransitionException("Entry " + entryId + " is not an unpaid held entitlement.");
        }
        registerGate.requireRegisterOpen(action.getAssetId(), "Held entitlement payment");
        List<String> blockers = partyGate.check(entry.getInvestorId(), entry.getWalletAddress());
        if (!blockers.isEmpty()) {
            throw new ComplianceGateException("The holder still cannot be paid: the entity "
                    + String.join("; ", blockers));
        }

        String heldReason = entry.getHeldReason();
        entry.setPayoutStatus(CorporateActionEntry.PayoutStatus.PAYABLE);
        entry.setHeldReason(null);
        entry.setSettlementTxHash(reference);
        entry.setSettledAt(Instant.now());
        entries.save(entry);

        events.publishEvent(new CorporateActionHeldEntitlementPaidEvent(corporateActionId, entryId,
                entry.getInvestorId(), entry.getWalletAddress(), entry.getEntitlementAmount(), heldReason, reference,
                actorId, actorRole));
        if (action.getActionType() == CorporateAction.ActionType.REDEMPTION
                || action.getActionType() == CorporateAction.ActionType.CALL) {
            events.publishEvent(new HeldRedemptionPaidEvent(action.getAssetId(), entry.getWalletAddress(),
                    entry.getNominalAtRecord(), actorId, actorRole));
        }
    }

    private static boolean isUnpaidHold(CorporateActionEntry entry) {
        return entry.getPayoutStatus() == CorporateActionEntry.PayoutStatus.HELD_BLOCKED && entry.getSettledAt() == null
                && entry.getEntitlementAmount() != null && entry.getEntitlementAmount().signum() != 0;
    }

    private String nameOf(UUID entityId) {
        return entityId == null ? null
                : entities.findById(entityId).map(e -> e.getCurrentName()).orElse(null);
    }
}
