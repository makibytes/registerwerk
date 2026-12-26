package de.makibytes.registerwerk.trading.web;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.deployment.api.AssetBondTerms;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import de.makibytes.registerwerk.deployment.api.AssetHolder;
import de.makibytes.registerwerk.deployment.api.AssetHolderRepository;
import de.makibytes.registerwerk.externalref.ExternalRefApi;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("What a holding is worth per unit")
class InvestmentControllerTest {

    @Test
    @DisplayName("the denomination; once part of the bond is repaid, what a unit is still owed")
    void unitNominalFollowsRepayments() {
        AssetHolderRepository holders = mock(AssetHolderRepository.class);
        AssetRepository assets = mock(AssetRepository.class);
        AssetBondTermsRepository bondTerms = mock(AssetBondTermsRepository.class);
        InvestmentController controller =
                new InvestmentController(holders, assets, mock(ExternalRefApi.class), bondTerms);
        UUID assetId = UUID.randomUUID();
        AssetHolder holder = new AssetHolder();
        holder.setAssetId(assetId);
        UUID holderId = UUID.randomUUID();
        Asset asset = new Asset();
        asset.setDenomination(new BigDecimal("1000"));
        AssetBondTerms terms = new AssetBondTerms();
        terms.setFaceValue(new BigDecimal("1000"));
        when(holders.findById(holderId)).thenReturn(Optional.of(holder));
        when(assets.findById(assetId)).thenReturn(Optional.of(asset));
        when(bondTerms.findById(assetId)).thenReturn(Optional.of(terms));

        assertThat(controller.getInvestment(holderId, null).getBody().denomination()).isEqualByComparingTo("1000");

        terms.addRepayment(LocalDate.of(2026, 6, 30), new BigDecimal("250"), UUID.randomUUID());

        assertThat(controller.getInvestment(holderId, null).getBody().denomination()).isEqualByComparingTo("750");
    }
}
