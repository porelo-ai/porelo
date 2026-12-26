package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.AgentEnd;
import org.fuin.porelo.agent.api.AgentServer;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.TestAgent;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.testsupport.SocketPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The record of a run that just ended says how its agent ended, read through the machine's own
 * listing from an installed agent. Without it, whoever follows the record waits for ever for an end
 * nothing adds later.
 */
class TaskRecordEndAtOnceTest {

    private static final String ENDS = "porelo-uc-ends";

    private static final String WORKS = "porelo-uc-works";

    private static final String DEFINITION =
            """
            name: asker
            binary: asker-cli
            config_dir: "~/.asker"
            git_identity: { name: Asker, email: asker@example.com }
            headless: { prompt_flag: "-p" }
            """;

    @TempDir Path dir;

    private PoreloContext context;

    private Path asked;

    private final RecordingRuntime runtime = new RecordingRuntime();

    @BeforeEach
    void twoTasksWhoseAgentsWroteTheirLastLinesJustNow() throws IOException {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        SocketPaths.shortest(dir.resolve("run")),
                        dir);
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        xdg,
                                        dir.resolve("bin"),
                                        dir.resolve("no-hooks"),
                                        dir.resolve("no-agents")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
        asked = dir.resolve("asked");
        final Path agents = Files.createDirectories(xdg.data().resolve("adapters"));
        final Path definition = agents.resolve("asker.yaml");
        Files.writeString(definition, DEFINITION);
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, "asker");
        Files.writeString(
                executable,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + Program.class.getName()
                        + "' '"
                        + definition
                        + "' '"
                        + asked
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
        task(ENDS, "ends", "a".repeat(64));
        task(WORKS, "works", "b".repeat(64));
    }

    private void task(final String container, final String name, final String id)
            throws IOException {
        TaskIdentityFixture.running(context.paths(), container, "uc", name, id);
        final Path state = context.paths().tasks().containerState(container);
        new TaskProfile(
                        TaskProfile.VERSION,
                        "asker",
                        TaskMode.UNATTENDED,
                        "work",
                        null,
                        "2026-11-10T11:50:00Z",
                        "prompt")
                .writeTo(state);
        Files.writeString(state.resolve("task.log"), name + " refused: invalid key\n");
        final RecordingRuntime.Task running = new RecordingRuntime.Task(container, id);
        running.running = true;
        running.labels.put(Sidecar.PROJECT_LABEL, "uc");
        running.labels.put(Sidecar.CLASS_LABEL, "guarded");
        running.labels.put(Sidecar.TASK_LABEL, name);
        running.answers.put("sh", new RecordingRuntime.Reply(0, "0 0"));
        runtime.state().tasks.put(container, running);
    }

    private TaskRunRecords started() throws IOException {
        final TaskRunRecords records = new TaskRunRecords(context);
        records.started(ENDS, "uc", "ends", Map.of(), "worker-one", null, "asker");
        return records;
    }

    private void assertSaysTheEnd(final TaskRunRecords records) throws IOException {
        final Map<String, Object> record =
                records.since("uc", Instant.parse("2026-01-01T00:00:00Z")).getFirst();
        assertThat(record.get("agentEnded"))
                .as("how the agent ended")
                .isInstanceOfSatisfying(
                        Map.class,
                        ended -> {
                            assertThat(ended.get("finished")).isEqualTo(false);
                            assertThat(ended.get("error")).isEqualTo("ends refused: invalid key");
                        });
        assertThat(record.get("ended"))
                .as("the outcome derived from it")
                .isInstanceOfSatisfying(
                        Map.class, ended -> assertThat(ended.get("outcome")).isEqualTo("FAILED"));
        assertThat(Files.readString(asked))
                .as("a task still writing its log is a run still going, and is not asked")
                .contains("ends refused")
                .doesNotContain("works refused");
    }

    @Test
    void aRunThatEndedRightAfterItsAgentsLastLineSaysHowItsAgentEnded() throws IOException {
        final TaskRunRecords records = started();

        records.runEnded(ENDS, new ToolCalls(ENDS, new CommandMask(List.of())), 0);

        assertSaysTheEnd(records);
    }

    @Test
    void aRunSettledRightAfterItsAgentsLastLineSaysHowItsAgentEnded() throws IOException {
        final TaskRunRecords records = started();

        records.runSettled(ENDS, 0, false);

        assertSaysTheEnd(records);
    }

    @Test
    void aRunWhoseAgentMayStillBeThereIsNotSaidToHaveEndedByALineWrittenJustNow()
            throws IOException {
        // A refusal the agent is about to try again would stand in the record for good.
        final TaskRunRecords records = started();

        records.runEnded(ENDS, new ToolCalls(ENDS, new CommandMask(List.of())), 124, false, false);

        assertThat(records.since("uc", Instant.parse("2026-01-01T00:00:00Z")).getFirst())
                .as("a run whose stop did not go through")
                .doesNotContainKeys("agentEnded", "ended");
    }

    @Test
    void aTaskThatRunsAgainNoLongerSaysHowItsEarlierRunEnded() throws IOException {
        // Whoever follows the record takes the earlier run's failure for this one's.
        final TaskRunRecords records = started();
        records.runEnded(ENDS, new ToolCalls(ENDS, new CommandMask(List.of())), 0);
        assertSaysTheEnd(records);

        records.runStarted(ENDS);

        assertThat(records.since("uc", Instant.parse("2026-01-01T00:00:00Z")).getFirst())
                .as("the record of a task at work")
                .doesNotContainKeys("agentEnded", "ended");
    }

    /** An agent's program that notes each line it is asked about and reads a refusal as an end. */
    public static final class Program {

        /**
         * Serves the agent.
         *
         * @param args Definition file, where to note the lines, and what an agent is started with,
         *     its socket last.
         * @throws IOException If a file cannot be read or written.
         */
        public static void main(final String[] args) throws IOException {
            final AgentDefinition definition =
                    AgentDefinitionReader.read(
                            new StringReader(Files.readString(Path.of(args[0]))), args[0]);
            final Path asked = Path.of(args[1]);
            final TestAgent agent =
                    new TestAgent() {
                        @Override
                        public AgentDefinition definition() {
                            return definition;
                        }

                        @Override
                        public AgentEnd ended(final String line) {
                            try {
                                Files.writeString(
                                        asked,
                                        line + "\n",
                                        java.nio.file.StandardOpenOption.CREATE,
                                        java.nio.file.StandardOpenOption.APPEND);
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                            return new AgentEnd(false, line, AgentEnd.PROVIDER, 401);
                        }
                    };
            final String last = args[args.length - 1];
            if ("describe".equals(last)) {
                System.out.println(
                        org.fuin.porelo.contracts.base.Json.write(agent.describe().asMap()));
                return;
            }
            try (AgentServer server = new AgentServer(agent, Path.of(last))) {
                System.out.println("ready " + last);
                System.out.flush();
                server.serve();
            }
        }
    }
}
