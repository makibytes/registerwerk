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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isA;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Paying an entitlement that settlement held back")
class HeldEntitlementServiceTest {

    private final CorporateActionRepository actions = mock(CorporateActionRepository.class);
    private final CorporateActionEntryRepository entries = mock(CorporateActionEntryRepository.class);
    private final PartyEligibilityGate partyGate = mock(PartyEligibilityGate.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final HeldEntitlementService service = new HeldEntitlementService(actions, entries, partyGate,
            mock(RegisterFreshnessGate.class), mock(LegalEntityRepository.class), events);

    private final UUID actor = UUID.randomUUID();
    private CorporateAction action;
    private CorporateActionEntry entry;

    @BeforeEach
    void setUp() {
        action = new CorporateAction();
        ReflectionTestUtils.setField(action, "id", UUID.randomUUID());
        action.setAssetId(UUID.randomUUID());
        action.setActionType(CorporateAction.ActionType.COUPON);
        action.setStatus(CorporateAction.Status.SETTLED);
        action.setCurrency("EUR");
        entry = entry(CorporateActionEntry.PayoutStatus.HELD_BLOCKED);
        when(actions.findById(action.getId())).thenReturn(Optional.of(action));
        when(actions.findByAssetIdAndStatus(action.getAssetId(), CorporateAction.Status.SETTLED))
                .thenReturn(List.of(action));
    }

    private CorporateActionEntry entry(CorporateActionEntry.PayoutStatus status) {
        CorporateActionEntry e = new CorporateActionEntry();
        ReflectionTestUtils.setField(e, "id", UUID.randomUUID());
        e.setCorporateActionId(action.getId());
        e.setInvestorId(UUID.randomUUID());
        e.setWalletAddress("0xlate");
        e.setNominalAtRecord(new BigDecimal("100"));
        e.setEntitlementAmount(new BigDecimal("45.00"));
        e.setPayoutStatus(status);
        e.setHeldReason("the entity has no approved KYC");
        when(entries.findByIdForUpdate(e.getId())).thenReturn(Optional.of(e));
        return e;
    }

    private void pay(CorporateActionEntry target) {
        service.recordPayment(action.getId(), target.getId(), "SEPA-2026-12-0001", actor, "REGISTRY_ADMIN");
    }

    @Test
    @DisplayName("lists the unpaid holds with what still blocks each of them; nominee pools and paid entries are left out")
    void listsUnpaidHolds() {
        CorporateActionEntry pool = entry(CorporateActionEntry.PayoutStatus.HELD_LOOK_THROUGH);
        CorporateActionEntry paid = entry(CorporateActionEntry.PayoutStatus.PAYABLE);
        when(entries.findByCorporateActionId(action.getId())).thenReturn(List.of(entry, pool, paid));
        when(partyGate.check(entry.getInvestorId(), "0xlate")).thenReturn(List.of("has an active Sperrvermerk"));

        List<HeldEntitlementService.HeldEntitlement> held = service.heldFor(action.getAssetId());

        assertThat(held).singleElement().satisfies(h -> {
            assertThat(h.entryId()).isEqualTo(entry.getId());
            assertThat(h.amount()).isEqualByComparingTo("45.00");
            assertThat(h.stillBlockedBy()).containsExactly("has an active Sperrvermerk");
        });
    }

    @Test
    @DisplayName("refused while the holder still fails the eligibility gate")
    void refusesAStillBlockedHolder() {
        when(partyGate.check(entry.getInvestorId(), "0xlate")).thenReturn(List.of("has no approved KYC"));

        assertThatThrownBy(() -> pay(entry))
                .isInstanceOf(ComplianceGateException.class).hasMessageContaining("has no approved KYC");

        assertThat(entry.getSettledAt()).isNull();
        verify(entries, never()).save(any());
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("records the payment on the entry and audits it, keeping the reason it had been held")
    void recordsThePayment() {
        pay(entry);

        assertThat(entry.getPayoutStatus()).isEqualTo(CorporateActionEntry.PayoutStatus.PAYABLE);
        assertThat(entry.getSettledAt()).isNotNull();
        assertThat(entry.getSettlementTxHash()).isEqualTo("SEPA-2026-12-0001");
        assertThat(entry.getHeldReason()).isNull();
        var audited = org.mockito.ArgumentCaptor.forClass(CorporateActionHeldEntitlementPaidEvent.class);
        verify(events).publishEvent(audited.capture());
        assertThat(audited.getValue().heldReason()).isEqualTo("the entity has no approved KYC");
        verify(events, never()).publishEvent(isA(HeldRedemptionPaidEvent.class));
    }

    @Test
    @DisplayName("a redemption payment also hands the units to the asset side to burn")
    void announcesALateRedemptionPayment() {
        action.setActionType(CorporateAction.ActionType.REDEMPTION);

        pay(entry);

        verify(events).publishEvent(new HeldRedemptionPaidEvent(action.getAssetId(), "0xlate", new BigDecimal("100"),
                actor, "REGISTRY_ADMIN"));
    }

    @Test
    @DisplayName("refused unless the action is settled, the entry is its own and it is still an unpaid hold")
    void refusesEverythingElse() {
        action.setStatus(CorporateAction.Status.AWAITING_SETTLEMENT);
        assertThatThrownBy(() -> pay(entry)).isInstanceOf(InvalidStateTransitionException.class);
        action.setStatus(CorporateAction.Status.SETTLED);

        CorporateActionEntry foreign = entry(CorporateActionEntry.PayoutStatus.HELD_BLOCKED);
        foreign.setCorporateActionId(UUID.randomUUID());
        assertThatThrownBy(() -> pay(foreign)).isInstanceOf(EntityNotFoundException.class);

        CorporateActionEntry pool = entry(CorporateActionEntry.PayoutStatus.HELD_LOOK_THROUGH);
        assertThatThrownBy(() -> pay(pool)).isInstanceOf(InvalidStateTransitionException.class);

        pay(entry);
        assertThatThrownBy(() -> pay(entry)).isInstanceOf(InvalidStateTransitionException.class);
    }
}
