package de.makibytes.registerwerk.crypto.internal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("PKCS#11 key references (RFC 7512)")
class Pkcs11UriTest {

    @Test
    @DisplayName("token, object and id survive a round trip; the id is always percent-encoded")
    void roundTrip() {
        Pkcs11Uri uri = new Pkcs11Uri("registerwerk prod", "audit-row:ml-dsa-65", new byte[]{1, 2, (byte) 0xAB});

        assertThat(uri.format()).isEqualTo("pkcs11:token=registerwerk%20prod;object=audit-row%3Aml-dsa-65;id=%01%02%AB;type=private");
        Pkcs11Uri parsed = Pkcs11Uri.parse(uri.format());
        assertThat(parsed.token()).isEqualTo("registerwerk prod");
        assertThat(parsed.object()).isEqualTo("audit-row:ml-dsa-65");
        assertThat(parsed.id()).containsExactly(1, 2, 0xAB);
        assertThat(parsed).isEqualTo(uri);
    }

    @Test
    @DisplayName("examples in the style of RFC 7512 parse; attribute names are case-insensitive, text may be UTF-8")
    void parsing() {
        Pkcs11Uri uri = Pkcs11Uri.parse("pkcs11:TOKEN=Token%201;object=K%C3%BCrzel;type=private");
        assertThat(uri.token()).isEqualTo("Token 1");
        assertThat(uri.object()).isEqualTo("Kürzel");
        assertThat(uri.id()).isNull();

        assertThat(Pkcs11Uri.parse("pkcs11:id=%01").object()).isNull();
        assertThat(Pkcs11Uri.parse("pkcs11:object=Grüße").object()).isEqualTo("Grüße");
    }

    @Test
    @DisplayName("a reference never carries a PIN or a module, and names exactly one private key")
    void refusals() {
        assertThatThrownBy(() -> Pkcs11Uri.parse("pkcs11:object=a;pin-value=1234")).hasMessageContaining("pin-value");
        assertThatThrownBy(() -> Pkcs11Uri.parse("pkcs11:object=a?module-path=/evil.so")).hasMessageContaining("query");
        assertThatThrownBy(() -> Pkcs11Uri.parse("pkcs11:object=a;type=public")).hasMessageContaining("private");
        assertThatThrownBy(() -> Pkcs11Uri.parse("pkcs11:object=a;object=b")).hasMessageContaining("twice");
        assertThatThrownBy(() -> Pkcs11Uri.parse("pkcs11:token=t")).hasMessageContaining("object (label) or id");
        assertThatThrownBy(() -> Pkcs11Uri.parse("file:///x")).hasMessageContaining("pkcs11:");
        assertThatThrownBy(() -> Pkcs11Uri.parse("pkcs11:object=%4")).hasMessageContaining("Truncated");
        assertThatThrownBy(() -> Pkcs11Uri.parse("pkcs11:novalue")).hasMessageContaining("Malformed");
    }
}
