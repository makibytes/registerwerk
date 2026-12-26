package de.makibytes.registerwerk.corporateactions.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.api.AssetStatus;
import de.makibytes.registerwerk.asset.api.OpenSubscriptionOrdersPort;
import de.makibytes.registerwerk.corporateactions.api.CorporateAction;
import de.makibytes.registerwerk.corporateactions.api.CorporateActionRepository;
import de.makibytes.registerwerk.deployment.api.AssetCouponPayment;
import de.makibytes.registerwerk.deployment.api.AssetCouponPaymentRepository;
import de.makibytes.registerwerk.deployment.api.CouponStatus;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.corporateactions.web.dto.ProposeCorporateActionRequest;
import de.makibytes.registerwerk.deployment.api.AssetBondTerms;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * Covers per-type field validation for issuer proposals — only DIVIDEND/SPLIT/CALL are
 * proposable; CALL's callScheduleIndex resolution is the trickiest path, since it must never
 * trust client-supplied date/price for a scheduled call (only an operator, via BondTermsController,
 * can set the schedule those indices resolve against).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("CorporateActionProposalValidator unit tests")
class CorporateActionProposalValidatorTest {

    @Mock private AssetBondTermsRepository bondTermsRepository;
    @Mock private AssetRepository assetRepository;
    @Mock private AssetCouponPaymentRepository couponRepository;
    @Mock private CorporateActionRepository actionRepository;
    @Mock private OpenSubscriptionOrdersPort subscriptionOrders;

    private CorporateActionProposalValidator validator;

    private static final LocalDate TODAY = LocalDate.of(2025, 1, 15);

    private final UUID assetId = UUID.randomUUID();

    private CorporateActionProposalValidatorTest init() {
        // Pinned to Wed 15 Jan 2025 so the fixed call dates below are still ahead (T3-06 rule).
        validator = new CorporateActionProposalValidator(bondTermsRepository,
                CorporateActionTestSupport.registerClockAt(TODAY), assetRepository, couponRepository,
                actionRepository, subscriptionOrders);
        return this;
    }

    private static ProposeCorporateActionRequest dividendRequest(BigDecimal amountPerUnit, String currency,
                                                                  LocalDate recordDate, LocalDate paymentDate) {
        return new ProposeCorporateActionRequest(CorporateAction.ActionType.DIVIDEND, null, recordDate, paymentDate,
                amountPerUnit, currency, null, null, null, null);
    }

    private static ProposeCorporateActionRequest splitRequest(BigDecimal numerator, BigDecimal denominator, LocalDate recordDate) {
        return new ProposeCorporateActionRequest(CorporateAction.ActionType.SPLIT, null, recordDate, null,
                null, null, numerator, denominator, null, null);
    }

    private static ProposeCorporateActionRequest callRequestByIndex(int index) {
        return new ProposeCorporateActionRequest(CorporateAction.ActionType.CALL, null, null, null,
                null, null, null, null, index, null);
    }

    private static ProposeCorporateActionRequest callRequestByCustomDate(LocalDate callDate, BigDecimal callPrice) {
        return new ProposeCorporateActionRequest(CorporateAction.ActionType.CALL, null, null, callDate,
                callPrice, null, null, null, null, null);
    }

    private AssetBondTerms callableBondTerms(LocalDate issueDate, LocalDate maturityDate) {
        AssetBondTerms terms = new AssetBondTerms();
        terms.setAssetId(assetId);
        terms.setCallable(true);
        terms.setIssueDate(issueDate);
        terms.setMaturityDate(maturityDate);
        terms.setCurrencyIso("EUR");
        return terms;
    }

    @Test
    @DisplayName("rejects every ActionType other than DIVIDEND/SPLIT/CALL")
    void rejectsUnsupportedActionTypes() {
        init();
        for (CorporateAction.ActionType type : List.of(CorporateAction.ActionType.COUPON,
                CorporateAction.ActionType.REVERSE_SPLIT, CorporateAction.ActionType.CONVERSION,
                CorporateAction.ActionType.REDEMPTION, CorporateAction.ActionType.PARTIAL_REDEMPTION,
                CorporateAction.ActionType.CAPITAL_CALL, CorporateAction.ActionType.INTEREST_PAYMENT)) {
            ProposeCorporateActionRequest request = new ProposeCorporateActionRequest(type, null, null, null,
                    null, null, null, null, null, null);
            assertThatThrownBy(() -> validator.validateAndBuild(assetId, request))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("not yet supported");
        }
    }

    @Test
    @DisplayName("DIVIDEND builds a fully-populated action from a valid request")
    void dividend_buildsValidAction() {
        init();
        LocalDate recordDate = LocalDate.now().plusDays(10);
        LocalDate paymentDate = LocalDate.now().plusDays(20);
        ProposeCorporateActionRequest request = dividendRequest(new BigDecimal("1.50"), "eur", recordDate, paymentDate);

        CorporateAction action = validator.validateAndBuild(assetId, request);

        assertThat(action.getAssetId()).isEqualTo(assetId);
        assertThat(action.getActionType()).isEqualTo(CorporateAction.ActionType.DIVIDEND);
        assertThat(action.getAmountPerUnit()).isEqualByComparingTo("1.50");
        assertThat(action.getCurrency()).isEqualTo("EUR");
        assertThat(action.getRecordDate()).isEqualTo(recordDate);
        assertThat(action.getPaymentDate()).isEqualTo(paymentDate);
    }

    @Test
    @DisplayName("DIVIDEND rejects a recordDate after paymentDate")
    void dividend_rejectsRecordDateAfterPaymentDate() {
        init();
        LocalDate paymentDate = LocalDate.now().plusDays(5);
        LocalDate recordDate = paymentDate.plusDays(1);
        ProposeCorporateActionRequest request = dividendRequest(BigDecimal.ONE, "EUR", recordDate, paymentDate);

        assertThatThrownBy(() -> validator.validateAndBuild(assetId, request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recordDate must not be after paymentDate");
    }

    @Test
    @DisplayName("DIVIDEND rejects a non-positive amountPerUnit")
    void dividend_rejectsNonPositiveAmount() {
        init();
        ProposeCorporateActionRequest request = dividendRequest(BigDecimal.ZERO, "EUR",
                LocalDate.now(), LocalDate.now().plusDays(1));

        assertThatThrownBy(() -> validator.validateAndBuild(assetId, request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("amountPerUnit");
    }

    @Test
    @DisplayName("SPLIT builds an action carrying the ratio, with paymentDate defaulted to recordDate")
    void split_buildsValidAction() {
        init();
        LocalDate recordDate = LocalDate.now().plusDays(3);
        ProposeCorporateActionRequest request = splitRequest(new BigDecimal("2"), new BigDecimal("1"), recordDate);

        CorporateAction action = validator.validateAndBuild(assetId, request);

        assertThat(action.getRatioNumerator()).isEqualByComparingTo("2");
        assertThat(action.getRatioDenominator()).isEqualByComparingTo("1");
        assertThat(action.getRecordDate()).isEqualTo(recordDate);
        assertThat(action.getPaymentDate()).isEqualTo(recordDate);
    }

    @Test
    @DisplayName("SPLIT rejects a missing recordDate")
    void split_rejectsMissingRecordDate() {
        init();
        ProposeCorporateActionRequest request = splitRequest(new BigDecimal("2"), new BigDecimal("1"), null);

        assertThatThrownBy(() -> validator.validateAndBuild(assetId, request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("recordDate");
    }

    @Test
    @DisplayName("CALL by callScheduleIndex resolves callDate/callPrice from the bond's own terms, never the request's")
    void call_byScheduleIndex_resolvesFromBondTerms() {
        init();
        AssetBondTerms terms = callableBondTerms(LocalDate.of(2020, 1, 1), LocalDate.of(2030, 1, 1));
        terms.setCallSchedule(List.of(
                Map.of("callDate", "2025-06-01", "callPrice", new BigDecimal("101.5")),
                Map.of("callDate", "2027-06-01", "callPrice", new BigDecimal("100.0"))));
        when(bondTermsRepository.findById(assetId)).thenReturn(Optional.of(terms));

        CorporateAction action = validator.validateAndBuild(assetId, callRequestByIndex(0));

        assertThat(action.getPaymentDate()).isEqualTo(LocalDate.of(2025, 6, 1));
        // Sun 1 Jun 2025 minus the default 1-business-day record offset = Fri 30 May 2025.
        assertThat(action.getRecordDate()).isEqualTo(LocalDate.of(2025, 5, 30));
        assertThat(action.getAmountPerUnit()).isEqualByComparingTo("101.5");
        assertThat(action.getCurrency()).isEqualTo("EUR");
    }

    @Test
    @DisplayName("CALL by callScheduleIndex=0 (the first scheduled call) is accepted — a 0-based index must not be rejected as non-positive")
    void call_byScheduleIndexZero_isAccepted() {
        init();
        AssetBondTerms terms = callableBondTerms(LocalDate.of(2020, 1, 1), LocalDate.of(2030, 1, 1));
        terms.setCallSchedule(List.of(Map.of("callDate", "2025-06-01", "callPrice", new BigDecimal("101.5"))));
        when(bondTermsRepository.findById(assetId)).thenReturn(Optional.of(terms));

        CorporateAction action = validator.validateAndBuild(assetId, callRequestByIndex(0));

        assertThat(action.getPaymentDate()).isEqualTo(LocalDate.of(2025, 6, 1));
    }

    @Test
    @DisplayName("CALL by callScheduleIndex rejects an out-of-range index")
    void call_byScheduleIndex_rejectsOutOfRange() {
        init();
        AssetBondTerms terms = callableBondTerms(LocalDate.of(2020, 1, 1), LocalDate.of(2030, 1, 1));
        terms.setCallSchedule(List.of(Map.of("callDate", "2025-06-01", "callPrice", new BigDecimal("101.5"))));
        when(bondTermsRepository.findById(assetId)).thenReturn(Optional.of(terms));

        assertThatThrownBy(() -> validator.validateAndBuild(assetId, callRequestByIndex(5)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("out of range");
    }

    @Test
    @DisplayName("CALL without a callScheduleIndex accepts a custom paymentDate/amountPerUnit within the bond's window")
    void call_withCustomDate_isAccepted() {
        init();
        AssetBondTerms terms = callableBondTerms(LocalDate.of(2020, 1, 1), LocalDate.of(2030, 1, 1));
        when(bondTermsRepository.findById(assetId)).thenReturn(Optional.of(terms));

        CorporateAction action = validator.validateAndBuild(assetId,
                callRequestByCustomDate(LocalDate.of(2026, 1, 1), new BigDecimal("102.0")));

        assertThat(action.getPaymentDate()).isEqualTo(LocalDate.of(2026, 1, 1));
        assertThat(action.getAmountPerUnit()).isEqualByComparingTo("102.0");
    }

    @Test
    @DisplayName("CALL rejects a call date outside the bond's issue/maturity window")
    void call_rejectsDateOutsideWindow() {
        init();
        AssetBondTerms terms = callableBondTerms(LocalDate.of(2020, 1, 1), LocalDate.of(2025, 1, 1));
        when(bondTermsRepository.findById(assetId)).thenReturn(Optional.of(terms));

        assertThatThrownBy(() -> validator.validateAndBuild(assetId,
                callRequestByCustomDate(LocalDate.of(2030, 1, 1), new BigDecimal("100"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("outside the bond's issue/maturity window");
    }

    @Test
    @DisplayName("CALL rejects an asset with no bond terms at all")
    void call_rejectsMissingBondTerms() {
        init();
        when(bondTermsRepository.findById(assetId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> validator.validateAndBuild(assetId, callRequestByCustomDate(LocalDate.now(), BigDecimal.TEN)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no callable bond terms");
    }

    @Test
    @DisplayName("CALL rejects a non-callable bond")
    void call_rejectsNonCallableBond() {
        init();
        AssetBondTerms terms = callableBondTerms(LocalDate.of(2020, 1, 1), LocalDate.of(2030, 1, 1));
        terms.setCallable(false);
        when(bondTermsRepository.findById(assetId)).thenReturn(Optional.of(terms));

        assertThatThrownBy(() -> validator.validateAndBuild(assetId, callRequestByCustomDate(LocalDate.of(2026, 1, 1), BigDecimal.TEN)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no callable bond terms");
    }

    @Test
    @DisplayName("T3-06: a record date that is not ahead (before the next business day) is refused at proposal")
    void rejectsRecordDateThatIsNotAhead() {
        init();
        // Wed 15 Jan 2025: the earliest acceptable record date is Thu 16 Jan.
        assertThatThrownBy(() -> validator.validateAndBuild(assetId,
                dividendRequest(BigDecimal.ONE, "EUR", TODAY, TODAY.plusDays(5))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not ahead");
        assertThat(validator.validateAndBuild(assetId,
                dividendRequest(BigDecimal.ONE, "EUR", TODAY.plusDays(1), TODAY.plusDays(5))).getRecordDate())
                .isEqualTo(TODAY.plusDays(1));
    }

    // ── partial redemption ───────────────────────────────────────────────────

    private static final LocalDate COUPON_DATE = LocalDate.of(2026, 6, 30);
    private static final LocalDate LATER_COUPON_DATE = LocalDate.of(2027, 6, 30);

    private AssetBondTerms repayableBond(TokenStandard standard) {
        init();
        Asset asset = new Asset();
        asset.setId(assetId);
        asset.setStatus(AssetStatus.ISSUED);
        asset.setTokenStandard(standard);
        org.mockito.Mockito.lenient().when(assetRepository.findById(assetId)).thenReturn(Optional.of(asset));
        AssetBondTerms terms = callableBondTerms(LocalDate.of(2025, 6, 30), LocalDate.of(2028, 6, 30));
        terms.setFaceValue(new BigDecimal("1000"));
        when(bondTermsRepository.findById(assetId)).thenReturn(Optional.of(terms));
        List<AssetCouponPayment> coupons = List.of(coupon(COUPON_DATE), coupon(LATER_COUPON_DATE),
                coupon(LocalDate.of(2028, 6, 30)));
        org.mockito.Mockito.lenient().when(couponRepository.findByAssetIdOrderByPeriodNo(assetId)).thenReturn(coupons);
        return terms;
    }

    private AssetCouponPayment coupon(LocalDate date) {
        AssetCouponPayment row = new AssetCouponPayment();
        org.springframework.test.util.ReflectionTestUtils.setField(row, "id", UUID.randomUUID());
        row.setAssetId(assetId);
        row.setScheduledDate(date);
        row.setPeriodEnd(date);
        row.setCouponStatus(CouponStatus.SCHEDULED);
        return row;
    }

    private CorporateAction propose(LocalDate paymentDate, String amount) {
        return validator.buildPartialRedemption(assetId, paymentDate, new BigDecimal(amount), null);
    }

    @Test
    @DisplayName("part of the nominal is repaid on a coupon date, recorded a business day before")
    void partialRedemptionOnACouponDate() {
        repayableBond(TokenStandard.ERC20);

        CorporateAction action = propose(COUPON_DATE, "250.00");

        assertThat(action.getActionType()).isEqualTo(CorporateAction.ActionType.PARTIAL_REDEMPTION);
        assertThat(action.getPaymentDate()).isEqualTo(COUPON_DATE);
        assertThat(action.getRecordDate()).isEqualTo(LocalDate.of(2026, 6, 29));
        assertThat(action.getAmountPerUnit()).isEqualByComparingTo("250");
        assertThat(action.getCurrency()).isEqualTo("EUR");
    }

    @Test
    @DisplayName("not between coupon dates, at maturity, for all that is left, or in fractions of a cent")
    void partialRedemptionRefusals() {
        AssetBondTerms terms = repayableBond(TokenStandard.ERC20);

        assertThatThrownBy(() -> propose(COUPON_DATE.plusDays(1), "250"))
                .hasMessageContaining("coupon date before maturity");
        assertThatThrownBy(() -> propose(LocalDate.of(2028, 6, 30), "250"))
                .hasMessageContaining("coupon date before maturity");
        assertThatThrownBy(() -> propose(COUPON_DATE, "1000")).hasMessageContaining("less than the 1000 EUR");
        assertThatThrownBy(() -> propose(COUPON_DATE, "1.005")).hasMessageContaining("decimal places");
        terms.addRepayment(LocalDate.of(2026, 1, 1), new BigDecimal("900"), UUID.randomUUID());
        assertThatThrownBy(() -> propose(COUPON_DATE, "100")).hasMessageContaining("less than the 100 EUR");
    }

    @Test
    @DisplayName("not for a Canton bond, whose ledger instrument fixes the face value")
    void partialRedemptionNotForCanton() {
        repayableBond(TokenStandard.DAML_BOND_FIXED);

        assertThatThrownBy(() -> propose(COUPON_DATE, "250")).hasMessageContaining("Canton");
    }

    @Test
    @DisplayName("not while another repayment, a subscription or an already raised later coupon stands in the way")
    void partialRedemptionWaitsForWhatIsOpen() {
        repayableBond(TokenStandard.ERC20);

        CorporateAction redemption = new CorporateAction();
        redemption.setActionType(CorporateAction.ActionType.REDEMPTION);
        redemption.setStatus(CorporateAction.Status.ANNOUNCED);
        when(actionRepository.findByAssetId(assetId)).thenReturn(List.of(redemption));
        assertThatThrownBy(() -> propose(COUPON_DATE, "250")).hasMessageContaining("still open");

        redemption.setStatus(CorporateAction.Status.CANCELLED);
        when(subscriptionOrders.openOrders(assetId)).thenReturn(List.of(new OpenSubscriptionOrdersPort.OpenOrder(
                UUID.randomUUID(), UUID.randomUUID(), "0xabc", BigDecimal.TEN, null, "SUBMITTED")));
        assertThatThrownBy(() -> propose(COUPON_DATE, "250")).hasMessageContaining("Subscription orders");

        when(actionRepository.existsByCouponPaymentId(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        assertThatThrownBy(() -> propose(COUPON_DATE, "250")).hasMessageContaining("already been raised");
    }

    @Test
    @DisplayName("a scheduled call price applies in proportion once part of the bond is repaid")
    void scheduledCallPriceAfterRepayment() {
        init();
        AssetBondTerms terms = callableBondTerms(LocalDate.of(2024, 6, 30), LocalDate.of(2030, 6, 30));
        terms.setFaceValue(new BigDecimal("1000"));
        terms.setCallSchedule(List.of(Map.of("callDate", "2027-06-30", "callPrice", "1010")));
        terms.addRepayment(LocalDate.of(2025, 1, 2), new BigDecimal("400"), UUID.randomUUID());
        when(bondTermsRepository.findById(assetId)).thenReturn(Optional.of(terms));

        CorporateAction action = validator.validateAndBuild(assetId, callRequestByIndex(0));

        assertThat(action.getAmountPerUnit()).isEqualByComparingTo("606.00");
    }
}
