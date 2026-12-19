package de.makibytes.registerwerk.crypto.api;

/**
 * Signs the PDFs the register issues (PAdES baseline signatures). Callers check {@link #isConfigured()} first and render
 * an honest "unsigned" footer otherwise; the footer of a signed document names {@link #claim()}, which is printed before
 * the signature is made and is therefore what the signature will be, never more.
 */
public interface DocumentSigner {

    /** Whether {@link #signPdf} will sign: certificate and key are available and the key may be used. */
    boolean isConfigured();

    /** The baseline level and algorithm of the next signature, e.g. {@code PAdES-B-T, ECDSA P-384}; empty if unsigned. */
    String claim();

    /** The signer's certificate subject, for the signature dictionary and footers; empty if unsigned. */
    String signerDescription();

    /**
     * Embeds the signature into {@code unsignedPdf}. Throws if signing is not configured, or if any part of it fails (a
     * timestamp authority that does not answer included): a document is never returned with less than {@link #claim()}.
     */
    byte[] signPdf(byte[] unsignedPdf, String reason);
}
