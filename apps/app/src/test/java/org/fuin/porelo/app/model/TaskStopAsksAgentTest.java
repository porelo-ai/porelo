package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.AgentServer;
import org.fuin.porelo.agent.api.SessionIds;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.TestAgent;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.testsupport.SocketPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.container.ContainerState;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A stop asks an agent's program only while nobody holds the task lock: every start, stop and
 * removal of the account waits for that lock, and an agent may take as long as it likes to answer.
 */
class TaskStopAsksAgentTest {

    private static final String TASK = "porelo-uc-all";

    private static final String ID = "c0ffee".repeat(10) + "abcd";

    private static final String DEFINITION =
            """
            name: asker
            binary: asker-cli
            config_dir: "~/.asker"
            git_identity: { name: Asker, email: asker@example.com }
            headless: { prompt_flag: "-p" }
            session:
              supports_resume: true
              resume_flag: "--resume"
              session_id:
                directory: ".sessions"
                suffix: ".session"
            """;

    @TempDir Path dir;

    private final StoppingCommandRunner runner = new StoppingCommandRunner();

    private PoreloContext context;

    private Path saw;

    @BeforeEach
    void anAttendedTaskRunsWithAnAgentThatTriesTheLock() throws IOException {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        SocketPaths.shortest(dir.resolve("run")),
                        dir);
        context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(
                                        xdg,
                                        dir.resolve("bin"),
                                        dir.resolve("no-hooks"),
                                        dir.resolve("no-agents")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        saw = dir.resolve("saw");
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
                        + context.paths().tasks().reservationsLock().toAbsolutePath()
                        + "' '"
                        + saw
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));

        TaskIdentityFixture.running(context.paths(), TASK, "uc", "all", ID);
        Files.writeString(
                context.paths().tasks().containerState(TASK).resolve(TaskProfile.FILE),
                "{\"version\":4,\"agent\":\"asker\",\"mode\":\"agent\"}");
        runner.answering(
                "ps", TASK + "\tUp 4 minutes\t1700000000\t0\tuc\tguarded\t\t\t" + ID + "\tall\n");
        runner.answering(".sessions", "/home/agent/.sessions/project/s-77.session\n");
    }

    @Test
    void theAgentAskedByAStopFindsTheTaskLockFree() throws IOException {
        assertThat(new TaskControl(context).stop(TASK).outcome())
                .isEqualTo(TaskControl.Outcome.STOPPED);

        assertThat(asked()).as("what the agent's program got for the lock").isEqualTo("free\n");
    }

    @Test
    void theSessionAnAttendedTaskKeptIsContinuedAfterItsStop() {
        new TaskControl(context).stop(TASK);

        assertThat(resumed()).containsExactly("asker-cli", "--resume", "s-77");
    }

    @Test
    void aBulkStopAsksNoAgentAndStopsTheTask() throws IOException {
        // A panic must end every task, whatever an agent's program does.
        assertThat(new TaskControl(context).stop(TASK, ContainerState.UNCONFIRMED).outcome())
                .isEqualTo(TaskControl.Outcome.STOPPED);

        assertThat(asked()).isEmpty();
        assertStopped();
    }

    @Test
    void aStopUnderTheLockOfItsCallerAsksNoAgentAndStopsTheTask() throws IOException {
        assertThat(
                        new TaskReservations(context)
                                .mutate(TASK, () -> new TaskControl(context).stop(TASK))
                                .outcome())
                .isEqualTo(TaskControl.Outcome.STOPPED);

        assertThat(asked()).isEmpty();
        assertStopped();
    }

    @Test
    void aRunAfterABulkStopContinuesTheSessionTheAgentKept() {
        // Its stop recorded none, and an earlier one is there.
        new TaskSession(context).record(TASK, "s-1");
        new TaskControl(context).stop(TASK, ContainerState.UNCONFIRMED);

        new TaskSession(context)
                .rememberFiles(
                        TASK, AgentDefinitionReader.read(new StringReader(DEFINITION), "asker"));

        assertThat(resumed()).containsExactly("asker-cli", "--resume", "s-77");
    }

    @Test
    void aTaskMadeAnewSinceItsAgentWasAskedKeepsNoSessionOfTheOther() {
        // Another container's agent must not continue a conversation it was not asked about.
        new TaskSession(context)
                .rememberAttached(
                        TASK,
                        ID,
                        new TaskSession.Asked(
                                "beef".repeat(16),
                                new SessionIds(java.util.Map.of(), null, ".sessions", ".session")));

        assertThat(resumed()).containsExactly("asker-cli");
    }

    private void assertStopped() {
        assertThat(runner.lines())
                .anyMatch(line -> line.startsWith("podman stop") && line.endsWith(ID));
    }

    /** What the agent's program got each time it was started, or "" when it never was. */
    private String asked() throws IOException {
        return Files.exists(saw) ? Files.readString(saw) : "";
    }

    private java.util.List<String> resumed() {
        final AgentDefinition definition =
                AgentDefinitionReader.read(new StringReader(DEFINITION), "asker");
        return TaskSession.attachedCommand(
                definition,
                null,
                new TaskSession(context).toContinue(TASK, definition).orElse(null));
    }

    /** An agent's program that tries to take the task lock, writes what it got, and then serves. */
    public static final class Program {

        /**
         * Serves the agent.
         *
         * @param args Definition file, the lock, where to write what it got, and what an agent is
         *     started with, its socket last.
         * @throws IOException If a file cannot be read or written.
         */
        public static void main(final String[] args) throws IOException {
            final AgentDefinition definition =
                    AgentDefinitionReader.read(
                            new StringReader(Files.readString(Path.of(args[0]))), args[0]);
            if ("describe".equals(args[args.length - 1])) {
                System.out.println(
                        org.fuin.porelo.contracts.base.Json.write(
                                TestAgent.of(definition).describe().asMap()));
                return;
            }
            final Path lock = Path.of(args[1]);
            Files.createDirectories(lock.getParent());
            try (FileChannel channel =
                            FileChannel.open(
                                    lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    FileLock got = channel.tryLock()) {
                Files.writeString(
                        Path.of(args[2]),
                        got == null ? "held\n" : "free\n",
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
            }
            final String socket = args[args.length - 1];
            try (AgentServer server = new AgentServer(TestAgent.of(definition), Path.of(socket))) {
                System.out.println("ready " + socket);
                System.out.flush();
                server.serve();
            }
        }
    }
}
