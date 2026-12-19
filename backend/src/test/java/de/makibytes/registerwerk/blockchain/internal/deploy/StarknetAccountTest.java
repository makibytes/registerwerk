package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.blockchain.internal.deploy.StarknetTokenService.FeeBounds;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.math.BigInteger;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Starknet operator accounts and fee bounds")
class StarknetAccountTest {

    private static final String CLASS_HASH = "0x1234";
    private final StarknetAccountKeysImpl keys = new StarknetAccountKeysImpl(CLASS_HASH);

    @Test
    @DisplayName("the wallet address is the OpenZeppelin account address of the public key")
    void addressFollowsThePublicKey() {
        var key = keys.generate();

        assertThat(key.privateKey()).hasSize(32);
        BigInteger scalar = new BigInteger(1, key.privateKey());
        BigInteger publicKey = StarknetTokenService.publicKey(scalar);
        assertThat(key.accountAddress()).isEqualTo("0x" + StarknetTokenService.computeUdcContractAddress(
                publicKey, BigInteger.valueOf(0x1234), List.of(publicKey)).toString(16));
        assertThat(keys.fromPrivateKey(HexFormat.of().formatHex(key.privateKey())).accountAddress())
                .isEqualTo(key.accountAddress());
        assertThat(keys.generate().accountAddress()).isNotEqualTo(key.accountAddress());
    }

    @Test
    @DisplayName("imported keys are padded to 32 bytes and must be scalars of the curve")
    void importedKeys() {
        assertThat(keys.fromPrivateKey("0x7").privateKey()).hasSize(32).endsWith((byte) 7).startsWith((byte) 0);
        String order = "800000000000010ffffffffffffffffb781126dcae7b2321e66a241adc64d2f";
        for (String invalid : new String[]{"0x0", order, "not-hex"}) {
            assertThatThrownBy(() -> keys.fromPrivateKey(invalid)).as(invalid)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("no account class hash, no Starknet wallet")
    void requiresTheAccountClassHash() {
        assertThatThrownBy(() -> new StarknetAccountKeysImpl("").generate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("registerwerk.chains.starknet.account-class-hash");
    }

    @Test
    @DisplayName("fee bounds add 50 % to every estimated amount and price, rounding up")
    void feeBoundsHeadroom() {
        var estimate = new ObjectMapper().readTree("""
                {"l1_gas_consumed":"0x0","l1_gas_price":"0x64","l2_gas_consumed":"0xf4241","l2_gas_price":"0x3",
                 "l1_data_gas_consumed":"0x81","l1_data_gas_price":"0x2"}""");

        FeeBounds bounds = FeeBounds.fromEstimate(estimate);

        assertThat(bounds.l1Gas().maxAmount()).isEqualTo(BigInteger.ZERO);
        assertThat(bounds.l1Gas().maxPricePerUnit()).isEqualTo(BigInteger.valueOf(150));
        assertThat(bounds.l2Gas().maxAmount()).isEqualTo(BigInteger.valueOf(1_500_002));
        assertThat(bounds.l2Gas().maxPricePerUnit()).isEqualTo(BigInteger.valueOf(5));
        assertThat(bounds.l1DataGas().maxAmount()).isEqualTo(BigInteger.valueOf(194));
        assertThat(bounds.maxFee()).isEqualTo(BigInteger.valueOf(1_500_002L * 5 + 194 * 3));
        assertThatThrownBy(() -> FeeBounds.fromEstimate(new ObjectMapper().readTree("{}")))
                .hasMessageContaining("l1_gas_consumed");
    }

    @Test
    @DisplayName("the STARK-curve account takes its public key as salt and as its one constructor argument")
    void deploymentArgumentsFollowTheScheme() {
        byte[] publicKey = {0, 0, 1, 2};

        var deployment = StarknetTokenService.accountDeployment(AlgorithmId.STARK_ECDSA, publicKey);

        assertThat(deployment.salt()).isEqualTo(BigInteger.valueOf(0x0102));
        assertThat(deployment.constructorCalldata()).containsExactly(BigInteger.valueOf(0x0102));
    }

    @Test
    @DisplayName("a scheme without an account class is refused rather than deployed as if its key were one felt")
    void noAccountClassForOtherSchemes() {
        assertThatThrownBy(() -> StarknetTokenService.accountDeployment(AlgorithmId.FALCON_512, new byte[897]))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("falcon-512");
    }
}
