package org.fuin.porelo.acceptance.suite;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.gherkin.GherkinParser;
import io.cucumber.messages.types.Envelope;
import io.cucumber.messages.types.Pickle;
import io.cucumber.messages.types.PickleDocString;
import io.cucumber.messages.types.PickleStep;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every scenario that starts a task in an offline project carries {@code @offline-task}, which a
 * run under gVisor selects, or {@code @standard-runtime} when it cannot work there. Harm: a new
 * scenario without the tag is never run under gVisor, and nothing says so.
 */
class OfflineTaskTagTest {

    private static final Path RESOURCES = Path.of("src", "test", "resources");

    private static final Set<String> TAGS = Set.of("@offline-task", "@standard-runtime");

    /** The kit's project steps: the name, and the class where the step says one. */
    private static final Pattern PROJECT =
            Pattern.compile("^a project called \"([^\"]+)\"(?: of class \"([^\"]+)\")?.*");

    /** A step that starts tasks, or a command that does. */
    private static final Pattern START =
            Pattern.compile("\\btasks? .*\\b(?:is|are) started\\b|\\bporelo task start\\b");

    @Test
    void everyScenarioWithATaskInAnOfflineProjectIsTagged() throws IOException {
        final List<String> starting = new ArrayList<>();
        final List<String> untagged = new ArrayList<>();
        for (final Path feature : features()) {
            for (final Pickle scenario : scenarios(Files.readString(feature))) {
                if (startsAnOfflineTask(scenario)) {
                    final String named = RESOURCES.relativize(feature) + ": " + scenario.getName();
                    starting.add(named);
                    if (!tagged(scenario)) {
                        untagged.add(named);
                    }
                }
            }
        }

        assertThat(starting)
                .as("the scenarios found, one of each way to make the project and start the task")
                .anyMatch(each -> each.contains("the workspace holds the project"))
                .anyMatch(each -> each.contains("seeded from a bundle"))
                .anyMatch(each -> each.contains("a declared host service is reachable"));
        assertThat(untagged)
                .as("scenarios that start a task in an offline project without one of %s", TAGS)
                .isEmpty();
    }

    @Test
    void aPlantedScenarioIsFoundByItsProjectAndItsStart() {
        final List<String> found =
                scenarios(
                                """
                                Feature: planted
                                  Scenario: typed
                                    Given a project called "shop" with a file in it
                                    When I run "porelo task start t --project shop"

                                  Scenario: in a script
                                    Given a project called "shop" of class "offline" with a file in it
                                    When a script runs:
                                      \"""
                                      cd ~/shop && porelo task start t
                                      \"""

                                  Scenario: guarded
                                    Given a project called "shop" of class "guarded" with a file in it
                                    When a task called "t" is started in "shop" for the "example" agent and left running

                                  Scenario: no start
                                    Given a project called "shop" with a file in it
                                    When a script runs "porelo task list"

                                  Scenario: a dry run
                                    Given a project called "shop" with a file in it
                                    When a script runs "porelo task start t --project shop --dry-run"

                                  Scenario: a start in the other project
                                    Given a project called "shop" with a file in it
                                    And a project called "other" of class "guarded" with a file in it
                                    When a task called "t" is started in "other" for the "example" agent and left running

                                  Scenario Outline: by class <class>
                                    Given a project called "shop-<class>" of class "<class>" with a file in it
                                    When a task called "t" is started in "shop-<class>" for the "example" agent and left running

                                    Examples:
                                      | class   |
                                      | guarded |
                                      | offline |
                                """)
                        .stream()
                        .filter(OfflineTaskTagTest::startsAnOfflineTask)
                        .map(Pickle::getName)
                        .toList();

        assertThat(found).containsExactly("typed", "in a script", "by class offline");
    }

    private static boolean startsAnOfflineTask(Pickle scenario) {
        final Set<String> offline =
                scenario.getSteps().stream()
                        .map(step -> PROJECT.matcher(step.getText()))
                        .filter(Matcher::matches)
                        .filter(made -> made.group(2) == null || "offline".equals(made.group(2)))
                        .map(made -> made.group(1))
                        .collect(Collectors.toSet());
        return scenario.getSteps().stream()
                .flatMap(OfflineTaskTagTest::lines)
                .filter(line -> START.matcher(line).find() && !line.contains("--dry-run"))
                .anyMatch(line -> offline.stream().anyMatch(project -> names(line, project)));
    }

    /** A step's text and each line of its script. */
    private static Stream<String> lines(PickleStep step) {
        final String script =
                step.getArgument()
                        .flatMap(argument -> argument.getDocString())
                        .map(PickleDocString::getContent)
                        .orElse("");
        // A command continued on the next line is one command.
        return Stream.concat(
                Stream.of(step.getText()), script.replaceAll("\\\\\\n\\s*", "").lines());
    }

    private static boolean names(String line, String project) {
        return Pattern.compile("(?<![\\w.-])" + Pattern.quote(project) + "(?![\\w.-])")
                .matcher(line)
                .find();
    }

    private static boolean tagged(Pickle scenario) {
        return scenario.getTags().stream().anyMatch(tag -> TAGS.contains(tag.getName()));
    }

    private static List<Path> features() throws IOException {
        try (Stream<Path> paths = Files.walk(RESOURCES)) {
            return paths.filter(path -> path.toString().endsWith(".feature")).sorted().toList();
        }
    }

    private static List<Pickle> scenarios(String feature) {
        final List<Envelope> read =
                GherkinParser.builder()
                        .includeSource(false)
                        .includeGherkinDocument(false)
                        .includePickles(true)
                        .build()
                        .parse("a.feature", feature.getBytes(StandardCharsets.UTF_8))
                        .toList();
        assertThat(read)
                .as("what could not be parsed")
                .noneMatch(e -> e.getParseError().isPresent());
        return read.stream().flatMap(each -> each.getPickle().stream()).toList();
    }
}
