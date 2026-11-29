package de.makibytes.registerwerk.wallet;

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.p2p.solanaj.core.Account;
import org.p2p.solanaj.core.PublicKey;
import org.p2p.solanaj.core.Transaction;
import org.p2p.solanaj.programs.SystemProgram;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("SolanaJ signs without the crypto libraries excluded in pom.xml")
class SolanaSigningDependencyTest {

    /** BIP32 derivation, the only part of SolanaJ that needs them, is not used. */
    @Test
    void excludedLibrariesStayOffTheClasspath() {
        assertThatThrownBy(() -> Class.forName("net.i2p.crypto.eddsa.EdDSAPublicKey"))
                .isInstanceOf(ClassNotFoundException.class);
        // One BouncyCastle only: bcprov-jdk15to18 would ship the same packages a second time.
        assertThat(getClass().getClassLoader()
                .resources("org/bouncycastle/crypto/signers/Ed25519Signer.class").toList()).hasSize(1);
    }

    @Test
    @DisplayName("a new account's transaction signature verifies with an independent Ed25519 implementation")
    void signsVerifiably() {
        Account payer = new Account();
        assertThat(new Account(payer.getSecretKey()).getPublicKey()).isEqualTo(payer.getPublicKey());
        Transaction transaction = new Transaction();
        transaction.addInstruction(SystemProgram.transfer(payer.getPublicKey(), new Account().getPublicKey(), 1));
        transaction.setRecentBlockHash(PublicKey.valueOf("11111111111111111111111111111111").toBase58());
        transaction.sign(List.of(payer));

        // Wire format: signature count (1), the 64-byte signature, then the signed message.
        byte[] wire = transaction.serialize();
        assertThat(wire[0]).isEqualTo((byte) 1);
        byte[] signature = Arrays.copyOfRange(wire, 1, 65);
        byte[] message = Arrays.copyOfRange(wire, 65, wire.length);
        Ed25519Signer verifier = new Ed25519Signer();
        verifier.init(false, new Ed25519PublicKeyParameters(payer.getPublicKey().toByteArray()));
        verifier.update(message, 0, message.length);

        assertThat(verifier.verifySignature(signature)).isTrue();
    }
}
