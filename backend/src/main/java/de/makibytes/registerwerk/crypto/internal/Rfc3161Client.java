package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.CryptoException;
import de.makibytes.registerwerk.crypto.api.TimestampService;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cms.CMSException;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.tsp.TSPException;
import org.bouncycastle.tsp.TimeStampRequest;
import org.bouncycastle.tsp.TimeStampRequestGenerator;
import org.bouncycastle.tsp.TimeStampResponse;
import org.bouncycastle.tsp.TimeStampToken;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.cert.CertPathBuilder;
import java.security.cert.CertStore;
import java.security.cert.CollectionCertStoreParameters;
import java.security.cert.PKIXBuilderParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509CertSelector;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Obtains RFC 3161 timestamp tokens. Every answer is checked before it is used: granted status, the nonce and message
 * imprint of this request, the token's signature by a certificate meant for timestamping, and, when trust anchors are
 * configured, a certificate path from the TSA certificate to one of them. One retry on a network error or a 5xx answer.
 */
final class Rfc3161Client {

    private static final Provider BC = new BouncyCastleProvider();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final URI url;
    private final String digest;
    private final ASN1ObjectIdentifier digestOid;
    private final Duration timeout;
    private final List<X509Certificate> trust;
    private final HttpClient http;

    Rfc3161Client(URI url, String digest, Duration timeout, List<X509Certificate> trust) {
        this.url = url;
        this.timeout = timeout;
        this.trust = List.copyOf(trust);
        this.digestOid = switch (digest.toLowerCase(Locale.ROOT)) {
            case "sha256" -> NISTObjectIdentifiers.id_sha256;
            case "sha384" -> NISTObjectIdentifiers.id_sha384;
            case "sha512" -> NISTObjectIdentifiers.id_sha512;
            default -> throw new IllegalStateException("registerwerk.docsig.tsa-digest must be sha256, sha384 or sha512, not "
                    + digest);
        };
        this.digest = "SHA-" + digest.substring(3);
        this.http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    List<X509Certificate> trust() {
        return trust;
    }

    URI url() {
        return url;
    }

    /** The DER-encoded timestamp token (a CMS ContentInfo) over {@code data}. */
    byte[] timestamp(byte[] data) {
        byte[] imprint;
        try {
            imprint = MessageDigest.getInstance(digest).digest(data);
        } catch (GeneralSecurityException e) {
            throw new CryptoException(digest + " is not available", e);
        }
        TimeStampRequestGenerator generator = new TimeStampRequestGenerator();
        generator.setCertReq(true);
        TimeStampRequest request = generator.generate(digestOid, imprint, new BigInteger(64, RANDOM));
        byte[] answer = post(request);
        try {
            TimeStampResponse response = new TimeStampResponse(answer);
            response.validate(request);
            TimeStampToken token = response.getTimeStampToken();
            if (token == null) {
                throw new CryptoException("The timestamp authority refused the request: " + response.getStatusString());
            }
            X509CertificateHolder tsa = signerCertificate(token);
            token.validate(new JcaSimpleSignerInfoVerifierBuilder().setProvider(BC).build(tsa));
            if (!trust.isEmpty()) {
                requirePath(tsa, token, trust);
            }
            return token.getEncoded();
        } catch (TSPException | IOException | GeneralSecurityException | org.bouncycastle.operator.OperatorCreationException e) {
            throw new CryptoException("The timestamp from " + url + " is not acceptable: " + e.getMessage(), e);
        }
    }

    private byte[] post(TimeStampRequest request) {
        byte[] body;
        try {
            body = request.getEncoded();
        } catch (IOException e) {
            throw new CryptoException("Timestamp request could not be encoded", e);
        }
        HttpRequest http = HttpRequest.newBuilder(url).timeout(timeout)
                .header("Content-Type", "application/timestamp-query")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        CryptoException last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                HttpResponse<byte[]> response = this.http.send(http, HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() == 200) {
                    return response.body();
                }
                last = new CryptoException("The timestamp authority " + url + " answered HTTP " + response.statusCode());
                if (response.statusCode() < 500) {
                    break;
                }
            } catch (IOException e) {
                last = new CryptoException("The timestamp authority " + url + " is not reachable: " + e.getMessage(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CryptoException("Interrupted while waiting for the timestamp authority", e);
            }
        }
        throw last;
    }

    @SuppressWarnings("unchecked")
    private static X509CertificateHolder signerCertificate(TimeStampToken token) {
        Collection<X509CertificateHolder> matches = token.getCertificates().getMatches(token.getSID());
        if (matches.isEmpty()) {
            throw new CryptoException("The timestamp token does not carry the TSA certificate");
        }
        return matches.iterator().next();
    }

    /**
     * Checks a stored token against {@code data}: the imprint (SHA-256, -384 or -512, as the token names it), the TSA's
     * signature by the certificate in the token (valid for timestamping at the token's time) and, with trust anchors, a
     * path to one of them.
     */
    static TimestampService.Check check(byte[] data, byte[] encoded, List<X509Certificate> trust) {
        TimeStampToken token;
        try {
            token = new TimeStampToken(new CMSSignedData(encoded));
        } catch (CMSException | TSPException | IOException | RuntimeException e) {
            return new TimestampService.Check(null, null, "not a timestamp token: " + e.getMessage());
        }
        java.time.Instant time = token.getTimeStampInfo().getGenTime().toInstant();
        String authority;
        X509CertificateHolder tsa;
        try {
            tsa = signerCertificate(token);
            authority = tsa.getSubject().toString();
        } catch (CryptoException e) {
            return new TimestampService.Check(time, null, e.getMessage());
        }
        ASN1ObjectIdentifier oid = token.getTimeStampInfo().getMessageImprintAlgOID();
        String digest = oid.equals(NISTObjectIdentifiers.id_sha256) ? "SHA-256"
                : oid.equals(NISTObjectIdentifiers.id_sha384) ? "SHA-384"
                : oid.equals(NISTObjectIdentifiers.id_sha512) ? "SHA-512" : null;
        if (digest == null) {
            return new TimestampService.Check(time, authority, "the token's imprint uses " + oid
                    + ", not SHA-256, SHA-384 or SHA-512");
        }
        try {
            if (!MessageDigest.isEqual(MessageDigest.getInstance(digest).digest(data),
                    token.getTimeStampInfo().getMessageImprintDigest())) {
                return new TimestampService.Check(time, authority, "the token is about other data (message imprint differs)");
            }
            token.validate(new JcaSimpleSignerInfoVerifierBuilder().setProvider(BC).build(tsa));
            if (!trust.isEmpty()) {
                requirePath(tsa, token, trust);
            }
        } catch (TSPException | GeneralSecurityException | org.bouncycastle.operator.OperatorCreationException
                 | CryptoException e) {
            return new TimestampService.Check(time, authority, "the TSA signature does not hold: " + e.getMessage());
        }
        return new TimestampService.Check(time, authority, null);
    }

    @SuppressWarnings("unchecked")
    private static void requirePath(X509CertificateHolder tsa, TimeStampToken token, List<X509Certificate> trust)
            throws GeneralSecurityException {
        JcaX509CertificateConverter converter = new JcaX509CertificateConverter();
        List<X509Certificate> pool = new ArrayList<>();
        for (X509CertificateHolder holder : (Collection<X509CertificateHolder>) token.getCertificates().getMatches(null)) {
            pool.add(converter.getCertificate(holder));
        }
        X509Certificate target = converter.getCertificate(tsa);
        pool.add(target);
        Set<TrustAnchor> anchors = new HashSet<>();
        for (X509Certificate anchor : trust) {
            if (anchor.equals(target)) {
                return;
            }
            anchors.add(new TrustAnchor(anchor, null));
        }
        X509CertSelector selector = new X509CertSelector();
        selector.setCertificate(target);
        PKIXBuilderParameters parameters = new PKIXBuilderParameters(anchors, selector);
        parameters.setRevocationEnabled(false);
        parameters.setDate(token.getTimeStampInfo().getGenTime());
        parameters.addCertStore(CertStore.getInstance("Collection", new CollectionCertStoreParameters(pool)));
        try {
            CertPathBuilder.getInstance("PKIX").build(parameters);
        } catch (GeneralSecurityException e) {
            throw new CryptoException("The TSA certificate " + target.getSubjectX500Principal().getName()
                    + " does not chain to registerwerk.docsig.tsa-trust", e);
        }
    }
}
