package de.makibytes.registerwerk.chain.web;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapabilities;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapability;
import de.makibytes.registerwerk.chain.web.dto.CryptoStatusResponse;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverride;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrides;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("The emergency banner's status endpoint")
class CryptoStatusControllerTest {

    private final CryptoPolicy policy = mock(CryptoPolicy.class);
    private final AlgorithmOverrides overrides = mock(AlgorithmOverrides.class);
    private final ChainCryptoCapabilities capabilities = mock(ChainCryptoCapabilities.class);
    private final ChainConfigRepository chains = mock(ChainConfigRepository.class);
    private final CryptoStatusController controller =
            new CryptoStatusController(policy, overrides, capabilities, chains);

    private static Authentication as(String role) {
        return new UsernamePasswordAuthenticationToken("u", "n/a", List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    private ChainConfig chain(ChainConfig.ChainType type, String name) {
        ChainConfig chain = new ChainConfig();
        ReflectionTestUtils.setField(chain, "id", UUID.randomUUID());
        chain.setChainType(type);
        chain.setIdentifier(name);
        chain.setDisplayName(name);
        return chain;
    }

    /** secp256k1 and Ed25519 broken, on an EVM chain, a Canton chain and a disabled Solana capability. */
    private void broken() {
        when(policy.overriddenStates()).thenReturn(Map.of(
                AlgorithmId.ECDSA_SECP256K1, AlgorithmState.BROKEN,
                AlgorithmId.ED25519, AlgorithmState.BROKEN,
                AlgorithmId.SHA_256, AlgorithmState.DEPRECATED));
        ChainConfig evm = chain(ChainConfig.ChainType.EVM, "Base");
        ChainConfig canton = chain(ChainConfig.ChainType.CANTON, "Canton");
        ChainConfig solana = chain(ChainConfig.ChainType.SOLANA, "Solana");
        when(chains.findAll()).thenReturn(List.of(evm, canton, solana));
        when(capabilities.list()).thenReturn(List.of(
                new ChainCryptoCapability(evm.getId(), "EOA", "ecdsa-secp256k1",
                        ChainCryptoCapability.Status.ACTIVE, null, null),
                new ChainCryptoCapability(canton.getId(), "CANTON_PARTY", "ed25519",
                        ChainCryptoCapability.Status.ACTIVE, null, null),
                new ChainCryptoCapability(solana.getId(), "SOLANA_ACCOUNT", "ed25519",
                        ChainCryptoCapability.Status.DISABLED, null, null)));
        when(capabilities.implemented(any(), any(), any())).thenReturn(true);
        when(overrides.open()).thenReturn(List.of(new AlgorithmOverride(AlgorithmId.ECDSA_SECP256K1, "freeze",
                UUID.randomUUID(), null, Instant.now().plusSeconds(60))));
    }

    @Test
    @DisplayName("with no algorithm declared broken the level is OK and nothing is listed")
    void ok() {
        when(policy.overriddenStates()).thenReturn(Map.of());
        when(overrides.open()).thenReturn(List.of());

        CryptoStatusResponse status = controller.status(as("REGISTRY_ADMIN"));

        assertThat(status.level()).isEqualTo("OK");
        assertThat(status.brokenAlgorithms()).isEmpty();
        assertThat(status.blockedChains()).isEmpty();
    }

    @Test
    @DisplayName("staff see the broken algorithms, the open windows and the chains whose signing is affected")
    void staffView() {
        broken();

        CryptoStatusResponse status = controller.status(as("COMPLIANCE_OFFICER"));

        assertThat(status.level()).isEqualTo("BROKEN");
        assertThat(status.brokenAlgorithms()).containsExactly("ecdsa-secp256k1", "ed25519");
        assertThat(status.deprecatedAlgorithms()).containsExactly("sha256");
        assertThat(status.breakGlass()).singleElement().satisfies(w -> assertThat(w.reason()).isEqualTo("freeze"));
        // Canton signs on the participant, and the Solana capability is switched off: only the EVM chain is listed.
        assertThat(status.blockedChains()).singleElement().satisfies(c -> {
            assertThat(c.chainDisplayName()).isEqualTo("Base");
            assertThat(c.overridden()).isTrue();
        });
    }

    @Test
    @DisplayName("a customer sees that an algorithm is broken, but neither the chains nor the windows' reasons")
    void customerView() {
        broken();

        CryptoStatusResponse status = controller.status(as("INVESTOR"));

        assertThat(status.level()).isEqualTo("BROKEN");
        assertThat(status.brokenAlgorithms()).containsExactly("ecdsa-secp256k1", "ed25519");
        assertThat(status.blockedChains()).isEmpty();
        assertThat(status.breakGlass()).isEmpty();
    }
}
