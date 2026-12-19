package de.makibytes.registerwerk.unit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The event topics the backend searches receipts for, pinned to literals taken from the compiled contract ABIs
 * ({@code cast keccak "<signature>"}). They must stay literals: a test that derives the topic the same way as the
 * code under test cannot notice that no log will ever carry it, which is how a doubled {@code 0x} prefix made
 * every factory deployment fail.
 */
@DisplayName("Event topics of the deployment factories")
class EventTopicsTest {

    private static final String TOKEN_DEPLOYED = "0x6dbd710b12fc5c591558b1a7efe731f603e284d205a1ebd725bf875fb74b93e0";
    private static final String VAULT_DEPLOYED = "0x6ecb33fa2b84d1b3c0a4fad78bf5bcc3284bfa6a8e3fcdcb41318f27ef86548c";
    private static final String SUITE_DEPLOYED = "0x3a0864808c1286e3ea5f85fd4bc5d74605ae850ee952c3f41006301441c3451a";

    @ParameterizedTest(name = "{0}.{1}")
    @CsvSource({
            "de.makibytes.registerwerk.asset.internal.AssetDeploymentService, TOKEN_DEPLOYED_TOPIC, " + TOKEN_DEPLOYED,
            "de.makibytes.registerwerk.asset.internal.AssetDeploymentService, VAULT_DEPLOYED_TOPIC, " + VAULT_DEPLOYED,
            "de.makibytes.registerwerk.asset.internal.AssetDeploymentService, REGISTERWERK_SUITE_DEPLOYED_TOPIC, "
                    + SUITE_DEPLOYED,
            "de.makibytes.registerwerk.blockchain.internal.deploy.EvmFactoryDeploymentSupport, TOKEN_DEPLOYED_TOPIC, "
                    + TOKEN_DEPLOYED,
            "de.makibytes.registerwerk.blockchain.internal.deploy.EvmFactoryDeploymentSupport, VAULT_DEPLOYED_TOPIC, "
                    + VAULT_DEPLOYED,
            "de.makibytes.registerwerk.erc3643.internal.Erc3643DeploymentService, REGISTERWERK_SUITE_DEPLOYED_TOPIC, "
                    + SUITE_DEPLOYED,
            "de.makibytes.registerwerk.blockchain.api.ConfidentialTokenEvents, TOKEN_DEPLOYED_TOPIC, "
                    + "0xd17a40e5ca80f04a411743d36c637a274885f0b12cf89387d841218548717f30",
    })
    void matchesTheCompiledContractEvent(String owner, String field, String expected) throws Exception {
        Object actual = ReflectionTestUtils.getField(Class.forName(owner), field);

        assertThat(actual).isEqualTo(expected);
    }
}
