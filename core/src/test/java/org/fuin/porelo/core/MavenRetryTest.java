package org.fuin.porelo.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Every Maven call of the Build, the legs' on a rented machine included, waits out Maven Central's
 * rate limit: the resolver's retry settings stand in {@code .mvn/jvm.config}, which every {@code
 * ./mvnw} call reads (the git-ignored {@code .mvn/maven.config} is each machine's own).
 */
class MavenRetryTest {

    private static final Path ROOT = Path.of("").toAbsolutePath().getParent();

    @Test
    void theResolverRetriesARateLimitForABoundedTime() throws Exception {
        final List<String> lines = Files.readAllLines(ROOT.resolve(".mvn/jvm.config"));
        assertThat(lines)
                .as(
                        "8 retries after the first try, 15 s apart at first, at most 2 minutes between tries")
                .contains(
                        "-Daether.connector.http.retryHandler.count=8",
                        "-Daether.connector.http.retryHandler.interval=15000",
                        "-Daether.connector.http.retryHandler.intervalMax=120000",
                        "-Daether.connector.http.retryHandler.serviceUnavailable=429,503");
    }
}
