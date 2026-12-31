package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Holds every scenario that starts a task to name its agent. Harm guarded: a scenario that names
 * none passes with whichever agent the machine happens to have, or fails on one that has another.
 *
 * <p>A scan of the feature files: a step or a script's line that runs {@code porelo task start}, a
 * script that calls {@code TaskControl/Start}, and a step of the kit that says a task is started.
 */
class ScenarioAgentTest {

    /**
     * The starts that need no agent named, by the feature and what stands in it: a task that has
     * its agent already is started again, or the missing name is what the scenario is about.
     */
    private static final List<String> WITHOUT =
            List.of(
                    "agent-session.feature: porelo task start {task}",
                    "package-credentials.feature: porelo task start {task}",
                    "task-host-directory.feature: porelo task start {task}",
                    "task-network-interface.feature: porelo task start fresh",
                    "task-network-interface.feature: porelo task start {task}",
                    "task-package-upgrade.feature: new upgrade tasks are started",
                    "task-parameters.feature: porelo task start kept",
                    "task-reboot-reproduced.feature: porelo task start kept",
                    "task-repository-agent.feature: porelo task start",
                    "task-restart-conversation.feature: porelo task start --restarted",
                    "task-stock-starts.feature: a start in \"released\" from its stock",
                    "task-view.feature: porelo task start {task}",
                    "task-web-names-2.feature: porelo task start {task}",
                    "task-web-names-3.feature: porelo task start {task}",
                    "trying-waiting-work.feature: porelo task start trier");

    private static final Pattern STEP = Pattern.compile("(?:Given|When|Then|And|But|\\*) .*");

    private static final Pattern COMMAND = Pattern.compile("\\btask start\\b(?! exit)");

    private static final Pattern NAMED = Pattern.compile("--agent[ =]");

    private static final Pattern CALL = Pattern.compile("TaskControl/Start\\b");

    /** A step of the kit that starts one, such as "a task is started in ...". */
    private static final Pattern STARTED =
            Pattern.compile("\\btasks? .*\\b(?:is|are) started\\b|\\ba start in \"");

    @Test
    void everyScenarioThatStartsATaskNamesItsAgent() throws IOException {
        final List<String> starts = new ArrayList<>();
        final List<String> nameless = new ArrayList<>();
        for (final Path file : RepositoryFiles.of(RepositoryFiles.root())) {
            final String name = file.getFileName().toString();
            if (name.endsWith(".feature")) {
                final String text = Files.readString(file);
                starts.addAll(starts(name, text));
                nameless.addAll(nameless(name, text));
            }
        }
        final TreeSet<String> used = new TreeSet<>();
        nameless.removeIf(
                start ->
                        WITHOUT.stream()
                                .filter(exception -> excepted(start, exception))
                                .peek(used::add)
                                .findFirst()
                                .isPresent());

        assertThat(starts).as("the starts the scan finds").hasSizeGreaterThan(100);
        assertThat(nameless).as("starts that name no agent").isEmpty();
        assertThat(used).as("the exceptions still there").containsExactlyElementsOf(WITHOUT);
    }

    @Test
    void aStartWithoutAnAgentIsFoundInEveryForm() {
        final String planted =
                """
                Feature: Planted, which says 'porelo task start' in its description

                    Scenario: planted
                        # porelo task start in a comment
                        When a script runs "porelo task start one --project a"
                        And a script runs "porelo task start two --project a --agent planted"
                        And a script runs:
                            \"""
                            timeout 9 porelo task start three \\
                                --project a \\
                                --detach
                            timeout 9 porelo task start four \\
                                --agent planted
                            echo "task start exit $?"
                            \"""
                        And a script runs:
                            \"""
                            ask_daemon 9 TaskControl/Start '{"task":"five","project":"a"}'
                            \"""
                        And a script runs:
                            \"""
                            ask_daemon 9 TaskControl/Start '{"task":"six","agent":"planted"}'
                            \"""
                        And a task called "seven" is started in "a" and left running
                        And a task called "eight" is started in "a" for the "planted" agent
                        Then its output contains "started"
                """;

        assertThat(starts("p", planted)).as("all starts").hasSize(8);
        assertThat(nameless("p", planted))
                .as("those that name no agent")
                .satisfiesExactly(
                        one -> assertThat(one).contains("start one"),
                        three -> assertThat(three).contains("start three", "--detach"),
                        five -> assertThat(five).contains("TaskControl/Start"),
                        seven -> assertThat(seven).contains("\"seven\""));
    }

    /** Whether a start is the exception's: of its feature, with its text anywhere in it. */
    private static boolean excepted(final String start, final String exception) {
        final int end = exception.indexOf(": ") + 2;
        return start.startsWith(exception.substring(0, end))
                && start.contains(exception.substring(end));
    }

    private static List<String> starts(final String feature, final String text) {
        return read(feature, text, false);
    }

    private static List<String> nameless(final String feature, final String text) {
        return read(feature, text, true);
    }

    /** The starts of a feature, each with the feature's name, all or those without an agent. */
    private static List<String> read(
            final String feature, final String text, final boolean namelessOnly) {
        final List<String> found = new ArrayList<>();
        final List<String> script = new ArrayList<>();
        boolean inside = false;
        for (final String each : text.replaceAll("\\\\\\R\\s*", "").lines().toList()) {
            final String line = each.strip();
            if (line.equals("\"\"\"")) {
                inside = !inside;
                // A call's request may stand on other lines of its script.
                final String whole = String.join(" ", script);
                if (!inside
                        && CALL.matcher(whole).find()
                        && !(namelessOnly && whole.contains("\"agent\""))) {
                    found.add(feature + ": TaskControl/Start in " + whole);
                }
                script.clear();
                continue;
            }
            if (inside) {
                script.add(line);
            } else if (!STEP.matcher(line).matches()) {
                continue;
            }
            final boolean command =
                    COMMAND.matcher(line).find() && line.contains("porelo task start");
            final boolean step = !inside && STARTED.matcher(line).find();
            final boolean named = command ? NAMED.matcher(line).find() : line.contains("agent");
            if ((command || step) && !(namelessOnly && named)) {
                found.add(feature + ": " + line);
            }
        }
        return found;
    }
}
