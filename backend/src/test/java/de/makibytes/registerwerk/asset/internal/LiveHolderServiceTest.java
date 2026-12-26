package de.makibytes.registerwerk.asset.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.asset.web.dto.LiveHolderResponse;
import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.chain.api.Chain;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetDeploymentRepository;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.shared.TransientChainException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.web3j.protocol.core.methods.request.EthFilter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.crypto.Hash;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.methods.response.EthLog;
import org.web3j.protocol.core.Response;
import org.web3j.utils.Numeric;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("LiveHolderService — balances per token standard from on-chain events")
class LiveHolderServiceTest {

    private static final String ZERO = "0x" + "0".repeat(40);
    private static final String ALICE = "0x" + "a1".repeat(20);
    private static final String BOB = "0x" + "b2".repeat(20);

    private static final String TRANSFER = Hash.sha3String("Transfer(address,address,uint256)");
    private static final String SINGLE = Hash.sha3String("TransferSingle(address,address,address,uint256,uint256)");
    private static final String BATCH = Hash.sha3String("TransferBatch(address,address,address,uint256[],uint256[])");
    private static final String VALUE = Hash.sha3String("TransferValue(uint256,uint256,uint256)");

    private final AssetDeploymentRepository deployments = mock(AssetDeploymentRepository.class);
    private final AssetRepository assets = mock(AssetRepository.class);
    private final BlockchainClientRegistry clients = mock(BlockchainClientRegistry.class);
    private final Web3j web3j = mock(Web3j.class, RETURNS_DEEP_STUBS);
    private final LiveHolderService service = new LiveHolderService(deployments, mock(HolderService.class),
            mock(LegalEntityRepository.class), clients, assets);
    private final UUID deploymentId = UUID.randomUUID();
    private final List<EthLog.LogResult<?>> logs = new ArrayList<>();

    private void givenDeployment(TokenStandard standard, Chain chain) {
        AssetDeployment deployment = new AssetDeployment();
        deployment.setId(deploymentId);
        deployment.setAssetId(UUID.randomUUID());
        deployment.setChain(chain);
        deployment.setNetwork(Network.TESTNET);
        deployment.setContractAddress("0x" + "c".repeat(40));
        when(deployments.findById(deploymentId)).thenReturn(Optional.of(deployment));
        Asset asset = new Asset();
        asset.setId(deployment.getAssetId());
        asset.setTokenStandard(standard);
        when(assets.findById(deployment.getAssetId())).thenReturn(Optional.of(asset));
    }

    private static String word(BigInteger value) {
        return Numeric.toHexStringWithPrefixZeroPadded(value, 64);
    }

    private static String addressTopic(String address) {
        return word(Numeric.toBigInt(address));
    }

    private static String data(long... values) {
        StringBuilder out = new StringBuilder("0x");
        for (long v : values) {
            out.append(word(BigInteger.valueOf(v)).substring(2));
        }
        return out.toString();
    }

    /** Appends a log; {@code position} orders it (block, then log index). */
    private void log(int position, String data, String... topics) {
        EthLog.LogObject entry = new EthLog.LogObject();
        entry.setTopics(Arrays.asList(topics));
        entry.setData(data);
        entry.setBlockNumber("0x" + Integer.toHexString(1 + position / 10));
        entry.setLogIndex("0x" + Integer.toHexString(position % 10));
        logs.add(entry);
    }

    private List<LiveHolderResponse> holders() throws IOException {
        EthLog response = new EthLog();
        response.setResult(logs);
        when(clients.getEvmClient(any())).thenReturn(web3j);
        when(web3j.ethGetLogs(any()).send()).thenReturn(response);
        return service.refreshLiveHolders(deploymentId).orElseThrow();
    }

    private static org.assertj.core.groups.Tuple balance(String wallet, long units) {
        return tuple(wallet, BigDecimal.valueOf(units));
    }

    @Test
    @DisplayName("ERC-20: amounts are netted; the zero address of mints and burns is not a holder")
    void erc20() throws IOException {
        givenDeployment(TokenStandard.ERC20, Chain.ETHEREUM);
        log(0, data(100), TRANSFER, addressTopic(ZERO), addressTopic(ALICE));
        log(1, data(40), TRANSFER, addressTopic(ALICE), addressTopic(BOB));
        log(2, data(5), TRANSFER, addressTopic(BOB), addressTopic(ZERO));

        assertThat(holders()).extracting(LiveHolderResponse::walletAddress, LiveHolderResponse::balance)
                .containsExactlyInAnyOrder(balance(ALICE, 60), balance(BOB, 35));
    }

    @Test
    @DisplayName("ERC-721: the token id is indexed and each token counts as one")
    void erc721() throws IOException {
        givenDeployment(TokenStandard.ERC721, Chain.ETHEREUM);
        for (int token = 1; token <= 3; token++) {
            log(token, "0x", TRANSFER, addressTopic(ZERO), addressTopic(ALICE), word(BigInteger.valueOf(token)));
        }
        log(4, "0x", TRANSFER, addressTopic(ALICE), addressTopic(BOB), word(BigInteger.TWO));

        assertThat(holders()).extracting(LiveHolderResponse::walletAddress, LiveHolderResponse::balance)
                .containsExactlyInAnyOrder(balance(ALICE, 2), balance(BOB, 1));
    }

    @Test
    @DisplayName("ERC-1155: single and batch transfers add up over all token ids")
    void erc1155() throws IOException {
        givenDeployment(TokenStandard.ERC1155, Chain.POLYGON);
        log(0, data(7, 10), SINGLE, addressTopic(ALICE), addressTopic(ZERO), addressTopic(ALICE));
        String batch = "0x" + FunctionEncoder.encodeConstructor(List.<Type>of(
                new DynamicArray<>(Uint256.class, new Uint256(8), new Uint256(9)),
                new DynamicArray<>(Uint256.class, new Uint256(20), new Uint256(30))));
        log(1, batch, BATCH, addressTopic(ALICE), addressTopic(ZERO), addressTopic(ALICE));
        log(2, data(8, 15), SINGLE, addressTopic(ALICE), addressTopic(ALICE), addressTopic(BOB));

        assertThat(holders()).extracting(LiveHolderResponse::walletAddress, LiveHolderResponse::balance)
                .containsExactlyInAnyOrder(balance(ALICE, 45), balance(BOB, 15));
    }

    @Test
    @DisplayName("ERC-3525: an owner holds the sum of its tokens' values, which move with the token")
    void erc3525() throws IOException {
        givenDeployment(TokenStandard.ERC3525, Chain.ETHEREUM);
        BigInteger one = BigInteger.ONE;
        BigInteger two = BigInteger.TWO;
        // _mintToken emits Transfer and then TransferValue(0, id, value).
        log(0, "0x", TRANSFER, addressTopic(ZERO), addressTopic(ALICE), word(one));
        log(1, data(100), VALUE, word(BigInteger.ZERO), word(one));
        log(2, "0x", TRANSFER, addressTopic(ZERO), addressTopic(BOB), word(two));
        log(3, data(1), VALUE, word(BigInteger.ZERO), word(two));
        log(4, data(30), VALUE, word(one), word(two));
        // A value burn (Einziehung), then token 2 changes hands with its value.
        log(5, data(11), VALUE, word(one), word(BigInteger.ZERO));
        log(6, "0x", TRANSFER, addressTopic(BOB), addressTopic(ALICE), word(two));

        assertThat(holders()).extracting(LiveHolderResponse::walletAddress, LiveHolderResponse::balance)
                .containsExactly(balance(ALICE, 90));
    }

    @ParameterizedTest(name = "{0} deployments have no live view")
    @EnumSource(value = Chain.class, names = {"SOLANA", "STARKNET", "STELLAR", "CANTON"})
    void otherChainsHaveNoLiveView(Chain chain) {
        givenDeployment(TokenStandard.ERC20, chain);

        assertThat(service.refreshLiveHolders(deploymentId)).isEmpty();
        verifyNoInteractions(clients);
    }

    @ParameterizedTest(name = "{0} amounts are encrypted: no live view")
    @EnumSource(value = TokenStandard.class, names = {"CONF_ERC20", "CONF_ERC3643"})
    void confidentialTokensHaveNoLiveView(TokenStandard standard) {
        givenDeployment(standard, Chain.ETHEREUM);

        assertThat(service.refreshLiveHolders(deploymentId)).isEmpty();
        verifyNoInteractions(clients);
    }

    @Test
    @DisplayName("an RPC error is a transient chain error, not an empty holder list or a crash")
    void rpcErrorsAreTransient() throws IOException {
        givenDeployment(TokenStandard.ERC20, Chain.ETHEREUM);
        EthLog failed = new EthLog();
        failed.setError(new Response.Error(-32000, "query returned more than 10000 results"));
        when(clients.getEvmClient(any())).thenReturn(web3j);
        when(web3j.ethGetLogs(any()).send()).thenReturn(failed);

        assertThatThrownBy(() -> service.refreshLiveHolders(deploymentId))
                .isInstanceOf(TransientChainException.class)
                .hasMessageContaining("more than 10000 results");
    }

    @Test
    @DisplayName("the history is read from the deployment's creation block, not from the node's oldest block")
    void readsFromTheCreationBlock() throws IOException {
        givenDeployment(TokenStandard.ERC20, Chain.ETHEREUM);
        deployments.findById(deploymentId).orElseThrow().setBlockNumber(4321L);

        holders();

        ArgumentCaptor<EthFilter> filter = ArgumentCaptor.forClass(EthFilter.class);
        verify(web3j, atLeastOnce()).ethGetLogs(filter.capture());
        assertThat(filter.getValue().getFromBlock().getValue()).isEqualTo("0x10e1");
    }
}
