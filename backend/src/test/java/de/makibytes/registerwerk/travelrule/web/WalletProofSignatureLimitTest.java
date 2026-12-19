package de.makibytes.registerwerk.travelrule.web;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Wallet-control proof: the signature cap is a sanity bound, not a signature scheme")
class WalletProofSignatureLimitTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private boolean accepts(String signature) {
        return validator.validate(new WalletProofController.SignatureRequest(signature)).isEmpty();
    }

    @Test
    @DisplayName("ECDSA, ERC-1271 and post-quantum sized signatures are accepted")
    void acceptsEveryRealisticSignatureSize() {
        assertThat(accepts("0x" + "ab".repeat(65))).as("ECDSA r,s,v").isTrue();
        assertThat(accepts("0x" + "ab".repeat(130))).as("2-owner smart-account signature").isTrue();
        assertThat(accepts("0x" + "ab".repeat(3309))).as("ML-DSA-65").isTrue();
        assertThat(accepts("0x" + "ab".repeat(29_792))).as("SLH-DSA-256s").isTrue();
    }

    @Test
    @DisplayName("an empty signature and an absurdly large one are still refused")
    void refusesEmptyAndOversized() {
        assertThat(accepts("")).isFalse();
        assertThat(accepts(" ")).isFalse();
        assertThat(accepts("a".repeat(WalletProofController.MAX_SIGNATURE_CHARS + 1))).isFalse();
    }
}
