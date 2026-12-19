package de.makibytes.registerwerk.admin.web.dto;

/** @param csr a PKCS#10 certificate signing request, PEM, signed by the key's private half */
public record CryptoKeyCsrResponse(String kid, String csr) {
}
