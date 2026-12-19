package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.jcajce.spec.SLHDSAParameterSpec;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The signatures the Solidity SLH-DSA verifier is tested with come from the implementation the registry signs with in
 * software. This test keeps the two sides honest: every vector in
 * {@code contracts/test/vectors/slh-dsa-sha2-128s-bc.json} must verify here under the key derived from its seed.
 * <p>
 * To add a vector or re-sign one after a hash changed, edit its {@code hash} (the Foundry test names it) and run with
 * {@code -Dregisterwerk.vectors.write=true}.
 */
class SlhDsaContractVectorTest {

    private static final Path VECTORS = Path.of("..", "contracts", "test", "vectors", "slh-dsa-sha2-128s-bc.json");
    private static final BouncyCastleProvider BC = new BouncyCastleProvider();
    private static final HexFormat HEX = HexFormat.of();

    @Test
    void contractVectorsVerifyInBouncyCastle() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode document = (ObjectNode) mapper.readTree(Files.readString(VECTORS, StandardCharsets.UTF_8));
        boolean write = Boolean.getBoolean("registerwerk.vectors.write");

        for (var entry : document.get("vectors").properties()) {
            ObjectNode vector = (ObjectNode) entry.getValue();
            KeyPair keys = keyPair(vector.get("seed").asString());
            byte[] hash = fromHex(vector.get("hash").asString());
            // ERC-7913 key: the raw PK.seed || PK.root out of the SubjectPublicKeyInfo.
            byte[] publicKey = SubjectPublicKeyInfo.getInstance(keys.getPublic().getEncoded())
                    .getPublicKeyData().getOctets();
            assertThat(publicKey).hasSize(32);

            if (write) {
                Signature signer = Jca.signature(AlgorithmId.SLH_DSA_SHA2_128S);
                signer.initSign(keys.getPrivate());
                signer.update(hash);
                vector.put("publicKey", toHex(publicKey));
                vector.put("signature", toHex(signer.sign()));
            }

            assertThat(vector.get("publicKey").asString()).as(entry.getKey()).isEqualTo(toHex(publicKey));
            Signature verifier = Jca.signature(AlgorithmId.SLH_DSA_SHA2_128S);
            verifier.initVerify(keys.getPublic());
            verifier.update(hash);
            assertThat(verifier.verify(fromHex(vector.get("signature").asString()))).as(entry.getKey()).isTrue();
        }

        if (write) {
            Files.writeString(VECTORS, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(document) + "\n",
                    StandardCharsets.UTF_8);
        }
    }

    /** The same key pair for the same seed text: the generator draws all its seeds from the source handed to it. */
    private static KeyPair keyPair(String seed) throws Exception {
        byte[] material = MessageDigest.getInstance("SHA-512").digest(seed.getBytes(StandardCharsets.UTF_8));
        SecureRandom fixed = new SecureRandom() {
            private int next;

            @Override
            public void nextBytes(byte[] bytes) {
                for (int i = 0; i < bytes.length; i++) {
                    bytes[i] = material[next++ % material.length];
                }
            }
        };
        KeyPairGenerator generator = KeyPairGenerator.getInstance("SLH-DSA-SHA2-128S", BC);
        generator.initialize(SLHDSAParameterSpec.slh_dsa_sha2_128s, fixed);
        return generator.generateKeyPair();
    }

    private static byte[] fromHex(String value) {
        return HEX.parseHex(value.substring(2));
    }

    private static String toHex(byte[] value) {
        return "0x" + HEX.formatHex(value);
    }
}
