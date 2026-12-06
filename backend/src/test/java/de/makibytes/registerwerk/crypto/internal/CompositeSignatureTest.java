package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CompositeSignature.Leg;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Crypto module - the RWS2 signature container")
class CompositeSignatureTest {

    /**
     * Pinned wire format. If this changes, signatures already stored stop parsing: that is a format version bump
     * (RWS3), never an edit of this vector.
     */
    private static final String GOLDEN = "52575332"      // "RWS2"
            + "09" + "61756469742d726f77"                // purpose "audit-row"
            + "02"                                        // two legs
            + "0001" + "02" + "6b31" + "00000003" + "aabbcc"   // ed25519, kid "k1", 3-byte signature
            + "0102" + "02" + "6b32" + "00000002" + "ddee";    // ml-dsa-65, kid "k2", 2-byte signature

    private static CompositeSignature golden() {
        return new CompositeSignature(CryptoPurpose.AUDIT_ROW, List.of(
                new Leg(AlgorithmId.ED25519, "k1", new byte[]{(byte) 0xaa, (byte) 0xbb, (byte) 0xcc}),
                new Leg(AlgorithmId.ML_DSA_65, "k2", new byte[]{(byte) 0xdd, (byte) 0xee})));
    }

    @Test
    @DisplayName("encoding is the pinned golden vector, and it decodes back")
    void goldenVector() {
        assertThat(HexFormat.of().formatHex(golden().encode())).isEqualTo(GOLDEN);
        CompositeSignature decoded = CompositeSignature.decode(HexFormat.of().parseHex(GOLDEN));
        assertThat(decoded.purpose()).isEqualTo(CryptoPurpose.AUDIT_ROW);
        assertThat(decoded.algorithms()).containsExactly(AlgorithmId.ED25519, AlgorithmId.ML_DSA_65);
        assertThat(decoded.legs().get(1).kid()).isEqualTo("k2");
        assertThat(decoded.encode()).isEqualTo(HexFormat.of().parseHex(GOLDEN));
    }

    @Test
    @DisplayName("every leg signs the purpose and the full algorithm list in front of the data")
    void signedMessageBindsPurposeAndSuite() {
        byte[] data = "x".getBytes();
        byte[] both = CompositeSignature.signedMessage(CryptoPurpose.AUDIT_ROW,
                List.of(AlgorithmId.ED25519, AlgorithmId.ML_DSA_65), data);
        byte[] onlyEd = CompositeSignature.signedMessage(CryptoPurpose.AUDIT_ROW, List.of(AlgorithmId.ED25519), data);
        byte[] otherPurpose = CompositeSignature.signedMessage(CryptoPurpose.AUDIT_EXPORT,
                List.of(AlgorithmId.ED25519, AlgorithmId.ML_DSA_65), data);
        byte[] reordered = CompositeSignature.signedMessage(CryptoPurpose.AUDIT_ROW,
                List.of(AlgorithmId.ML_DSA_65, AlgorithmId.ED25519), data);

        assertThat(both).isNotEqualTo(onlyEd).isNotEqualTo(otherPurpose).isNotEqualTo(reordered);
        assertThat(both).endsWith(data);
    }

    /** Pinned in scripts/verify-audit-export.test.mjs too: the offline verifier rebuilds this message. */
    private static final String GOLDEN_MESSAGE = "525753322d7369676e65642d6d6573736167650c61756469742d6578706f7274"
            + "020001010278";

    @Test
    @DisplayName("the message every leg signs is the pinned golden vector")
    void signedMessageGoldenVector() {
        byte[] message = CompositeSignature.signedMessage(CryptoPurpose.AUDIT_EXPORT,
                List.of(AlgorithmId.ED25519, AlgorithmId.ML_DSA_65), "x".getBytes());

        assertThat(HexFormat.of().formatHex(message)).isEqualTo(GOLDEN_MESSAGE);
    }

    @Test
    @DisplayName("malformed containers are refused with a reason, never half-read")
    void malformed() {
        byte[] good = HexFormat.of().parseHex(GOLDEN);

        assertThatThrownBy(() -> CompositeSignature.decode("RWH1....".getBytes())).hasMessageContaining("not an RWS2");
        assertThatThrownBy(() -> CompositeSignature.decode(java.util.Arrays.copyOf(good, good.length - 1)))
                .hasMessageContaining("exceeds the data");
        assertThatThrownBy(() -> CompositeSignature.decode(java.util.Arrays.copyOf(good, 8)))
                .isInstanceOf(CompositeSignature.MalformedSignatureException.class);
        byte[] trailing = java.util.Arrays.copyOf(good, good.length + 1);
        assertThatThrownBy(() -> CompositeSignature.decode(trailing)).hasMessageContaining("trailing");
        byte[] unknownAlgorithm = good.clone();
        unknownAlgorithm[4 + 1 + 9 + 1] = 0x7f;
        assertThatThrownBy(() -> CompositeSignature.decode(unknownAlgorithm)).hasMessageContaining("algorithm code");
        byte[] zeroLegs = HexFormat.of().parseHex("52575332" + "09" + "61756469742d726f77" + "00");
        assertThatThrownBy(() -> CompositeSignature.decode(zeroLegs)).hasMessageContaining("leg count");
        byte[] unknownPurpose = HexFormat.of().parseHex("52575332" + "03" + "786f78" + "01");
        assertThatThrownBy(() -> CompositeSignature.decode(unknownPurpose)).hasMessageContaining("unknown purpose");
    }

    @Test
    @DisplayName("a leg cannot name an algorithm twice or a non-signature algorithm")
    void rejectsDuplicateAndWrongKind() {
        assertThatThrownBy(() -> new CompositeSignature(CryptoPurpose.AUDIT_ROW, List.of(
                new Leg(AlgorithmId.ED25519, "a", new byte[1]), new Leg(AlgorithmId.ED25519, "b", new byte[1]))))
                .hasMessageContaining("twice");
        assertThatThrownBy(() -> new CompositeSignature(CryptoPurpose.AUDIT_ROW, List.of(
                new Leg(AlgorithmId.SHA_256, "a", new byte[1])))).hasMessageContaining("not a signature");
    }
}
