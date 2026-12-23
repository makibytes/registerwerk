package de.makibytes.registerwerk.asset.internal;

import de.makibytes.registerwerk.asset.api.CouponPaymentActionLookup;
import de.makibytes.registerwerk.asset.events.CouponRateFixedEvent;
import de.makibytes.registerwerk.deployment.api.AssetBondTerms;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import de.makibytes.registerwerk.deployment.api.AssetCouponPayment;
import de.makibytes.registerwerk.deployment.api.AssetCouponPaymentRepository;
import de.makibytes.registerwerk.deployment.api.CouponStatus;
import de.makibytes.registerwerk.deployment.api.PaymentFrequency;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import de.makibytes.registerwerk.shared.RegisterClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Recording the reference rate of a floating-rate coupon")
class CouponRateFixingTest {

    private final UUID assetId = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private final AssetBondTermsRepository termsRepo = mock(AssetBondTermsRepository.class);
    private final AssetCouponPaymentRepository couponRepo = mock(AssetCouponPaymentRepository.class);
    private final CouponPaymentActionLookup actions = mock(CouponPaymentActionLookup.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);

    private AssetBondTerms terms;
    private AssetCouponPayment row;

    @BeforeEach
    void setUp() {
        terms = new AssetBondTerms();
        terms.setAssetId(assetId);
        terms.setFaceValue(new BigDecimal("1000"));
        terms.setPaymentFrequency(PaymentFrequency.SEMI_ANNUAL);
        terms.setReferenceRate("EURIBOR_6M");
        terms.setSpread(new BigDecimal("0.0100"));
        row = new AssetCouponPayment();
        ReflectionTestUtils.setField(row, "id", UUID.randomUUID());
        row.setAssetId(assetId);
        row.setPeriodNo(1);
        // Monday 4 January 2027: two TARGET days earlier is Wednesday 30 December 2026.
        row.setPeriodStart(LocalDate.parse("2027-01-04"));
        row.setDayCountFraction(new BigDecimal("0.5"));
        row.setCouponStatus(CouponStatus.SCHEDULED);
        when(termsRepo.findById(assetId)).thenReturn(Optional.of(terms));
        when(couponRepo.findById(row.getId())).thenReturn(Optional.of(row));
        when(couponRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private CouponScheduleService service(String today) {
        RegisterClock clock = new RegisterClock(
                Clock.fixed(Instant.parse(today + "T12:00:00Z"), ZoneOffset.UTC), ZoneId.of("Europe/Berlin"));
        return new CouponScheduleService(termsRepo, couponRepo, actions, events, clock, null);
    }

    private AssetCouponPayment fix(String today, String rate) {
        return service(today).recordRateFixing(assetId, row.getId(), new BigDecimal(rate), actor, "REGISTRY_ADMIN");
    }

    @Test
    @DisplayName("amount = face x (reference rate + spread) x day-count fraction, dated by the lag convention")
    void setsTheAmount() {
        AssetCouponPayment fixed = fix("2026-12-30", "0.0250");

        assertThat(fixed.getRateFixingDate()).isEqualTo(LocalDate.parse("2026-12-30"));
        assertThat(fixed.getReferenceRateValue()).isEqualByComparingTo("0.025");
        assertThat(fixed.getAmountPerUnit()).isEqualByComparingTo("17.5");
        ArgumentCaptor<CouponRateFixedEvent> audited = ArgumentCaptor.forClass(CouponRateFixedEvent.class);
        verify(events).publishEvent(audited.capture());
        assertThat(audited.getValue().payload()).containsEntry("referenceRate", "EURIBOR_6M")
                .containsEntry("value", "0.0250").containsEntry("fixingDate", "2026-12-30");
    }

    @Test
    @DisplayName("a configured lag moves the fixing date")
    void honoursTheConfiguredLag() {
        terms.setFixingLagBusinessDays(0);

        assertThat(fix("2027-01-04", "0.02").getRateFixingDate()).isEqualTo(LocalDate.parse("2027-01-04"));
    }

    @Test
    @DisplayName("a negative rate never turns the coupon into a payment by the holder")
    void floorsTheCouponAtZero() {
        assertThat(fix("2026-12-30", "-0.0300").getAmountPerUnit()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("refused before the fixing date, for a fixed-rate bond, once the coupon was raised, or for another asset's row")
    void refusals() {
        assertThatThrownBy(() -> fix("2026-12-29", "0.02"))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("2026-12-30");

        when(actions.hasCorporateAction(row.getId())).thenReturn(true);
        assertThatThrownBy(() -> fix("2026-12-30", "0.02")).isInstanceOf(InvalidStateTransitionException.class);
        when(actions.hasCorporateAction(row.getId())).thenReturn(false);

        terms.setReferenceRate(null);
        assertThatThrownBy(() -> fix("2026-12-30", "0.02")).isInstanceOf(InvalidStateTransitionException.class);
        terms.setReferenceRate("EURIBOR_6M");

        row.setAssetId(UUID.randomUUID());
        assertThatThrownBy(() -> fix("2026-12-30", "0.02"))
                .isInstanceOf(de.makibytes.registerwerk.shared.EntityNotFoundException.class);

        verify(couponRepo, never()).save(any());
    }

    @Test
    @DisplayName("a rate that is not a fraction (5 instead of 0.05) is refused")
    void refusesAPercentage() {
        assertThatThrownBy(() -> fix("2026-12-30", "5")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("regenerating keeps a recorded rate with its period and does not drop an earlier, unfixed one")
    void keepsTheRateOnRegeneration() {
        List<AssetCouponPayment> rows = regenerated();

        assertThat(rows).extracting(AssetCouponPayment::getPeriodStart)
                .startsWith(LocalDate.parse("2027-01-04"), LocalDate.parse("2027-07-04"));
        assertThat(rows.get(0).getAmountPerUnit()).isNull();
        assertThat(rows.get(1).getReferenceRateValue()).isEqualByComparingTo("0.025");
        assertThat(rows.get(1).getRateFixingDate()).isEqualTo(LocalDate.parse("2027-07-01"));
    }

    @Test
    @DisplayName("a kept rate is applied to the current spread")
    void recomputesTheAmountFromTheCurrentTerms() {
        terms.setSpread(new BigDecimal("0.0200"));
        AssetCouponPayment second = regenerated().get(1);

        assertThat(second.getAmountPerUnit()).isEqualByComparingTo(new BigDecimal("1000")
                .multiply(new BigDecimal("0.045")).multiply(second.getDayCountFraction()));
    }

    @Test
    @DisplayName("a rate recorded for another index, or for another fixing day, is discarded")
    void discardsAStaleRate() {
        terms.setReferenceRate("EURIBOR_3M");
        assertThat(regenerated()).allSatisfy(r -> assertThat(r.getAmountPerUnit()).isNull());

        org.mockito.Mockito.clearInvocations(couponRepo);
        terms.setReferenceRate("EURIBOR_6M");
        terms.setFixingLagBusinessDays(0);
        assertThat(regenerated()).allSatisfy(r -> assertThat(r.getReferenceRateValue()).isNull());
    }

    /** A two-period bond whose second period already has a recorded rate while the first has none. */
    @SuppressWarnings("unchecked")
    private List<AssetCouponPayment> regenerated() {
        terms.setIssueDate(LocalDate.parse("2027-01-04"));
        terms.setMaturityDate(LocalDate.parse("2028-01-04"));
        AssetCouponPayment second = new AssetCouponPayment();
        ReflectionTestUtils.setField(second, "id", UUID.randomUUID());
        second.setAssetId(assetId);
        second.setPeriodNo(2);
        second.setPeriodStart(LocalDate.parse("2027-07-04"));
        second.setPeriodEnd(LocalDate.parse("2028-01-04"));
        second.setScheduledDate(LocalDate.parse("2028-01-04"));
        second.setCouponStatus(CouponStatus.SCHEDULED);
        second.setReferenceRateCode("EURIBOR_6M");
        second.setReferenceRateValue(new BigDecimal("0.025"));
        second.setRateFixingDate(LocalDate.parse("2027-07-01"));
        second.setAmountPerUnit(new BigDecimal("17.5"));
        row.setPeriodEnd(LocalDate.parse("2027-07-04"));
        row.setScheduledDate(LocalDate.parse("2027-07-05"));
        when(couponRepo.findByAssetIdOrderByPeriodNo(assetId)).thenReturn(List.of(row, second));

        service("2027-07-01").regenerate(assetId, actor, "REGISTRY_ADMIN", CouponScheduleService.TRIGGER_TERMS_AMENDMENT);

        ArgumentCaptor<Iterable<AssetCouponPayment>> saved = ArgumentCaptor.forClass(Iterable.class);
        verify(couponRepo).saveAll(saved.capture());
        return (List<AssetCouponPayment>) saved.getValue();
    }
}
