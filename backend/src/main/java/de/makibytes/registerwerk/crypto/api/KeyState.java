package de.makibytes.registerwerk.crypto.api;

/** Lifecycle of a key in the registry. Public keys are never deleted: old evidence has to stay checkable. */
public enum KeyState {
    /** Registered, not yet used. Neither signs nor verifies. */
    PENDING,
    /** The key new artefacts are signed with (one per purpose and algorithm). Also verifies. */
    ACTIVE,
    /** Replaced; still verifies what it signed. */
    VERIFY_ONLY,
    /** The private key may be known to others. Its signatures stay checkable but never count towards evidence. */
    COMPROMISED;

    public boolean canVerify() {
        return this != PENDING;
    }
}
