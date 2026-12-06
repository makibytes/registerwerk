package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.blockchain.api.StarknetFinalityReader;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The calldata of the Cairo ERC-20 admin entry points ({@code contracts/cairo/src/erc20/interface.cairo}):
 * {@code ContractAddress} is one felt, {@code u256} is (low, high), {@code felt252} reasons are short strings.
 */
@DisplayName("StarknetErc20AdminService — calldata")
class StarknetErc20AdminServiceTest {

    private static final UUID DEP_ID = UUID.randomUUID();
    private static final String CONTRACT = "0x04a2be89cf7db5e2d698da900bd6e3dec83b7cf11a2be89cf7db5e2d698da90";
    private static final String HOLDER = "0x49d36570d4e46f48e99674bd3fcc84644ddd6b96f7c741b1562b82f9e004dc7";
    private static final String OTHER = "0x1234";
    private static final BigInteger HOLDER_FELT = new BigInteger(HOLDER.substring(2), 16);

    private final AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
    private final ChainConfigRepository chains = mock(ChainConfigRepository.class);
    private final StarknetTokenService starknet = mock(StarknetTokenService.class);
    private StarknetErc20AdminService service;

    @BeforeEach
    void setUp() {
        AssetDeployment dep = new AssetDeployment();
        dep.setId(DEP_ID);
        dep.setAssetId(UUID.randomUUID());
        dep.setChain(Chain.STARKNET);
        dep.setNetwork(Network.TESTNET);
        dep.setContractAddress(CONTRACT);
        when(deployments.findById(DEP_ID)).thenReturn(Optional.of(dep));
        when(starknet.invokeContract(any(), anyString(), anyString(), anyList()))
                .thenReturn(CompletableFuture.completedFuture("0xtx"));
        when(starknet.shortStringToFeltPublic("court order")).thenReturn(BigInteger.valueOf(42));
        when(starknet.shortStringToFeltPublic("BaFin 4711")).thenReturn(BigInteger.valueOf(43));
        service = new StarknetErc20AdminService(deployments, chains, starknet);
    }

    @Test
    @DisplayName("whitelist, remove_from_whitelist, freeze_address and unfreeze_address take the account felt")
    void holderControls() {
        service.whitelist(DEP_ID, HOLDER).join();
        service.removeFromWhitelist(DEP_ID, HOLDER).join();
        service.freezeAddress(DEP_ID, HOLDER, "court order").join();
        service.unfreezeAddress(DEP_ID, HOLDER).join();

        verify(starknet).invokeContract(Network.TESTNET, CONTRACT, "whitelist", List.of(HOLDER_FELT));
        verify(starknet).invokeContract(Network.TESTNET, CONTRACT, "remove_from_whitelist", List.of(HOLDER_FELT));
        verify(starknet).invokeContract(Network.TESTNET, CONTRACT, "freeze_address",
                List.of(HOLDER_FELT, BigInteger.valueOf(42)));
        verify(starknet).invokeContract(Network.TESTNET, CONTRACT, "unfreeze_address", List.of(HOLDER_FELT));
    }

    @Test
    @DisplayName("mint passes the amount as a u256: low felt, then high felt")
    void mintEncodesU256() {
        BigInteger amount = BigInteger.ONE.shiftLeft(128).add(BigInteger.valueOf(5)); // low 5, high 1

        service.mint(DEP_ID, HOLDER, amount).join();

        verify(starknet).invokeContract(Network.TESTNET, CONTRACT, "mint",
                List.of(HOLDER_FELT, BigInteger.valueOf(5), BigInteger.ONE));
    }

    @Test
    @DisplayName("forced_transfer passes from, to, the u256 amount and the legal basis as a short string")
    void forcedTransfer() {
        service.forcedTransfer(DEP_ID, HOLDER, OTHER, BigInteger.valueOf(1000), "BaFin 4711").join();

        verify(starknet).invokeContract(Network.TESTNET, CONTRACT, "forced_transfer",
                List.of(HOLDER_FELT, BigInteger.valueOf(0x1234), BigInteger.valueOf(1000), BigInteger.ZERO,
                        BigInteger.valueOf(43)));
    }

    @Test
    @DisplayName("u256 refuses a negative number and one wider than 256 bits")
    void u256Bounds() {
        assertThat(StarknetErc20AdminService.u256(BigInteger.ZERO)).containsExactly(BigInteger.ZERO, BigInteger.ZERO);
        assertThatThrownBy(() -> StarknetErc20AdminService.u256(BigInteger.valueOf(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StarknetErc20AdminService.u256(BigInteger.ONE.shiftLeft(256)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a deployment that is not on chain yet is refused")
    void pendingDeploymentIsRefused() {
        AssetDeployment pending = new AssetDeployment();
        pending.setId(UUID.randomUUID());
        pending.setContractAddress("0x-PENDING-1");
        when(deployments.findById(pending.getId())).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> service.whitelist(pending.getId(), HOLDER)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("awaitAccepted returns once the sequencer included the transaction and fails on a revert")
    void awaitAccepted() {
        ChainConfig chain = new ChainConfig();
        chain.setId(UUID.randomUUID());
        chain.setIdentifier("STARKNET_SEPOLIA");
        chain.setChainType(ChainConfig.ChainType.STARKNET);
        chain.setNetworkType(ChainConfig.NetworkType.TESTNET);
        chain.setEnabled(true);
        when(chains.findByIdentifierStartingWith("STARKNET_")).thenReturn(List.of(chain));
        when(starknet.transactionResult(chain.getId(), "0xok")).thenReturn(StarknetFinalityReader.Result.included());
        when(starknet.transactionResult(chain.getId(), "0xbad"))
                .thenReturn(StarknetFinalityReader.Result.failed(null, null, "not whitelisted"));

        service.awaitAccepted(DEP_ID, "0xok");
        assertThatThrownBy(() -> service.awaitAccepted(DEP_ID, "0xbad"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("not whitelisted");
    }
}
