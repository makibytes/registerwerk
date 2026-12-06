package de.makibytes.registerwerk.auth.internal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Password hashes that name their scheme")
class PasswordEncodersTest {

    @Test
    @DisplayName("bcrypt is the default scheme and the hash says so")
    void bcryptPrefix() {
        PasswordEncoder encoder = PasswordEncoders.create("bcrypt");
        String hash = encoder.encode("correct horse");

        assertThat(hash).startsWith("{bcrypt}$2");
        assertThat(encoder.matches("correct horse", hash)).isTrue();
        assertThat(encoder.matches("wrong", hash)).isFalse();
        assertThat(encoder.upgradeEncoding(hash)).isFalse();
    }

    @Test
    @DisplayName("a hash from before schemes were named is bcrypt: it still matches, and it is due for a rewrite")
    void legacyUnprefixedHash() {
        String legacy = new BCryptPasswordEncoder().encode("correct horse");
        PasswordEncoder encoder = PasswordEncoders.create("bcrypt");

        assertThat(encoder.matches("correct horse", legacy)).isTrue();
        assertThat(encoder.matches("wrong", legacy)).isFalse();
        assertThat(encoder.upgradeEncoding(legacy)).isTrue();
        assertThat(encoder.matches("anything", null)).isFalse();
    }

    @Test
    @DisplayName("moving to argon2 keeps every older hash readable and marks them for a rewrite on the next login")
    void movingToArgon2() {
        String oldBcrypt = PasswordEncoders.create("bcrypt").encode("correct horse");
        PasswordEncoder argon = PasswordEncoders.create("argon2");

        assertThat(argon.matches("correct horse", oldBcrypt)).isTrue();
        assertThat(argon.upgradeEncoding(oldBcrypt)).isTrue();

        String fresh = argon.encode("correct horse");
        assertThat(fresh).startsWith("{argon2}$argon2id$");
        assertThat(argon.matches("correct horse", fresh)).isTrue();
        assertThat(argon.upgradeEncoding(fresh)).isFalse();
        assertThat(fresh.length()).as("fits password_hash VARCHAR(255)").isLessThan(255);
        // and moving back still reads the argon2 hash
        assertThat(PasswordEncoders.create("bcrypt").matches("correct horse", fresh)).isTrue();
    }

    @Test
    @DisplayName("an unknown scheme is refused at start-up")
    void unknownScheme() {
        assertThatThrownBy(() -> PasswordEncoders.create("md5")).isInstanceOf(IllegalStateException.class);
    }
}
