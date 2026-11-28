package de.makibytes.registerwerk.blockchain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.Keys;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.TransactionEncoder;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameter;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.Request;
import org.web3j.protocol.core.Response;
import org.web3j.protocol.core.methods.request.EthFilter;
import org.web3j.protocol.core.methods.response.EthBlock;
import org.web3j.protocol.core.methods.response.Log;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.protocol.http.HttpService;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins what the backend relies on from a Glamsterdam (Amsterdam) execution client, against
 * {@code anvil --hardfork amsterdam}:
 * <ul>
 *   <li>web3j still decodes blocks (which carry the new EIP-7928/7843 header fields) and receipts;</li>
 *   <li>a contract creation may use more than the EIP-7825 cap of 2^24 gas, because EIP-8037 applies that
 *       cap to execution gas only — the registry's 60M gas ceiling and 40M deploy fallback depend on it;</li>
 *   <li>EIP-7708 ETH-transfer logs come from the system address, so the registry's address-filtered
 *       {@code eth_getLogs} calls can never book them as token transfers.</li>
 * </ul>
 */
@Testcontainers
@DisplayName("Glamsterdam execution-layer compatibility (anvil --hardfork amsterdam)")
class EvmAmsterdamCompatibilityIT {

    private static final BigInteger TX_MAX_GAS_LIMIT = BigInteger.valueOf(1L << 24);
    private static final String EIP7708_SYSTEM_ADDRESS = "0xfffffffffffffffffffffffffffffffffffffffe";
    private static final String TRANSFER_TOPIC =
            "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef";
    private static final long CHAIN_ID = 11155111L;

    @Container
    static GenericContainer<?> anvil = new GenericContainer<>("ghcr.io/foundry-rs/foundry:v1.10.1")
            .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("anvil"))
            .withCommand("--host", "0.0.0.0", "--chain-id", Long.toString(CHAIN_ID),
                    "--hardfork", "amsterdam", "--gas-limit", "200000000")
            .withExposedPorts(8545)
            .waitingFor(Wait.forLogMessage(".*Listening on.*\\n", 1));

    @Test
    @DisplayName("deploys above the 2^24 execution-gas cap and decodes the block and receipt")
    void largeDeploymentAndNewHeaderFields() throws Exception {
        try (Web3j web3j = Web3j.build(new HttpService(rpcUrl()))) {
            Credentials deployer = fundedAccount(web3j);
            // PUSH2 24000, PUSH1 0, RETURN: deploys 24,000 zero bytes of code (~37M gas of state creation).
            String initCode = "0x615dc06000f3";
            BigInteger gasLimit = BigInteger.valueOf(45_000_000);

            TransactionReceipt receipt = send(web3j, deployer, RawTransaction.createTransaction(
                    CHAIN_ID, BigInteger.ZERO, gasLimit, "", BigInteger.ZERO, initCode,
                    BigInteger.valueOf(1_000_000_000L), BigInteger.valueOf(100_000_000_000L)));

            assertThat(receipt.isStatusOK()).isTrue();
            assertThat(receipt.getGasUsed()).isGreaterThan(TX_MAX_GAS_LIMIT);
            assertThat(web3j.ethGetCode(receipt.getContractAddress(), DefaultBlockParameterName.LATEST)
                    .send().getCode()).hasSize(2 + 24_000 * 2);

            EthBlock.Block block = web3j.ethGetBlockByNumber(
                    DefaultBlockParameter.valueOf(receipt.getBlockNumber()), true).send().getBlock();
            assertThat(block.getHash()).isEqualTo(receipt.getBlockHash());
            assertThat(block.getTransactions()).hasSize(1);
            assertThat(web3j.ethGetBlockByNumber(DefaultBlockParameterName.FINALIZED, false).send().hasError())
                    .isFalse();
        }
    }

    @Test
    @DisplayName("EIP-7708 ETH-transfer logs are emitted by the system address, not by any token")
    void ethTransferLogsComeFromTheSystemAddress() throws Exception {
        try (Web3j web3j = Web3j.build(new HttpService(rpcUrl()))) {
            Credentials sender = fundedAccount(web3j);
            String recipient = Credentials.create(Keys.createEcKeyPair()).getAddress();

            TransactionReceipt receipt = send(web3j, sender, RawTransaction.createEtherTransaction(
                    CHAIN_ID, BigInteger.ZERO, BigInteger.valueOf(500_000), recipient, BigInteger.ONE,
                    BigInteger.valueOf(1_000_000_000L), BigInteger.valueOf(100_000_000_000L)));

            assertThat(receipt.isStatusOK()).isTrue();
            assertThat(receipt.getLogs()).extracting(Log::getAddress)
                    .containsExactly(EIP7708_SYSTEM_ADDRESS);
            EthFilter anyAddressButSystem = new EthFilter(
                    DefaultBlockParameter.valueOf(receipt.getBlockNumber()),
                    DefaultBlockParameter.valueOf(receipt.getBlockNumber()), recipient);
            anyAddressButSystem.addSingleTopic(TRANSFER_TOPIC);
            assertThat(web3j.ethGetLogs(anyAddressButSystem).send().getLogs()).isEmpty();
        }
    }

    private static String rpcUrl() {
        return "http://" + anvil.getHost() + ":" + anvil.getMappedPort(8545);
    }

    /** A fresh key funded through anvil's cheat RPC, so no development private key is written down. */
    private static Credentials fundedAccount(Web3j web3j) throws Exception {
        Credentials account = Credentials.create(Keys.createEcKeyPair());
        Response<?> funded = new Request<>("anvil_setBalance",
                List.of(account.getAddress(), "0x56bc75e2d63100000"), // 100 ETH
                new HttpService(rpcUrl()), VoidResponse.class).send();
        assertThat(funded.hasError()).isFalse();
        return account;
    }

    private static TransactionReceipt send(Web3j web3j, Credentials from, RawTransaction tx) throws Exception {
        byte[] signed = TransactionEncoder.signMessage(tx, CHAIN_ID, from);
        var sent = web3j.ethSendRawTransaction(Numeric.toHexString(signed)).send();
        assertThat(sent.getError() == null ? null : sent.getError().getMessage()).isNull();
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) {
            var receipt = web3j.ethGetTransactionReceipt(sent.getTransactionHash()).send().getTransactionReceipt();
            if (receipt.isPresent()) {
                return receipt.get();
            }
            Thread.sleep(100);
        }
        throw new AssertionError("no receipt for " + sent.getTransactionHash());
    }

    public static class VoidResponse extends Response<Object> {}
}
