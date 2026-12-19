package de.makibytes.registerwerk.blockchain.internal.deploy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Cairo ByteArray constructor calldata: [full words, ...31-byte words, pending word, pending length]")
class StarknetByteArrayCalldataTest {

    private static BigInteger hex(String value) {
        return new BigInteger(value, 16);
    }

    private static BigInteger n(long value) {
        return BigInteger.valueOf(value);
    }

    @Test
    void shortString() {
        assertThat(StarknetTokenService.byteArrayFelts("TBND"))
                .containsExactly(n(0), hex("54424e44"), n(4));
    }

    @Test
    void emptyString() {
        assertThat(StarknetTokenService.byteArrayFelts("")).containsExactly(n(0), n(0), n(0));
    }

    @Test
    @DisplayName("31 bytes fill one word and leave an empty pending word")
    void exactlyOneWord() {
        assertThat(StarknetTokenService.byteArrayFelts("A".repeat(31)))
                .containsExactly(n(1), hex("41".repeat(31)), n(0), n(0));
    }

    @Test
    @DisplayName("longer strings are not cut, unlike felt252 short strings")
    void spansWords() {
        List<BigInteger> felts = StarknetTokenService.byteArrayFelts("A".repeat(31) + "BC");

        assertThat(felts).containsExactly(n(1), hex("41".repeat(31)), hex("4243"), n(2));
    }
}
