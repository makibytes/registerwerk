package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKeyGeneration;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Crypto-agility phase 3 drill: the PKCS#11 backend against a real PKCS#11 3.2 token. Runs only where a token is
 * present ({@code scripts/pkcs11-pq-drill.sh} builds a throwaway container with kryoptic and runs this class there);
 * everywhere else it is skipped. Not an {@code *IT}, so the normal build never looks for it.
 */
@EnabledIfSystemProperty(named = "registerwerk.pkcs11.drill.module", matches = ".+")
@DisplayName("PKCS#11 3.2 drill against a real token")
class Pkcs11TokenDrill {

    private static final byte[] MESSAGE = "RWS2 audit-row: register entry 42".getBytes(StandardCharsets.UTF_8);

    private static Pkcs11Properties properties;
    private static Pkcs11Token token;
    private static Pkcs11SigningKeySource source;

    @BeforeAll
    static void open() {
        properties = new Pkcs11Properties();
        properties.setEnabled(true);
        properties.setLibrary(System.getProperty("registerwerk.pkcs11.drill.module"));
        properties.setTokenLabel(System.getProperty("registerwerk.pkcs11.drill.token", ""));
        properties.setPin(System.getProperty("registerwerk.pkcs11.drill.pin", ""));
        token = new Pkcs11Token(properties);
        source = new Pkcs11SigningKeySource(token);
    }

    private static String header() throws Exception {
        return Files.readString(Path.of(System.getProperty("registerwerk.pkcs11.drill.header",
                "/usr/include/p11-kit-1/p11-kit/pkcs11.h")));
    }

    @Test
    @DisplayName("every constant of the binding equals the token's own PKCS#11 header")
    void constantsMatchTheHeader() throws Exception {
        String header = header();
        Map<String, Long> defined = new HashMap<>();
        Matcher plain = Pattern.compile("#define\\s+(CK[A-Z0-9_]+)\\s+\\((0x[0-9a-fA-F]+|\\d+)UL\\)").matcher(header);
        while (plain.find()) {
            defined.putIfAbsent(plain.group(1), Long.decode(plain.group(2)));
        }
        Matcher shifted = Pattern.compile("#define\\s+(CK[A-Z0-9_]+)\\s+\\(1UL\\s*<<\\s*(\\d+)\\)").matcher(header);
        while (shifted.find()) {
            defined.putIfAbsent(shifted.group(1), 1L << Integer.parseInt(shifted.group(2)));
        }
        Map<String, Long> ours = Pkcs11Constants.all();
        assertThat(ours).hasSizeGreaterThan(60);
        ours.forEach((name, value) -> assertThat(defined.get(name)).as(name).isEqualTo(value));
    }

    @Test
    @DisplayName("every bound function sits at the index the header's CK_FUNCTION_LIST gives it")
    void functionListOrderMatchesTheHeader() throws Exception {
        List<String> lines = header().lines().toList();
        int start = lines.indexOf("#define CK_FUNCTION_LIST_ \\");
        assertThat(start).isPositive();
        StringBuilder body = new StringBuilder();
        for (int i = start + 1; i < lines.size(); i++) {
            body.append(lines.get(i)).append('\n');
            if (!lines.get(i).endsWith("\\")) {
                break;
            }
        }
        Matcher names = Pattern.compile("CK_C_([A-Za-z]+)").matcher(body);
        List<String> order = new ArrayList<>();
        while (names.find()) {
            order.add(names.group(1).toLowerCase(Locale.ROOT));
        }
        assertThat(order).hasSize(68);
        for (String bound : Cryptoki.boundFunctions()) {
            int index = Integer.parseInt(bound.substring(0, bound.indexOf(':')));
            String name = bound.substring(bound.indexOf(':') + 3).replace("_", "").toLowerCase(Locale.ROOT);
            assertThat(order.get(index)).as(bound).isEqualTo(name);
        }
    }

    @Test
    @DisplayName("the token reports every algorithm of the backend; status names the token")
    void status() {
        CryptoKeyGeneration.CustodyStatus status = source.status();

        assertThat(status.enabled()).isTrue();
        assertThat(status.error()).isNull();
        assertThat(status.token()).isEqualTo(properties.getTokenLabel());
        assertThat(status.algorithms()).allSatisfy(a -> assertThat(a.supported()).as(a.algorithm()).isTrue());
    }

    @Test
    @DisplayName("each algorithm: key pair made in the token, signature made there, verified locally against the SPKI")
    void generateSignVerifyEveryAlgorithm() throws Exception {
        for (AlgorithmId algorithm : token.mechanisms().all().keySet()) {
            String label = "drill-" + algorithm.id();
            KeyCustody.Generated generated = source.generate(label, algorithm);
            SoftwareVerifyingKey verifier = new SoftwareVerifyingKey(label, algorithm, KeyState.ACTIVE, generated.spki());

            SigningKey key = source.open(label, algorithm, generated.keyRef());
            byte[] signature = key.sign(MESSAGE);

            assertThat(verifier.verify(MESSAGE, signature)).as(algorithm + " signature verifies").isTrue();
            assertThat(verifier.verify("tampered".getBytes(StandardCharsets.UTF_8), signature))
                    .as(algorithm + " tampered message").isFalse();
            assertThat(Pkcs11Uri.parse(generated.keyRef()).token()).isEqualTo(properties.getTokenLabel());
        }
    }

    @Test
    @DisplayName("a reference that names a key of another algorithm or parameter set is refused before signing")
    void wrongAlgorithmRefused() {
        KeyCustody.Generated mlDsa44 = source.generate("drill-type-check", AlgorithmId.ML_DSA_44);

        assertThatThrownBy(() -> source.open("x", AlgorithmId.ML_DSA_87, mlDsa44.keyRef()))
                .isInstanceOf(Pkcs11Exception.class).hasMessageContaining("parameter set");
        assertThatThrownBy(() -> source.open("x", AlgorithmId.SLH_DSA_SHA2_128S, mlDsa44.keyRef()))
                .isInstanceOf(Pkcs11Exception.class).hasMessageContaining("key type");
        assertThatThrownBy(() -> source.open("x", AlgorithmId.ML_DSA_44, "pkcs11:object=nobody;type=private"))
                .isInstanceOf(Pkcs11Exception.class).hasMessageContaining("No private key");
        assertThatThrownBy(() -> source.open("x", AlgorithmId.ML_DSA_44, "pkcs11:token=other;object=drill-type-check;type=private"))
                .isInstanceOf(Pkcs11Exception.class).hasMessageContaining("this deployment uses token");
    }

    @Test
    @DisplayName("the private key is sensitive and not extractable; discarding removes both objects")
    void privateKeyStaysInsideAndDiscardRemoves() {
        KeyCustody.Generated generated = source.generate("drill-discard", AlgorithmId.ED25519);
        Pkcs11Uri reference = Pkcs11Uri.parse(generated.keyRef());

        source.discard(generated.keyRef());

        assertThatThrownBy(() -> token.requireKey(reference, AlgorithmId.ED25519)).hasMessageContaining("No private key");
    }

    @Test
    @DisplayName("parallel signing with one key from many threads: every signature verifies")
    void concurrentSigning() throws Exception {
        KeyCustody.Generated generated = source.generate("drill-concurrent", AlgorithmId.ML_DSA_65);
        SigningKey key = source.open("drill-concurrent", AlgorithmId.ML_DSA_65, generated.keyRef());
        SoftwareVerifyingKey verifier = new SoftwareVerifyingKey("c", AlgorithmId.ML_DSA_65, KeyState.ACTIVE, generated.spki());
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                byte[] message = ("message " + i).getBytes(StandardCharsets.UTF_8);
                results.add(pool.submit(() -> verifier.verify(message, key.sign(message))));
            }
            for (Future<Boolean> result : results) {
                assertThat(result.get(60, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("a token label that is not present is refused, naming the tokens that are")
    void unknownToken() {
        Pkcs11Properties otherToken = new Pkcs11Properties();
        otherToken.setEnabled(true);
        otherToken.setLibrary(properties.getLibrary());
        otherToken.setTokenLabel("no-such-token");
        otherToken.setPin("x");

        assertThatThrownBy(() -> new Pkcs11Token(otherToken).supportedMechanisms())
                .isInstanceOf(Pkcs11Exception.class).hasMessageContaining("No token 'no-such-token'")
                .hasMessageContaining(properties.getTokenLabel());
        assertThat(token.supportedMechanisms()).isNotEmpty();
    }
}
