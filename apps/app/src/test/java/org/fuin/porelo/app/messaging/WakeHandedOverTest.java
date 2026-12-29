package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.runtime.TestRuntimes;
import org.fuin.porelo.runtime.container.Screen;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that an agent with a command of its own is handed Porelo's line by it and never typed into.
 * Harm: a person's half-written text is cut in two and sent, or a message is taken as told that the
 * agent never got.
 */
class WakeHandedOverTest {

    private static final String TASK = "porelo-p-writer";

    private static final AgentDefinition AGENT =
            AgentDefinitionReader.read(
                    new StringReader(
                            """
            name: agent-a
            binary: agent-a
            git_identity: { name: C, email: c@example.com }
            headless: { prompt_flag: "-p" }
            session:
              wake_command: ["/opt/take", "--line", "{line}"]
              at_rest:
                shows: ["bypass permissions on"]
                lacks: ["esc to interrupt"]
              waiting:
                screen:
                  - { contains: "Esc to cancel", for: "a choice" }
            """),
                    "agent-a.yaml");

    /** At rest, while a person writes. */
    private static final String WRITING =
            "> Please look at the\n  bypass permissions on (shift+tab)";

    @TempDir private Path dir;

    private final List<List<String>> ran = new ArrayList<>();

    private final List<String> typed = new ArrayList<>();

    /** How the agent's command ends: its exit code, or {@code null} for one that never answers. */
    private Integer exit = 0;

    private boolean wake(final String shown) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                this::answered,
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(TestRuntimes.PODMAN);
        return new AgentWake(
                        context,
                        Duration.ZERO,
                        new AgentWake.Terminal() {
                            @Override
                            public Screen screen(final String container) {
                                return new Screen(List.of(shown.split("\n")), true);
                            }

                            @Override
                            public boolean type(final String container, final String line) {
                                return typed.add(line);
                            }

                            @Override
                            public boolean enter(final String container) {
                                return typed.add("Enter");
                            }
                        })
                .wake(TASK, AGENT, AgentWake.LINE);
    }

    private CommandResult answered(final Command command) {
        final int at = command.arguments().indexOf("/opt/take");
        if (at < 0) {
            final boolean runtime = command.arguments().contains("{{.OCIRuntime}}");
            return new CommandResult(command, 0, runtime ? "crun\n" : "", "");
        }
        ran.add(command.arguments().subList(at, command.arguments().size()));
        if (exit == null) {
            throw CommandException.timedOut(command, Duration.ofSeconds(10), "");
        }
        return new CommandResult(command, exit, "token-of-the-agent", "token-of-the-agent");
    }

    @Test
    void theLineIsHandedOverBesideAPersonsTextAndNothingIsTyped() {
        assertThat(wake(WRITING)).isTrue();

        assertThat(ran).containsExactly(List.of("/opt/take", "--line", AgentWake.LINE));
        assertThat(typed).as("into the person's text").isEmpty();
    }

    @Test
    void aLineNotHandedOverIsNotToldNorTypedAndIsTriedAgain() {
        exit = 1;
        assertThat(wake(WRITING)).as("the agent did not take it").isFalse();
        exit = null;
        assertThat(wake(WRITING)).as("no answer is no yes").isFalse();
        exit = 0;
        assertThat(wake(WRITING)).as("told at a later pass").isTrue();

        assertThat(ran).hasSize(3);
        assertThat(typed).as("never typed instead").isEmpty();
    }

    @Test
    void theSameFailureIsSaidOnceAndNothingTheCommandPrinted() {
        final PrintStream before = System.out;
        final ByteArrayOutputStream said = new ByteArrayOutputStream();
        System.setOut(new PrintStream(said, true, StandardCharsets.UTF_8));
        try {
            exit = 1;
            wake(WRITING);
            wake(WRITING);
            exit = 0;
            wake(WRITING);
            exit = 1;
            wake(WRITING);
        } finally {
            System.setOut(before);
        }

        assertThat(said.toString(StandardCharsets.UTF_8).lines())
                .as("once, and once more after it had worked")
                .hasSize(2)
                .allSatisfy(
                        line ->
                                assertThat(line)
                                        .contains(TASK, "exit code 1")
                                        .doesNotContain("token-of-the-agent"));
    }

    @Test
    void anAgentAtWorkOrWithAQuestionOpenIsHandedNothing() {
        assertThat(wake("* Thinking (esc to interrupt)\n  bypass permissions on")).isFalse();
        assertThat(wake("Proceed? Esc to cancel\n  bypass permissions on")).isFalse();

        assertThat(ran).isEmpty();
    }
}
