package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.CryptoException;
import org.bouncycastle.asn1.x509.CRLDistPoint;
import org.bouncycastle.asn1.x509.DistributionPoint;
import org.bouncycastle.asn1.x509.DistributionPointName;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509CRL;
import java.security.cert.X509CRLEntry;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Revocation lists for PAdES-B-LT: fetched from the HTTP(S) CRL distribution points a certificate names, and checked
 * before they go into a document: signed by the certificate's issuer, current (issued, not past its next update), and
 * not listing the certificate. A list is reused until its next update or {@code maxAge}, whichever comes first.
 *
 * <p>A revoked certificate is a definite answer and stops the document; an unreachable or unacceptable list only moves
 * on to the next distribution point.
 */
final class CrlSource {

    /** Clock skew tolerated between the CA, which dates the list, and this backend. */
    private static final Duration SKEW = Duration.ofMinutes(5);

    /** A checked list, DER as published. */
    record Crl(String url, byte[] encoded, X509CRL crl, Instant fetchedAt) {
    }

    private final HttpClient http;
    private final Duration timeout;
    private final Duration maxAge;
    private final Clock clock;
    private final Map<String, Crl> cache = new ConcurrentHashMap<>();

    CrlSource(Duration timeout, Duration maxAge, Clock clock) {
        this.timeout = timeout;
        this.maxAge = maxAge;
        this.clock = clock;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NORMAL).build();
    }

    /** The list that shows {@code certificate} is not revoked; refuses a revoked certificate or one without a list. */
    Crl notRevoked(X509Certificate certificate, X509Certificate issuer) {
        List<String> urls = distributionPoints(certificate);
        String subject = certificate.getSubjectX500Principal().getName();
        if (urls.isEmpty()) {
            throw new CryptoException("The certificate " + subject + " names no HTTP CRL distribution point; "
                    + "PAdES-B-LT needs its revocation status");
        }
        List<String> failures = new ArrayList<>();
        for (String url : urls) {
            Crl crl;
            try {
                crl = fetch(url, issuer);
            } catch (CryptoException e) {
                failures.add(e.getMessage());
                continue;
            }
            X509CRLEntry entry = crl.crl().getRevokedCertificate(certificate.getSerialNumber());
            if (entry != null) {
                throw new CryptoException("The certificate " + subject + " is revoked (since " + entry.getRevocationDate()
                        .toInstant() + ", " + url + ")");
            }
            return crl;
        }
        throw new CryptoException("No usable revocation list for " + subject + ": " + String.join("; ", failures));
    }

    private Crl fetch(String url, X509Certificate issuer) {
        Instant now = clock.instant();
        Crl cached = cache.get(url);
        if (cached != null && cached.fetchedAt().plus(maxAge).isAfter(now) && current(cached.crl(), now)
                && cached.crl().getIssuerX500Principal().equals(issuer.getSubjectX500Principal())) {
            return cached;
        }
        byte[] body;
        try {
            HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(timeout).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new CryptoException(url + " answered HTTP " + response.statusCode());
            }
            body = response.body();
        } catch (IOException e) {
            throw new CryptoException(url + " cannot be reached: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CryptoException(url + ": interrupted", e);
        }
        X509CRL crl;
        try {
            crl = (X509CRL) CertificateFactory.getInstance("X.509").generateCRL(new ByteArrayInputStream(body));
        } catch (GeneralSecurityException e) {
            throw new CryptoException(url + " is not a revocation list: " + e.getMessage(), e);
        }
        if (!crl.getIssuerX500Principal().equals(issuer.getSubjectX500Principal())) {
            throw new CryptoException(url + " is issued by " + crl.getIssuerX500Principal().getName() + ", not by "
                    + issuer.getSubjectX500Principal().getName());
        }
        try {
            crl.verify(issuer.getPublicKey());
        } catch (GeneralSecurityException e) {
            throw new CryptoException(url + " is not signed by its issuer's key", e);
        }
        if (!current(crl, now)) {
            throw new CryptoException(url + " is not current (this update " + crl.getThisUpdate().toInstant()
                    + ", next update " + (crl.getNextUpdate() == null ? "none" : crl.getNextUpdate().toInstant()) + ")");
        }
        Crl checked = new Crl(url, body, crl, now);
        cache.put(url, checked);
        return checked;
    }

    private static boolean current(X509CRL crl, Instant now) {
        return !crl.getThisUpdate().toInstant().isAfter(now.plus(SKEW))
                && (crl.getNextUpdate() == null || crl.getNextUpdate().toInstant().isAfter(now));
    }

    /** The HTTP and HTTPS URLs of the certificate's CRL distribution points, in the order it names them. */
    static List<String> distributionPoints(X509Certificate certificate) {
        byte[] extension = certificate.getExtensionValue(Extension.cRLDistributionPoints.getId());
        if (extension == null) {
            return List.of();
        }
        List<String> urls = new ArrayList<>();
        try {
            CRLDistPoint points = CRLDistPoint.getInstance(JcaX509ExtensionUtils.parseExtensionValue(extension));
            for (DistributionPoint point : points.getDistributionPoints()) {
                DistributionPointName name = point.getDistributionPoint();
                if (name == null || name.getType() != DistributionPointName.FULL_NAME) {
                    continue;
                }
                for (GeneralName general : GeneralNames.getInstance(name.getName()).getNames()) {
                    if (general.getTagNo() == GeneralName.uniformResourceIdentifier) {
                        String url = general.getName().toString();
                        String lower = url.toLowerCase(Locale.ROOT);
                        if (lower.startsWith("http://") || lower.startsWith("https://")) {
                            urls.add(url);
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            throw new CryptoException("The CRL distribution points of " + certificate.getSubjectX500Principal().getName()
                    + " cannot be read: " + e.getMessage(), e);
        }
        return urls;
    }
}
