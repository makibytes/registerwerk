package de.makibytes.registerwerk.crypto.api;

import de.makibytes.registerwerk.crypto.api.AlgorithmId.Kind;

/**
 * What a cryptographic operation is for. Callers name the purpose, never an algorithm; the policy maps the purpose to
 * algorithms. The {@link #id()} is also written into every composite signature, so a signature made for one purpose
 * cannot be replayed as another.
 */
public enum CryptoPurpose {

    // signatures
    AUDIT_ROW("audit-row", Kind.SIGNATURE, true),
    AUDIT_ANCHOR("audit-anchor", Kind.SIGNATURE, true),
    AUDIT_EXPORT("audit-export", Kind.SIGNATURE, true),
    /** CMS signature inside register statements and extracts; readers and eIDAS do not accept post-quantum yet. */
    DOCUMENT_SIGNATURE("document-signature", Kind.SIGNATURE, false),
    /** ERC-3643 claims signed as claim issuer; the verifying contracts dictate the scheme. */
    CLAIM_SIGNATURE("claim-signature", Kind.SIGNATURE, false),

    // message authentication
    SESSION_TOKEN("session-token", Kind.MAC, false),
    STEP_UP_TOKEN("step-up-token", Kind.MAC, false),
    DUAL_CONTROL_TOKEN("dual-control-token", Kind.MAC, false),
    CHAINCACHE_TOKEN("chaincache-token", Kind.MAC, false),
    WEBHOOK_MAC("webhook-mac", Kind.MAC, false),
    TRAVEL_RULE_MAC("travel-rule-mac", Kind.MAC, false),
    /** One-time passwords: authenticator apps fix HMAC-SHA1. */
    TOTP("totp", Kind.MAC, false),

    // authenticated encryption
    SECRET_AT_REST("secret-at-rest", Kind.AEAD, false),
    WALLET_KEYSTORE("wallet-keystore", Kind.AEAD, false),

    // digests
    /** The hash chain and anchors of the audit trail. */
    AUDIT_HASH("audit-hash", Kind.DIGEST, false),
    /** Fingerprints of content kept for later comparison: documents, requests, tokens. */
    CONTENT_DIGEST("content-digest", Kind.DIGEST, false);

    private final String id;
    private final Kind kind;
    private final boolean postQuantumRequiredInProduction;

    CryptoPurpose(String id, Kind kind, boolean postQuantumRequiredInProduction) {
        this.id = id;
        this.kind = kind;
        this.postQuantumRequiredInProduction = postQuantumRequiredInProduction;
    }

    public String id() { return id; }

    public Kind kind() { return kind; }

    /**
     * True for evidence that has to stay trustworthy for years: production mode refuses a policy whose signature has
     * no quantum-resistant leg.
     */
    public boolean postQuantumRequiredInProduction() { return postQuantumRequiredInProduction; }

    /**
     * True when the audit trail signs its own records with this purpose's key. Such a key cannot be compromised
     * without a replacement: the record of the compromise would have nothing to be signed with.
     */
    public boolean auditTrailSignsWithIt() {
        return this == AUDIT_ROW;
    }

    /**
     * True when a chain's contracts fix the algorithm, so no setting can replace it. Declaring it broken stops the
     * signing itself (see {@link AlgorithmUseGate}), not the start of the application.
     */
    public boolean algorithmDictatedByChain() {
        return this == CLAIM_SIGNATURE;
    }

    public static java.util.Optional<CryptoPurpose> byId(String id) {
        String wanted = AlgorithmId.normalize(id);
        for (CryptoPurpose purpose : values()) {
            if (AlgorithmId.normalize(purpose.id).equals(wanted)) {
                return java.util.Optional.of(purpose);
            }
        }
        return java.util.Optional.empty();
    }

    @Override
    public String toString() {
        return id;
    }
}
