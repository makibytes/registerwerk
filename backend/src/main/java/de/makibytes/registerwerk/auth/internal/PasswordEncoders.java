package de.makibytes.registerwerk.auth.internal;

import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Map;

/**
 * Password hashes that name their scheme: {@code {bcrypt}$2a$...}, {@code {argon2}$argon2id$...}. The scheme new
 * hashes are written in is configuration ({@code registerwerk.auth.password-hash}); every scheme stays readable, so a
 * change never locks anyone out, and a successful login re-hashes an account whose hash is not in the current scheme
 * ({@link PasswordEncoder#upgradeEncoding}). A hash without a prefix is what the column held before schemes were
 * named: bcrypt.
 */
final class PasswordEncoders {

    static final String BCRYPT = "bcrypt";
    static final String ARGON2 = "argon2";

    private PasswordEncoders() {
    }

    static PasswordEncoder create(String scheme) {
        if (!BCRYPT.equals(scheme) && !ARGON2.equals(scheme)) {
            throw new IllegalStateException("registerwerk.auth.password-hash must be 'bcrypt' or 'argon2', not '" + scheme + "'");
        }
        PasswordEncoder bcrypt = new BCryptPasswordEncoder();
        DelegatingPasswordEncoder encoder = new DelegatingPasswordEncoder(scheme, Map.of(
                BCRYPT, bcrypt,
                ARGON2, Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8()));
        encoder.setDefaultPasswordEncoderForMatches(bcrypt);
        return encoder;
    }
}
