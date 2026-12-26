package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.container.ExecWay;
import org.fuin.porelo.runtime.container.ExecWays;
import org.fuin.porelo.runtime.container.RuntimeSettings;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/**
 * Tests that a command in a task takes the way of the runtime podman recorded for its container.
 * Harm: the agent's command runs as the container's root, or a container's own label decides it.
 */
class ExecWayChoiceTest {

    private static final String ONE = "porelo-p-one";

    private static final String TWO = "porelo-p-two";

    private static final String ONE_ID = "a".repeat(64);

    private static final String TWO_ID = "b".repeat(64);

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private TaskCommands commands(final ExecWays ways) {
        return commands(ways, Map.of(ONE, ONE_ID, TWO, TWO_ID)::get);
    }

    private TaskCommands commands(final ExecWays ways, final Function<String, String> recorded) {
        return Podman.of(
                        new RuntimeSettings(
                                runner,
                                null,
                                Map.<String, String>of()::get,
                                null,
                                () -> LimitFactors.DEFAULT,
                                recorded,
                                ways))
                .commands();
    }

    /** A gVisor container's exec knows only root; a standard one's names users. */
    private static ExecWays mixed() {
        return new ExecWays(
                runtime -> runtime == TaskRuntime.GVISOR ? ExecWay.ROOT_ONLY : ExecWay.NAMES_USERS);
    }

    private void made() {
        runner.answering("{{.OCIRuntime}} " + ONE_ID, "crun\n")
                .answering("{{.OCIRuntime}} " + TWO_ID, GvisorContainer.PROGRAM + "\n");
    }

    private List<String> execs() {
        return runner.invocations().stream()
                .map(Command::arguments)
                .filter(words -> words.get(1).equals("exec"))
                .map(words -> words.get(3))
                .toList();
    }

    private List<List<String>> questions() {
        return runner.invocations().stream()
                .map(Command::arguments)
                .filter(words -> !words.get(1).equals("exec"))
                .toList();
    }

    @Test
    void eachOfTwoTasksIsAnsweredByItsOwnWayAndAskedAboutOnce() {
        made();
        final ExecWays ways = mixed();

        for (int n = 0; n < 2; n++) {
            // A program makes its runtime anew at each use; only the ways outlive it.
            commands(ways).ask(ONE, Map.of(), List.of("true"));
            commands(ways).ask(TWO, Map.of(), List.of("true"));
        }

        assertThat(execs()).containsExactly("agent", "root", "agent", "root");
        assertThat(questions())
                .as("only what podman recorded is asked, never a label")
                .containsExactly(
                        List.of(
                                "podman",
                                "container",
                                "inspect",
                                "--format",
                                "{{.OCIRuntime}}",
                                ONE_ID),
                        List.of(
                                "podman",
                                "container",
                                "inspect",
                                "--format",
                                "{{.OCIRuntime}}",
                                TWO_ID));
    }

    @Test
    void theRuntimesPoreloShipsNameUsersAndTheirExecIsWordForWordTheSame() {
        made();
        final TaskCommands commands = commands(new ExecWays());

        commands.ask(ONE, Map.of("MARKER", "one"), List.of("echo", "marker"));
        commands.ask(TWO, Map.of("MARKER", "one"), List.of("echo", "marker"));

        assertThat(
                        runner.invocations().stream()
                                .map(Command::arguments)
                                .filter(words -> words.get(1).equals("exec")))
                .containsExactly(
                        List.of(
                                "podman", "exec", "--user", "agent", "--env", "MARKER", ONE_ID,
                                "echo", "marker"),
                        List.of(
                                "podman", "exec", "--user", "agent", "--env", "MARKER", TWO_ID,
                                "echo", "marker"));
    }

    @Test
    void whereTheRuntimeStartsNoCommandNoneIsStarted() {
        made();

        assertThatThrownBy(
                        () ->
                                commands(new ExecWays(runtime -> ExecWay.NONE))
                                        .ask(ONE, Map.of(), List.of("true")))
                .isInstanceOf(ContainerException.class)
                .hasMessageContaining(ONE_ID);
        assertThat(execs()).isEmpty();
    }

    @Test
    void aFailedOrEmptyAnswerIsNoWayAndIsNotKept() {
        // Harm: the agent's command runs as root on a guess, or a caller that reads a refusal's
        // exit code meets an exception of another kind.
        final ExecWays ways = mixed();
        runner.failing("{{.OCIRuntime}}", 125, "Error: marker");
        commands(ways).ask(TWO, Map.of("MARKER", "one"), List.of("agents-own"));
        runner.answering("{{.OCIRuntime}}", "\n");
        commands(ways).ask(TWO, Map.of("MARKER", "one"), List.of("agents-own"));

        assertThat(
                        runner.invocations().stream()
                                .map(Command::arguments)
                                .filter(words -> words.get(1).equals("exec")))
                .hasSize(2)
                .allSatisfy(
                        words ->
                                assertThat(words)
                                        .as("an exec that only says why and ends as a refusal")
                                        .startsWith(
                                                "podman",
                                                "exec",
                                                "--user",
                                                "root",
                                                TWO_ID,
                                                "/bin/sh",
                                                "-c",
                                                "echo \"porelo: $1\" >&2; exit 125")
                                        .doesNotContain("agents-own", "MARKER"))
                .first()
                .satisfies(words -> assertThat(words.getLast()).contains("Error: marker"));

        runner.answering("{{.OCIRuntime}}", GvisorContainer.PROGRAM + "\n");
        commands(ways).ask(TWO, Map.of(), List.of("true"));
        assertThat(runner.invocations().getLast().arguments())
                .as("asked again, and the way is known now")
                .containsSequence(AsUser.of("agent", List.of("true")));
    }

    @Test
    void rootsCommandStartsAsEverWhereNobodyKnowsTheWay() {
        runner.failing("{{.OCIRuntime}}", 125, "Error: marker");

        commands(mixed()).askAsRoot(TWO, List.of("true"));

        assertThat(runner.invocations().getLast().arguments())
                .containsExactly("podman", "exec", "--user", "root", TWO_ID, "true");
    }

    @Test
    void aContainerKnownOnlyByItsNameIsAskedAboutEachTime() {
        runner.answering("{{.OCIRuntime}} some-name", "crun\n");
        final TaskCommands commands = commands(mixed(), name -> null);

        commands.ask("some-name", Map.of(), List.of("true"));
        commands.ask("some-name", Map.of(), List.of("true"));

        assertThat(questions()).as("another one can bear the name by then").hasSize(2);
    }

    @Test
    void aContainerAboutToBeMadeHasTheWayOfItsRuntime() {
        assertThat(mixed().madeFor(TaskRuntime.GVISOR)).isEqualTo(ExecWay.ROOT_ONLY);
        assertThat(mixed().madeFor(TaskRuntime.STANDARD)).isEqualTo(ExecWay.NAMES_USERS);
        assertThat(TaskRuntime.values())
                .allSatisfy(
                        runtime ->
                                assertThat(new ExecWays().madeFor(runtime))
                                        .isEqualTo(ExecWay.NAMES_USERS));
    }
}
