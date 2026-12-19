package de.makibytes.registerwerk.auth.internal;

import de.makibytes.registerwerk.auth.api.AppUser;
import de.makibytes.registerwerk.auth.api.AppUserRepository;
import de.makibytes.registerwerk.auth.api.AppUserRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Crypto-agility 2f: with {@code registerwerk.auth.password-hash=argon2} a bcrypt hash that was written before schemes
 * were named (no prefix) is replaced at the account's next successful login, and the new hash keeps working.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("Password hash scheme upgrade at login (crypto-agility 2f)")
class PasswordHashUpgradeIT {

    private static final String PASSWORD = "Sup3rSecret!pw";

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(de.makibytes.registerwerk.TestPostgres.IMAGE);

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.entra-enabled", () -> "false");
        registry.add("registerwerk.auth.password-hash", () -> "argon2");
    }

    @Autowired TestRestTemplate rest;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;

    private ResponseEntity<String> login(String email, String password, String clientIp) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("X-Forwarded-For", clientIp);
        return rest.exchange("http://localhost:" + port + "/api/v1/public/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("email", email, "password", password), h), String.class);
    }

    private String storedHash(UUID id) {
        return jdbc.queryForObject("SELECT password_hash FROM app_user WHERE id = ?", String.class, id);
    }

    @Test
    @DisplayName("an old bcrypt hash becomes an argon2 hash at the next login; a wrong password changes nothing")
    void upgradesAtLogin() {
        AppUser u = new AppUser();
        u.setEmail("upgrade-" + UUID.randomUUID() + "@test.local");
        String legacy = new BCryptPasswordEncoder().encode(PASSWORD);
        u.setPasswordHash(legacy);
        u.setRoles(Set.of(AppUserRole.REGISTRY_ADMIN));
        u = users.save(u);

        assertThat(login(u.getEmail(), "not-the-password", "198.51.100.7").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(storedHash(u.getId())).as("a failed login rewrites nothing").isEqualTo(legacy);

        assertThat(login(u.getEmail(), PASSWORD, "198.51.100.7").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(storedHash(u.getId())).startsWith("{argon2}$argon2id$");

        String upgraded = storedHash(u.getId());
        assertThat(login(u.getEmail(), PASSWORD, "198.51.100.7").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(storedHash(u.getId())).as("an up-to-date hash is left alone").isEqualTo(upgraded);
    }

    @Test
    @DisplayName("the rewrite is compare-and-set: a hash that changed in between is not overwritten")
    void compareAndSet() {
        AppUser u = new AppUser();
        u.setEmail("cas-" + UUID.randomUUID() + "@test.local");
        u.setPasswordHash("{bcrypt}old");
        u.setRoles(Set.of(AppUserRole.REGISTRY_ADMIN));
        u = users.save(u);

        assertThat(users.replacePasswordHash(u.getId(), "{bcrypt}something-else", "{argon2}new")).isZero();
        assertThat(storedHash(u.getId())).isEqualTo("{bcrypt}old");
        assertThat(users.replacePasswordHash(u.getId(), "{bcrypt}old", "{argon2}new")).isEqualTo(1);
        assertThat(storedHash(u.getId())).isEqualTo("{argon2}new");
    }
}
