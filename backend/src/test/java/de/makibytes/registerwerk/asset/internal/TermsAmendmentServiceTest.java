package de.makibytes.registerwerk.asset.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.api.AssetStatus;
import de.makibytes.registerwerk.asset.web.dto.TermsAmendmentRequest;
import de.makibytes.registerwerk.deployment.api.AssetBondTerms;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Amending the terms of a partly repaid bond")
class TermsAmendmentServiceTest {

    @Test
    @DisplayName("the face value it was issued at stays: repayments are counted from it")
    void faceValueIsFixedOnceRepaid() {
        AssetRepository assets = mock(AssetRepository.class);
        AssetBondTermsRepository bondTerms = mock(AssetBondTermsRepository.class);
        TermsAmendmentService service = new TermsAmendmentService(assets, bondTerms,
                mock(AssetDeploymentRepository.class), mock(CouponScheduleService.class),
                mock(ApplicationEventPublisher.class));
        UUID assetId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setStatus(AssetStatus.ISSUED);
        AssetBondTerms terms = new AssetBondTerms();
        terms.setFaceValue(new BigDecimal("1000"));
        terms.addRepayment(LocalDate.of(2026, 6, 30), new BigDecimal("250"), UUID.randomUUID());
        when(assets.findById(assetId)).thenReturn(Optional.of(asset));
        when(bondTerms.findById(assetId)).thenReturn(Optional.of(terms));
        TermsAmendmentRequest request = mock(TermsAmendmentRequest.class);
        when(request.faceValue()).thenReturn(new BigDecimal("900"));

        assertThatThrownBy(() -> service.amend(assetId, request, UUID.randomUUID(), "REGISTRY_ADMIN", UUID.randomUUID()))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("redeemed");
    }
}
