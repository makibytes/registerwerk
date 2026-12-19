package de.makibytes.registerwerk.crypto.internal;

import com.sun.net.httpserver.HttpServer;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.cmp.PKIFailureInfo;
import org.bouncycastle.asn1.cmp.PKIStatus;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.cert.jcajce.JcaCertStore;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoGeneratorBuilder;
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder;
import org.bouncycastle.tsp.TSPAlgorithms;
import org.bouncycastle.tsp.TimeStampRequest;
import org.bouncycastle.tsp.TimeStampRequestGenerator;
import org.bouncycastle.tsp.TimeStampResponse;
import org.bouncycastle.tsp.TimeStampResponseGenerator;
import org.bouncycastle.tsp.TimeStampTokenGenerator;

import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** An RFC 3161 timestamp authority on a loopback port, with ways to misbehave; also serves the PKI's CRL. */
final class TestTsa implements AutoCloseable {

    enum Mode { OK, HTTP_500, WRONG_IMPRINT, REJECT }

    final TestPki.Issued tsa;
    final AtomicInteger requests = new AtomicInteger();
    final AtomicInteger crlRequests = new AtomicInteger();
    volatile Mode mode = Mode.OK;
    volatile byte[] crl;
    private final HttpServer server;
    private final TimeStampResponseGenerator responses;
    private final AtomicLong serial = new AtomicLong(1);

    TestTsa(TestPki pki) throws Exception {
        this(pki, false);
    }

    TestTsa(TestPki pki, boolean publishCrl) throws Exception {
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        if (publishCrl) {
            pki.crlUrl(crlUrl());
        }
        this.tsa = pki.tsa();
        TimeStampTokenGenerator tokens = new TimeStampTokenGenerator(
                new JcaSimpleSignerInfoGeneratorBuilder().build("SHA256withECDSA", tsa.keys().getPrivate(), tsa.certificate()),
                new JcaDigestCalculatorProviderBuilder().build().get(new AlgorithmIdentifier(NISTObjectIdentifiers.id_sha256)),
                new ASN1ObjectIdentifier("1.3.6.1.4.1.99999.1"));
        tokens.addCertificates(new JcaCertStore(List.of(tsa.certificate(), pki.root)));
        this.responses = new TimeStampResponseGenerator(tokens, TSPAlgorithms.ALLOWED);
        server.createContext("/tsa", exchange -> {
            requests.incrementAndGet();
            try (exchange) {
                TimeStampRequest request = new TimeStampRequest(exchange.getRequestBody().readAllBytes());
                if (mode == Mode.HTTP_500) {
                    exchange.sendResponseHeaders(500, -1);
                    return;
                }
                TimeStampResponse response = switch (mode) {
                    case WRONG_IMPRINT -> {
                        TimeStampRequestGenerator other = new TimeStampRequestGenerator();
                        other.setCertReq(true);
                        yield responses.generate(other.generate(request.getMessageImprintAlgOID(),
                                new byte[request.getMessageImprintDigest().length], request.getNonce()),
                                BigInteger.valueOf(serial.getAndIncrement()), new Date());
                    }
                    case REJECT -> responses.generateFailResponse(PKIStatus.REJECTION, PKIFailureInfo.badAlg, "rejected");
                    default -> responses.generate(request, BigInteger.valueOf(serial.getAndIncrement()), new Date());
                };
                byte[] body = response.getEncoded();
                exchange.getResponseHeaders().add("Content-Type", "application/timestamp-reply");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            } catch (Exception e) {
                exchange.sendResponseHeaders(400, -1);
            }
        });
        server.createContext("/crl", exchange -> {
            crlRequests.incrementAndGet();
            try (exchange) {
                byte[] body = crl;
                if (body == null) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                exchange.getResponseHeaders().add("Content-Type", "application/pkix-crl");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
        });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/tsa";
    }

    String crlUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/crl";
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
