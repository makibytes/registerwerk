package de.makibytes.registerwerk.blockchain.internal.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.wallet.api.ChainSigner;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.internal.SoftwareEd25519Signer;
import de.makibytes.registerwerk.wallet.internal.SoftwareStarkSigner;
import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.p2p.solanaj.core.Account;
import org.p2p.solanaj.core.PublicKey;
import org.p2p.solanaj.core.Transaction;
import org.p2p.solanaj.programs.SystemProgram;
import org.p2p.solanaj.utils.TweetNaclFast;
import org.stellar.sdk.KeyPair;
import org.stellar.sdk.Network;
import org.stellar.sdk.TransactionBuilder;

@DisplayName("Signing without the key: the signer makes the same signatures the client libraries make with it")
class ChainSigningTest {

    private static final String BLOCKHASH = "EETubP5AKHgjPAhzPAFcb8BAY1hMH639CWCFTqi3hq1k";

    @Test
    @DisplayName("a Solana transaction signed through a ChainSigner is byte-identical to the library signing it with the secret key")
    void solanaTransactionMatchesTheLibrary() {
        Account registry = new Account();
        Account mint = new Account();
        ChainSigner signer = new SoftwareEd25519Signer(registry.getSecretKey());
        assertThat(SolanaSigning.address(signer)).isEqualTo(registry.getPublicKey());

        Transaction viaSigner = twoSignerTransaction(registry.getPublicKey(), mint.getPublicKey());
        byte[] wire = SolanaSigning.signedTransaction(viaSigner, signer, List.of(mint), BLOCKHASH);

        Transaction reference = twoSignerTransaction(registry.getPublicKey(), mint.getPublicKey());
        reference.setRecentBlockHash(BLOCKHASH);
        reference.sign(List.of(registry, mint));

        assertThat(wire).isEqualTo(reference.serialize());
    }

    @Test
    @DisplayName("a Solana transaction signed by a signer holds the signer's signature, not the stand-in's")
    void solanaFeePayerSignatureVerifies() {
        Account registry = new Account();
        ChainSigner signer = new SoftwareEd25519Signer(registry.getSecretKey());
        Transaction transaction = new Transaction();
        transaction.addInstruction(SystemProgram.transfer(registry.getPublicKey(), new Account().getPublicKey(), 1));

        byte[] wire = SolanaSigning.signedTransaction(transaction, signer, List.of(), BLOCKHASH);

        byte[] signature = java.util.Arrays.copyOfRange(wire, 1, 65);
        byte[] message = java.util.Arrays.copyOfRange(wire, 65, wire.length);
        assertThat(new TweetNaclFast.Signature(registry.getPublicKey().toByteArray(), new byte[64])
                .detached_verify(message, signature)).isTrue();
    }

    @Test
    @DisplayName("a signer that returns something other than 64 bytes is refused before anything is sent")
    void solanaRefusesAShortSignature() {
        Account registry = new Account();
        ChainSigner broken = new ChainSigner() {
            @Override public AlgorithmId algorithm() { return AlgorithmId.ED25519; }
            @Override public OperatorWallet.CustodyType custody() { return OperatorWallet.CustodyType.KMS; }
            @Override public byte[] publicKey() { return registry.getPublicKey().toByteArray(); }
            @Override public byte[] sign(byte[] message) { return new byte[63]; }
        };
        Transaction transaction = new Transaction();
        transaction.addInstruction(SystemProgram.transfer(registry.getPublicKey(), new Account().getPublicKey(), 1));

        assertThatThrownBy(() -> SolanaSigning.signedTransaction(transaction, broken, List.of(), BLOCKHASH))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("63-byte");
    }

    @Test
    @DisplayName("a Stellar transaction signed through a ChainSigner carries the signature and hint the SDK makes with the seed")
    void stellarTransactionMatchesTheLibrary() {
        KeyPair keyPair = KeyPair.random();
        ChainSigner signer = new SoftwareEd25519Signer(
                org.stellar.sdk.StrKey.decodeEd25519SecretSeed(keyPair.getSecretSeed()));
        assertThat(StellarSigning.account(signer).getAccountId()).isEqualTo(keyPair.getAccountId());

        String destination = KeyPair.random().getAccountId();
        org.stellar.sdk.Transaction viaSigner = payment(keyPair, destination);
        StellarSigning.sign(viaSigner, signer);
        org.stellar.sdk.Transaction reference = payment(keyPair, destination);
        reference.sign(keyPair);

        assertThat(viaSigner.getSignatures()).hasSize(1);
        assertThat(viaSigner.toEnvelopeXdrBase64()).isEqualTo(reference.toEnvelopeXdrBase64());
    }

    @Test
    @DisplayName("a Starknet signer reports the key's public x-coordinate and signs as the curve code does")
    void starknetSignerMatchesTheCurveCode() {
        StarknetAccountKeysImpl curve = new StarknetAccountKeysImpl("");
        BigInteger privateKey = new BigInteger("1234567890abcdef1234567890abcdef1234567890abcdef", 16);
        byte[] privateBytes = new byte[32];
        byte[] raw = privateKey.toByteArray();
        System.arraycopy(raw, 0, privateBytes, 32 - raw.length, raw.length);
        SoftwareStarkSigner signer = new SoftwareStarkSigner(privateBytes, curve);

        assertThat(new BigInteger(1, signer.publicKey())).isEqualTo(StarknetTokenService.publicKey(privateKey));
        assertThat(signer.algorithm()).isEqualTo(AlgorithmId.STARK_ECDSA);

        BigInteger hash = new BigInteger("2f12ab34cd56ef78", 16);
        byte[] hashBytes = new byte[32];
        byte[] hashRaw = hash.toByteArray();
        System.arraycopy(hashRaw, 0, hashBytes, 32 - hashRaw.length, hashRaw.length);
        byte[] rs = signer.sign(hashBytes);
        BigInteger[] expected = StarknetTokenService.starkSign(privateKey, hash);

        assertThat(rs).hasSize(64);
        assertThat(new BigInteger(1, java.util.Arrays.copyOfRange(rs, 0, 32))).isEqualTo(expected[0]);
        assertThat(new BigInteger(1, java.util.Arrays.copyOfRange(rs, 32, 64))).isEqualTo(expected[1]);
    }

    private static Transaction twoSignerTransaction(PublicKey registry, PublicKey mint) {
        Transaction transaction = new Transaction();
        transaction.addInstruction(SystemProgram.createAccount(registry, mint, 1_000_000L, 82, registry));
        return transaction;
    }

    private static org.stellar.sdk.Transaction payment(KeyPair source, String destination) {
        org.stellar.sdk.Account account = new org.stellar.sdk.Account(source.getAccountId(), 7L);
        return new TransactionBuilder(account, Network.TESTNET)
                .setBaseFee(100)
                .setTimeout(0)
                .addOperation(org.stellar.sdk.operations.PaymentOperation.builder()
                        .destination(destination)
                        .asset(new org.stellar.sdk.AssetTypeNative())
                        .amount(java.math.BigDecimal.ONE)
                        .build())
                .build();
    }
}
