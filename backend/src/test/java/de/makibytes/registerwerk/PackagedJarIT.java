package de.makibytes.registerwerk;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests run on Maven's classpath, which has every dependency. The shipped image runs the repackaged jar, which
 * leaves out optional ones — also the transitive ones that Maven only reaches through an optional dependency.
 * This checks the jar itself for the libraries that are only loaded when a feature is used or configured.
 */
@DisplayName("The repackaged application jar carries the libraries its optional features load")
class PackagedJarIT {

    private static final List<String> REQUIRED = List.of(
            // Canton Ledger API (without grpc-stub the backend does not even start)
            "bindings-java", "ledger-api-proto", "grpc-stub", "grpc-protobuf", "grpc-netty-shaded",
            // Cloud KMS wallet keys, signing and audit signing, chosen by configuration
            "kms", "google-cloud-kms", "azure-security-keyvault-keys", "azure-identity");

    @Test
    void containsFeatureLibraries() throws IOException {
        Path jar;
        try (Stream<Path> target = Files.list(Path.of("target"))) {
            jar = target.filter(p -> p.getFileName().toString().matches("registerwerk-.*\\.jar"))
                    .findFirst().orElseThrow(() -> new AssertionError("No packaged jar in target/"));
        }
        try (JarFile packaged = new JarFile(jar.toFile())) {
            List<String> libraries = packaged.stream().map(e -> e.getName())
                    .filter(name -> name.startsWith("BOOT-INF/lib/"))
                    .map(name -> name.substring("BOOT-INF/lib/".length()))
                    .toList();
            assertThat(REQUIRED).allSatisfy(artifact -> assertThat(libraries)
                    .as(artifact).anyMatch(file -> file.matches(artifact + "-[0-9].*\\.jar")));
        }
    }
}
