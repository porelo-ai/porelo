package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.GitIdentity;
import org.fuin.porelo.agent.api.HeadlessFlags;
import org.fuin.porelo.agent.api.SessionIds;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link TaskSession}: the session a task's agent was running, recorded where a reboot
 * does not reach it, and continued only where the agent says how.
 */
class TaskSessionTest {

    private static final String TASK = "porelo-p-t";

    private static final SessionIds IDS =
            new SessionIds(Map.of("kind", "session"), "id", ".sessions", ".session");

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void endingWithTheAgentWritesTheMarkerAndExitsBeforeTheFallbackShell() {
        assertThat(TaskSession.sessionCommand(List.of("asker-cli", "two words"), true))
                .isEqualTo(
                        "'asker-cli' 'two words'; porelo_agent_exit=$?; "
                                + org.fuin.porelo.runtime.PodmanSessions.agentEnded(
                                        "$porelo_agent_exit")
                                + "; "
                                + "[ \"$porelo_agent_exit\" -ge 128 ] || : > "
                                + org.fuin.porelo.runtime.Containerfile.SESSION_ENDED
                                + "; exit \"$porelo_agent_exit\"");
    }

    @Test
    void anOrdinaryAgentCommandReturnsToTheFallbackShell() {
        assertThat(TaskSession.sessionCommand(List.of("asker-cli", "two words"), false))
                .isEqualTo("'asker-cli' 'two words'");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 7, 129, 130, 143})
    void endingWithTheAgentSkipsTheShellAndOnlyMarksANormalReturn(int code) throws Exception {
        final Path marker = dir.resolve("ended");
        final Path fallback = dir.resolve("fallback");
        final Path agentEnded = dir.resolve("agent-ended");
        final String command =
                TaskSession.sessionCommand(List.of("/bin/sh", "-c", "exit " + code), true)
                        .replace(
                                org.fuin.porelo.runtime.Containerfile.SESSION_ENDED,
                                org.fuin.porelo.runtime.ShellWords.quote(
                                        List.of(marker.toString())))
                        .replace(
                                org.fuin.porelo.runtime.Containerfile.AGENT_ENDED,
                                org.fuin.porelo.runtime.ShellWords.quote(
                                        List.of(agentEnded.toString())));
        final Process process =
                new ProcessBuilder(
                                "/bin/bash",
                                "-c",
                                command
                                        + "; : > "
                                        + org.fuin.porelo.runtime.ShellWords.quote(
                                                List.of(fallback.toString())))
                        .start();
        try {
            assertThat(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isEqualTo(code);
            assertThat(Files.exists(marker)).isEqualTo(code < 128);
            assertThat(agentEnded).content().as("how it ended").startsWith(code + " 20");
            assertThat(fallback).as("the shell after the agent never runs").doesNotExist();
        } finally {
            process.destroyForcibly();
        }
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private static AgentDefinition agent(boolean resumes, SessionIds ids) {
        return new AgentDefinition(
                "asker",
                "Asker",
                "asker-cli",
                new GitIdentity("A", "a@example.invalid"),
                new HeadlessFlags("", "--model", null, null, List.of()),
                resumes,
                resumes ? "--resume" : null,
                Map.of(),
                null,
                List.of(),
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                null,
                null,
                null,
                List.of(),
                null,
                null,
                ids,
                List.of(),
                null,
                null,
                List.of(),
                null,
                org.fuin.porelo.agent.api.SubagentLimit.OFF,
                null,
                org.fuin.porelo.agent.api.Effort.NONE,
                org.fuin.porelo.agent.api.AgentModels.NONE,
                null,
                null);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullSource
    @org.junit.jupiter.params.provider.ValueSource(strings = "s-1")
    void anAgentStartedAgainOnAttachIsAskedForTheModelItsTaskWasStartedWith(String sessionId)
            throws IOException {
        // Losing the model can send work to a service the task was not intended to use.
        final AgentDefinition definition = agent(true, IDS);
        assertThat(TaskSession.attachedCommand(definition, "chosen-model", sessionId))
                .as("an attach asks for the chosen model before its session, if any")
                .containsExactlyElementsOf(
                        sessionId == null
                                ? List.of("asker-cli", "--model", "chosen-model")
                                : List.of(
                                        "asker-cli",
                                        "--model",
                                        "chosen-model",
                                        "--resume",
                                        sessionId));
        final Path state = Files.createDirectories(dir.resolve("old-task"));
        Files.writeString(
                state.resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                "{\"version\":4,\"agent\":\"asker\",\"mode\":\"agent\"}");
        final org.fuin.porelo.wire.TaskProfile old =
                org.fuin.porelo.wire.TaskProfile.readFrom(state);
        assertThat(TaskSession.attachedCommand(definition, old.model(), "s-1"))
                .as("older tasks continue on the agent's default model")
                .containsExactly("asker-cli", "--resume", "s-1");
    }

    @Test
    void aRecordedSessionSurvivesUntilTheTaskIsRemovedAndLivesWhereARebootDoesNotReach() {
        final PoreloContext context = context();
        final TaskSession sessions = new TaskSession(context);

        sessions.record(TASK, "s-1");

        assertThat(sessions.recorded(TASK)).contains("s-1");
        assertThat(context.paths().tasks().sessionRecord(TASK)).startsWith(dir.resolve("state"));
        assertThat(context.paths().tasks().sessionRecord(TASK).startsWith(dir.resolve("run")))
                .isFalse();
        sessions.forget(TASK);
        assertThat(sessions.recorded(TASK)).isEmpty();
    }

    @Test
    void whetherTheLastStartContinuedASessionIsKeptUntilTheNextStartOrTheTaskIsRemoved() {
        // A program asks this after the start's own line is gone; a start that began afresh
        // must say false even where an earlier one continued.
        final TaskSession sessions = new TaskSession(context());

        assertThat(sessions.continued(TASK)).as("nothing started yet").isFalse();
        sessions.recordStarted(TASK, "s-1");
        assertThat(sessions.continued(TASK)).as("the start continued s-1").isTrue();
        sessions.recordStarted(TASK, null);
        assertThat(sessions.continued(TASK)).as("the next start began afresh").isFalse();
        sessions.recordStarted(TASK, "s-2");
        sessions.forget(TASK);
        assertThat(sessions.continued(TASK)).as("removed with the task").isFalse();
    }

    @Test
    void aStartWhoseAnswerCannotBeWrittenLeavesNoEarlierStartsAnswerStanding() throws IOException {
        // An earlier start's 'continued' must not stand for a start that could not say its own.
        final PoreloContext context = context();
        final TaskSession sessions = new TaskSession(context);
        sessions.recordStarted(TASK, "s-1");
        Files.createDirectories(
                context.paths().tasks().containerState(TASK).resolve("session-continued.new"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sessions.recordStarted(TASK, null))
                .isInstanceOf(java.io.UncheckedIOException.class);
        assertThat(sessions.continued(TASK)).as("the earlier start's answer is gone").isFalse();
    }

    @Test
    void theIdAnUnattendedRunNamedIsReadFromItsRecords() throws IOException {
        final Path log =
                Files.writeString(
                        dir.resolve("task.log"),
                        """
                stub output that is not a record
                {"kind":"session","id":"s-42"}
                {"kind":"result","said":"done"}
                """);

        assertThat(TaskSession.fromRun(log, IDS)).contains("s-42");
    }

    @Test
    void theNewestSessionFileOfAnAttachedAgentNamesItsSession() {
        runner.answering("find", "/home/agent/.sessions/project/s-77.session\n");

        assertThat(new TaskSession(context()).fromFiles(TASK, IDS)).contains("s-77");
        // Looked up by the host in the container, under the agent's home, by the declared suffix.
        assertThat(runner.invocations())
                .filteredOn(command -> !command.arguments().contains("{{.OCIRuntime}}"))
                .first()
                .asString()
                .contains("$HOME/.sessions")
                .contains("'*.session'");
    }

    @Test
    void anAbsoluteSessionDirectoryIsLookedInAsItIs() {
        final SessionIds ids =
                new SessionIds(Map.of(), null, "/var/lib/example/agent/sessions", ".session");
        runner.answering("find", "/var/lib/example/agent/sessions/--workspace--/s-77.session\n");

        assertThat(new TaskSession(context()).fromFiles(TASK, ids))
                .as("the newest file in the absolute directory names the session to continue")
                .contains("s-77");
        assertThat(runner.invocations())
                .as("the container searches the absolute directory without prepending its home")
                .filteredOn(command -> !command.arguments().contains("{{.OCIRuntime}}"))
                .first()
                .asString()
                .contains("find \"/var/lib/example/agent/sessions\"")
                .doesNotContain("$HOME/");
    }

    @Test
    void theIdIsReadFromInsideTheNewestFileWhenItsNameIsNotOne() {
        runner.answering(
                "find", "/home/agent/.sessions/project/2026-09-29T10-00-00_s-88.session\n");
        runner.answering(
                "-n 50",
                """
                {"kind":"title","id":"not-this-one"}
                {"kind":"session","id":"s-88"}
                """);

        // The first record of the declared kind, not the title before it and not the file's name.
        assertThat(new TaskSession(context()).fromFiles(TASK, IDS)).contains("s-88");
    }

    @Test
    void aSessionFileIsReadByItsOwnRecordWhenItDiffersFromARunsOne() {
        // As an agent writes them: a run names its thread, a session file its payload.
        final SessionIds fileLike =
                new SessionIds(
                        Map.of("type", "thread.started"),
                        "thread_id",
                        ".agent-a/sessions",
                        ".jsonl",
                        Map.of("type", "session_meta"),
                        "payload.id");
        runner.answering(
                "find",
                "/home/agent/.agent-a/sessions/2026/10/22/rollout-2026-10-22T05-00-00-u-1.jsonl\n");
        runner.answering(
                "-n 50",
                "{\"type\":\"session_meta\",\"payload\":{\"id\":\"u-1\",\"cwd\":\"/w\"}}\n");

        assertThat(new TaskSession(context()).fromFiles(TASK, fileLike))
                .as("the id inside the file's own record, not the file's name")
                .contains("u-1");
    }

    @Test
    void aFileWithNoMatchingRecordFallsBackToItsName() {
        runner.answering("find", "/home/agent/.sessions/project/s-77.session\n");
        runner.answering("-n 50", "not a record\n{\"kind\":\"title\"}\n");

        assertThat(new TaskSession(context()).fromFiles(TASK, IDS)).contains("s-77");
    }

    @Test
    void noSessionFileMeansNoSession() {
        runner.answering("find", "");

        assertThat(new TaskSession(context()).fromFiles(TASK, IDS)).isEmpty();
    }

    @Test
    void continuesOnlyWhereTheAgentSaysHowAndSomethingWasRecorded() {
        final TaskSession sessions = new TaskSession(context());

        assertThat(sessions.toContinue(TASK, agent(true, IDS)))
                .as("nothing recorded yet")
                .isEmpty();
        sessions.record(TASK, "s-1");
        assertThat(sessions.toContinue(TASK, agent(true, IDS))).contains("s-1");
        // No declaration, no claim that anything continued: a fresh session, whatever is lying
        // about.
        assertThat(sessions.toContinue(TASK, agent(false, null))).isEmpty();
        assertThat(sessions.toContinue(TASK, null)).isEmpty();
    }

    @Test
    void anAttendedTasksPromptIsItsFirstFreshSessionsFirstTurnAndOnlyThat() throws IOException {

        // An attended task started with a prompt runs nothing at its start: its prompt waits for
        // the session a person opens, which the agent starts on that text and then waits.
        final PoreloContext context = context();
        Files.createDirectories(context.paths().tasks().containerState(TASK));
        final TaskSession sessions = new TaskSession(context);

        sessions.open(TASK, "Let us discuss the idea.");

        final String taken = sessions.takeOpening(TASK);
        assertThat(taken)
                .as("the kept text, for the first fresh session")
                .isEqualTo("Let us discuss the idea.");
        assertThat(TaskSession.attachedCommand(agent(true, IDS), "chosen-model", null, taken))
                .as("the agent started on it as its first turn, after every flag")
                .containsExactly(
                        "asker-cli", "--model", "chosen-model", "Let us discuss the idea.");
        assertThat(sessions.takeOpening(TASK))
                .as("a second fresh session is the person starting over, without it")
                .isNull();
    }
}
