package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.TimestampService;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.security.cert.X509Certificate;
import java.util.List;

/** The register's timestamp authority, configured under {@code registerwerk.docsig.tsa-*}. */
@Service
class TsaTimestampService implements TimestampService {

    private final Rfc3161Client client;
    private final List<X509Certificate> trust;

    TsaTimestampService(DocumentSigningProperties properties) {
        this.trust = PadesDocumentSigner.certificates(properties.getTsaTrust());
        String url = properties.getTsaUrl();
        this.client = url == null || url.isBlank() ? null
                : new Rfc3161Client(URI.create(url.trim()), properties.getTsaDigest(), properties.getTsaTimeout(), trust);
    }

    @Override
    public boolean isConfigured() {
        return client != null;
    }

    @Override
    public String authority() {
        return client != null ? client.url().toString() : "";
    }

    @Override
    public byte[] timestamp(byte[] data) {
        if (client == null) {
            throw new CryptoException("No timestamp authority is configured (registerwerk.docsig.tsa-url)");
        }
        return client.timestamp(data);
    }

    @Override
    public Check check(byte[] data, byte[] token) {
        return Rfc3161Client.check(data, token, trust);
    }
}
