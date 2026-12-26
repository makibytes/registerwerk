package de.makibytes.registerwerk.blockchain.internal;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.chain.api.RpcNodeChainVerifier.Outcome;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameter;
import org.web3j.protocol.core.Request;
import org.web3j.protocol.core.methods.response.EthBlock;

import java.math.BigInteger;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Answers.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("RpcChainIdentityChecker: chain id + genesis pin (P4C-1)")
class RpcChainIdentityCheckerTest {

    private ChainConfigRepository repo;
    private RpcChainIdentityChecker checker;
    private SimpleMeterRegistry meters;
    private ChainConfig chain;

    @BeforeEach
    void setUp() {
        repo = mock(ChainConfigRepository.class);
        meters = new SimpleMeterRegistry();
        checker = new RpcChainIdentityChecker(null, null, repo, meters, 5,
                new LocalDevChainRepinPolicy(false, false, "http://anvil:8545"),
                mock(org.springframework.context.ApplicationEventPublisher.class),
                mock(org.springframework.transaction.PlatformTransactionManager.class));
        chain = new ChainConfig();
        chain.setId(UUID.randomUUID());
        chain.setIdentifier("ETHEREUM_MAINNET");
        chain.setChainType(ChainConfig.ChainType.EVM);
        chain.setChainId(1L);
    }

    private static Web3j node(long chainId, String genesisHash) throws Exception {
        return node(chainId, genesisHash, "0x0");
    }

    /** A node whose answer for block 0 is a block with this hash and number; a null hash means it has no such block. */
    private static Web3j node(long chainId, String hash, String number) throws Exception {
        Web3j w = mock(Web3j.class, RETURNS_DEEP_STUBS);
        var idResp = mock(org.web3j.protocol.core.methods.response.EthChainId.class);
        when(idResp.getChainId()).thenReturn(BigInteger.valueOf(chainId));
        when(w.ethChainId().sendAsync()).thenReturn(CompletableFuture.completedFuture(idResp));
        EthBlock.Block block = null;
        if (hash != null) {
            block = new EthBlock.Block();
            block.setHash(hash);
            block.setNumber(number);
        }
        var blockResp = mock(EthBlock.class);
        when(blockResp.getBlock()).thenReturn(block);
        // What a node with pruned history calls "earliest" is a recent block; only block 0 is the genesis.
        var recent = new EthBlock.Block();
        recent.setHash("0xpruningboundary");
        recent.setNumber("0x3c14dc0");
        var recentResp = mock(EthBlock.class);
        when(recentResp.getBlock()).thenReturn(recent);
        @SuppressWarnings("unchecked")
        Request<?, EthBlock> atZero = mock(Request.class);
        when(atZero.sendAsync()).thenReturn(CompletableFuture.completedFuture(blockResp));
        @SuppressWarnings("unchecked")
        Request<?, EthBlock> elsewhere = mock(Request.class);
        when(elsewhere.sendAsync()).thenReturn(CompletableFuture.completedFuture(recentResp));
        doAnswer(call -> "0x0".equals(call.<DefaultBlockParameter>getArgument(0).getValue()) ? atZero : elsewhere)
                .when(w).ethGetBlockByNumber(any(), eq(false));
        return w;
    }

    @Test
    @DisplayName("a node answering chain id 137 on a chain pinned to 1 is a MISMATCH")
    void foreignChainIdMismatch() throws Exception {
        assertThat(checker.checkEvm(chain, node(137, "0xabc")).outcome()).isEqualTo(Outcome.MISMATCH);
        assertThat(meters.counter("registerwerk.rpc.chain_mismatch", "chain", "ETHEREUM_MAINNET").count()).isEqualTo(1.0);
        verify(repo, never()).pinGenesisHashIfAbsent(any(), anyString());
    }

    @Test
    @DisplayName("the first matching node pins the genesis hash; a later node with another genesis is a MISMATCH")
    void genesisPinnedThenEnforced() throws Exception {
        when(repo.pinGenesisHashIfAbsent(chain.getId(), "0xgenesis")).thenReturn(1);
        assertThat(checker.checkEvm(chain, node(1, "0xGENESIS")).outcome()).isEqualTo(Outcome.MATCH);
        assertThat(chain.getGenesisHash()).isEqualTo("0xgenesis");

        assertThat(checker.checkEvm(chain, node(1, "0xgenesis")).outcome()).isEqualTo(Outcome.MATCH);
        assertThat(checker.checkEvm(chain, node(1, "0xforkedgenesis")).outcome()).isEqualTo(Outcome.MISMATCH);
    }

    @Test
    @DisplayName("an unpinned chain id cannot be verified (and never captures a genesis hash)")
    void unpinnedChainIdUnverifiable() throws Exception {
        chain.setChainId(null);
        assertThat(checker.checkEvm(chain, node(1, "0xg")).outcome()).isEqualTo(Outcome.UNVERIFIABLE);
        verify(repo, never()).pinGenesisHashIfAbsent(any(), anyString());
    }

    @Test
    @DisplayName("a node that cannot serve block 0 is unverifiable and pins nothing")
    void prunedNodeWithoutBlockZero() throws Exception {
        assertThat(checker.checkEvm(chain, node(1, null, null)).outcome()).isEqualTo(Outcome.UNVERIFIABLE);
        verify(repo, never()).pinGenesisHashIfAbsent(any(), anyString());
    }

    @Test
    @DisplayName("an answer for block 0 that carries another block number is not taken as the genesis")
    void otherBlockInPlaceOfZero() throws Exception {
        assertThat(checker.checkEvm(chain, node(1, "0xlater", "0x3c14dc0")).outcome())
                .isEqualTo(Outcome.UNVERIFIABLE);
        verify(repo, never()).pinGenesisHashIfAbsent(any(), anyString());
    }
}
