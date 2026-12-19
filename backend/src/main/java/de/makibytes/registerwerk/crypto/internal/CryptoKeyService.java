package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.ContentDigest;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyAdmin;
import de.makibytes.registerwerk.crypto.api.CryptoKeyRepository;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.DigestService;
import de.makibytes.registerwerk.crypto.api.KeyState;
import de.makibytes.registerwerk.crypto.api.SigningKey;
import de.makibytes.registerwerk.crypto.events.CryptoKeyChangedEvent;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.PKCS10CertificationRequestBuilder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.security.GeneralSecurityException;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Life of the keys in the registry. A key is registered (public key and where its private half lives), proved and
 * activated, retired when the next one is activated, and marked compromised if its private half may be known.
 */
@Service
public class CryptoKeyService implements CryptoKeyAdmin {

    static final Pattern KID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Provider BC = new BouncyCastleProvider();

    private final CryptoKeyRepository repository;
    private final DatabaseKeyRegistry registry;
    private final DigestService digests;
    private final ApplicationEventPublisher events;

    CryptoKeyService(CryptoKeyRepository repository, DatabaseKeyRegistry registry, DigestService digests,
                     ApplicationEventPublisher events) {
        this.repository = repository;
        this.registry = registry;
        this.digests = digests;
        this.events = events;
    }

    @Override
    @Transactional(readOnly = true)
    public List<CryptoKey> list() {
        return repository.findAllByOrderByCreatedAtDesc();
    }

    @Override
    @Transactional
    public CryptoKey register(String kid, CryptoPurpose purpose, AlgorithmId algorithm, String provider,
                              String keyRef, byte[] publicKeySpki, UUID actorId, String actorRole) {
        if (algorithm.kind() != AlgorithmId.Kind.SIGNATURE || !algorithm.softwareSupported()) {
            throw new IllegalArgumentException(algorithm + " cannot be registered here: only signature algorithms the "
                    + "software verifier implements; chain-specific keys belong to the wallet module");
        }
        if (purpose.kind() != AlgorithmId.Kind.SIGNATURE) {
            throw new IllegalArgumentException(purpose + " is not a signature purpose");
        }
        if (provider == null || !provider.matches("[A-Z0-9_]{2,20}")) {
            throw new IllegalArgumentException("provider must be 2 to 20 upper-case letters, digits or underscores");
        }
        if (publicKeySpki == null || publicKeySpki.length == 0) {
            publicKeySpki = reportedPublicKey(provider, algorithm, keyRef);
        }
        try {
            new SoftwareVerifyingKey("check", algorithm, KeyState.PENDING, publicKeySpki);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IllegalArgumentException("The public key is not a valid " + algorithm + " SubjectPublicKeyInfo", e);
        }
        ContentDigest fingerprint = digests.digest(CryptoPurpose.CONTENT_DIGEST, publicKeySpki);
        String effectiveKid = kid == null || kid.isBlank()
                ? purpose.id() + "-" + algorithm.id() + "-" + fingerprint.hex().substring(0, 12) : kid.trim();
        if (!KID.matcher(effectiveKid).matches()) {
            throw new IllegalArgumentException("A key id is 1 to 128 characters: letters, digits and . _ : -");
        }
        if (repository.findByKid(effectiveKid).isPresent()) {
            throw new InvalidStateTransitionException("A key with id " + effectiveKid + " is already registered");
        }
        CryptoKey saved = repository.save(new CryptoKey(effectiveKid, purpose, algorithm, provider, keyRef,
                publicKeySpki, fingerprint.format(), actorId));
        publish(saved, "REGISTERED", actorId, actorRole, null, Map.of("provider", provider));
        return saved;
    }

    /** Asks the custody for the public key, which a cloud KMS can report; anything else needs it in the request. */
    private byte[] reportedPublicKey(String provider, AlgorithmId algorithm, String keyRef) {
        try {
            return registry.custodyPublicKey(provider, algorithm, keyRef).orElseThrow(() -> new IllegalArgumentException(
                    "publicKey is required: provider " + provider + " cannot report the public key itself"));
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("The public key of " + provider + " key " + keyRef + " cannot be read: "
                    + e.getMessage(), e);
        }
    }

    /**
     * Makes a PENDING key the one that signs. Before it does, the private half is opened and signs a challenge that
     * the registered public key must verify: a key that is unreachable, or is not the key it claims to be, never
     * becomes active. The previously active key for the purpose and algorithm becomes verify-only.
     */
    @Override
    @Transactional
    public CryptoKey activate(String kid, UUID actorId, String actorRole, UUID approverId) {
        CryptoKey key = require(kid);
        if (key.getState() != KeyState.PENDING) {
            throw new InvalidStateTransitionException("CryptoKey", key.getState().name(), KeyState.ACTIVE.name());
        }
        proveControl(key);
        CryptoKey previous = repository.findByPurposeAndAlgorithmAndState(
                key.getPurposeId(), key.getAlgorithmId(), KeyState.ACTIVE).orElse(null);
        if (previous != null) {
            previous.retire(Instant.now());
            repository.saveAndFlush(previous);
        }
        key.activate(Instant.now());
        repository.saveAndFlush(key);
        evictWhenDone();
        // Only now, with both states settled: the audit trail signs these events with the key that is active.
        Map<String, Object> details = new LinkedHashMap<>();
        if (previous != null) {
            details.put("replaced", previous.getKid());
            publish(previous, "RETIRED", actorId, actorRole, approverId, Map.of("replacedBy", kid));
        }
        publish(key, "ACTIVATED", actorId, actorRole, approverId, details);
        return key;
    }

    @Override
    @Transactional
    public CryptoKey markCompromised(String kid, String reason, String replacementKid, UUID actorId, String actorRole,
                                     UUID approverId) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A reason is required");
        }
        CryptoKey key = require(kid);
        if (key.getState() == KeyState.COMPROMISED) {
            throw new InvalidStateTransitionException("CryptoKey", key.getState().name(), KeyState.COMPROMISED.name());
        }
        boolean wasActive = key.getState() == KeyState.ACTIVE;
        boolean hasReplacement = replacementKid != null && !replacementKid.isBlank();
        if (wasActive && !hasReplacement && key.purpose().auditTrailSignsWithIt()) {
            throw new InvalidStateTransitionException("Key " + kid + " is the active " + key.purpose() + " key, which the "
                    + "audit trail signs with: its compromise is itself an audit record. Register a replacement and "
                    + "pass its id as replacementKid.");
        }
        if (hasReplacement && !wasActive) {
            throw new IllegalArgumentException("replacementKid is for replacing the active key; " + kid + " is "
                    + key.getState());
        }
        CryptoKey replacement = null;
        if (hasReplacement) {
            replacement = require(replacementKid.trim());
            if (replacement.getState() != KeyState.PENDING
                    || !replacement.getPurposeId().equals(key.getPurposeId())
                    || !replacement.getAlgorithmId().equals(key.getAlgorithmId())) {
                throw new InvalidStateTransitionException("The replacement must be a PENDING " + key.getAlgorithmId()
                        + " key for " + key.getPurposeId() + "; " + replacement.getKid() + " is "
                        + replacement.getState() + " " + replacement.getAlgorithmId() + " for " + replacement.getPurposeId());
            }
            proveControl(replacement);
        }
        key.compromise(Instant.now(), reason.trim());
        repository.saveAndFlush(key);
        if (replacement != null) {
            replacement.activate(Instant.now());
            repository.saveAndFlush(replacement);
        }
        evictWhenDone();
        publish(key, "COMPROMISED", actorId, actorRole, approverId, replacement == null
                ? Map.of("reason", reason.trim(), "wasActive", wasActive)
                : Map.of("reason", reason.trim(), "wasActive", true, "replacedBy", replacement.getKid()));
        if (replacement != null) {
            publish(replacement, "ACTIVATED", actorId, actorRole, approverId, Map.of("replaced", kid));
        }
        return key;
    }

    @Override
    @Transactional
    public String certificateRequest(String kid, String subject, UUID actorId, String actorRole) {
        CryptoKey key = require(kid);
        if (key.getState() != KeyState.PENDING && key.getState() != KeyState.ACTIVE) {
            throw new InvalidStateTransitionException("Key " + kid + " is " + key.getState()
                    + "; only a PENDING or ACTIVE key can ask for a certificate");
        }
        X500Name name;
        try {
            name = new X500Name(subject == null ? "" : subject.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("subject must be an X.500 name, for example "
                    + "'CN=Register Statements,O=Example Registrar AG,C=DE'", e);
        }
        if (name.getRDNs().length == 0) {
            throw new IllegalArgumentException("subject must not be empty");
        }
        SigningKey signer = openForProof(key);
        SubjectPublicKeyInfo publicKey = SubjectPublicKeyInfo.getInstance(key.getPublicKey());
        PKCS10CertificationRequest request = new PKCS10CertificationRequestBuilder(name, publicKey)
                .build(Certificates.contentSigner(key.algorithm(), signer));
        try {
            if (!request.isSignatureValid(new JcaContentVerifierProviderBuilder().setProvider(BC).build(publicKey))) {
                throw new InvalidStateTransitionException("Key " + kid + " signed a certificate request that its "
                        + "registered public key does not verify");
            }
        } catch (InvalidStateTransitionException e) {
            throw e;
        } catch (Exception e) {
            throw new InvalidStateTransitionException("The certificate request of key " + kid + " cannot be checked: "
                    + e.getMessage());
        }
        publish(key, "CERTIFICATE_REQUESTED", actorId, actorRole, null, Map.of("subject", name.toString()));
        try {
            return Certificates.pem("CERTIFICATE REQUEST", request.getEncoded());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("The certificate request cannot be encoded", e);
        }
    }

    @Override
    @Transactional
    public CryptoKey attachCertificate(String kid, String pemChain, UUID actorId, String actorRole, UUID approverId) {
        CryptoKey key = require(kid);
        if (key.getState() != KeyState.PENDING && key.getState() != KeyState.ACTIVE) {
            throw new InvalidStateTransitionException("Key " + kid + " is " + key.getState()
                    + "; only a PENDING or ACTIVE key takes a certificate");
        }
        List<X509Certificate> chain = Certificates.parse(pemChain);
        X509Certificate leaf = chain.getFirst();
        if (!CloudKmsKeySource.samePublicKey(leaf.getPublicKey().getEncoded(), key.getPublicKey())) {
            throw new IllegalArgumentException("The first certificate (" + Certificates.subject(leaf) + ") is for another "
                    + "key than " + kid);
        }
        Certificates.checkChain(chain);
        try {
            leaf.checkValidity();
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("The certificate " + Certificates.subject(leaf) + " is not valid now ("
                    + e.getMessage() + ")", e);
        }
        if (key.purpose() == CryptoPurpose.DOCUMENT_SIGNATURE) {
            AlgorithmId implied;
            try {
                implied = PadesDocumentSigner.algorithmOf(leaf);
            } catch (IllegalStateException e) {
                throw new IllegalArgumentException(e.getMessage(), e);
            }
            if (implied != key.algorithm()) {
                throw new IllegalArgumentException("The certificate's key makes " + implied.id() + " signatures; key "
                        + kid + " is registered as " + key.algorithm().id());
            }
            String usage = PadesDocumentSigner.usageProblem(leaf);
            if (usage != null) {
                throw new IllegalArgumentException(usage);
            }
        }
        key.attachCertificate(Certificates.pem(chain), Instant.now());
        repository.saveAndFlush(key);
        Map<String, Object> details = new LinkedHashMap<>();
        try {
            details.put("certificateFingerprint", digests.digest(CryptoPurpose.CONTENT_DIGEST, leaf.getEncoded()).format());
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("The certificate cannot be encoded", e);
        }
        details.put("subject", Certificates.subject(leaf));
        details.put("issuer", leaf.getIssuerX500Principal().getName());
        details.put("serial", Certificates.serial(leaf));
        details.put("notBefore", leaf.getNotBefore().toInstant().toString());
        details.put("notAfter", leaf.getNotAfter().toInstant().toString());
        details.put("chainLength", chain.size());
        publish(key, "CERTIFICATE_ATTACHED", actorId, actorRole, approverId, details);
        return key;
    }

    /**
     * Drops the registry's cached lookups now, so what runs later in this transaction (the audit trail signing the
     * lifecycle events) sees the new states, and again when the transaction ends. The second eviction matters: another
     * thread may have cached the old committed state in between, and a rolled-back change must not stay cached.
     */
    private void evictWhenDone() {
        registry.evictAll();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    registry.evictAll();
                }
            });
        }
    }

    /** Opens the private half of a key that is not (yet) the active one, for proofs of control. */
    private SigningKey openForProof(CryptoKey key) {
        SigningKey signer;
        try {
            signer = registry.open(key);
        } catch (RuntimeException e) {
            throw new InvalidStateTransitionException("Key " + key.getKid() + " cannot be opened: " + e.getMessage());
        }
        if (signer.algorithm() != key.algorithm()) {
            throw new InvalidStateTransitionException("Key " + key.getKid() + " opens as " + signer.algorithm()
                    + ", registered as " + key.algorithm());
        }
        return signer;
    }

    private void proveControl(CryptoKey key) {
        byte[] challenge = new byte[32];
        RANDOM.nextBytes(challenge);
        SigningKey signer = openForProof(key);
        try {
            byte[] signature = signer.sign(challenge);
            boolean matches = new SoftwareVerifyingKey(key.getKid(), key.algorithm(), KeyState.ACTIVE, key.getPublicKey())
                    .verify(challenge, signature);
            if (!matches) {
                throw new InvalidStateTransitionException("Key " + key.getKid()
                        + " signed a challenge that its registered public key does not verify");
            }
        } catch (GeneralSecurityException e) {
            throw new InvalidStateTransitionException("Key " + key.getKid() + " cannot be checked: " + e.getMessage());
        }
    }

    private CryptoKey require(String kid) {
        return repository.findByKid(kid).orElseThrow(() -> new EntityNotFoundException("CryptoKey", "kid", kid));
    }

    private void publish(CryptoKey key, String action, UUID actorId, String actorRole, UUID approverId,
                         Map<String, Object> extra) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("kid", key.getKid());
        details.put("purpose", key.getPurposeId());
        details.put("algorithm", key.getAlgorithmId());
        details.put("fingerprint", key.getFingerprint());
        if (extra != null) {
            details.putAll(extra);
        }
        events.publishEvent(new CryptoKeyChangedEvent(key.getId(), action, actorId, actorRole, details, approverId));
    }
}
