package de.makibytes.registerwerk.blockchain.api;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.wallet.api.EvmSigner;
import de.makibytes.registerwerk.wallet.api.SmartAccountInspector;
import de.makibytes.registerwerk.wallet.api.SmartAccountRecovery;
import de.makibytes.registerwerk.wallet.api.SmartAccountSigner;
import de.makibytes.registerwerk.wallet.api.WalletSigner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.FunctionReturnDecoder;
import org.web3j.abi.TypeReference;
import org.web3j.abi.datatypes.Address;
import org.web3j.abi.datatypes.Bool;
import org.web3j.abi.datatypes.DynamicArray;
import org.web3j.abi.datatypes.DynamicBytes;
import org.web3j.abi.datatypes.DynamicStruct;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.abi.datatypes.generated.Bytes4;
import org.web3j.abi.datatypes.generated.Uint32;
import org.web3j.abi.datatypes.generated.Uint256;
import org.web3j.abi.datatypes.generated.Uint48;
import org.web3j.abi.datatypes.generated.Uint64;
import org.web3j.crypto.Hash;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.utils.Numeric;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Talks to the {@code RegistryAccount} contract: turns calls into a signed execution that the gas payer sends, and
 * proves that recorded keys control an account.
 *
 * <p>Every digest the keys sign is computed here, from the pinned chain id, the account address and the calls
 * themselves. It is never read from the node: an RPC node that could choose what gets signed could choose what the
 * account does.
 */
@Component
public class RegistryAccountClient implements SmartAccountInspector {

    private static final String ERC1271_MAGIC = "0x1626ba7e";

    private static final byte[] DOMAIN_TYPEHASH = typehash(
            "EIP712Domain(string name,string version,uint256 chainId,address verifyingContract)");
    private static final byte[] NAME_HASH = typehash("RegistryAccount");
    private static final byte[] VERSION_HASH = typehash("1");
    private static final byte[] EXECUTION_TYPEHASH = typehash(
            "RegistryAccountExecution(address submitter,bytes32 calls,uint256 nonce,uint48 validUntil)");
    private static final byte[] MESSAGE_TYPEHASH = typehash("RegistryAccountMessage(bytes32 hash)");
    private static final byte[] ENROLMENT_TYPEHASH = typehash("RegistryAccountEnrolment(bytes signer)");
    private static final byte[] RECOVERY_TYPEHASH = typehash("RegistryAccountRecovery(bytes32 signers,uint64 nonce)");
    private static final byte[] RECOVERY_KEY_TYPEHASH =
            typehash("RegistryAccountRecoveryKey(bytes signer,uint32 delay,uint64 nonce)");

    private final ChainConfigRepository chains;
    private final BlockchainClientRegistry clients;
    private final ContractAddressConfig addresses;
    private final Supplier<WalletSigner> walletSigner;
    private final Supplier<BigInteger> nonces;
    private final Duration validity;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @org.springframework.beans.factory.annotation.Autowired
    public RegistryAccountClient(ChainConfigRepository chains, BlockchainClientRegistry clients,
            ContractAddressConfig addresses, org.springframework.beans.factory.ObjectProvider<WalletSigner> walletSigner,
            JdbcTemplate jdbc,
            @Value("${registerwerk.smart-account.execution-validity:24h}") Duration validity) {
        this(chains, clients, addresses, walletSigner::getObject,
                () -> jdbc.queryForObject("SELECT nextval('smart_account_execution_nonce_seq')", BigInteger.class),
                validity, Clock.systemUTC());
    }

    RegistryAccountClient(ChainConfigRepository chains, BlockchainClientRegistry clients,
            ContractAddressConfig addresses, Supplier<WalletSigner> walletSigner, Supplier<BigInteger> nonces,
            Duration validity, Clock clock) {
        this.chains = chains;
        this.clients = clients;
        this.addresses = addresses;
        this.walletSigner = walletSigner;
        this.nonces = nonces;
        this.validity = validity;
        this.clock = clock;
    }

    /** What is actually sent for a smart account: {@code sender} calls {@code to} with {@code data}. */
    record Execution(EvmSigner sender, String to, String data) {
    }

    /** One call of the batch, with its calldata already encoded. */
    record EncodedCall(String target, String data) {
    }

    /** Signs the calls with both keys of the account and wraps them in {@code executeSigned}. */
    Execution execution(UUID chainConfigId, Web3j web3j, SmartAccountSigner account, List<EncodedCall> calls) {
        ChainConfig chain = chain(chainConfigId);
        if (calls.isEmpty() || calls.stream().anyMatch(c -> c.target() == null || c.target().isBlank())) {
            throw new IllegalStateException("A smart account makes calls; it cannot create a contract");
        }
        EvmSigner sender = walletSigner.get().evmFeePayer(chainConfigId);
        byte[] batch = encodeBatch(calls);
        BigInteger nonce = unusedNonce(web3j, account.address());
        BigInteger validUntil = BigInteger.valueOf(clock.instant().plus(validity).getEpochSecond());
        byte[] digest = typedData(chain, account.address(), Hash.sha3(concat(EXECUTION_TYPEHASH,
                word(sender.address()), Hash.sha3(batch), word(nonce), word(validUntil))));
        byte[] signature = signatureBlob(signerEntries(web3j, account.address()), account.authorize(digest));
        Function execute = new Function("executeSigned",
                List.of(new DynamicBytes(batch), new Uint256(nonce), new Uint48(validUntil),
                        new DynamicBytes(signature)),
                List.of());
        return new Execution(sender, account.address(), FunctionEncoder.encode(execute));
    }

    @Override
    public void requireControlled(UUID chainConfigId, SmartAccountSigner account, byte[] recoveryPublicKey) {
        ChainConfig chain = chain(chainConfigId);
        Web3j web3j = clients.getEvmClientByIdentifier(chain.getIdentifier());
        String address = account.address();
        try {
            String code = web3j.ethGetCode(address, DefaultBlockParameterName.LATEST).send().getCode();
            if (code == null || code.length() <= 2) {
                throw new IllegalArgumentException("No contract at " + address + " on " + chain.getIdentifier());
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Cannot read " + address + " on " + chain.getIdentifier(), e);
        }

        String verifier = addresses.requireSlhDsaVerifier(chain);
        byte[] ecdsaEntry = Numeric.hexStringToByteArray(account.ecdsaSignerAddress());
        byte[] pqEntry = concat(Numeric.hexStringToByteArray(verifier), account.pqPublicKey());
        List<byte[]> entries = signerEntries(web3j, address);
        BigInteger threshold = (BigInteger) read(web3j, address, new Function("threshold", List.of(),
                List.of(new TypeReference<Uint64>() {}))).getFirst().getValue();
        if (entries.size() != 2 || !threshold.equals(BigInteger.TWO)
                || entries.stream().noneMatch(e -> Arrays.equals(e, ecdsaEntry))
                || entries.stream().noneMatch(e -> Arrays.equals(e, pqEntry))) {
            throw new IllegalArgumentException("Account " + address + " does not require exactly the ECDSA signer "
                    + account.ecdsaSignerAddress() + " and this SLH-DSA key behind the configured verifier " + verifier);
        }

        byte[] challenge = new byte[32];
        random.nextBytes(challenge);
        byte[] digest = typedData(chain, address, Hash.sha3(concat(MESSAGE_TYPEHASH, challenge)));
        byte[] signature = signatureBlob(entries, account.authorize(digest));
        List<Type> answer = read(web3j, address, new Function("isValidSignature",
                List.of(new Bytes32(challenge), new DynamicBytes(signature)),
                List.of(new TypeReference<Bytes4>() {})));
        if (!ERC1271_MAGIC.equals(Numeric.toHexString((byte[]) answer.getFirst().getValue()))) {
            throw new IllegalArgumentException("Account " + address + " does not accept a signature of these two keys");
        }
        requireRecoveryKey(chainConfigId, address, recoveryPublicKey);
    }

    private void requireRecoveryKey(UUID chainConfigId, String account, byte[] recoveryPublicKey) {
        SmartAccountRecovery recovery = recovery(chainConfigId, account);
        String expected = recoveryPublicKey == null
                ? null : Numeric.toHexString(recoveryEntry(chain(chainConfigId), recoveryPublicKey));
        if (!Objects.equals(expected, recovery.recoveryKey())) {
            throw new IllegalArgumentException(recovery.recoveryKey() == null
                    ? "Account " + account + " has no recovery key, but one was declared"
                    : "Account " + account + " has a recovery key that was not declared: whoever holds it could take "
                            + "the account over");
        }
        if (recovery.proposed()) {
            throw new IllegalArgumentException("A recovery of account " + account + " is proposed. Cancel it (or "
                    + "execute it) first");
        }
    }

    // ── Recovery ─────────────────────────────────────────────────────────────

    SmartAccountRecovery recovery(UUID chainConfigId, String account) {
        ChainConfig chain = chain(chainConfigId);
        Web3j web3j = clients.getEvmClientByIdentifier(chain.getIdentifier());
        List<Type> settings = read(web3j, account, new Function("recovery", List.of(), List.of(
                new TypeReference<DynamicBytes>() {}, new TypeReference<Uint32>() {},
                new TypeReference<Uint64>() {})));
        List<Type> proposed = read(web3j, account, new Function("proposedRecovery", List.of(), List.of(
                new TypeReference<Bytes32>() {}, new TypeReference<Uint48>() {})));
        byte[] key = (byte[]) settings.get(0).getValue();
        long delay = ((BigInteger) settings.get(1).getValue()).longValueExact();
        byte[] signersHash = (byte[]) proposed.get(0).getValue();
        boolean pending = !Arrays.equals(signersHash, new byte[32]);
        return new SmartAccountRecovery(
                key.length == 0 ? null : Numeric.toHexString(key),
                publicKeyBehindVerifier(chain, key),
                delay,
                pending ? Numeric.toHexString(signersHash) : null,
                pending ? Instant.ofEpochSecond(((BigInteger) proposed.get(1).getValue()).longValueExact()) : null);
    }

    /** What the recovery key signs to replace the signers with {@code next}'s keys. */
    byte[] recoveryDigest(UUID chainConfigId, SmartAccountSigner next) {
        ChainConfig chain = chain(chainConfigId);
        byte[] signers = Numeric.hexStringToByteArray(FunctionEncoder.encodeConstructor(
                List.of(signerArray(signersOf(chain, next)))));
        return typedData(chain, next.address(), Hash.sha3(concat(RECOVERY_TYPEHASH, Hash.sha3(signers),
                word(recoveryNonce(chain, next.address())))));
    }

    /** What a new recovery key signs before the account takes it. */
    byte[] recoveryKeyDigest(UUID chainConfigId, String account, byte[] recoveryPublicKey, long delaySeconds) {
        ChainConfig chain = chain(chainConfigId);
        return typedData(chain, account, Hash.sha3(concat(RECOVERY_KEY_TYPEHASH,
                Hash.sha3(recoveryEntry(chain, recoveryPublicKey)), word(BigInteger.valueOf(delaySeconds)),
                word(recoveryNonce(chain, account)))));
    }

    Function setRecoveryKeyCall(UUID chainConfigId, byte[] recoveryPublicKey, long delaySeconds, byte[] proof) {
        ChainConfig chain = chain(chainConfigId);
        byte[] key = recoveryPublicKey == null ? new byte[0] : recoveryEntry(chain, recoveryPublicKey);
        return new Function("setRecoveryKey",
                List.of(new DynamicBytes(key), new Uint32(BigInteger.valueOf(delaySeconds)),
                        new DynamicBytes(proof == null ? new byte[0] : proof)),
                List.of());
    }

    /** {@code proposeRecovery}: the new keys enrol themselves, the recovery key's signature authorises the set. */
    Function proposeRecoveryCall(UUID chainConfigId, SmartAccountSigner next, byte[] recoverySignature) {
        ChainConfig chain = chain(chainConfigId);
        List<byte[]> signers = signersOf(chain, next);
        List<byte[]> proofs = new ArrayList<>();
        for (byte[] entry : signers) {
            SmartAccountSigner.Authorization proof = next.authorize(typedData(chain, next.address(),
                    Hash.sha3(concat(ENROLMENT_TYPEHASH, Hash.sha3(entry)))));
            proofs.add(entry.length == 20 ? proof.ecdsaSignature() : proof.pqSignature());
        }
        return new Function("proposeRecovery",
                List.of(signerArray(signers), signerArray(proofs), new DynamicBytes(recoverySignature)), List.of());
    }

    Function executeRecoveryCall(UUID chainConfigId, SmartAccountSigner next) {
        return new Function("executeRecovery",
                List.of(signerArray(signersOf(chain(chainConfigId), next))), List.of());
    }

    /** The gas payer of the chain, which sends what anybody may send to the account. */
    EvmSigner feePayer(UUID chainConfigId) {
        return walletSigner.get().evmFeePayer(chainConfigId);
    }

    /** The signer entries of {@code keys}' account, in the order a recovery names them. */
    private List<byte[]> signersOf(ChainConfig chain, SmartAccountSigner keys) {
        return List.of(Numeric.hexStringToByteArray(keys.ecdsaSignerAddress()),
                concat(Numeric.hexStringToByteArray(addresses.requireSlhDsaVerifier(chain)), keys.pqPublicKey()));
    }

    private static DynamicArray<DynamicBytes> signerArray(List<byte[]> entries) {
        return new DynamicArray<>(DynamicBytes.class, entries.stream().map(DynamicBytes::new).toList());
    }

    private byte[] recoveryEntry(ChainConfig chain, byte[] recoveryPublicKey) {
        return concat(Numeric.hexStringToByteArray(addresses.requireSlhDsaVerifier(chain)), recoveryPublicKey);
    }

    private String publicKeyBehindVerifier(ChainConfig chain, byte[] key) {
        if (key.length != 52) {
            return null;
        }
        byte[] verifier = Numeric.hexStringToByteArray(addresses.requireSlhDsaVerifier(chain));
        return Arrays.equals(Arrays.copyOfRange(key, 0, 20), verifier)
                ? Numeric.toHexString(Arrays.copyOfRange(key, 20, 52)) : null;
    }

    private BigInteger recoveryNonce(ChainConfig chain, String account) {
        Web3j web3j = clients.getEvmClientByIdentifier(chain.getIdentifier());
        return (BigInteger) read(web3j, account, new Function("recovery", List.of(), List.of(
                new TypeReference<DynamicBytes>() {}, new TypeReference<Uint32>() {},
                new TypeReference<Uint64>() {}))).get(2).getValue();
    }

    /**
     * {@code rotateSigners(remove, add, proofs)} that leaves the account requiring exactly {@code next}'s keys, the
     * post-quantum one behind the configured verifier. Every added signer signs its enrolment with its own key.
     */
    Function rotationCall(UUID chainConfigId, Web3j web3j, SmartAccountSigner next) {
        ChainConfig chain = chain(chainConfigId);
        String account = next.address();
        byte[] ecdsaEntry = Numeric.hexStringToByteArray(next.ecdsaSignerAddress());
        byte[] pqEntry = concat(
                Numeric.hexStringToByteArray(addresses.requireSlhDsaVerifier(chain)), next.pqPublicKey());
        List<byte[]> current = signerEntries(web3j, account);

        List<DynamicBytes> remove = current.stream()
                .filter(entry -> !Arrays.equals(entry, ecdsaEntry) && !Arrays.equals(entry, pqEntry))
                .map(DynamicBytes::new)
                .toList();
        List<DynamicBytes> add = new ArrayList<>();
        List<DynamicBytes> proofs = new ArrayList<>();
        for (byte[] entry : List.of(ecdsaEntry, pqEntry)) {
            if (current.stream().anyMatch(existing -> Arrays.equals(existing, entry))) {
                continue;
            }
            SmartAccountSigner.Authorization proof = next.authorize(
                    typedData(chain, account, Hash.sha3(concat(ENROLMENT_TYPEHASH, Hash.sha3(entry)))));
            add.add(new DynamicBytes(entry));
            proofs.add(new DynamicBytes(
                    Arrays.equals(entry, ecdsaEntry) ? proof.ecdsaSignature() : proof.pqSignature()));
        }
        if (add.isEmpty()) {
            throw new IllegalArgumentException("Account " + account + " already requires exactly these keys");
        }
        return new Function("rotateSigners",
                List.of(new DynamicArray<>(DynamicBytes.class, remove),
                        new DynamicArray<>(DynamicBytes.class, add),
                        new DynamicArray<>(DynamicBytes.class, proofs)),
                List.of());
    }

    @SuppressWarnings("unchecked")
    private List<byte[]> signerEntries(Web3j web3j, String account) {
        List<Type> result = read(web3j, account, new Function("getSigners",
                List.of(new Uint64(BigInteger.ZERO), new Uint64(BigInteger.valueOf(8))),
                List.of(new TypeReference<DynamicArray<DynamicBytes>>() {})));
        return ((List<DynamicBytes>) result.getFirst().getValue()).stream().map(DynamicBytes::getValue).toList();
    }

    /** {@code abi.encode(bytes[] signers, bytes[] signatures)}, as {@code MultiSignerERC7913} reads it. */
    private static byte[] signatureBlob(List<byte[]> entries, SmartAccountSigner.Authorization authorization) {
        byte[] ecdsa = Numeric.hexStringToByteArray(authorization.ecdsaSigner());
        List<DynamicBytes> signers = new ArrayList<>();
        List<DynamicBytes> signatures = new ArrayList<>();
        for (byte[] entry : entries) {
            if (Arrays.equals(entry, ecdsa)) {
                signers.add(new DynamicBytes(entry));
                signatures.add(new DynamicBytes(authorization.ecdsaSignature()));
            } else if (entry.length > 20
                    && Arrays.equals(Arrays.copyOfRange(entry, 20, entry.length), authorization.pqPublicKey())) {
                signers.add(new DynamicBytes(entry));
                signatures.add(new DynamicBytes(authorization.pqSignature()));
            }
        }
        if (signers.size() != 2) {
            throw new IllegalStateException("The account no longer lists the signers recorded for this wallet");
        }
        return Numeric.hexStringToByteArray(FunctionEncoder.encodeConstructor(List.of(
                new DynamicArray<>(DynamicBytes.class, signers),
                new DynamicArray<>(DynamicBytes.class, signatures))));
    }

    /** {@code abi.encode(Execution[])}, the ERC-7579 batch: (target, value, callData), no value is ever sent. */
    private static byte[] encodeBatch(List<EncodedCall> calls) {
        List<DynamicStruct> executions = calls.stream()
                .map(c -> new DynamicStruct(new Address(c.target()), new Uint256(BigInteger.ZERO),
                        new DynamicBytes(Numeric.hexStringToByteArray(c.data()))))
                .toList();
        return Numeric.hexStringToByteArray(FunctionEncoder.encodeConstructor(
                List.of(new DynamicArray<>(DynamicStruct.class, executions))));
    }

    private BigInteger unusedNonce(Web3j web3j, String account) {
        // The sequence only repeats itself after a database restore; skip what the account has seen.
        for (int attempt = 0; attempt < 100; attempt++) {
            BigInteger nonce = nonces.get();
            List<Type> used = read(web3j, account, new Function("isExecutionNonceUsed",
                    List.of(new Uint256(nonce)), List.of(new TypeReference<Bool>() {})));
            if (Boolean.FALSE.equals(used.getFirst().getValue())) {
                return nonce;
            }
        }
        throw new IllegalStateException("No unused execution nonce for account " + account
                + "; advance smart_account_execution_nonce_seq past the ones it has used");
    }

    private ChainConfig chain(UUID chainConfigId) {
        ChainConfig chain = chains.findById(chainConfigId)
                .orElseThrow(() -> new EntityNotFoundException("ChainConfig", chainConfigId));
        if (chain.getChainId() == null) {
            throw new IllegalStateException("Chain " + chain.getIdentifier() + " has no pinned chain id");
        }
        return chain;
    }

    private static List<Type> read(Web3j web3j, String contract, Function function) {
        try {
            EthCall response = web3j.ethCall(
                    Transaction.createEthCallTransaction(null, contract, FunctionEncoder.encode(function)),
                    DefaultBlockParameterName.LATEST).send();
            if (response.hasError() || response.isReverted()) {
                throw new IllegalStateException(function.getName() + " on " + contract + " failed: "
                        + (response.hasError() ? response.getError().getMessage() : response.getRevertReason()));
            }
            List<Type> values = FunctionReturnDecoder.decode(response.getValue(), function.getOutputParameters());
            if (values.size() != function.getOutputParameters().size()) {
                throw new IllegalStateException(contract + " does not answer " + function.getName()
                        + " like a registry account");
            }
            return values;
        } catch (java.io.IOException e) {
            throw new IllegalStateException(function.getName() + " on " + contract + " failed", e);
        }
    }

    /** The EIP-712 digest of {@code structHash} in the account's own domain. */
    private static byte[] typedData(ChainConfig chain, String account, byte[] structHash) {
        byte[] domain = Hash.sha3(concat(DOMAIN_TYPEHASH, NAME_HASH, VERSION_HASH,
                word(BigInteger.valueOf(chain.getChainId())), word(account)));
        return Hash.sha3(concat(new byte[] {0x19, 0x01}, domain, structHash));
    }

    private static byte[] typehash(String value) {
        return Hash.sha3(value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] word(BigInteger value) {
        return Numeric.toBytesPadded(value, 32);
    }

    private static byte[] word(String address) {
        return word(Numeric.toBigInt(address));
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
