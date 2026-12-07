package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.KeyState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("PKCS#11 mechanism map and the conversions between token and verifier formats")
class Pkcs11MechanismsTest {

    private static final byte[] MESSAGE = "register entry".getBytes();

    @Test
    @DisplayName("the defaults are the PKCS#11 3.2 numbers")
    void defaults() {
        Pkcs11Mechanisms map = new Pkcs11Mechanisms(Map.of());

        var mlDsa = map.of(AlgorithmId.ML_DSA_65).orElseThrow();
        assertThat(mlDsa.keyType()).isEqualTo(0x4AL);
        assertThat(mlDsa.keyGen()).isEqualTo(0x1CL);
        assertThat(mlDsa.sign()).isEqualTo(0x1DL);
        assertThat(mlDsa.parameterSet()).isEqualTo(2L);
        var slh = map.of(AlgorithmId.SLH_DSA_SHA2_192S).orElseThrow();
        assertThat(slh.sign()).isEqualTo(0x2EL);
        assertThat(slh.parameterSet()).isEqualTo(5L);
        assertThat(map.of(AlgorithmId.ED25519).orElseThrow().sign()).isEqualTo(0x1057L);
        assertThat(map.of(AlgorithmId.ECDSA_P384).orElseThrow().sign()).isEqualTo(0x1045L);
        assertThat(map.of(AlgorithmId.ECDSA_SECP256K1)).as("EVM keys stay with the wallet module").isEmpty();
        assertThat(map.of(AlgorithmId.FALCON_512)).as("no PKCS#11 standard mechanism yet").isEmpty();
    }

    @Test
    @DisplayName("a vendor's own mechanism numbers replace the standard ones per algorithm")
    void overrides() {
        Pkcs11Properties.MechanismOverride vendor = new Pkcs11Properties.MechanismOverride();
        vendor.setSign("0x80000123");
        vendor.setKeyGen("2147483940");
        vendor.setParameterSet("0x20");

        var m = new Pkcs11Mechanisms(Map.of("ml-dsa-65", vendor)).of(AlgorithmId.ML_DSA_65).orElseThrow();

        assertThat(m.sign()).isEqualTo(0x80000123L);
        assertThat(m.keyGen()).isEqualTo(2147483940L);
        assertThat(m.parameterSet()).isEqualTo(0x20L);
        assertThat(m.keyType()).as("not overridden").isEqualTo(0x4AL);

        assertThatThrownBy(() -> new Pkcs11Mechanisms(Map.of("rot13", vendor))).hasMessageContaining("unknown algorithm");
        assertThatThrownBy(() -> new Pkcs11Mechanisms(Map.of("falcon-512", vendor))).hasMessageContaining("not an algorithm the PKCS#11 backend signs with");
        Pkcs11Properties.MechanismOverride bad = new Pkcs11Properties.MechanismOverride();
        bad.setSign("0xZZ");
        assertThatThrownBy(() -> new Pkcs11Mechanisms(Map.of("ed25519", bad))).hasMessageContaining("not a number");
    }

    @Test
    @DisplayName("a raw ML-DSA or SLH-DSA public key becomes the SubjectPublicKeyInfo the verifier reads")
    void spkiForLatticeAndHashKeys() throws Exception {
        Pkcs11Mechanisms map = new Pkcs11Mechanisms(Map.of());
        KeyPair pair = KeyPairGenerator.getInstance("ML-DSA-65").generateKeyPair();
        byte[] spki = pair.getPublic().getEncoded();
        byte[] raw = Arrays.copyOfRange(spki, spki.length - 1952, spki.length);

        byte[] rebuilt = Pkcs11Mechanisms.spki(map.of(AlgorithmId.ML_DSA_65).orElseThrow(), raw);

        assertThat(rebuilt).isEqualTo(spki);
        Signature signer = Signature.getInstance("ML-DSA-65");
        signer.initSign(pair.getPrivate());
        signer.update(MESSAGE);
        assertThat(new SoftwareVerifyingKey("k", AlgorithmId.ML_DSA_65, KeyState.ACTIVE, rebuilt)
                .verify(MESSAGE, signer.sign())).isTrue();
    }

    @Test
    @DisplayName("an Ed25519 EC_POINT is accepted wrapped in an OCTET STRING or bare")
    void ed25519Point() throws Exception {
        Pkcs11Mechanisms map = new Pkcs11Mechanisms(Map.of());
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] spki = pair.getPublic().getEncoded();
        byte[] raw = Arrays.copyOfRange(spki, spki.length - 32, spki.length);
        byte[] wrapped = new byte[34];
        wrapped[0] = 0x04;
        wrapped[1] = 0x20;
        System.arraycopy(raw, 0, wrapped, 2, 32);
        var mechanism = map.of(AlgorithmId.ED25519).orElseThrow();

        assertThat(Pkcs11Mechanisms.spki(mechanism, wrapped)).isEqualTo(spki);
        assertThat(Pkcs11Mechanisms.spki(mechanism, raw)).isEqualTo(spki);
    }

    @Test
    @DisplayName("an ECDSA point and an r||s signature from the token verify with the JCA after conversion")
    void ecdsa() throws Exception {
        Pkcs11Mechanisms map = new Pkcs11Mechanisms(Map.of());
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp384r1"));
        KeyPair pair = generator.generateKeyPair();
        byte[] spki = pair.getPublic().getEncoded();
        byte[] point = Arrays.copyOfRange(spki, spki.length - 97, spki.length);
        byte[] ecPoint = new byte[2 + point.length];
        ecPoint[0] = 0x04;
        ecPoint[1] = (byte) point.length;
        System.arraycopy(point, 0, ecPoint, 2, point.length);
        Signature p1363 = Signature.getInstance("SHA384withECDSAinP1363Format");
        p1363.initSign(pair.getPrivate());
        p1363.update(MESSAGE);
        byte[] rs = p1363.sign();

        byte[] rebuilt = Pkcs11Mechanisms.spki(map.of(AlgorithmId.ECDSA_P384).orElseThrow(), ecPoint);
        assertThat(rebuilt).isEqualTo(spki);
        assertThat(new SoftwareVerifyingKey("k", AlgorithmId.ECDSA_P384, KeyState.ACTIVE, rebuilt)
                .verify(MESSAGE, Pkcs11Mechanisms.ecdsaToDer(rs))).isTrue();
        assertThatThrownBy(() -> Pkcs11Mechanisms.ecdsaToDer(new byte[3])).isInstanceOf(Pkcs11Exception.class);
    }

    @Test
    @DisplayName("return values are named in error messages; an unknown one is shown as hex")
    void returnValueNames() {
        assertThat(Pkcs11Constants.rvName(0xA0L)).isEqualTo("CKR_PIN_INCORRECT (0xa0)");
        assertThat(Pkcs11Constants.rvName(0x80000001L)).isEqualTo("0x80000001");
        assertThat(new Pkcs11Exception("C_Login", 0xA0L).getMessage()).isEqualTo("C_Login failed: CKR_PIN_INCORRECT (0xa0)");
        assertThat(new Pkcs11Exception("C_Sign", 0xB3L).sessionLost()).isTrue();
        assertThat(new Pkcs11Exception("C_Sign", 0x68L).sessionLost()).isFalse();
    }

    @Test
    @DisplayName("loading refuses a path that is not a module, before any native call")
    void loadRefusesMissingModule() {
        assertThatThrownBy(() -> Cryptoki.load("/nonexistent/libpkcs11.so")).isInstanceOf(Pkcs11Exception.class)
                .hasMessageContaining("readable PKCS#11 module");
        assertThatThrownBy(() -> Cryptoki.load("")).isInstanceOf(Pkcs11Exception.class);
    }
}
