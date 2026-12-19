package de.makibytes.registerwerk.blockchain.api;

import de.makibytes.registerwerk.blockchain.internal.NonceCoordinator;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmUseGate;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.finality.api.ChainQuarantinePort;
import de.makibytes.registerwerk.wallet.api.SmartAccountSigner;
import de.makibytes.registerwerk.wallet.api.SmartAccountRecovery;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import de.makibytes.registerwerk.wallet.internal.SoftwareEvmSigner;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Bool;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.DynamicBytes;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.Utf8String;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.abi.datatypes.generated.Uint8;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.Keys;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.TransactionEncoder;
import org.web3j.protocol.Web3j;
import org.web3j.abi.datatypes.generated.Uint32;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.Request;
import org.web3j.protocol.core.Response;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.TransactionReceipt;
import org.web3j.protocol.http.HttpService;
import org.web3j.utils.Numeric;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.time.Instant;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The backend's signing path against the real contracts on {@code anvil --hardfork amsterdam}: the EIP-712 digests the
 * backend computes, its ABI encoding of the batch and of the two signatures, and the SLH-DSA signature of a
 * Bouncy Castle key all have to be what {@code RegistryAccount} expects, or nothing here goes through.
 *
 * <p>The bytecode under {@code evm-fixtures/} comes from {@code node scripts/gen-evm-fixtures.mjs}; the contracts
 * workflow fails when it no longer matches the sources.
 */
@Testcontainers
@DisplayName("Registry smart account: backend signing against the deployed contracts")
class RegistrySmartAccountIT {

    private static final long CHAIN_ID = 11155111L;
    private static final UUID CHAIN = UUID.randomUUID();
    private static final BouncyCastleProvider BC = new BouncyCastleProvider();

    @Container
    static GenericContainer<?> anvil = new GenericContainer<>("ghcr.io/foundry-rs/foundry:v1.10.1")
            .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("anvil"))
            .withCommand("--host", "0.0.0.0", "--chain-id", Long.toString(CHAIN_ID), "--hardfork", "amsterdam",
                    "--gas-limit", "200000000")
            .withExposedPorts(8545)
            .waitingFor(Wait.forLogMessage(".*Listening on.*\\n", 1));

    private static Web3j web3j;
    private static Credentials gasPayer;
    private static Credentials ecdsaKey;
    private static String verifier;
    private static String account;
    private static String issuer;
    private static String subject;
    private static byte[] pqPublicKey;
    private static SmartAccountSigner signer;

    private static final long DELAY = 7 * 24 * 3600;

    /** The offline recovery key: the backend never signs with it, the test stands in for the operator who does. */
    private static KeyPair recovery;

    private static final AtomicLong nonces = new AtomicLong(1);
    /** Seconds the chain was moved ahead; the backend's clock moves with it, as real clocks would. */
    private static final AtomicLong warped = new AtomicLong();
    private static final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.now().plusSeconds(warped.get());
        }
    };
    private static HttpService rpc;
    private static EvmContractService evm;
    private static RegistryAccountClient accounts;

    @BeforeAll
    static void deploy() throws Exception {
        rpc = new HttpService(rpcUrl());
        web3j = Web3j.build(rpc);
        Credentials deployer = funded();
        gasPayer = funded();
        ecdsaKey = Credentials.create(Keys.createEcKeyPair()); // signs, never holds ether

        KeyPair pq = slhDsaKeys();
        pqPublicKey = rawKey(pq);
        recovery = slhDsaKeys();

        verifier = deploy(deployer, "SlhDsaSha2128sVerifier", "");
        account = deploy(deployer, "RegistryAccount", FunctionEncoder.encodeConstructor(List.of(
                new Address("0x0000000000000000000000000000000000004337"),
                new DynamicArray<>(DynamicBytes.class, List.of(
                        new DynamicBytes(Numeric.hexStringToByteArray(ecdsaKey.getAddress())),
                        new DynamicBytes(concat(Numeric.hexStringToByteArray(verifier), pqPublicKey)))),
                new DynamicBytes(concat(Numeric.hexStringToByteArray(verifier), rawKey(recovery))),
                new Uint32(BigInteger.valueOf(DELAY)))));
        issuer = deploy(deployer, "RegistryClaimIssuer",
                FunctionEncoder.encodeConstructor(List.of(new Address(account))));
        subject = deploy(deployer, "MockClaimSubject",
                FunctionEncoder.encodeConstructor(List.of(new Address(account))));
        signer = signerWith(pq);

        ChainConfig chain = mock(ChainConfig.class);
        when(chain.getId()).thenReturn(CHAIN);
        when(chain.getIdentifier()).thenReturn("ETHEREUM_SEPOLIA");
        when(chain.getNetworkType()).thenReturn(ChainConfig.NetworkType.TESTNET);
        when(chain.getChainId()).thenReturn(CHAIN_ID);
        ChainConfigRepository chains = mock(ChainConfigRepository.class);
        when(chains.findById(CHAIN)).thenReturn(Optional.of(chain));
        when(chain.isEnabled()).thenReturn(true);
        when(chain.getChainType()).thenReturn(ChainConfig.ChainType.EVM);
        BlockchainClientRegistry clients = mock(BlockchainClientRegistry.class);
        when(clients.getEvmClientByIdentifier("ETHEREUM_SEPOLIA")).thenReturn(web3j);
        WalletSigner wallets = mock(WalletSigner.class);
        when(wallets.evmFeePayer(CHAIN)).thenReturn(new SoftwareEvmSigner(gasPayer));

        // The fleet-wide nonce lease needs a database; here the node's pending count does.
        NonceCoordinator coordinator = mock(NonceCoordinator.class);
        when(coordinator.withReservedNonce(anyLong(), anyString(), any(), any())).thenAnswer(call ->
                call.<NonceCoordinator.NonceCallback<?>>getArgument(3).withNonce(pendingCount(call.getArgument(1))));
        when(coordinator.withNonce(anyLong(), anyString(), any(), any())).thenAnswer(call ->
                call.<NonceCoordinator.NonceCallback<?>>getArgument(3).withNonce(pendingCount(call.getArgument(1))));

        accounts = new RegistryAccountClient(chains, clients, addresses(verifier), () -> wallets,
                () -> BigInteger.valueOf(nonces.getAndIncrement()), Duration.ofHours(1), clock);
        evm = new EvmContractService(clients, chains, wallets, coordinator, mock(ChainQuarantinePort.class));
        evm.setRegistryAccounts(accounts);
    }

    @Test
    @DisplayName("enrolment accepts the account that lists these two keys, and no other key or verifier")
    void enrolmentProvesControlOnChain() throws Exception {
        accounts.requireControlled(CHAIN, signer, rawKey(recovery));

        assertThatThrownBy(() -> accounts.requireControlled(CHAIN, signer, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("was not declared");
        assertThatThrownBy(() -> accounts.requireControlled(CHAIN, signer, rawKey(slhDsaKeys())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("was not declared");
        assertThatThrownBy(() -> accounts.requireControlled(CHAIN, signerWith(slhDsaKeys()), rawKey(recovery)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not require exactly");
        assertThatThrownBy(() -> accounts.requireControlled(CHAIN, new SmartAccountSigner(issuer,
                new SoftwareEvmSigner(ecdsaKey), signerKey(slhDsaKeys()), pqPublicKey, AlgorithmUseGate.OPEN),
                rawKey(recovery)))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("the no-op sent on enrolment goes through and is recorded, so roles can be handed over")
    void theAccountIsProvenOperable() throws Exception {
        String txHash = new RegistryAccountOperations(accounts, evm).proveOperable(CHAIN, signer);

        assertThat(txHash).startsWith("0x");
        Function proven = new Function("hasRunSignedExecution", List.of(), List.of(new TypeReference<Bool>() {}));
        String value = web3j.ethCall(Transaction.createEthCallTransaction(null, account,
                FunctionEncoder.encode(proven)), DefaultBlockParameterName.LATEST).send().getValue();
        assertThat((Boolean) FunctionReturnDecoder.decode(value, proven.getOutputParameters()).getFirst().getValue())
                .isTrue();
    }

    @Test
    @DisplayName("a claim is recorded and added to the identity in one execution sent by the gas payer, then revoked")
    void claimIssueAndRevocation() throws Exception {
        byte[] data = "claim-data".getBytes(StandardCharsets.UTF_8);
        Function register = new Function("registerClaim",
                List.of(new Address(subject), new Uint256(BigInteger.ONE), new DynamicBytes(data)), List.of());
        Function addClaim = new Function("addClaim",
                List.of(new Uint256(BigInteger.ONE), new Uint256(BigInteger.valueOf(7913)), new Address(issuer),
                        new DynamicBytes(new byte[0]), new DynamicBytes(data), new Utf8String("")), List.of());

        TransactionReceipt issued = broadcast(evm.prepareDurableBatch(CHAIN, web3j, signer,
                List.of(new ContractCall(issuer, register), new ContractCall(subject, addClaim))));

        assertThat(issued.isStatusOK()).isTrue();
        assertThat(issued.getFrom()).isEqualToIgnoringCase(gasPayer.getAddress());
        assertThat(issued.getTo()).isEqualToIgnoringCase(account);
        assertThat(statusOf(data)).isEqualTo(1);

        // A number the account has seen is skipped, as after a database restore.
        nonces.set(1);
        Function revoke = new Function("revokeClaim",
                List.of(new Address(subject), new Uint256(BigInteger.ONE), new DynamicBytes(data)), List.of());
        TransactionReceipt revoked = broadcast(evm.prepareDurable(CHAIN, web3j, signer, issuer, revoke));

        assertThat(revoked.isStatusOK()).isTrue();
        assertThat(statusOf(data)).isEqualTo(2);
    }

    @Test
    @DisplayName("the synchronous path routes through the account too")
    void synchronousSendRoutesThroughTheAccount() throws Exception {
        byte[] data = "sync".getBytes(StandardCharsets.UTF_8);
        Function register = new Function("registerClaim",
                List.of(new Address(subject), new Uint256(BigInteger.TWO), new DynamicBytes(data)), List.of());

        TransactionReceipt receipt = evm.send(CHAIN, web3j, signer, issuer, register);

        assertThat(receipt.getTo()).isEqualToIgnoringCase(account);
    }

    @Test
    @DisplayName("a call that would fail is refused before anything is signed for the gas payer")
    void aFailingCallIsRefusedAtPreparation() {
        Function revokeUnknown = new Function("revokeClaim",
                List.of(new Address(subject), new Uint256(BigInteger.TEN), new DynamicBytes(new byte[1])), List.of());

        assertThatThrownBy(() -> evm.prepareDurable(CHAIN, web3j, signer, issuer, revokeUnknown))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("rotation replaces the post-quantum key: the account then answers to the new one only")
    void rotationReplacesThePostQuantumKey() throws Exception {
        KeyPair next = slhDsaKeys();
        SmartAccountSigner rotated = signerWith(next);

        String txHash = new RegistryAccountOperations(accounts, evm).rotate(CHAIN, signer, rotated);

        assertThat(txHash).startsWith("0x");
        accounts.requireControlled(CHAIN, rotated, rawKey(recovery));
        assertThatThrownBy(() -> accounts.requireControlled(CHAIN, signer, rawKey(recovery)))
                .isInstanceOf(IllegalArgumentException.class);
        // Back to the first key, so the other tests do not depend on the order they run in.
        new RegistryAccountOperations(accounts, evm).rotate(CHAIN, rotated, signer);
        accounts.requireControlled(CHAIN, signer, rawKey(recovery));
    }

    @Test
    @DisplayName("recovery: proposed with the offline key, refused by the signers, then executed after the delay")
    void recoveryWithTheOfflineKey() throws Exception {
        RegistryAccountOperations operations = new RegistryAccountOperations(accounts, evm);
        SmartAccountSigner replacement = signerWith(slhDsaKeys());

        operations.proposeRecovery(CHAIN, replacement, signOffline(recovery, operations.recoveryDigest(CHAIN,
                replacement)));
        SmartAccountRecovery proposed = operations.recovery(CHAIN, account);
        assertThat(proposed.proposed()).isTrue();
        assertThat(proposed.delaySeconds()).isEqualTo(DELAY);
        assertThat(proposed.recoveryPublicKey()).isEqualTo(Numeric.toHexString(rawKey(recovery)));
        assertThat(proposed.dueAt()).isAfter(clock.instant().plusSeconds(DELAY - 600));
        assertThatThrownBy(() -> accounts.requireControlled(CHAIN, signer, rawKey(recovery)))
                .hasMessageContaining("is proposed");
        assertThatThrownBy(() -> operations.executeRecovery(CHAIN, replacement)).isInstanceOf(RuntimeException.class);

        operations.cancelRecovery(CHAIN, signer);
        assertThat(operations.recovery(CHAIN, account).proposed()).isFalse();

        operations.proposeRecovery(CHAIN, replacement, signOffline(recovery, operations.recoveryDigest(CHAIN,
                replacement)));
        warp(DELAY);
        operations.executeRecovery(CHAIN, replacement);

        accounts.requireControlled(CHAIN, replacement, rawKey(recovery));
        assertThatThrownBy(() -> accounts.requireControlled(CHAIN, signer, rawKey(recovery)))
                .isInstanceOf(IllegalArgumentException.class);
        operations.rotate(CHAIN, replacement, signer);
    }

    @Test
    @DisplayName("the recovery key is replaced and removed by the account, a new one proving itself first")
    void theRecoveryKeyIsSetByTheAccount() throws Exception {
        RegistryAccountOperations operations = new RegistryAccountOperations(accounts, evm);
        KeyPair next = slhDsaKeys();

        String digest = operations.recoveryKeyDigest(CHAIN, account, rawKey(next), DELAY);
        assertThatThrownBy(() -> operations.setRecoveryKey(CHAIN, signer, rawKey(next), DELAY,
                signOffline(recovery, digest))).isInstanceOf(RuntimeException.class);
        operations.setRecoveryKey(CHAIN, signer, rawKey(next), DELAY, signOffline(next, digest));
        accounts.requireControlled(CHAIN, signer, rawKey(next));

        operations.setRecoveryKey(CHAIN, signer, null, 0, null);
        assertThat(operations.recovery(CHAIN, account).recoveryKey()).isNull();
        accounts.requireControlled(CHAIN, signer, null);

        operations.setRecoveryKey(CHAIN, signer, rawKey(recovery), DELAY,
                signOffline(recovery, operations.recoveryKeyDigest(CHAIN, account, rawKey(recovery), DELAY)));
        accounts.requireControlled(CHAIN, signer, rawKey(recovery));
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static byte[] signOffline(KeyPair key, String digest) {
        return signerKey(key).sign(Numeric.hexStringToByteArray(digest));
    }

    private static void warp(long seconds) throws IOException {
        new Request<>("evm_increaseTime", List.of(seconds), rpc, RawResponse.class).send();
        new Request<>("evm_mine", List.of(), rpc, RawResponse.class).send();
        warped.addAndGet(seconds);
    }

    public static class RawResponse extends Response<Object> {
    }

    private static int statusOf(byte[] data) throws IOException {
        Function statusOf = new Function("statusOf",
                List.of(new Address(subject), new Uint256(BigInteger.ONE), new DynamicBytes(data)),
                List.of(new TypeReference<Uint8>() {}));
        String value = web3j.ethCall(Transaction.createEthCallTransaction(null, issuer,
                FunctionEncoder.encode(statusOf)), DefaultBlockParameterName.LATEST).send().getValue();
        List<Type> decoded = FunctionReturnDecoder.decode(value, statusOf.getOutputParameters());
        return ((BigInteger) decoded.getFirst().getValue()).intValueExact();
    }

    private static TransactionReceipt broadcast(EvmContractService.PreparedRawTransaction prepared) throws Exception {
        evm.broadcastPrepared(CHAIN, web3j, prepared.signedPayload(), prepared.txHash());
        return evm.waitForReceipt(web3j, prepared.txHash());
    }

    private static BigInteger pendingCount(String address) throws IOException {
        return web3j.ethGetTransactionCount(address, DefaultBlockParameterName.PENDING).send().getTransactionCount();
    }

    private static ContractAddressConfig addresses(String verifierAddress) {
        ContractAddressConfig config = new ContractAddressConfig();
        config.setSlhDsaVerifier(Map.of("ethereum-sepolia", verifierAddress));
        return config;
    }

    private static SmartAccountSigner signerWith(KeyPair pq) throws Exception {
        return new SmartAccountSigner(account, new SoftwareEvmSigner(ecdsaKey), signerKey(pq), rawKey(pq),
                AlgorithmUseGate.OPEN);
    }

    private static SigningKey signerKey(KeyPair pq) {
        return new SigningKey() {
            @Override
            public String kid() {
                return "test";
            }

            @Override
            public AlgorithmId algorithm() {
                return AlgorithmId.SLH_DSA_SHA2_128S;
            }

            @Override
            public byte[] sign(byte[] message) {
                try {
                    Signature signature = Signature.getInstance("SLH-DSA-SHA2-128S", BC);
                    signature.initSign(pq.getPrivate());
                    signature.update(message);
                    return signature.sign();
                } catch (java.security.GeneralSecurityException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
    }

    private static KeyPair slhDsaKeys() throws Exception {
        return KeyPairGenerator.getInstance("SLH-DSA-SHA2-128S", BC).generateKeyPair();
    }

    /** The raw PK.seed ‖ PK.root out of the SubjectPublicKeyInfo. */
    private static byte[] rawKey(KeyPair keys) {
        return SubjectPublicKeyInfo.getInstance(keys.getPublic().getEncoded()).getPublicKeyData().getOctets();
    }

    private static byte[] concat(byte[] first, byte[] second) {
        byte[] out = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, out, first.length, second.length);
        return out;
    }

    private static String deploy(Credentials deployer, String contract, String constructorArguments)
            throws Exception {
        String bytecode;
        try (InputStream in = RegistrySmartAccountIT.class.getResourceAsStream("/evm-fixtures/" + contract + ".bin")) {
            bytecode = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        }
        RawTransaction creation = RawTransaction.createTransaction(CHAIN_ID, pendingCount(deployer.getAddress()),
                BigInteger.valueOf(40_000_000), "", BigInteger.ZERO, bytecode + constructorArguments,
                BigInteger.valueOf(1_000_000_000L), BigInteger.valueOf(100_000_000_000L));
        var sent = web3j.ethSendRawTransaction(Numeric.toHexString(
                TransactionEncoder.signMessage(creation, CHAIN_ID, deployer))).send();
        assertThat(sent.hasError()).as(() -> contract + ": " + sent.getError().getMessage()).isFalse();
        String hash = sent.getTransactionHash();
        Optional<TransactionReceipt> receipt = Optional.empty();
        for (int i = 0; i < 100 && receipt.isEmpty(); i++) {
            receipt = web3j.ethGetTransactionReceipt(hash).send().getTransactionReceipt();
            Thread.sleep(50);
        }
        assertThat(receipt).as(contract).hasValueSatisfying(r -> assertThat(r.isStatusOK()).isTrue());
        return receipt.orElseThrow().getContractAddress();
    }

    private static String rpcUrl() {
        return "http://" + anvil.getHost() + ":" + anvil.getMappedPort(8545);
    }

    /** A fresh key funded through anvil's cheat RPC, so no development private key is written down. */
    private static Credentials funded() throws Exception {
        Credentials credentials = Credentials.create(Keys.createEcKeyPair());
        Response<?> funded = new Request<>("anvil_setBalance",
                List.of(credentials.getAddress(), "0x56bc75e2d63100000"), // 100 ETH
                new HttpService(rpcUrl()), VoidResponse.class).send();
        assertThat(funded.hasError()).isFalse();
        return credentials;
    }

    public static final class VoidResponse extends Response<Object> {
    }
}
