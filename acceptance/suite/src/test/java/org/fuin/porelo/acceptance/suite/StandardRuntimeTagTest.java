package org.fuin.porelo.acceptance.suite;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A run under gVisor leaves out the scenarios tagged {@code @standard-runtime} alone, each with its
 * reason. Harm: a scenario that is never run under gVisor, or one whose task runs under the
 * machine's own runtime there, and nothing says so.
 */
class StandardRuntimeTagTest {

    private static final Path RESOURCES = Path.of("src", "test", "resources");

    private static final String TAG = "@standard-runtime";

    private static final Pattern REASON =
            Pattern.compile("\\s*# Standard runtime only: \\S.*\\.\\s*");

    /** A line of a script that puts a project block into a file, not into a question. */
    private static final Pattern WRITES = Pattern.compile(">>?\\s*\\S*project\\.yml");

    private static final Pattern STARTS =
            Pattern.compile("\\btasks? .*\\b(?:is|are) started\\b|\\bporelo task start\\b");

    @Test
    void everyScenarioLeftOutSaysWhy() throws IOException {
        final List<String> tagged = new ArrayList<>();
        final List<String> silent = new ArrayList<>();
        for (final Path feature : features()) {
            final List<String> lines = Files.readAllLines(feature);
            for (int i = 0; i < lines.size(); i++) {
                if (tags(lines.get(i))) {
                    final String where = RESOURCES.relativize(feature) + ":" + (i + 1);
                    tagged.add(where);
                    if (!saysWhy(lines, i)) {
                        silent.add(where);
                    }
                }
            }
        }

        assertThat(tagged).as("the scan finds the task's view").anyMatch(at -> at.contains("view"));
        assertThat(silent)
                .as("%s without '# Standard runtime only: <reason>.' above", TAG)
                .isEmpty();
    }

    @Test
    void aTagWithoutAReasonIsFound() {
        final List<String> lines =
                List.of("", "  # Standard runtime only: it has no screen.", "  " + TAG, "  " + TAG);

        assertThat(tags(lines.get(2))).isTrue();
        assertThat(saysWhy(lines, 2)).isTrue();
        assertThat(saysWhy(lines, 3)).isFalse();
    }

    @Test
    void everyProjectFileAScriptWritesAsksForTheRunsRuntime() throws IOException {
        final List<String> own = new ArrayList<>();
        final List<String> silent = new ArrayList<>();
        for (final Path feature : features()) {
            for (final String scenario : scenarios(Files.readString(feature))) {
                if (writesAProjectFile(scenario)) {
                    own.add(feature.toString());
                    if (!scenario.contains("project_runtime")) {
                        silent.add(RESOURCES.relativize(feature) + ": " + firstLine(scenario));
                    }
                }
            }
        }

        assertThat(own).as("the scan finds the subtrees").anyMatch(at -> at.contains("subtrees"));
        assertThat(silent).as("project files written without project_runtime").isEmpty();
    }

    @Test
    void aPlantedProjectFileIsFound() {
        final String writing =
                "Scenario: planted\n  echo '  security_class: guarded' > ~/p/project.yml\n"
                        + "  porelo task start t --project p\n";

        assertThat(writesAProjectFile(writing)).isTrue();
        assertThat(writesAProjectFile(TAG + "\n" + writing)).isFalse();
        assertThat(writesAProjectFile(writing.replace("task start", "task list"))).isFalse();
    }

    @Test
    void aScenarioKeepsItsOwnTagsAndNoOthers() {
        final List<String> found =
                scenarios("Feature: f\n\n  @a\n  @b\n  Scenario: one\n\n  Scenario: two\n");

        assertThat(found).hasSize(2);
        assertThat(found.getFirst()).contains("@a", "@b", "Scenario: one");
        assertThat(found.getLast()).contains("Scenario: two").doesNotContain("@");
    }

    private static boolean tags(String line) {
        return line.strip().startsWith("@") && List.of(line.strip().split("\\s+")).contains(TAG);
    }

    private static boolean saysWhy(List<String> lines, int tag) {
        return tag > 0 && REASON.matcher(lines.get(tag - 1)).matches();
    }

    private static boolean writesAProjectFile(String scenario) {
        return !scenario.contains(TAG)
                && scenario.contains("security_class:")
                && WRITES.matcher(scenario).find()
                && STARTS.matcher(scenario).find();
    }

    private static String firstLine(String scenario) {
        return scenario.lines()
                .filter(line -> line.strip().startsWith("Scenario"))
                .findFirst()
                .orElse("")
                .strip();
    }

    /** The scenarios of a feature, each with its own tags and what stands before the first. */
    private static List<String> scenarios(String feature) {
        final String[] parts =
                Pattern.compile(
                                "(?m)^(?<![ \\t]@[^\\n]{0,200}\\n)(?=(?:[ \\t]*@.*\\n)*[ \\t]*Scenario(?: Outline)?:)")
                        .split(feature);
        final List<String> found = new ArrayList<>();
        for (int i = 1; i < parts.length; i++) {
            if (!parts[i].strip().isEmpty()) {
                // The background a scenario's tag does not speak for stands behind it.
                found.add(parts[i] + parts[0].replace(TAG, ""));
            }
        }
        return found;
    }

    private static List<Path> features() throws IOException {
        try (Stream<Path> paths = Files.walk(RESOURCES)) {
            return paths.filter(path -> path.toString().endsWith(".feature")).sorted().toList();
        }
    }
}
