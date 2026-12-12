package de.makibytes.registerwerk.chain.internal;

import de.makibytes.registerwerk.chain.api.ChainConfig.ChainType;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapability.Status;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.wallet.api.AccountModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The chain module names account models as text; these tests keep that text in step with the wallet module. */
@DisplayName("Default chain crypto capabilities")
class ChainCapabilityDefaultsTest {

    private static final Map<ChainType, AlgorithmId> NATIVE_SCHEME = Map.of(
            ChainType.EVM, AlgorithmId.ECDSA_SECP256K1,
            ChainType.SOLANA, AlgorithmId.ED25519,
            ChainType.STARKNET, AlgorithmId.STARK_ECDSA,
            ChainType.STELLAR, AlgorithmId.ED25519,
            ChainType.CANTON, AlgorithmId.ED25519);

    @ParameterizedTest
    @EnumSource(ChainType.class)
    @DisplayName("every default names an account model of the chain's wallet type and a signature algorithm, once")
    void namesKnownThings(ChainType type) {
        List<ChainCapabilityDefaults.Default> defaults = ChainCapabilityDefaults.forType(type);
        assertThat(defaults).isNotEmpty();
        assertThat(defaults).extracting(d -> d.accountModel() + "/" + d.scheme().id()).doesNotHaveDuplicates();
        assertThat(defaults).allSatisfy(d -> {
            assertThat(AccountModel.valueOf(d.accountModel()).walletType().primaryChainType()).isEqualTo(type);
            assertThat(d.scheme().kind()).isEqualTo(AlgorithmId.Kind.SIGNATURE);
            assertThat(d.note()).isNotBlank().hasSizeLessThanOrEqualTo(500);
        });
    }

    @ParameterizedTest
    @EnumSource(ChainType.class)
    @DisplayName("exactly the account a wallet has today is ACTIVE: nothing else has an adapter")
    void onlyTodaysAccountIsActive(ChainType type) {
        String nativeModel = ChainCapabilityDefaults.forType(type).getFirst().accountModel();
        assertThat(ChainCapabilityDefaults.forType(type).stream().filter(d -> d.status() == Status.ACTIVE))
                .singleElement()
                .satisfies(d -> {
                    assertThat(d.accountModel()).isEqualTo(nativeModel);
                    assertThat(d.scheme()).isEqualTo(NATIVE_SCHEME.get(type));
                });
        assertThat(ChainCapabilityDefaults.implemented(type, nativeModel, NATIVE_SCHEME.get(type))).isTrue();
        assertThat(ChainCapabilityDefaults.implemented(type, nativeModel, AlgorithmId.ML_DSA_87)).isFalse();
    }

    @Test
    @DisplayName("a post-quantum scheme is never ACTIVE by default")
    void noPostQuantumSchemeIsActive() {
        for (ChainType type : ChainType.values()) {
            assertThat(ChainCapabilityDefaults.forType(type))
                    .filteredOn(d -> d.scheme().quantumResistant())
                    .allSatisfy(d -> assertThat(d.status()).isNotEqualTo(Status.ACTIVE));
        }
    }
}
