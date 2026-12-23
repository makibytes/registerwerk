package de.makibytes.registerwerk.integration;

import de.makibytes.registerwerk.TestPostgres;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps {@code src/test/resources/api-schemas.json} equal to what the API really accepts and returns. The portals write
 * their types by hand; {@code scripts/check-portal-types.mjs} compares them with that file, so a field a screen reads
 * but the backend never sends, or sends but the backend drops, fails the build instead of showing as an empty column.
 *
 * <p>After changing a request or response: {@code ./mvnw verify -Dit.test=ApiSchemaContractIT -Dtest=none
 * -Dsurefire.failIfNoSpecifiedTests=false -Djacoco.skip=true -Dapi.schemas.write=true}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@DisplayName("API schemas the portals are checked against")
class ApiSchemaContractIT {

    private static final Path CONTRACT = Path.of("src/test/resources/api-schemas.json");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(TestPostgres.IMAGE);

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
        registry.add("registerwerk.auth.entra-enabled", () -> "false");
        registry.add("springdoc.api-docs.enabled", () -> "true");
        // Two records with the same simple name would otherwise share one schema, and one of them would be wrong.
        registry.add("springdoc.use-fqn", () -> "true");
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @LocalServerPort
    private int port;

    @Test
    @DisplayName("the committed schemas match the running API")
    void committedSchemasMatchTheApi() throws IOException {
        String document = restTemplate.getForObject("http://localhost:" + port + "/api-docs", String.class);
        String actual = reduce(MAPPER.readTree(document));

        if (Boolean.getBoolean("api.schemas.write")) {
            Files.writeString(CONTRACT, actual, StandardCharsets.UTF_8);
        }
        assertThat(Files.readString(CONTRACT, StandardCharsets.UTF_8))
                .as("A request or response changed. Regenerate with -Dapi.schemas.write=true and check the portals: "
                        + "node scripts/check-portal-types.mjs")
                .isEqualTo(actual);
    }

    /** Only what the check reads, one route or schema per line so that a change shows as a short diff. */
    private static String reduce(JsonNode document) {
        Map<String, String> routes = new TreeMap<>();
        for (Map.Entry<String, JsonNode> path : document.path("paths").properties()) {
            for (Map.Entry<String, JsonNode> operation : path.getValue().properties()) {
                Map<String, Object> route = new TreeMap<>();
                schemaOf(operation.getValue().path("requestBody"))
                        .ifPresent(schema -> route.put("request", describe(schema)));
                operation.getValue().path("responses").properties().stream()
                        .filter(response -> response.getKey().startsWith("2"))
                        .sorted(Map.Entry.comparingByKey())
                        .findFirst()
                        .flatMap(response -> schemaOf(response.getValue()))
                        .ifPresent(schema -> route.put("response", describe(schema)));
                routes.put(operation.getKey().toUpperCase(java.util.Locale.ROOT) + " " + path.getKey(),
                        MAPPER.writeValueAsString(route));
            }
        }
        Map<String, String> schemas = new TreeMap<>();
        for (Map.Entry<String, JsonNode> schema : document.path("components").path("schemas").properties()) {
            JsonNode properties = schema.getValue().path("properties");
            if (properties.isMissingNode() || schema.getValue().has("additionalProperties")) {
                continue; // free-form: nothing to check a portal type against
            }
            Map<String, Object> fields = new TreeMap<>();
            properties.properties().forEach(p -> fields.put(p.getKey(), describe(p.getValue())));
            schemas.put(shorten(schema.getKey()), MAPPER.writeValueAsString(fields));
        }
        return "{\n\"routes\": {\n" + lines(routes) + "\n},\n\"schemas\": {\n" + lines(schemas) + "\n}\n}\n";
    }

    private static java.util.Optional<JsonNode> schemaOf(JsonNode body) {
        return body.path("content").properties().stream()
                .map(content -> content.getValue().path("schema"))
                .filter(schema -> !schema.isMissingNode())
                .findFirst();
    }

    /** A type: {@code "string"}, a schema name prefixed with {@code #}, or a one-element list for an array. */
    private static Object describe(JsonNode schema) {
        if (schema.has("$ref")) {
            String ref = schema.get("$ref").asString();
            return "#" + shorten(ref.substring(ref.lastIndexOf('/') + 1));
        }
        String type = schema.path("type").asString("object");
        return "array".equals(type) ? List.of(describe(schema.path("items"))) : type;
    }

    private static String shorten(String schemaName) {
        // springdoc capitalises the package of a generic argument ("PageResponseDe.makibytes...").
        return schemaName.replaceAll("(?i)de\\.makibytes\\.registerwerk\\.", "");
    }

    private static String lines(Map<String, String> entries) {
        return entries.entrySet().stream()
                .map(e -> MAPPER.writeValueAsString(e.getKey()) + ": " + e.getValue())
                .collect(Collectors.joining(",\n"));
    }
}
