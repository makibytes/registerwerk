package de.makibytes.registerwerk.trading.internal;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The reference values come from {@code cast abi-encode} + {@code cast keccak}, the encoding
 * {@code DvpSettlement.tradeIdFor} and {@code hashTerms} use. {@code DvpSettlementTest} pins the same terms hash
 * against the contract itself.
 */
class DvpTermsTest {

    private static final String CONTRACT = "0x5fbdb2315678afecb367f032d93f642f64180aa3";
    private static final String SELLER = "0x90f79bf6eb2c4f870365e785982e1f101e93b906";
    private static final String BUYER = "0x70997970c51812dc3a010c7d01b50e0d17dc79c8";
    private static final String ASSET = "0xe7f1725e7734ce288f8367e1bb143e90bb3f0512";
    private static final String PAYMENT = "0x9fe46736679d2d9a65f0992f2272de9f3c7fa6e0";

    @Test
    void clientRefIsDerivedFromTheTrade() {
        assertThat(DvpTerms.clientRef(UUID.fromString("00000000-0000-0000-0000-000000000001")))
                .isEqualTo("0x0aab94b422acc9510566495153a7bfd9485d933f483a5b78db3c2b355dea6626");
    }

    @Test
    void tradeIdMatchesTheContract() {
        assertThat(DvpTerms.tradeId(11155111L, CONTRACT, BUYER,
                "0x0aab94b422acc9510566495153a7bfd9485d933f483a5b78db3c2b355dea6626"))
                .isEqualTo("0x411aa2aa2f2cae748381911faf9655d0c8c23a951dabfc2384e22b4c1ed0982b");
    }

    @Test
    void termsHashMatchesTheContract() {
        assertThat(DvpTerms.termsHash(SELLER, BUYER, ASSET, BigInteger.valueOf(50), PAYMENT,
                BigInteger.valueOf(5_000_000_000L), 1_798_329_600L))
                .isEqualTo("0x3914ef7a8d2bc0ee7b96f4d64170207dca67c7f34dbf1ab271543806b898935b");
    }
}
