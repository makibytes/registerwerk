package de.makibytes.registerwerk.audit.internal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Audit signing — hybrid Ed25519 + ML-DSA-65 with seed-derived development keys")
class EnvVarSigningKeyProviderTest {

    private static final byte[] DATA = "some entry_hash bytes".getBytes(StandardCharsets.UTF_8);

    private final EnvVarSigningKeyProvider provider = new EnvVarSigningKeyProvider("stable-seed");

    @Test
    void signsHybridSignaturesThatBothVerifyIndependently() throws Exception {
        byte[] signature = provider.sign(DATA);

        assertThat(provider.verify(DATA, signature)).isTrue();
        assertThat(provider.verify("tampered".getBytes(StandardCharsets.UTF_8), signature)).isFalse();
        var parts = HybridSignature.parse(signature).orElseThrow();
        assertThat(jdkVerifies("Ed25519", provider.publicKeys().ed25519(), parts.ed25519())).isTrue();
        assertThat(jdkVerifies("ML-DSA-65", provider.publicKeys().mlDsa65(), parts.mlDsa65())).isTrue();
    }

    @Test
    @DisplayName("both signatures must verify: breaking either one is enough to refuse")
    void eitherHalfBrokenFails() {
        byte[] signature = provider.sign(DATA);
        for (int position : new int[]{HybridSignature.MAGIC.length + 3, HybridSignature.LENGTH - 7}) {
            byte[] broken = signature.clone();
            broken[position] ^= 1;
            assertThat(provider.verify(DATA, broken)).as("byte %s flipped", position).isFalse();
        }
    }

    @Test
    @DisplayName("an Ed25519-only signature passes only the legacy check, never the hybrid one")
    void ed25519OnlyIsNotHybrid() {
        byte[] ed25519Only = HybridSignature.parse(provider.sign(DATA)).orElseThrow().ed25519();

        assertThat(provider.verify(DATA, ed25519Only)).isFalse();
        assertThat(provider.verifyEd25519(DATA, ed25519Only)).isTrue();
    }

    @Test
    @DisplayName("the same seed derives the same keys, and the Ed25519 key of rows signed before hybrid signing")
    void keysAreStable() {
        var again = new EnvVarSigningKeyProvider("stable-seed");

        assertThat(again.verify(DATA, provider.sign(DATA))).isTrue();
        assertThat(again.publicKeys().mlDsa65()).isEqualTo(provider.publicKeys().mlDsa65());
        // Pinned from the previous Ed25519-only provider for the same seed.
        assertThat(HexFormat.of().formatHex(provider.publicKeys().ed25519())).isEqualTo(
                "302a300506032b65700321001aa13473f1294d6857167c37644d836124743d15d0e9b772eac15e029b5bd9d4");
    }

    @Test
    void differentSeedsDeriveDifferentKeys() {
        var other = new EnvVarSigningKeyProvider("other-seed");

        assertThat(Arrays.equals(other.publicKeys().ed25519(), provider.publicKeys().ed25519())).isFalse();
        assertThat(Arrays.equals(other.publicKeys().mlDsa65(), provider.publicKeys().mlDsa65())).isFalse();
        assertThat(other.verify(DATA, provider.sign(DATA))).isFalse();
    }

    @Test
    void blankSeedFallsBackToAnEphemeralKey() {
        var ephemeral = new EnvVarSigningKeyProvider("");

        assertThat(ephemeral.verify(DATA, ephemeral.sign(DATA))).isTrue();
    }

    private static boolean jdkVerifies(String algorithm, byte[] spki, byte[] signature) throws Exception {
        Signature verifier = Signature.getInstance(algorithm);
        verifier.initVerify(KeyFactory.getInstance(algorithm).generatePublic(new X509EncodedKeySpec(spki)));
        verifier.update(DATA);
        return verifier.verify(signature);
    }
}
