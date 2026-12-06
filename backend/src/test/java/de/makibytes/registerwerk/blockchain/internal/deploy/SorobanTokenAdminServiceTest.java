package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.stellar.sdk.KeyPair;
import org.stellar.sdk.scval.Scv;
import org.stellar.sdk.xdr.SCVal;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The arguments of the Soroban RWA token's operator functions ({@code contracts/soroban/token}, allowlist). */
@DisplayName("SorobanTokenAdminService — contract arguments")
class SorobanTokenAdminServiceTest {

    private static final UUID DEP_ID = UUID.randomUUID();
    private static final String TOKEN = "CA3D5KRYM6CB7OWQ6TWYRR3Z4T7GNZLKERYNZGGA5SOAOPIFY6YQGAXE";
    private static final String VERIFIER = "CDLZFC3SYJYDZT7K67VZ75HPJVIEUVNIXF47ZG2FB2RMQQVU2HHGCYSC";
    private static final String REGISTRY = KeyPair.random().getAccountId();
    private static final String HOLDER = KeyPair.random().getAccountId();

    private final AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
    private final SorobanTokenService soroban = mock(SorobanTokenService.class);
    private SorobanTokenAdminService service;

    @BeforeEach
    void setUp() {
        AssetDeployment dep = new AssetDeployment();
        dep.setId(DEP_ID);
        dep.setAssetId(UUID.randomUUID());
        dep.setChain(Chain.STELLAR);
        dep.setNetwork(Network.TESTNET);
        dep.setContractAddress(TOKEN);
        when(deployments.findById(DEP_ID)).thenReturn(Optional.of(dep));
        when(soroban.registryAccount(Network.TESTNET)).thenReturn(REGISTRY);
        when(soroban.read(Network.TESTNET, TOKEN, "identity_verifier", List.of())).thenReturn(Scv.toAddress(VERIFIER));
        when(soroban.invoke(any(), anyString(), anyString(), anyList()))
                .thenReturn(CompletableFuture.completedFuture("txhash"));
        service = new SorobanTokenAdminService(deployments, soroban);
    }

    @SuppressWarnings("unchecked")
    private List<SCVal> argsOf(String contract, String function) {
        ArgumentCaptor<List<SCVal>> args = ArgumentCaptor.forClass(List.class);
        verify(soroban).invoke(eq(Network.TESTNET), eq(contract), eq(function), args.capture());
        return args.getValue();
    }

    @Test
    @DisplayName("mint(to, amount, operator) calls the token with an i128 amount and the registry as operator")
    void mint() {
        assertThat(service.mint(DEP_ID, HOLDER, BigInteger.valueOf(250)).join()).isEqualTo("txhash");

        List<SCVal> args = argsOf(TOKEN, "mint");
        assertThat(Scv.fromAddress(args.get(0)).toString()).isEqualTo(HOLDER);
        assertThat(Scv.fromInt128(args.get(1))).isEqualTo(BigInteger.valueOf(250));
        assertThat(Scv.fromAddress(args.get(2)).toString()).isEqualTo(REGISTRY);
    }

    @Test
    @DisplayName("allow and disallow go to the token's identity verifier, read from the token")
    void allowlist() {
        service.whitelist(DEP_ID, HOLDER).join();
        service.removeFromWhitelist(DEP_ID, HOLDER).join();

        assertThat(Scv.fromAddress(argsOf(VERIFIER, "allow").get(0)).toString()).isEqualTo(HOLDER);
        assertThat(Scv.fromAddress(argsOf(VERIFIER, "disallow").get(1)).toString()).isEqualTo(REGISTRY);
    }

    @Test
    @DisplayName("set_address_frozen carries the flag; forced_transfer carries from, to, amount and operator")
    void freezeAndForcedTransfer() {
        service.setAddressFrozen(DEP_ID, HOLDER, true).join();
        String other = KeyPair.random().getAccountId();
        service.forcedTransfer(DEP_ID, HOLDER, other, BigInteger.TEN).join();

        List<SCVal> freeze = argsOf(TOKEN, "set_address_frozen");
        assertThat(Scv.fromBoolean(freeze.get(1))).isTrue();
        List<SCVal> forced = argsOf(TOKEN, "forced_transfer");
        assertThat(Scv.fromAddress(forced.get(1)).toString()).isEqualTo(other);
        assertThat(Scv.fromInt128(forced.get(2))).isEqualTo(BigInteger.TEN);
        assertThat(Scv.fromAddress(forced.get(3)).toString()).isEqualTo(REGISTRY);
    }

    @Test
    @DisplayName("an amount that is not a positive i128 is refused before anything is sent")
    void amountBounds() {
        assertThatThrownBy(() -> service.mint(DEP_ID, HOLDER, BigInteger.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.mint(DEP_ID, HOLDER, BigInteger.ONE.shiftLeft(127)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
