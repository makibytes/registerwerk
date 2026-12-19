package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CompositeSignature;
import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.DocumentSigner;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SignatureService;
import de.makibytes.registerwerk.crypto.api.SignatureService.Outcome;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.api.SigningKeySource;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.security.KeyPair;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Crypto module - key registry lifecycle against PostgreSQL")
class CryptoKeyLifecycleIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    /** Private keys, by key reference: what a PKCS#11 or KMS source would look up. */
    static final Map<String, TestKeys.Pair> PRIVATE_KEYS = new ConcurrentHashMap<>();
    /** Keys of a cloud KMS, by reference: the KMS reports the public key itself. */
    static final Map<String, TestKeys.Pair> KMS_KEYS = new ConcurrentHashMap<>();

    @TestConfiguration
    static class Sources {
        @Bean
        SigningKeySource testKeySource() {
            return new SigningKeySource() {
                @Override
                public boolean supports(String provider) {
                    return "TEST".equals(provider);
                }

                @Override
                public SigningKey open(String kid, AlgorithmId algorithm, String keyRef) {
                    TestKeys.Pair pair = PRIVATE_KEYS.get(keyRef);
                    if (pair == null) {
                        throw new IllegalStateException("no such key " + keyRef);
                    }
                    return new SigningKey() {
                        @Override public String kid() { return kid; }
                        @Override public AlgorithmId algorithm() { return pair.algorithm; }
                        @Override public byte[] sign(byte[] message) { return pair.sign(message); }
                    };
                }
            };
        }
    }

    @TestConfiguration
    static class Kms {
        @Bean
        CloudKmsKeySource fakeKms() {
            return new CloudKmsKeySource() {
                @Override
                String provider() {
                    return "FAKE_KMS";
                }

                @Override
                Remote fetch(String keyRef) {
                    TestKeys.Pair pair = KMS_KEYS.get(keyRef);
                    if (pair == null) {
                        throw new CryptoException("NotFoundException: " + keyRef);
                    }
                    return new Remote(pair.algorithm, pair.keys.getPublic().getEncoded());
                }

                @Override
                byte[] sign(String keyRef, Remote remote, byte[] message) {
                    return KMS_KEYS.get(keyRef).sign(message);
                }
            };
        }
    }

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.default-admin.email", () -> "admin@test.local");
        registry.add("registerwerk.auth.default-admin.password", () -> "Sup3rSecret!");
    }

    @Autowired CryptoKeyService keys;
    @Autowired SignatureService signatures;
    @Autowired JdbcTemplate jdbc;
    @Autowired DocumentSigner documents;

    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID APPROVER = UUID.randomUUID();
    private static final byte[] DATA = "register entry 7".getBytes();

    private CryptoKey register(String kid, AlgorithmId algorithm, TestKeys.Pair pair) {
        String keyRef = "test/" + kid;
        CryptoKey registered = keys.register(kid, CryptoPurpose.AUDIT_EXPORT, algorithm, "TEST", keyRef,
                pair.keys.getPublic().getEncoded(), ADMIN, "REGISTRY_ADMIN");
        PRIVATE_KEYS.put(keyRef, pair);   // only once the registry took the key: a refused one must not replace a real one
        return registered;
    }

    @Test
    @Order(1)
    @DisplayName("a registered key is PENDING with a tagged fingerprint, and signs nothing yet")
    void registerIsPending() throws Exception {
        CryptoKey key = register("ed-2026-12", AlgorithmId.ED25519, new TestKeys.Pair("ed-2026-12", AlgorithmId.ED25519));

        assertThat(key.getState()).isEqualTo(KeyState.PENDING);
        assertThat(key.getFingerprint()).startsWith("sha256:").hasSize("sha256:".length() + 64);
        assertThatThrownBy(() -> signatures.sign(CryptoPurpose.AUDIT_EXPORT, DATA))
                .isInstanceOf(CryptoException.class).hasMessageContaining("no active ed25519 key");
        assertThatThrownBy(() -> register("ed-2026-12", AlgorithmId.ED25519, new TestKeys.Pair("x", AlgorithmId.ED25519)))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("already registered");
    }

    @Test
    @Order(2)
    @DisplayName("activation proves the private key matches the registered public key")
    void activationProvesControl() throws Exception {
        TestKeys.Pair real = new TestKeys.Pair("real", AlgorithmId.ML_DSA_65);
        TestKeys.Pair impostor = new TestKeys.Pair("impostor", AlgorithmId.ML_DSA_65);
        // The public key of `real` is registered, but the key reference opens `impostor`.
        PRIVATE_KEYS.put("test/mismatch", impostor);
        keys.register("mldsa-mismatch", CryptoPurpose.AUDIT_EXPORT, AlgorithmId.ML_DSA_65, "TEST", "test/mismatch",
                real.keys.getPublic().getEncoded(), ADMIN, "REGISTRY_ADMIN");

        assertThatThrownBy(() -> keys.activate("mldsa-mismatch", ADMIN, "REGISTRY_ADMIN", APPROVER))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("does not verify");
        assertThat(keys.list()).filteredOn(k -> k.getKid().equals("mldsa-mismatch"))
                .singleElement().extracting(CryptoKey::getState).isEqualTo(KeyState.PENDING);

        keys.register("mldsa-unreachable", CryptoPurpose.AUDIT_EXPORT, AlgorithmId.ML_DSA_65, "TEST", "test/nowhere",
                real.keys.getPublic().getEncoded(), ADMIN, "REGISTRY_ADMIN");
        assertThatThrownBy(() -> keys.activate("mldsa-unreachable", ADMIN, "REGISTRY_ADMIN", APPROVER))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("cannot be opened");
    }

    @Test
    @Order(3)
    @DisplayName("a hybrid audit signature is made and verified through the registry")
    void signThroughRegistry() throws Exception {
        keys.activate("ed-2026-12", ADMIN, "REGISTRY_ADMIN", APPROVER);
        register("mldsa-2026-12", AlgorithmId.ML_DSA_65, new TestKeys.Pair("mldsa-2026-12", AlgorithmId.ML_DSA_65));
        keys.activate("mldsa-2026-12", ADMIN, "REGISTRY_ADMIN", APPROVER);

        byte[] signature = signatures.sign(CryptoPurpose.AUDIT_EXPORT, DATA);

        assertThat(CompositeSignature.decode(signature).legs()).extracting(CompositeSignature.Leg::kid)
                .containsExactly("ed-2026-12", "mldsa-2026-12");
        assertThat(signatures.verify(CryptoPurpose.AUDIT_EXPORT, DATA, signature).outcome()).isEqualTo(Outcome.EVIDENCE);
    }

    @Test
    @Order(4)
    @DisplayName("rotating a key in the middle: old signatures verify, new ones use the new key")
    void rotationKeepsOldEvidence() throws Exception {
        byte[] before = signatures.sign(CryptoPurpose.AUDIT_EXPORT, DATA);

        register("ed-2027-01", AlgorithmId.ED25519, new TestKeys.Pair("ed-2027-01", AlgorithmId.ED25519));
        keys.activate("ed-2027-01", ADMIN, "REGISTRY_ADMIN", APPROVER);
        byte[] after = signatures.sign(CryptoPurpose.AUDIT_EXPORT, DATA);

        assertThat(CompositeSignature.decode(after).legs().get(0).kid()).isEqualTo("ed-2027-01");
        assertThat(signatures.verify(CryptoPurpose.AUDIT_EXPORT, DATA, before).outcome()).isEqualTo(Outcome.EVIDENCE);
        assertThat(signatures.verify(CryptoPurpose.AUDIT_EXPORT, DATA, after).outcome()).isEqualTo(Outcome.EVIDENCE);
        assertThat(keys.list()).filteredOn(k -> k.getKid().equals("ed-2026-12"))
                .singleElement().extracting(CryptoKey::getState).isEqualTo(KeyState.VERIFY_ONLY);
    }

    @Test
    @Order(5)
    @DisplayName("a compromised active key (of a purpose the audit does not depend on) stops signing: fail closed")
    void compromiseFailsClosed() {
        byte[] signed = signatures.sign(CryptoPurpose.AUDIT_EXPORT, DATA);

        keys.markCompromised("mldsa-2026-12", "HSM firmware advisory", null, ADMIN, "REGISTRY_ADMIN", APPROVER);

        assertThatThrownBy(() -> signatures.sign(CryptoPurpose.AUDIT_EXPORT, DATA))
                .isInstanceOf(CryptoException.class).hasMessageContaining("no active ml-dsa-65 key");
        assertThat(signatures.verify(CryptoPurpose.AUDIT_EXPORT, DATA, signed).outcome())
                .as("the Ed25519 leg alone is not a quantum-resistant leg, so the policy no longer accepts it")
                .isEqualTo(Outcome.NOT_EVIDENCE);
        assertThatThrownBy(() -> keys.markCompromised("mldsa-2026-12", "again", null, ADMIN, "REGISTRY_ADMIN", APPROVER))
                .isInstanceOf(InvalidStateTransitionException.class);
        assertThatThrownBy(() -> keys.markCompromised("ed-2027-01", " ", null, ADMIN, "REGISTRY_ADMIN", APPROVER))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("reason");
    }

    @Test
    @Order(6)
    @DisplayName("every step was audited with the second approver, and never with key material")
    void lifecycleIsAudited() {
        Integer activations = jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE event_type = 'CRYPTO_KEY_ACTIVATED'", Integer.class);
        Integer retirements = jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE event_type = 'CRYPTO_KEY_RETIRED'", Integer.class);
        String compromise = jdbc.queryForObject(
                "SELECT payload::text FROM audit_event WHERE event_type = 'CRYPTO_KEY_COMPROMISED'", String.class);

        assertThat(activations).isGreaterThanOrEqualTo(3);
        assertThat(retirements).isEqualTo(1);
        assertThat(compromise).contains("mldsa-2026-12").contains("HSM firmware advisory")
                .contains(APPROVER.toString()).contains("fingerprint");
    }

    @Test
    @Order(7)
    @DisplayName("the database keeps key history: identity cannot change, rows cannot be deleted by the app role")
    void databaseGuards() {
        assertThatThrownBy(() -> jdbc.update("UPDATE crypto_key SET public_key = '\\x00'::bytea WHERE kid = 'ed-2026-12'"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("is history");
        assertThatThrownBy(() -> jdbc.update("UPDATE crypto_key SET kid = 'renamed' WHERE kid = 'ed-2026-12'"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("is history");

        assertThat(jdbc.queryForObject("SELECT has_table_privilege('registerwerk_app', 'crypto_key', 'DELETE')", Boolean.class))
                .isFalse();
        assertThat(jdbc.queryForObject("SELECT has_table_privilege('registerwerk_app', 'crypto_key', 'TRUNCATE')", Boolean.class))
                .isFalse();
        assertThat(jdbc.queryForObject("SELECT has_table_privilege('registerwerk_app', 'crypto_key', 'UPDATE')", Boolean.class))
                .as("the state has to be able to move").isTrue();
    }

    @Test
    @Order(9)
    @DisplayName("the active key the audit trail signs with cannot be compromised without a replacement")
    void auditSigningKeyNeedsAReplacement() throws Exception {
        TestKeys.Pair active = new TestKeys.Pair("row-active", AlgorithmId.ED25519);
        TestKeys.Pair successor = new TestKeys.Pair("row-successor", AlgorithmId.ED25519);
        PRIVATE_KEYS.put("test/row-active", active);
        PRIVATE_KEYS.put("test/row-successor", successor);
        keys.register("row-active", CryptoPurpose.AUDIT_ROW, AlgorithmId.ED25519, "TEST", "test/row-active",
                active.keys.getPublic().getEncoded(), ADMIN, "REGISTRY_ADMIN");
        keys.activate("row-active", ADMIN, "REGISTRY_ADMIN", APPROVER);
        keys.register("row-successor", CryptoPurpose.AUDIT_ROW, AlgorithmId.ED25519, "TEST", "test/row-successor",
                successor.keys.getPublic().getEncoded(), ADMIN, "REGISTRY_ADMIN");

        assertThatThrownBy(() -> keys.markCompromised("row-active", "advisory", null, ADMIN, "REGISTRY_ADMIN", APPROVER))
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("replacementKid");
        assertThatThrownBy(() -> keys.markCompromised("row-active", "advisory", "ed-2027-01", ADMIN, "REGISTRY_ADMIN", APPROVER))
                .as("a replacement of another purpose is refused")
                .isInstanceOf(InvalidStateTransitionException.class).hasMessageContaining("PENDING");
        assertThat(keys.list()).filteredOn(k -> k.getKid().equals("row-active"))
                .singleElement().extracting(CryptoKey::getState).isEqualTo(KeyState.ACTIVE);

        keys.markCompromised("row-active", "advisory", "row-successor", ADMIN, "REGISTRY_ADMIN", APPROVER);

        assertThat(keys.list()).filteredOn(k -> k.getKid().startsWith("row-"))
                .extracting(CryptoKey::getKid, CryptoKey::getState)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("row-active", KeyState.COMPROMISED),
                        org.assertj.core.groups.Tuple.tuple("row-successor", KeyState.ACTIVE));
    }

    @Test
    @Order(8)
    @DisplayName("at most one active key per purpose and algorithm, enforced by the database")
    void oneActivePerPurposeAndAlgorithm() throws Exception {
        byte[] spki = new TestKeys.Pair("dup", AlgorithmId.ED25519).keys.getPublic().getEncoded();
        String insert = """
                INSERT INTO crypto_key (kid, purpose, algorithm, provider, public_key, fingerprint, state)
                VALUES (?, 'document-signature', 'ed25519', 'TEST', ?, 'sha256:00', ?)""";

        jdbc.update(insert, "export-active-1", spki, "ACTIVE");
        assertThatThrownBy(() -> jdbc.update(insert, "export-active-2", spki, "ACTIVE"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("uq_crypto_key_active");
        jdbc.update(insert, "export-retired", spki, "VERIFY_ONLY");   // history may hold any number of retired keys
    }

    @Test
    @Order(10)
    @DisplayName("a cloud-KMS key is registered by reference alone: the KMS reports the public key, activation proves it")
    void kmsKeyByReference() throws Exception {
        TestKeys.Pair pair = new TestKeys.Pair("kms-doc", AlgorithmId.ML_DSA_87);
        KMS_KEYS.put("kms/doc-1", pair);

        CryptoKey key = keys.register("kms-doc-1", CryptoPurpose.DOCUMENT_SIGNATURE, AlgorithmId.ML_DSA_87, "FAKE_KMS",
                "kms/doc-1", null, ADMIN, "REGISTRY_ADMIN");

        assertThat(key.getPublicKey()).isEqualTo(pair.keys.getPublic().getEncoded());
        assertThat(keys.activate("kms-doc-1", ADMIN, "REGISTRY_ADMIN", APPROVER).getState()).isEqualTo(KeyState.ACTIVE);
        assertThatThrownBy(() -> keys.register(null, CryptoPurpose.DOCUMENT_SIGNATURE, AlgorithmId.ML_DSA_65, "FAKE_KMS",
                "kms/doc-1", null, ADMIN, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("is a ml-dsa-87 key, not ml-dsa-65");
        assertThatThrownBy(() -> keys.register(null, CryptoPurpose.DOCUMENT_SIGNATURE, AlgorithmId.ML_DSA_87, "FAKE_KMS",
                "kms/missing", null, ADMIN, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("cannot be read")
                .hasMessageContaining("NotFoundException");
        assertThatThrownBy(() -> keys.register(null, CryptoPurpose.DOCUMENT_SIGNATURE, AlgorithmId.ED25519, "TEST",
                "test/no-public-key", null, ADMIN, "REGISTRY_ADMIN"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("publicKey is required");
    }

    @Test
    @Order(11)
    @DisplayName("a document key in custody: CSR signed by the key, certificate checked and attached, PDFs signed with it")
    void documentKeyWithCertificate() throws Exception {
        TestKeys.Pair pair = new TestKeys.Pair("doc-p384", AlgorithmId.ECDSA_P384);
        keys.register("doc-p384", CryptoPurpose.DOCUMENT_SIGNATURE, AlgorithmId.ECDSA_P384, "TEST", "test/doc-p384",
                pair.keys.getPublic().getEncoded(), ADMIN, "REGISTRY_ADMIN");
        PRIVATE_KEYS.put("test/doc-p384", pair);
        assertThat(documents.isConfigured()).isFalse();

        String subject = "CN=Register Statements,O=Example Registrar AG,C=DE";
        String pem = keys.certificateRequest("doc-p384", subject, ADMIN, "REGISTRY_ADMIN");
        PKCS10CertificationRequest csr = new PKCS10CertificationRequest(Base64.getMimeDecoder().decode(
                pem.replace("-----BEGIN CERTIFICATE REQUEST-----", "").replace("-----END CERTIFICATE REQUEST-----", "")));
        assertThat(csr.getSubject()).isEqualTo(new X500Name(subject));
        assertThat(csr.getSubjectPublicKeyInfo().getEncoded()).isEqualTo(pair.keys.getPublic().getEncoded());
        assertThat(csr.isSignatureValid(new JcaContentVerifierProviderBuilder().build(csr.getSubjectPublicKeyInfo()))).isTrue();

        // The CA certifies the public key of the request.
        TestPki pki = new TestPki(null);
        X509Certificate certificate = pki.issue(subject, new KeyPair(pair.keys.getPublic(), null),
                Instant.now().minus(Duration.ofDays(1)), Instant.now().plus(Duration.ofDays(365)),
                new KeyUsage(KeyUsage.digitalSignature | KeyUsage.nonRepudiation), null).certificate();
        X509Certificate otherKey = pki.signer(AlgorithmId.ECDSA_P384).certificate();
        X509Certificate otherRoot = new TestPki(null).root;   // same name, other key
        assertThatThrownBy(() -> keys.attachCertificate("doc-p384", Certificates.pem(List.of(otherKey, pki.root)),
                ADMIN, "REGISTRY_ADMIN", APPROVER)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("for another key");
        assertThatThrownBy(() -> keys.attachCertificate("doc-p384", Certificates.pem(List.of(certificate, otherRoot)),
                ADMIN, "REGISTRY_ADMIN", APPROVER)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not signed by the key of");

        CryptoKey attached = keys.attachCertificate("doc-p384", Certificates.pem(List.of(certificate, pki.root)),
                ADMIN, "REGISTRY_ADMIN", APPROVER);
        assertThat(attached.getCertificateChain()).contains("BEGIN CERTIFICATE");
        assertThat(documents.isConfigured()).as("a PENDING key signs no document").isFalse();

        keys.activate("doc-p384", ADMIN, "REGISTRY_ADMIN", APPROVER);
        assertThat(documents.isConfigured()).isTrue();
        assertThat(documents.claim()).isEqualTo("PAdES-B-B, ECDSA P-384");
        assertThat(documents.signerDescription()).contains("Register Statements");
        PadesDocumentSignerTest.Extracted extracted = PadesDocumentSignerTest.extract(
                documents.signPdf(PadesDocumentSignerTest.blankPdf(), "Registerauszug"));
        assertThat(extracted.signer().verify(new JcaSimpleSignerInfoVerifierBuilder().build(certificate))).isTrue();

        String audit = jdbc.queryForObject("SELECT payload::text FROM audit_event "
                + "WHERE event_type = 'CRYPTO_KEY_CERTIFICATE_ATTACHED'", String.class);
        assertThat(audit).contains("doc-p384").contains("Register Statements").contains("certificateFingerprint")
                .contains(APPROVER.toString()).doesNotContain("BEGIN CERTIFICATE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event "
                + "WHERE event_type = 'CRYPTO_KEY_CERTIFICATE_REQUESTED'", Integer.class)).isEqualTo(1);
    }
}
