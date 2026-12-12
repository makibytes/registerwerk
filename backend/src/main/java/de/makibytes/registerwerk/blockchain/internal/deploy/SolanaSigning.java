package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.wallet.api.ChainSigner;
import org.p2p.solanaj.core.Account;
import org.p2p.solanaj.core.PublicKey;
import org.p2p.solanaj.core.Transaction;
import org.p2p.solanaj.rpc.RpcApi;
import org.p2p.solanaj.rpc.RpcException;
import org.p2p.solanaj.rpc.types.config.RpcSendTransactionConfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * Signs a Solana transaction with a key that stays in the wallet module. The transaction class of the client library
 * only signs with an {@link Account} that holds the secret key, so the fee payer is entered as a stand-in carrying
 * just the public key: it makes the library name the fee payer, order the signatures and serialise the message, and
 * its (meaningless) signature is then replaced by the one the {@link ChainSigner} makes over that message.
 */
public final class SolanaSigning {

    private static final int SIGNATURE_LENGTH = 64;

    private SolanaSigning() {
    }

    /** The public key of a signer as a Solana address. */
    public static PublicKey address(ChainSigner signer) {
        return new PublicKey(signer.publicKey());
    }

    /**
     * The serialised, fully signed transaction. {@code others} are ephemeral keys the transaction needs as well (the
     * new mint's account), given in the order the instructions list them after the fee payer.
     */
    public static byte[] signedTransaction(Transaction transaction, ChainSigner feePayer, List<Account> others,
                                           String recentBlockhash) {
        List<Account> signers = new ArrayList<>();
        signers.add(standIn(feePayer));
        signers.addAll(others);
        if (signers.size() >= 128) {
            throw new IllegalArgumentException("A transaction with " + signers.size() + " signers is not supported");
        }
        transaction.setRecentBlockHash(recentBlockhash);
        transaction.sign(signers);
        byte[] wire = transaction.serialize();
        // One byte of signature count, the signatures, then the message the signatures cover.
        int messageOffset = 1 + SIGNATURE_LENGTH * signers.size();
        byte[] message = Arrays.copyOfRange(wire, messageOffset, wire.length);
        byte[] signature = feePayer.sign(message);
        if (signature.length != SIGNATURE_LENGTH) {
            throw new IllegalStateException("The signer returned a " + signature.length + "-byte signature; "
                    + "an Ed25519 signature is " + SIGNATURE_LENGTH + " bytes");
        }
        System.arraycopy(signature, 0, wire, 1, SIGNATURE_LENGTH);
        return wire;
    }

    /** Signs with {@code feePayer} and {@code others} and sends the transaction; returns its signature. */
    public static String send(RpcApi api, Transaction transaction, ChainSigner feePayer, List<Account> others,
                              String recentBlockhash) throws RpcException {
        byte[] wire = signedTransaction(transaction, feePayer, others, recentBlockhash);
        return api.sendRawTransaction(Base64.getEncoder().encodeToString(wire), new RpcSendTransactionConfig());
    }

    private static Account standIn(ChainSigner signer) {
        byte[] publicKey = signer.publicKey();
        byte[] secretKeyShape = new byte[64];
        System.arraycopy(publicKey, 0, secretKeyShape, 32, 32);
        return new Account(secretKeyShape);
    }
}
