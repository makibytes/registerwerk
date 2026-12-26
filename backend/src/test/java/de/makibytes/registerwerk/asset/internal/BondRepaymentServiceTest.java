package de.makibytes.registerwerk.asset.internal;

import de.makibytes.registerwerk.asset.events.BondNominalRepaidEvent;
import de.makibytes.registerwerk.deployment.api.AssetBondTerms;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Writing down a settled partial redemption")
class BondRepaymentServiceTest {

    @Test
    @DisplayName("lowers the nominal and recalculates the coupons once, however often the settlement is reported")
    void repaysOnce() {
        AssetBondTermsRepository repository = mock(AssetBondTermsRepository.class);
        CouponScheduleService coupons = mock(CouponScheduleService.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        BondRepaymentService service = new BondRepaymentService(repository, coupons, events);
        UUID assetId = UUID.randomUUID();
        UUID actionId = UUID.randomUUID();
        AssetBondTerms terms = new AssetBondTerms();
        terms.setAssetId(assetId);
        terms.setFaceValue(new BigDecimal("1000"));
        when(repository.findById(assetId)).thenReturn(Optional.of(terms));
        when(coupons.recalculate(terms)).thenReturn(3);

        service.repay(assetId, LocalDate.of(2027, 6, 30), new BigDecimal("250"), actionId, null, "SYSTEM");
        service.repay(assetId, LocalDate.of(2027, 6, 30), new BigDecimal("250"), actionId, null, "SYSTEM");

        assertThat(terms.getOutstandingNominal()).isEqualByComparingTo("750");
        verify(repository).save(terms);
        verify(coupons).recalculate(terms);
        ArgumentCaptor<BondNominalRepaidEvent> event = ArgumentCaptor.forClass(BondNominalRepaidEvent.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue().assetId()).isEqualTo(assetId);
    }
}
