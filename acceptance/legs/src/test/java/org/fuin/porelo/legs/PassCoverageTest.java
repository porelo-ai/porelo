package org.fuin.porelo.legs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.cucumber.gherkin.GherkinParser;
import io.cucumber.messages.types.Envelope;
import io.cucumber.messages.types.Pickle;
import io.cucumber.messages.types.PickleTag;
import io.cucumber.tagexpressions.Expression;
import io.cucumber.tagexpressions.TagExpressionParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every scenario is selected by one ordinary leg pass or has a documented reason to be excluded.
 */
class PassCoverageTest {

    private static final Path FEATURES =
            Path.of(
                    "..",
                    "suite",
                    "src",
                    "test",
                    "resources",
                    "org",
                    "fuin",
                    "porelo",
                    "acceptance");

    private static final String FILTER = "-Dcucumber.filter.tags=";

    private static final Map<String, String> EXCLUDED =
            Map.of(
                    "@upgrade", "Needs a published predecessor that speaks HTTP",
                    "@machine-package", "Needs the machine-wide package installation");

    @Test
    void everyScenarioIsTakenByExactlyOnePassOrHasAReason() throws IOException {
        final List<Expression> passes = filters().stream().map(TagExpressionParser::parse).toList();
        for (final Path feature : features(FEATURES)) {
            assertCovered(scenarios(feature.toString(), Files.readString(feature)), passes);
        }
    }

    @Test
    void aScenarioNeitherPassTakesIsNamed() {
        final List<Pickle> scenarios =
                scenarios(
                        "planted.feature",
                        """
                        Feature: planted
                          @features
                          Scenario: covered
                            Given a fixture
                          @unassigned
                          Scenario: forgotten scenario
                            Given a fixture
                        """);

        assertThatThrownBy(() -> assertCovered(scenarios, expressions("@features", "@restart")))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("planted.feature: forgotten scenario")
                .hasMessageContaining("selected by 0 passes")
                .hasMessageNotContaining("planted.feature: covered");
    }

    @Test
    void aScenarioTakenByBothPassesIsNamed() {
        final List<Pickle> scenarios =
                scenarios(
                        "overlap.feature",
                        """
                        @restart
                        Feature: planted
                          Scenario: duplicated scenario
                            Given a fixture
                        """);

        assertThatThrownBy(() -> assertCovered(scenarios, expressions("not @upgrade", "@restart")))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("overlap.feature: duplicated scenario")
                .hasMessageContaining("selected by 2 passes");
    }

    @Test
    void featureScenarioAndExamplesTagsAreInherited() {
        final List<Pickle> scenarios =
                scenarios(
                        "inherited.feature",
                        """
                        @feature-tag
                        Feature: inherited
                          @restart
                          Scenario Outline: case <name>
                            Given <name>
                            Examples:
                              | name    |
                              | covered |
                            @machine-package
                            Examples:
                              | name     |
                              | excluded |
                        """);

        assertThat(scenarios).hasSize(2);
        assertThat(tags(scenarios.getFirst())).containsExactly("@feature-tag", "@restart");
        assertThat(tags(scenarios.getLast()))
                .containsExactly("@feature-tag", "@restart", "@machine-package");
        assertCovered(scenarios, filters().stream().map(TagExpressionParser::parse).toList());
    }

    @Test
    void anEmptyFeatureDirectoryFails() throws IOException {
        final Path empty =
                Files.createTempDirectory(Files.createDirectories(Path.of("target")), "coverage-");
        try {
            assertThatThrownBy(() -> features(empty))
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("feature files")
                    .hasMessageContaining(empty.toString());
        } finally {
            Files.delete(empty);
        }
    }

    /** Read the command options the leg actually hands to each pass, never a copied expression. */
    private static List<String> filters() {
        return Leg.suitePasses(List.of("coverage")).stream()
                .map(
                        pass -> {
                            final List<String> filters =
                                    pass.stream()
                                            .filter(option -> option.startsWith(FILTER))
                                            .toList();
                            assertThat(filters).as("tag filter of pass %s", pass).hasSize(1);
                            return filters.getFirst().substring(FILTER.length());
                        })
                .toList();
    }

    private static List<Expression> expressions(String... filters) {
        return Stream.of(filters).map(TagExpressionParser::parse).toList();
    }

    private static void assertCovered(List<Pickle> scenarios, List<Expression> passes) {
        assertThat(scenarios).as("parsed scenarios").isNotEmpty();
        assertThat(passes).as("leg passes").isNotEmpty();
        final List<String> problems = new ArrayList<>();
        for (final Pickle scenario : scenarios) {
            final List<String> tags = tags(scenario);
            final long selected = passes.stream().filter(pass -> pass.evaluate(tags)).count();
            final List<String> reasons =
                    EXCLUDED.entrySet().stream()
                            .filter(exclusion -> tags.contains(exclusion.getKey()))
                            .map(Map.Entry::getValue)
                            .toList();
            if ((reasons.isEmpty() && selected != 1) || (!reasons.isEmpty() && selected != 0)) {
                problems.add(
                        scenario.getUri()
                                + ": "
                                + scenario.getName()
                                + " "
                                + tags
                                + ": selected by "
                                + selected
                                + " passes; exclusions: "
                                + reasons);
            }
        }
        assertThat(problems).as("scenarios without exactly one pass or an exclusion").isEmpty();
    }

    private static List<String> tags(Pickle scenario) {
        return scenario.getTags().stream().map(PickleTag::getName).toList();
    }

    private static List<Path> features(Path directory) throws IOException {
        final List<Path> features;
        try (Stream<Path> paths = Files.walk(directory)) {
            features =
                    paths.filter(Files::isRegularFile)
                            .filter(path -> path.toString().endsWith(".feature"))
                            .sorted()
                            .toList();
        }
        assertThat(features).as("feature files under %s", directory).isNotEmpty();
        return features;
    }

    private static List<Pickle> scenarios(String uri, String feature) {
        final List<Envelope> parsed =
                GherkinParser.builder()
                        .includeSource(false)
                        .includeGherkinDocument(false)
                        .includePickles(true)
                        .build()
                        .parse(uri, feature.getBytes(StandardCharsets.UTF_8))
                        .toList();
        assertThat(parsed)
                .as("parse errors in %s", uri)
                .noneMatch(e -> e.getParseError().isPresent());
        return parsed.stream().flatMap(each -> each.getPickle().stream()).toList();
    }
}
