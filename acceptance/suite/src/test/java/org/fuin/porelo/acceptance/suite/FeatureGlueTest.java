package org.fuin.porelo.acceptance.suite;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Every step of every feature has exactly one glue, checked by a dry run here rather than minutes
 * into a run on the machine. No tag filter: the features a leg never runs, on Forge, on HostedForge
 * or for a package upgrade, are dry-run as well.
 */
class FeatureGlueTest {

    /** Where the module's features lie, relative to the module, which is a test's working dir. */
    private static final Path RESOURCES = Path.of("src", "test", "resources");

    /**
     * How many features the module holds. A feature added or removed changes it here, so a walk
     * that stopped finding them cannot pass on an empty set.
     */
    private static final int FEATURES = 103;

    private static final Set<String> RAN = ConcurrentHashMap.newKeySet();

    static List<String> features() throws IOException {
        try (Stream<Path> paths = Files.walk(RESOURCES)) {
            return paths.filter(path -> path.getFileName().toString().endsWith(".feature"))
                    .map(path -> RESOURCES.relativize(path).toString())
                    .sorted()
                    .toList();
        }
    }

    @ParameterizedTest
    @MethodSource("features")
    void everyStepHasExactlyOneGlue(final String feature) {
        RAN.add(feature);

        final byte exit =
                io.cucumber.core.cli.Main.run(
                        new String[] {
                            "--dry-run",
                            "--glue",
                            "org.fuin.porelo.acceptance",
                            "--plugin",
                            "summary",
                            "classpath:" + feature
                        },
                        Thread.currentThread().getContextClassLoader());

        assertThat(exit)
                .as("a dry run of %s finds an undefined or ambiguous step", feature)
                .isZero();
    }

    @AfterAll
    static void everyFeatureWasDryRun() throws IOException {
        assertThat(features()).as("the features under %s", RESOURCES).hasSize(FEATURES);
        assertThat(RAN)
                .as("the features the dry run took, against those the module holds")
                .containsExactlyInAnyOrderElementsOf(features());
    }
}
