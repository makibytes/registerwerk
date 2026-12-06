package de.makibytes.registerwerk.crypto.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Hashes")
class HashesTest {

    @Test
    @DisplayName("SHA-256 and SHA-384 of 'abc' are the FIPS 180-4 example values")
    void knownAnswers() {
        assertThat(Hashes.sha256Hex("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(HexFormat.of().formatHex(Hashes.sha384("abc".getBytes(StandardCharsets.US_ASCII))))
                .isEqualTo("cb00753f45a35e8bb5a03d699ac65007272c32ab0eded1631a8b605a43ff5bed"
                        + "8086072ba1e7cc2358baeca134c825a7");
    }

    @Test
    @DisplayName("the incremental form hashes the parts as one message")
    void incremental() {
        String hex = Hashes.sha256().update("GET").update((byte) '\n').update("/api/v1/x").update("body".getBytes(StandardCharsets.UTF_8)).hex();
        assertThat(hex).isEqualTo(Hashes.sha256Hex("GET\n/api/v1/xbody"));
    }

    @Test
    @DisplayName("string and byte forms agree and the empty input has the well-known digest")
    void forms() {
        assertThat(Hashes.sha256Hex("héllo")).isEqualTo(Hashes.sha256Hex("héllo".getBytes(StandardCharsets.UTF_8)));
        assertThat(Hashes.sha256Hex(new byte[0]))
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }
}
