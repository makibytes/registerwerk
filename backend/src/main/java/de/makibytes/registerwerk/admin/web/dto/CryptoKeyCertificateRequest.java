package de.makibytes.registerwerk.admin.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** @param subject the X.500 name the certificate is to carry, for example {@code CN=Register Statements,O=Example AG,C=DE} */
public record CryptoKeyCertificateRequest(@NotBlank @Size(max = 1024) String subject) {
}
