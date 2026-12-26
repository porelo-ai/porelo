package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.FixtureAgent;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.StoppingCommandRunner;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.AgentBinary;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.runtime.PinnedBinary;
import org.fuin.porelo.runtime.RunTimedOut;
import org.fuin.porelo.runtime.container.CommandOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins what an agent's run says and answers where {@link StartRunPinTest} and {@code
 * TaskRunLimitTest} do not reach: the lines of a run, a run that ends at its time limit, a run in a
 * task that exists, and a run from its inbox.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class AgentRunPinTest {

    private static final String CONTAINER = StartRunPinTest.CONTAINER;

    private static final String ID = "c0ffee".repeat(10) + "abcd";

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final StoppingCommandRunner runner = new StoppingCommandRunner();

    /** A runner that checks a binary as installed and has its agent run past its limit. */
    private final class PastItsLimit extends Answering {

        PastItsLimit(final PoreloContext context) {
            super(
                    context,
                    timeout -> {
                        throw new RunTimedOut(timeout);
                    });
        }
    }

    /** A runner that checks a binary as installed and answers what became of its agent. */
    private class Answering extends TaskRunner {

        private final java.util.function.BiFunction<
                        Duration, org.fuin.porelo.runtime.container.RunClient, CommandOutcome>
                answer;

        Answering(
                final PoreloContext context,
                final java.util.function.Function<Duration, CommandOutcome> answer) {
            this(context, (timeout, client) -> answer.apply(timeout));
        }

        Answering(
                final PoreloContext context,
                final java.util.function.BiFunction<
                                Duration,
                                org.fuin.porelo.runtime.container.RunClient,
                                CommandOutcome>
                        answer) {
            super(runner, context.paths(), new org.fuin.porelo.runtime.Podman(runner));
            this.answer = answer;
        }

        @Override
        public AgentBinary.Checked agentBinary(
                final String container, final org.fuin.porelo.agent.api.AgentDefinition agent) {
            return new AgentBinary.Pinned(
                    "preview",
                    new PinnedBinary.Pinned("preview", List.of("/usr/local/bin/preview")));
        }

        @Override
        public CommandOutcome runAgent(
                final InstalledAgent agent,
                final AgentBinary.Pinned binary,
                final String container,
                final org.fuin.porelo.agent.api.RunRequest request,
                final @org.jspecify.annotations.Nullable String effort,
                final Map<String, String> environment,
                final Path logFile,
                final Duration timeout,
                final org.fuin.porelo.runtime.container.@org.jspecify.annotations.Nullable RunClient
                        client) {
            return answer.apply(timeout, java.util.Objects.requireNonNull(client));
        }
    }

    private PoreloContext context(final Path dir) throws IOException {
        return StartRunPinTest.context(runner, dir);
    }

    private PrintedNotices notices() {
        return new PrintedNotices(new PrintWriter(out, true), new PrintWriter(err, true));
    }

    private TaskLaunch launcher(final PoreloContext context, final LaunchRequest request) {
        return launcher(context, request, LaunchOptions.builder(request).build());
    }

    private TaskLaunch launcher(
            final PoreloContext context, final LaunchRequest request, final LaunchOptions options) {
        return new TaskLaunch(
                context,
                request,
                new StartSteps(step -> {}, new PrintWriter(new StringWriter())),
                new HostPerson(context),
                null,
                org.fuin.porelo.app.account.OrganizationProjects.of(context),
                context::agents,
                options);
    }

    private void runsAsPreview(final PoreloContext context) throws IOException {
        final Path definition = context.paths().xdg().data().resolve("adapters/stub.yaml");
        Files.writeString(
                definition,
                Files.readString(definition).replace("binary: stub", "binary: preview"));
        runner.answering(PinnedBinary.CHECKED_BY + " preview", "run\t/usr/local/bin/preview\n");
    }

    private <T> T withStub(
            final PoreloContext context,
            final java.util.function.Function<InstalledAgent, T> body) {
        try (InstalledAgents agents = context.agents()) {
            return body.apply(agents.find(FixtureAgent.name()).orElseThrow());
        }
    }

    @Test
    void aRunPastItsTimeLimitIsEndedWithItsTaskStoppedAndSaysWhy(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        StartRunPinTest.installStub(context);
        runsAsPreview(context);
        TaskIdentityFixture.record(context.paths(), CONTAINER, "acme", "t1", ID);
        Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        runner.answering(
                "ps",
                CONTAINER + "\tUp 4 minutes\t1700000000\t0\tacme\tguarded\t\t\t" + ID + "\tt1\n");
        final Path file = StartRunPinTest.projectFile(dir, StartRunPinTest.MINIMAL);
        final TaskLaunch launch =
                launcher(
                        context,
                        StartRunPinTest.request(file).prompt("echo marker").minutes(1).build());

        final StartResult ran =
                withStub(
                        context,
                        stub ->
                                launch.runAgent(
                                        new PastItsLimit(context),
                                        stub,
                                        CONTAINER,
                                        Map.of(),
                                        notices()));

        assertThat(ran).as("said: %s %s", out, err).isEqualTo(new StartResult.Started(124));
        assertThat(launch.runBegun()).isTrue();
        assertThat(launch.runResult()).as("a log with nothing in it answers nothing").isNull();
        final Path state = context.paths().tasks().containerState(CONTAINER);
        assertThat(RunLimit.endedBy(state))
                .as("its limit ended it, said: %s %s %s", out, err, runner.invocations())
                .isNotNull();
        assertThat(runner.invocations())
                .as("its container is stopped, which ends the agent inside it")
                .anyMatch(command -> command.describe().startsWith("podman stop "));
        assertThat(out.toString())
                .isEqualTo(
                        "\nrunning   stub (up to 1 minutes)\nsession   a fresh one - this agent does"
                                + " not say how to continue one\n");
        assertThat(err.toString())
                .as("what the killed run managed to say")
                .isEqualTo("porelo: The agent did not finish within 60 seconds\n");
    }

    private StartResult ran(
            final PoreloContext context, final Path dir, final CommandOutcome outcome)
            throws Exception {
        return ran(context, dir, client -> outcome);
    }

    private StartResult ran(
            final PoreloContext context,
            final Path dir,
            final java.util.function.Function<
                            org.fuin.porelo.runtime.container.RunClient, CommandOutcome>
                    outcome)
            throws Exception {
        StartRunPinTest.installStub(context);
        runsAsPreview(context);
        TaskIdentityFixture.record(context.paths(), CONTAINER, "acme", "t1", ID);
        Files.createDirectories(context.paths().tasks().containerState(CONTAINER));
        runner.answering("systemctl is-system-running", "running\n");
        new TaskRunRecords(context)
                .started(CONTAINER, "acme", null, Map.of(), FixtureAgent.name(), null, "default");
        final Path file = StartRunPinTest.projectFile(dir, StartRunPinTest.MINIMAL);
        final TaskLaunch launch =
                launcher(context, StartRunPinTest.request(file).prompt("echo marker").build());
        return withStub(
                context,
                stub ->
                        launch.runAgent(
                                new Answering(context, (timeout, client) -> outcome.apply(client)),
                                stub,
                                CONTAINER,
                                Map.of(),
                                notices()));
    }

    private static Map<String, Object> record(final PoreloContext context) throws IOException {
        return new TaskRunRecords(context).since("acme", java.time.Instant.EPOCH).getFirst();
    }

    // Harm: a lost connection is told as a failed run, and the agent that goes on loses its limit.
    @Test
    void aRunNobodyKnowsTheEndOfStaysOpenUntilItIsSettled(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);

        final StartResult ran =
                ran(context, dir, new CommandOutcome.Unknown(137, "it may go on in the task"));

        assertThat(ran).isEqualTo(new StartResult.Started(124));
        assertThat(record(context).get("endedAt")).as("its record stays open").isNull();
        assertThat(RunLimit.open(context.paths().tasks().containerState(CONTAINER)))
                .as("its limit stays")
                .isNotNull();
        assertThat(err.toString())
                .contains("how the agent's run ended is not known: it may go on in the task");
    }

    // Harm: the run of an agent that goes on is closed, and nothing ends it at its limit any more.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "node /usr/local/bin/preview, true",
        "sleep infinity, false"
    })
    void aKilledClientsRunIsOpenOnlyWhileTheTaskShowsItsAgent(
            final String process, final boolean open, @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        runner.answering("podman top", "COMMAND\n" + process + "\n");

        ran(
                context,
                dir,
                client ->
                        CommandOutcome.ofRun(
                                137,
                                () -> org.fuin.porelo.runtime.container.RunAnswer.RUNS,
                                client.mayRun()));

        assertThat(RunLimit.open(context.paths().tasks().containerState(CONTAINER)) != null)
                .as("said: %s, asked: %s", err, runner.invocations())
                .isEqualTo(open);
        assertThat(record(context).get("end")).isEqualTo(open ? null : "failed");
    }

    // Harm: a task that was stopped or lost is told as an agent that failed.
    @Test
    void aRunWhoseTaskIsGoneIsRecordedAsStoppedAndNotAsFailed(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);

        final StartResult ran = ran(context, dir, new CommandOutcome.TaskGone(137));

        assertThat(ran).isEqualTo(new StartResult.Started(137));
        assertThat(record(context)).containsEntry("end", "stopped");
        assertThat(RunLimit.open(context.paths().tasks().containerState(CONTAINER))).isNull();
    }

    @Test
    void aRunThatEndedKeepsItsCode(@TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);

        assertThat(ran(context, dir, new CommandOutcome.Ended(137)))
                .isEqualTo(new StartResult.Started(137));
        assertThat(record(context)).containsEntry("end", "failed");
    }

    @Test
    void aRunInATaskThatExistsIsSaidAsARunIsAndBringsTheTaskBack(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        StartRunPinTest.installStub(context);
        StartRunPinTest.profile(context, FixtureAgent.name(), "low");
        runsAsPreview(context);
        final Path file = StartRunPinTest.projectFile(dir, StartRunPinTest.MINIMAL);
        final TaskLaunch launch =
                launcher(context, StartRunPinTest.request(file).prompt("echo marker").build());

        final StartResult back =
                StartRunPinTest.endingWith(
                        dir, 0, () -> launch.runAgentInExisting(CONTAINER, null, notices()));

        assertThat(back).as("said: %s %s", out, err).isInstanceOf(StartResult.BroughtBack.class);
        assertThat(launch.runBegun()).isTrue();
        assertThat(out.toString())
                .isEqualTo(
                        "\nrunning   stub (up to 60 minutes)\nsession   a fresh one - this agent"
                                + " does not say how to continue one\n");
    }

    @Test
    void aRunFromTheInboxOfATaskThatExistsRunsWithoutTheRequestsPrompt(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        StartRunPinTest.installStub(context);
        StartRunPinTest.profile(context, FixtureAgent.name(), "low");
        runsAsPreview(context);
        final Path file = StartRunPinTest.projectFile(dir, StartRunPinTest.MINIMAL);
        final List<String> shown = new java.util.ArrayList<>();
        final LaunchRequest request = StartRunPinTest.request(file).build();
        final TaskLaunch launch =
                launcher(
                        context,
                        request,
                        LaunchOptions.builder(request).followRun(shown::add).build());

        final StartResult back =
                StartRunPinTest.endingWith(
                        dir,
                        0,
                        () ->
                                launch.runAgentFromInbox(
                                        CONTAINER, (agent, container) -> {}, notices()));

        assertThat(back).as("said: %s %s", out, err).isInstanceOf(StartResult.BroughtBack.class);
        assertThat(launch.runBegun()).isTrue();
        assertThat(launch.runLinesDropped()).isZero();
        assertThat(out.toString()).startsWith("\nrunning   stub (up to 60 minutes)\nsession   ");
    }
}
