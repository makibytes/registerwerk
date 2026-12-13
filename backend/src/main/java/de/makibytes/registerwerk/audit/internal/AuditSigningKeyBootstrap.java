package de.makibytes.registerwerk.audit.internal;

import de.makibytes.registerwerk.audit.api.SigningKeyProvider;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKey;
import de.makibytes.registerwerk.crypto.api.CryptoKeyAdmin;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.KeyState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Registers the keys of the configured audit signing provider in the crypto key registry, before the first audit row of
 * this run is written.
 *
 * <p>The first key ever seen for a purpose and algorithm becomes the active key without ceremony: the operator chose it
 * by configuring the provider. A <em>different</em> key (a changed KMS key id) is registered as PENDING and never
 * activated here, because replacing the signing key is a decision that needs step-up and a second approver
 * ({@code POST /api/v1/admin/crypto/keys/{kid}/activate}); until then signing keeps failing closed with a message that
 * names the key to activate. The seed-derived development provider is the exception: its keys are not worth ceremony
 * and change on every start without a configured seed.
 */
@Component
class AuditSigningKeyBootstrap implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(AuditSigningKeyBootstrap.class);

    /** Rows, anchors and exports are all signed through the crypto module, each under its own purpose. */
    static final List<CryptoPurpose> PURPOSES = List.of(
            CryptoPurpose.AUDIT_ROW, CryptoPurpose.AUDIT_ANCHOR, CryptoPurpose.AUDIT_EXPORT);

    private final Optional<SigningKeyProvider> provider;
    private final CryptoKeyAdmin keys;

    private final CryptoPolicy policy;

    private final TransactionTemplate tx;

    AuditSigningKeyBootstrap(Optional<SigningKeyProvider> provider, CryptoKeyAdmin keys, CryptoPolicy policy,
                             PlatformTransactionManager transactions) {
        this.provider = provider;
        this.keys = keys;
        this.policy = policy;
        this.tx = new TransactionTemplate(transactions);
    }

    @Override
    public void afterSingletonsInstantiated() {
        provider.ifPresent(signing -> {
            // One transaction: registering and activating publish audit events, and those are delivered only after the
            // commit, when every key that has to sign them is active.
            tx.executeWithoutResult(status -> bootstrap(signing));
            requireAKeyForEveryProducedAlgorithm();
        });
    }

    /**
     * Signing needs an active key for every algorithm the policy produces with. One that never had a key would leave
     * the audit trail unwritten while the backend looks healthy, so start-up refuses it. A key that was replaced or
     * marked compromised does not count as missing: its successor is activated on the running backend.
     */
    private void requireAKeyForEveryProducedAlgorithm() {
        List<CryptoKey> registered = keys.list();
        for (CryptoPurpose purpose : PURPOSES) {
            for (AlgorithmId algorithm : policy.purpose(purpose).produce()) {
                boolean activatedOnce = registered.stream().anyMatch(k -> k.getPurposeId().equals(purpose.id())
                        && k.getAlgorithmId().equals(algorithm.id()) && k.getState() != KeyState.PENDING);
                if (!activatedOnce) {
                    throw new IllegalStateException("AUDIT: registerwerk.crypto.purposes." + purpose.id()
                            + ".produce names " + algorithm.id() + ", but no " + algorithm.id() + " key has been "
                            + "activated for " + purpose.id() + ", so nothing could be signed. Start with the previous "
                            + "setting, register a key (POST /api/v1/admin/crypto/keys) and activate it, then change "
                            + "the setting.");
                }
            }
        }
    }

    void bootstrap(SigningKeyProvider signing) {
        SigningKeyProvider.PublicKeys publicKeys = signing.publicKeys();
        for (CryptoPurpose purpose : PURPOSES) {
            ensure(signing, purpose, AlgorithmId.ED25519, signing.ed25519KeyReference(), publicKeys.ed25519());
            ensure(signing, purpose, AlgorithmId.ML_DSA_65, signing.mlDsa65KeyReference(), publicKeys.mlDsa65());
        }
    }

    private void ensure(SigningKeyProvider signing, CryptoPurpose purpose, AlgorithmId algorithm, String reference,
                        byte[] spki) {
        List<CryptoKey> existing = keys.list().stream()
                .filter(k -> k.getPurposeId().equals(purpose.id()) && k.getAlgorithmId().equals(algorithm.id()))
                .toList();
        CryptoKey configured = existing.stream().filter(k -> Arrays.equals(k.getPublicKey(), spki)).findFirst()
                .orElseGet(() -> keys.register(null, purpose, algorithm, signing.custody(), reference, spki, null, "SYSTEM"));
        if (configured.getState() == KeyState.ACTIVE || configured.getState() == KeyState.COMPROMISED
                || configured.getState() == KeyState.VERIFY_ONLY) {
            if (configured.getState() == KeyState.COMPROMISED) {
                log.error("AUDIT: the configured {} key {} for {} is marked compromised; nothing can be signed with it",
                        algorithm, configured.getKid(), purpose);
            }
            return;
        }
        boolean otherActive = existing.stream().anyMatch(k -> k.getState() == KeyState.ACTIVE);
        if (!otherActive || signing.developmentOnly()) {
            keys.activate(configured.getKid(), null, "SYSTEM", null);
            log.info("AUDIT: {} key {} is now the active {} signing key", algorithm, configured.getKid(), purpose);
        } else {
            log.error("AUDIT: the configured {} key differs from the active one for {}. It is registered as {} (PENDING); "
                    + "until it is activated (POST /api/v1/admin/crypto/keys/{}/activate, step-up and a second approver) "
                    + "signing keeps using the registered key, which this deployment cannot open.",
                    algorithm, purpose, configured.getKid(), configured.getKid());
        }
    }
}
