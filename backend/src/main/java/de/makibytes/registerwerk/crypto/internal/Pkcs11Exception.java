package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.CryptoException;

/** A PKCS#11 call that did not return {@code CKR_OK}, or a token that is not usable as configured. */
class Pkcs11Exception extends CryptoException {

    private final long rv;

    Pkcs11Exception(String function, long rv) {
        super(function + " failed: " + Pkcs11Constants.rvName(rv));
        this.rv = rv;
    }

    Pkcs11Exception(String message) {
        super(message);
        this.rv = -1L;
    }

    long rv() {
        return rv;
    }

    /** Failures after which a fresh session (and login) may succeed: the token was reset, removed or logged out. */
    boolean sessionLost() {
        return rv == Pkcs11Constants.CKR_SESSION_HANDLE_INVALID || rv == Pkcs11Constants.CKR_SESSION_CLOSED
                || rv == Pkcs11Constants.CKR_USER_NOT_LOGGED_IN || rv == Pkcs11Constants.CKR_TOKEN_NOT_PRESENT
                || rv == Pkcs11Constants.CKR_DEVICE_REMOVED || rv == Pkcs11Constants.CKR_CRYPTOKI_NOT_INITIALIZED;
    }
}
