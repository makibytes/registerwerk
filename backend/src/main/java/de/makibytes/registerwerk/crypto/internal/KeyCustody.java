package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoKeyGeneration;

/** A custody that can make a key pair inside itself and hand out only the public key and a reference. */
interface KeyCustody {

    String provider();

    record Generated(String keyRef, byte[] spki) { }

    Generated generate(String label, AlgorithmId algorithm);

    /** Removes a generated key that was never registered (registration failed after generation). */
    void discard(String keyRef);

    CryptoKeyGeneration.CustodyStatus status();
}
