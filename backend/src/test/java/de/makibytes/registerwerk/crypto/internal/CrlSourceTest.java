package de.makibytes.registerwerk.crypto.internal;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Revocation lists for PAdES-B-LT")
class CrlSourceTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    @Test
    @DisplayName("a checked list is returned and reused until its maximum age")
    void fetchesChecksAndCaches() throws Exception {
        TestPki pki = new TestPki(null);
        try (TestTsa server = new TestTsa(pki, true)) {
            TestPki.Issued issued = pki.signer(AlgorithmId.ECDSA_P256);
            server.crl = pki.crl().getEncoded();
            CrlSource source = new CrlSource(TIMEOUT, Duration.ofHours(1), Clock.systemUTC());

            CrlSource.Crl crl = source.notRevoked(issued.certificate(), pki.root);
            assertThat(crl.url()).isEqualTo(server.crlUrl());
            assertThat(crl.encoded()).isEqualTo(server.crl);
            source.notRevoked(server.tsa.certificate(), pki.root);
            assertThat(server.crlRequests.get()).isEqualTo(1);

            CrlSource uncached = new CrlSource(TIMEOUT, Duration.ZERO, Clock.systemUTC());
            uncached.notRevoked(issued.certificate(), pki.root);
            uncached.notRevoked(issued.certificate(), pki.root);
            assertThat(server.crlRequests.get()).isEqualTo(3);
        }
    }

    @Test
    @DisplayName("a list of another key with the same issuer name, an outdated list, or no list at all is refused")
    void refusesWhatItCannotTrust() throws Exception {
        TestPki pki = new TestPki(null);
        try (TestTsa server = new TestTsa(pki, true)) {
            TestPki.Issued issued = pki.signer(AlgorithmId.ECDSA_P256);
            CrlSource source = new CrlSource(TIMEOUT, Duration.ZERO, Clock.systemUTC());

            TestPki impostor = new TestPki(null);   // same root name, different key
            server.crl = impostor.crl().getEncoded();
            assertThatThrownBy(() -> source.notRevoked(issued.certificate(), pki.root))
                    .hasMessageContaining("is not signed by its issuer's key");

            Instant now = Instant.now();
            server.crl = pki.crl(now.minus(Duration.ofDays(8)), now.minus(Duration.ofDays(1))).getEncoded();
            assertThatThrownBy(() -> source.notRevoked(issued.certificate(), pki.root)).hasMessageContaining("is not current");
            server.crl = pki.crl(now.plus(Duration.ofHours(1)), now.plus(Duration.ofDays(7))).getEncoded();
            assertThatThrownBy(() -> source.notRevoked(issued.certificate(), pki.root)).hasMessageContaining("is not current");

            server.crl = "not a crl".getBytes();
            assertThatThrownBy(() -> source.notRevoked(issued.certificate(), pki.root))
                    .hasMessageContaining("is not a revocation list");

            server.crl = pki.crl(issued.certificate()).getEncoded();
            assertThatThrownBy(() -> source.notRevoked(issued.certificate(), pki.root)).hasMessageContaining("is revoked");
        }
        TestPki plain = new TestPki(null);
        TestPki.Issued withoutCrl = plain.signer(AlgorithmId.ECDSA_P256);
        assertThat(CrlSource.distributionPoints(withoutCrl.certificate())).isEmpty();
        assertThatThrownBy(() -> new CrlSource(TIMEOUT, Duration.ZERO, Clock.systemUTC())
                .notRevoked(withoutCrl.certificate(), plain.root)).hasMessageContaining("names no HTTP CRL distribution point");
    }
}
