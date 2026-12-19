package de.makibytes.registerwerk.crypto;

import org.apache.sshd.client.SshClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import java.nio.ByteBuffer;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every outbound connection offers a post-quantum hybrid key exchange first without any setting of ours. That rests on
 * the JDK and library versions, so a downgrade, or a library that starts to choose its own groups, must fail here.
 * The documentation (docs/platform/post-quantum.md) states what these tests check.
 */
@DisplayName("Outbound connections offer post-quantum key exchange first")
class PostQuantumTransportTest {

    private static final int X25519_ML_KEM_768 = 0x11EC;
    private static final int SUPPORTED_GROUPS_EXTENSION = 10;

    @Test
    @DisplayName("TLS through the JDK: HTTP clients, JDBC, SMTP")
    void jdk() throws NoSuchAlgorithmException, SSLException {
        SSLEngine engine = SSLContext.getDefault().createSSLEngine("example.test", 443);
        engine.setUseClientMode(true);

        assertThat(offeredGroups(engine)).first().isEqualTo(X25519_ML_KEM_768);
    }

    @Test
    @DisplayName("TLS through Netty's own engine (Azure SDK)")
    void netty() throws SSLException {
        SSLEngine engine = io.netty.handler.ssl.SslContextBuilder.forClient().build()
                .newEngine(io.netty.buffer.ByteBufAllocator.DEFAULT, "example.test", 443);

        assertThat(offeredGroups(engine)).first().isEqualTo(X25519_ML_KEM_768);
    }

    @Test
    @DisplayName("TLS through gRPC's shaded engine (Cloud KMS)")
    void grpc() throws SSLException {
        SSLEngine engine = io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts.forClient().build()
                .newEngine(io.grpc.netty.shaded.io.netty.buffer.ByteBufAllocator.DEFAULT, "example.test", 443);

        assertThat(offeredGroups(engine)).first().isEqualTo(X25519_ML_KEM_768);
    }

    @Test
    @DisplayName("SSH: regulatory report upload over SFTP")
    void ssh() {
        try (SshClient client = SshClient.setUpDefaultClient()) {
            assertThat(client.getKeyExchangeFactories().getFirst().getName()).containsAnyOf("sntrup761", "mlkem");
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** The named groups in the ClientHello {@code engine} would send, in its order of preference. */
    private static List<Integer> offeredGroups(SSLEngine engine) throws SSLException {
        ByteBuffer hello = ByteBuffer.allocate(1 << 17);
        engine.beginHandshake();
        engine.wrap(ByteBuffer.allocate(0), hello);
        hello.flip();
        // record header, handshake header, version, random; then session id, cipher suites, compression, extensions
        hello.position(5 + 4 + 2 + 32);
        skip(hello, hello.get() & 0xff);
        skip(hello, hello.getShort() & 0xffff);
        skip(hello, hello.get() & 0xff);
        hello.getShort();
        while (hello.remaining() >= 4) {
            int type = hello.getShort() & 0xffff;
            int length = hello.getShort() & 0xffff;
            if (type != SUPPORTED_GROUPS_EXTENSION) {
                skip(hello, length);
                continue;
            }
            List<Integer> groups = new ArrayList<>();
            for (int left = (hello.getShort() & 0xffff) / 2; left > 0; left--) {
                groups.add(hello.getShort() & 0xffff);
            }
            return groups;
        }
        return List.of();
    }

    private static void skip(ByteBuffer buffer, int bytes) {
        buffer.position(buffer.position() + bytes);
    }
}
