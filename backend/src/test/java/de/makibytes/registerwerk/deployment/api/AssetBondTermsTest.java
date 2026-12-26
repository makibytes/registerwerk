package de.makibytes.registerwerk.deployment.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("What a unit of a bond is still owed")
class AssetBondTermsTest {

    @Test
    @DisplayName("the face value less the repayments; a repayment counts for payments after its date")
    void outstandingNominal() {
        AssetBondTerms terms = new AssetBondTerms();
        terms.setFaceValue(new BigDecimal("1000"));
        assertThat(terms.getOutstandingNominal()).isEqualByComparingTo("1000");

        UUID second = UUID.randomUUID();
        terms.addRepayment(LocalDate.of(2027, 6, 30), new BigDecimal("100"), second);
        terms.addRepayment(LocalDate.of(2026, 6, 30), new BigDecimal("250"), UUID.randomUUID());
        terms.addRepayment(LocalDate.of(2027, 6, 30), new BigDecimal("100"), second);   // said again

        assertThat(terms.getRepayments()).extracting(r -> r.get("paymentDate"))
                .containsExactly("2026-06-30", "2027-06-30");
        assertThat(terms.nominalOn(LocalDate.of(2026, 6, 30))).isEqualByComparingTo("1000");
        assertThat(terms.nominalOn(LocalDate.of(2027, 6, 30))).isEqualByComparingTo("750");
        assertThat(terms.getOutstandingNominal()).isEqualByComparingTo("650");
        assertThat(terms.getFaceValue()).isEqualByComparingTo("1000");
    }
}
