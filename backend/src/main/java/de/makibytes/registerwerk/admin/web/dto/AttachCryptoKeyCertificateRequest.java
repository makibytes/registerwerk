package de.makibytes.registerwerk.admin.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** @param certificateChain PEM, leaf first (the key's certificate, then its issuers; the root may be left out) */
public record AttachCryptoKeyCertificateRequest(@NotBlank @Size(max = 65536) String certificateChain) {
}
