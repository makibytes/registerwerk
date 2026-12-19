package de.makibytes.registerwerk.blockchain.internal.deploy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("STARK signing: blinding changes the computation, never the result")
class StarkSigningBlindingTest {

    private static final BigInteger N = new BigInteger(
            "800000000000010ffffffffffffffffb781126dcae7b2321e66a241adc64d2f", 16);
    private static final BigInteger[] G = {
            new BigInteger("1ef15c18599971b7beced415a40f0c7deacfd9b0d1819e03d723d8bc943cfca", 16),
            new BigInteger("5668060aa49730b7be4801df46ec62de53ecd11abe43a32873000c36e8dc1f", 16)};

    private final Random random = new Random(7);

    private BigInteger scalar() {
        return new BigInteger(251, random).mod(N.subtract(BigInteger.ONE)).add(BigInteger.ONE);
    }

    @Test
    @DisplayName("the blinded ladder equals plain double-and-add, also at the edges of the scalar range")
    void ladderMatchesDoubleAndAdd() {
        BigInteger[] scalars = {BigInteger.ONE, BigInteger.TWO, BigInteger.valueOf(3),
                N.subtract(BigInteger.ONE), N.subtract(BigInteger.TWO), scalar(), scalar(), scalar()};
        for (BigInteger k : scalars) {
            for (int round = 0; round < 3; round++) { // a fresh blinding factor each time
                assertThat(StarknetTokenService.ecMulBlinded(k, G)).as("k=" + k)
                        .containsExactly(StarknetTokenService.ecMul(k, G));
            }
        }
    }

    @Test
    @DisplayName("signatures verify against the public key and stay deterministic (RFC 6979)")
    void signaturesVerifyAndAreDeterministic() {
        for (int i = 0; i < 4; i++) {
            BigInteger privateKey = scalar();
            BigInteger hash = scalar();
            BigInteger[] signature = StarknetTokenService.starkSign(privateKey, hash);

            assertThat(StarknetTokenService.starkSign(privateKey, hash)).containsExactly(signature);

            BigInteger w = signature[1].modInverse(N);
            BigInteger[] point = StarknetTokenService.ecAdd(
                    StarknetTokenService.ecMul(hash.multiply(w).mod(N), G),
                    StarknetTokenService.ecMul(signature[0].multiply(w).mod(N),
                            StarknetTokenService.ecMul(privateKey, G)));
            assertThat(point[0].mod(N)).isEqualTo(signature[0]);
        }
    }
}
