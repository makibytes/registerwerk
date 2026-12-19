package de.makibytes.registerwerk.wallet.api;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmUseGate;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.Sign;

import java.util.Objects;

/**
 * The signer of a registry smart account: an ECDSA key and a post-quantum key that both have to sign. Its address is
 * the account's. It signs no transaction and no message of its own; it authorises operation digests, which the account
 * contract checks on chain, and somebody else (the gas payer) sends them.
 *
 * <p>The emergency switch gates the post-quantum key only. While secp256k1 is declared BROKEN the account keeps
 * working, because an authorisation still needs the unbroken leg; with the post-quantum scheme declared BROKEN it
 * refuses.
 */
public final class SmartAccountSigner implements EvmSigner {

    /** The scheme of the second signer that the account verifier contract implements. */
    public static final AlgorithmId PQ_ALGORITHM = AlgorithmId.SLH_DSA_SHA2_128S;

    /** Both signatures over one digest, with what identifies each signer on the account. */
    public record Authorization(String ecdsaSigner, byte[] ecdsaSignature, byte[] pqPublicKey, byte[] pqSignature) {
    }

    private final String accountAddress;
    private final EvmSigner ecdsa;
    private final SigningKey pq;
    private final byte[] pqPublicKey;
    private final AlgorithmUseGate gate;

    public SmartAccountSigner(String accountAddress, EvmSigner ecdsa, SigningKey pq, byte[] pqPublicKey,
                              AlgorithmUseGate gate) {
        this.accountAddress = Objects.requireNonNull(accountAddress, "accountAddress");
        this.ecdsa = Objects.requireNonNull(ecdsa, "ecdsa");
        this.pq = Objects.requireNonNull(pq, "pq");
        this.pqPublicKey = pqPublicKey.clone();
        this.gate = Objects.requireNonNull(gate, "gate");
    }

    /** The account's address: what every contract sees as the sender. */
    @Override
    public String address() {
        return accountAddress;
    }

    @Override
    public AlgorithmId algorithm() {
        return PQ_ALGORITHM;
    }

    /** The address by which the account knows the ECDSA key. */
    public String ecdsaSignerAddress() {
        return ecdsa.address();
    }

    /** The post-quantum public key, as the account's signer entry ends with it. */
    public byte[] pqPublicKey() {
        return pqPublicKey.clone();
    }

    /** Signs an operation digest, which already names the account, the chain and the sender, with both keys. */
    public Authorization authorize(byte[] digest) {
        if (digest == null || digest.length != 32) {
            throw new IllegalArgumentException("A registry account signs 32-byte digests");
        }
        gate.requireUsable(PQ_ALGORITHM, "authorising an operation of registry account " + accountAddress);
        Sign.SignatureData signature = ecdsa.signDigest(digest);
        byte[] ecdsaBytes = new byte[65];
        System.arraycopy(signature.getR(), 0, ecdsaBytes, 0, 32);
        System.arraycopy(signature.getS(), 0, ecdsaBytes, 32, 32);
        ecdsaBytes[64] = signature.getV()[0];
        return new Authorization(ecdsa.address(), ecdsaBytes, pqPublicKey.clone(), pq.sign(digest));
    }

    @Override
    public byte[] signTransaction(RawTransaction transaction, long chainId) {
        throw refused("sends no transaction");
    }

    @Override
    public Sign.SignatureData signDigest(byte[] digest) {
        throw refused("makes no ECDSA signature of its own");
    }

    private IllegalStateException refused(String what) {
        return new IllegalStateException("Account " + accountAddress + " is a smart account: it " + what
                + ". This operation needs an externally owned account.");
    }
}
