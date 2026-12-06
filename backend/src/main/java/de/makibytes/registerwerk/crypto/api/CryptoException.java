package de.makibytes.registerwerk.crypto.api;

/** A cryptographic operation could not be carried out; the message says which purpose and algorithm. */
public class CryptoException extends RuntimeException {

    public CryptoException(String message) {
        super(message);
    }

    public CryptoException(String message, Throwable cause) {
        super(message, cause);
    }
}
