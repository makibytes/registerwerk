package de.makibytes.registerwerk.corporateactions.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.api.AssetStatus;
import de.makibytes.registerwerk.asset.api.OpenSubscriptionOrdersPort;
import de.makibytes.registerwerk.corporateactions.api.CorporateAction;
import de.makibytes.registerwerk.corporateactions.api.CorporateActionRepository;
import de.makibytes.registerwerk.corporateactions.web.dto.ProposeCorporateActionRequest;
import de.makibytes.registerwerk.deployment.api.AssetBondTerms;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import de.makibytes.registerwerk.deployment.api.AssetCouponPayment;
import de.makibytes.registerwerk.deployment.api.AssetCouponPaymentRepository;
import de.makibytes.registerwerk.deployment.api.BondStatus;
import de.makibytes.registerwerk.deployment.api.CouponStatus;
import de.makibytes.registerwerk.deployment.api.schedule.BusinessDayCalendar;
import de.makibytes.registerwerk.deployment.api.schedule.HolidayCalendar;
import de.makibytes.registerwerk.deployment.api.schedule.Target2Calendar;
import de.makibytes.registerwerk.shared.Money;
import de.makibytes.registerwerk.shared.RegisterClock;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Validates an issuer's {@link ProposeCorporateActionRequest} beyond what bean validation on the
 * record itself can express — per-type required fields already checked there
 * ({@code isRatioShapeValid}), plus the domain-context checks that need a repository lookup
 * (CALL against the bond's own terms). An issuer can propose {@code DIVIDEND}/{@code SPLIT}/{@code CALL} —
 * every other {@link CorporateAction.ActionType} is a "not yet supported" rejection, not a silent
 * fallthrough, so an issuer gets a clear reason rather than a confusing validation failure on unrelated
 * fields. A {@code PARTIAL_REDEMPTION} is the registry's own to propose
 * ({@link #buildPartialRedemption}).
 *
 * <p>Record dates (T3-06): entitlements are fixed as of the end of the record date, so a record
 * date must still be ahead — at least the next TARGET2 business day — when the proposal is made
 * and again when an operator approves it ({@link #requireRecordDateAhead}). A past record date
 * would otherwise be snapshotted from a register that has moved on since. A CALL's record date is
 * the call date minus the bond's record-date offset (business days), like a coupon's.
 */
@Component
class CorporateActionProposalValidator {

    private static final Set<CorporateAction.ActionType> PROPOSABLE_TYPES =
            Set.of(CorporateAction.ActionType.DIVIDEND, CorporateAction.ActionType.SPLIT, CorporateAction.ActionType.CALL);

    /** Actions that repay principal; only one of them can be open on a bond at a time. */
    private static final Set<CorporateAction.ActionType> REPAYING = Set.of(CorporateAction.ActionType.REDEMPTION,
            CorporateAction.ActionType.CALL, CorporateAction.ActionType.PARTIAL_REDEMPTION);
    private static final Set<CorporateAction.Status> DONE = Set.of(CorporateAction.Status.REJECTED,
            CorporateAction.Status.SETTLED, CorporateAction.Status.CLOSED, CorporateAction.Status.CANCELLED);

    private final AssetBondTermsRepository bondTermsRepository;
    private final RegisterClock registerClock;
    private final AssetRepository assetRepository;
    private final AssetCouponPaymentRepository couponRepository;
    private final CorporateActionRepository actionRepository;
    private final OpenSubscriptionOrdersPort subscriptionOrders;

    CorporateActionProposalValidator(AssetBondTermsRepository bondTermsRepository, RegisterClock registerClock,
                                     AssetRepository assetRepository, AssetCouponPaymentRepository couponRepository,
                                     CorporateActionRepository actionRepository,
                                     OpenSubscriptionOrdersPort subscriptionOrders) {
        this.bondTermsRepository = bondTermsRepository;
        this.registerClock = registerClock;
        this.assetRepository = assetRepository;
        this.couponRepository = couponRepository;
        this.actionRepository = actionRepository;
        this.subscriptionOrders = subscriptionOrders;
    }

    /**
     * A partial redemption: {@code amountPerUnit} of the nominal is repaid on a coupon date, so that no interest
     * period is split.
     *
     * @return the action, not yet persisted
     */
    CorporateAction buildPartialRedemption(UUID assetId, LocalDate paymentDate, BigDecimal amountPerUnit,
                                           String notes) {
        CorporateAction action = new CorporateAction();
        action.setAssetId(assetId);
        action.setActionType(CorporateAction.ActionType.PARTIAL_REDEMPTION);
        action.setAnnouncementDate(registerClock.today());
        action.setPaymentDate(paymentDate);
        action.setAmountPerUnit(amountPerUnit);
        action.setNotes(notes);
        AssetBondTerms terms = bondTermsRepository.findById(assetId).orElse(null);
        if (terms != null) {
            BusinessDayCalendar calendar = (terms.getHolidayCalendar() != null
                    ? terms.getHolidayCalendar() : HolidayCalendar.TARGET2).calendar();
            action.setRecordDate(calendar.addBusinessDays(paymentDate, -terms.getRecordDateOffsetBd()));
            action.setCurrency(terms.getCurrencyIso());
        }
        String refusal = partialRedemptionRefusal(action);
        if (refusal == null) {
            refusal = recordDateRefusal(action.getRecordDate(), registerClock.today());
        }
        if (refusal != null) {
            throw new IllegalArgumentException(refusal);
        }
        return action;
    }

    /**
     * Why a partial redemption cannot go ahead, or null if it can. Asked when it is proposed and again when it is
     * approved, because the bond may have moved on in between.
     */
    String partialRedemptionRefusal(CorporateAction action) {
        UUID assetId = action.getAssetId();
        Asset asset = assetRepository.findById(assetId).orElse(null);
        AssetBondTerms terms = bondTermsRepository.findById(assetId).orElse(null);
        if (asset == null || terms == null) {
            return "Only a bond with terms can be partially redeemed.";
        }
        if (asset.getTokenStandard() != null && asset.getTokenStandard().name().startsWith("DAML_BOND_")) {
            return "A Canton bond's face value is fixed in its ledger instrument, so it cannot be partially redeemed.";
        }
        if (asset.getStatus() != AssetStatus.ISSUED || terms.getBondStatus() != BondStatus.ACTIVE) {
            return "Only an issued bond that is still active can be partially redeemed.";
        }
        BigDecimal amount = action.getAmountPerUnit();
        BigDecimal outstanding = terms.getOutstandingNominal();
        if (amount == null || amount.signum() <= 0 || amount.compareTo(outstanding) >= 0) {
            return "The amount per unit must be more than zero and less than the " + plain(outstanding) + " "
                    + terms.getCurrencyIso() + " a unit is still owed.";
        }
        if (amount.stripTrailingZeros().scale() > Money.minorUnits(terms.getCurrencyIso())) {
            return "The amount per unit has more decimal places than " + terms.getCurrencyIso() + " has.";
        }
        LocalDate paymentDate = action.getPaymentDate();
        List<AssetCouponPayment> coupons = couponRepository.findByAssetIdOrderByPeriodNo(assetId);
        boolean onCouponDate = paymentDate != null && coupons.stream().anyMatch(c ->
                c.getCouponStatus() == CouponStatus.SCHEDULED && paymentDate.equals(c.getScheduledDate())
                        && (c.getPeriodEnd() == null || c.getPeriodEnd().isBefore(terms.getMaturityDate())));
        if (!onCouponDate) {
            return "A partial redemption is paid on a coupon date before maturity, so that no interest period is "
                    + "split. " + paymentDate + " is not one.";
        }
        if (coupons.stream().anyMatch(c -> c.getScheduledDate().isAfter(paymentDate)
                && actionRepository.existsByCouponPaymentId(c.getId()))) {
            return "A coupon due after " + paymentDate + " has already been raised on the present nominal.";
        }
        if (actionRepository.findByAssetId(assetId).stream().anyMatch(other -> REPAYING.contains(other.getActionType())
                && !DONE.contains(other.getStatus()) && (action.getId() == null || !action.getId().equals(other.getId())))) {
            return "Another redemption or call of this bond is still open.";
        }
        if (!subscriptionOrders.openOrders(assetId).isEmpty()) {
            return "Subscription orders are still open for this bond; settle, reject or cancel them first.";
        }
        return null;
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    /** The earliest acceptable record date: the next TARGET2 business day after {@code today}. */
    static LocalDate earliestRecordDate(LocalDate today) {
        return Target2Calendar.INSTANCE.addBusinessDays(today, 1);
    }

    /** @return null when acceptable, else the refusal message */
    static String recordDateRefusal(LocalDate recordDate, LocalDate today) {
        LocalDate earliest = earliestRecordDate(today);
        if (recordDate != null && recordDate.isBefore(earliest)) {
            return "Record date " + recordDate + " is not ahead: entitlements are fixed as of the end of the "
                    + "record date, so it must be on or after " + earliest + " (the next business day). "
                    + "Propose the action again with a later record date.";
        }
        return null;
    }

    /** @return a fully-populated (but not yet persisted) {@link CorporateAction} ready for
     *          {@code CorporateActionService.propose} to save. */
    CorporateAction validateAndBuild(UUID assetId, ProposeCorporateActionRequest request) {
        if (!PROPOSABLE_TYPES.contains(request.actionType())) {
            throw new IllegalArgumentException(
                    "ActionType " + request.actionType() + " is not yet supported for issuer proposals "
                            + "(only DIVIDEND, SPLIT, and CALL are) — it remains a system-modelled type with no creation path.");
        }

        CorporateAction action = new CorporateAction();
        action.setAssetId(assetId);
        action.setActionType(request.actionType());
        action.setAnnouncementDate(request.announcementDate() != null ? request.announcementDate() : registerClock.today());
        action.setNotes(request.notes());

        switch (request.actionType()) {
            case DIVIDEND -> validateAndApplyDividend(action, request);
            case SPLIT -> validateAndApplySplit(action, request);
            case CALL -> validateAndApplyCall(assetId, action, request);
            default -> throw new IllegalStateException("Unreachable — checked by PROPOSABLE_TYPES above");
        }
        String refusal = recordDateRefusal(action.getRecordDate(), registerClock.today());
        if (refusal != null) {
            throw new IllegalArgumentException(refusal);
        }
        return action;
    }

    private void validateAndApplyDividend(CorporateAction action, ProposeCorporateActionRequest request) {
        if (request.amountPerUnit() == null || request.amountPerUnit().signum() <= 0) {
            throw new IllegalArgumentException("DIVIDEND requires a positive amountPerUnit");
        }
        if (request.currency() == null || request.currency().isBlank()) {
            throw new IllegalArgumentException("DIVIDEND requires a currency");
        }
        if (request.recordDate() == null || request.paymentDate() == null) {
            throw new IllegalArgumentException("DIVIDEND requires both recordDate and paymentDate");
        }
        if (request.recordDate().isAfter(request.paymentDate())) {
            throw new IllegalArgumentException("recordDate must not be after paymentDate");
        }
        action.setAmountPerUnit(request.amountPerUnit());
        action.setCurrency(request.currency().trim().toUpperCase());
        action.setRecordDate(request.recordDate());
        action.setPaymentDate(request.paymentDate());
    }

    private void validateAndApplySplit(CorporateAction action, ProposeCorporateActionRequest request) {
        // ratioNumerator/ratioDenominator positivity and amount/currency exclusion are already
        // enforced by ProposeCorporateActionRequest.isRatioShapeValid() bean validation.
        if (request.recordDate() == null) {
            throw new IllegalArgumentException("SPLIT requires a recordDate");
        }
        action.setRatioNumerator(request.ratioNumerator());
        action.setRatioDenominator(request.ratioDenominator());
        action.setRecordDate(request.recordDate());
        action.setPaymentDate(request.recordDate());
    }

    private void validateAndApplyCall(UUID assetId, CorporateAction action, ProposeCorporateActionRequest request) {
        AssetBondTerms terms = bondTermsRepository.findById(assetId).orElse(null);
        if (terms == null || !terms.isCallable()) {
            throw new IllegalArgumentException("Asset " + assetId + " has no callable bond terms — CALL cannot be proposed");
        }
        if (!actionRepository.findPendingPartialRedemptions(assetId).isEmpty()) {
            throw new IllegalArgumentException("A partial redemption of this bond is not settled yet, so what a call "
                    + "would repay is open. Propose the call afterwards.");
        }

        LocalDate callDate;
        BigDecimal callPrice;
        if (request.callScheduleIndex() != null) {
            List<Map<String, Object>> schedule = terms.getCallSchedule();
            if (schedule == null || request.callScheduleIndex() >= schedule.size()) {
                throw new IllegalArgumentException("callScheduleIndex " + request.callScheduleIndex()
                        + " is out of range for this bond's call schedule");
            }
            // Never trust client-supplied date/price for a scheduled call — resolve from the
            // bond's own terms, which only an operator (via BondTermsController) can set.
            Map<String, Object> entry = schedule.get(request.callScheduleIndex());
            callDate = LocalDate.parse(String.valueOf(entry.get("callDate")));
            callPrice = new BigDecimal(String.valueOf(entry.get("callPrice")));
            // The schedule's prices are per unit as issued; after partial redemptions they apply in proportion.
            if (!terms.getRepayments().isEmpty()) {
                callPrice = Money.round(callPrice.multiply(terms.getOutstandingNominal())
                        .divide(terms.getFaceValue(), 18, RoundingMode.HALF_UP), terms.getCurrencyIso());
            }
        } else {
            if (request.paymentDate() == null || request.amountPerUnit() == null || request.amountPerUnit().signum() <= 0) {
                throw new IllegalArgumentException(
                        "A CALL not referencing a scheduled callScheduleIndex requires both paymentDate (call date) "
                                + "and a positive amountPerUnit (call price)");
            }
            callDate = request.paymentDate();
            callPrice = request.amountPerUnit();
        }

        if (callDate.isBefore(terms.getIssueDate()) || callDate.isAfter(terms.getMaturityDate())) {
            throw new IllegalArgumentException("Call date " + callDate + " is outside the bond's issue/maturity window");
        }

        BusinessDayCalendar calendar = (terms.getHolidayCalendar() != null
                ? terms.getHolidayCalendar() : HolidayCalendar.TARGET2).calendar();
        action.setRecordDate(calendar.addBusinessDays(callDate, -terms.getRecordDateOffsetBd()));
        action.setPaymentDate(callDate);
        action.setAmountPerUnit(callPrice);
        action.setCurrency(terms.getCurrencyIso());
    }
}
