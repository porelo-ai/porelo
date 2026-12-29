package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link AgentRun} alone, one way a run ends at a time: over a machine whose podman is a fake
 * and a launch whose ports are fakes, so that what the run reads of the launch and what it hands
 * back are seen as they happen.
 */
class AgentRunTest {

    private static final String CONTAINER = "porelo-p-work";

    private final FakeCommandRunner runner =
            new FakeCommandRunner().answering("podman version", "5.8.1");

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private PoreloContext context(final Path dir) {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        return new PoreloContext(
                        runner,
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> {
                            throw new AssertionError("a run must never attach");
                        })
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private static LaunchRequest.Builder request(final Path dir) {
        return LaunchRequest.builder()
                .task("work")
                .projectFile(dir.resolve("project.yml"))
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(8)
                .upstream(null)
                .noGate(false)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .mode(TaskMode.UNATTENDED)
                .minutes(30)
                .repository("p");
    }

    private AgentRun run(final PoreloContext context, final Path dir, final Ports ports) {
        return new AgentRun(
                context,
                () -> new InstalledAgents(new AgentDirectory(List.of()), dir.resolve("sockets")),
                ports,
                null);
    }

    private PrintedNotices notices() {
        return new PrintedNotices(new PrintWriter(out, true), new PrintWriter(err, true));
    }

    private static void profile(
            final PoreloContext context,
            final @Nullable String agent,
            final TaskMode mode,
            final int subagents,
            final @Nullable String model,
            final @Nullable String effort)
            throws IOException {
        new TaskProfile(
                        TaskProfile.VERSION,
                        agent,
                        mode,
                        null,
                        null,
                        "2026-01-01T00:00:00Z",
                        "deny",
                        null,
                        null,
                        model,
                        null,
                        subagents,
                        null,
                        "",
                        null,
                        null,
                        null,
                        null,
                        effort,
                        false,
                        false)
                .writeTo(
                        Files.createDirectories(context.paths().tasks().containerState(CONTAINER)));
    }

    @Test
    void aRunThatHasNotBegunAnswersNothingAndDroppedNothing(@TempDir final Path dir) {
        final AgentRun run = run(context(dir), dir, new Ports(request(dir).build()));

        assertThat(run.runBegun()).isFalse();
        assertThat(run.runResult()).isNull();
        assertThat(run.runLinesDropped()).isZero();
    }

    @Test
    void aStartHeldRefusesItsRunBeforeAnythingOfItIsResetOrReleasedButItsAbandonedCleanUp(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = context(dir);
        profile(context, "gone", TaskMode.UNATTENDED, 0, null, null);
        final Ports ports = new Ports(request(dir).build());
        ports.held = "the account's starts are held";
        ports.uncleaned = "abandoned-run";
        final AgentRun run = run(context, dir, ports);

        final StartResult result = run.runAgentFromInbox(CONTAINER, null, notices());

        assertThat(result)
                .isEqualTo(
                        new StartResult.Refused(
                                StartRefusal.STARTS_HELD,
                                List.of("the account's starts are held"),
                                false));
        assertThat(run.runBegun()).isFalse();
        assertThat(ports.uncleaned).as("an abandoned clean-up is given up").isNull();
        assertThat(ports.released).as("the task's name is freed").isEqualTo(1);
        assertThat(ports.cleanedUp).as("nothing of it is cleaned up").isEmpty();
        assertThat(err.toString())
                .as("said as a refusal is, once")
                .isEqualTo("porelo: the account's starts are held\n");
    }

    @Test
    void aRunWithoutAnAgentIsRefusedAsAgentMissing(@TempDir final Path dir) {
        final Ports ports = new Ports(request(dir).prompt("echo marker").build());
        final AgentRun run = run(context(dir), dir, ports);

        final StartResult result =
                run.runAgent(
                        new org.fuin.porelo.app.taskstate.TaskRunner(
                                runner,
                                context(dir).paths(),
                                new org.fuin.porelo.runtime.Podman(runner)),
                        null,
                        CONTAINER,
                        Map.of(),
                        notices());

        assertThat(result)
                .isEqualTo(
                        new StartResult.Refused(
                                StartRefusal.AGENT_MISSING,
                                List.of("a prompt needs an agent, and none is installed"),
                                false));
        assertThat(run.runBegun()).isFalse();
        assertThat(err.toString())
                .as("said as a refusal is, once")
                .isEqualTo("porelo: a prompt needs an agent, and none is installed\n");
    }

    @Test
    void aRunThatIsCalledOffIsCanceledInTheStepLog(@TempDir final Path dir) {
        // Harm: a run a person called off is searched for a fault.
        final CommandException calledOff =
                CommandException.cancelled(Command.of("echo", "marker"), "");
        final Ports ports = new Ports(request(dir).prompt("echo marker").build());
        ports.steps().logged(() -> CONTAINER);
        final List<String> lines = new ArrayList<>();

        try (StepLog.Installed _ = StepLog.install(StepLog.of("porelo", lines::add))) {
            assertThatThrownBy(
                            () ->
                                    run(context(dir), dir, ports)
                                            .runAgent(
                                                    new org.fuin.porelo.app.taskstate.TaskRunner(
                                                            runner,
                                                            context(dir).paths(),
                                                            new org.fuin.porelo.runtime.Podman(
                                                                    runner)),
                                                    null,
                                                    CONTAINER,
                                                    Map.of(),
                                                    new StartNotices() {
                                                        @Override
                                                        public void notice(final Notice notice) {
                                                            throw calledOff;
                                                        }

                                                        @Override
                                                        public void ended(
                                                                final StartResult result) {
                                                            throw calledOff;
                                                        }
                                                    }))
                    .isSameAs(calledOff);
        }

        assertThat(lines).hasSize(2);
        assertThat(lines.get(1))
                .contains(" task=" + CONTAINER + " start-agent end result=canceled ");
    }

    @Test
    void aRunInATaskWithoutAProfileIsRefusedAndFreesWhatItHeld(@TempDir final Path dir) {
        final Ports ports = new Ports(request(dir).build());
        final AgentRun run = run(context(dir), dir, ports);
        ports.uncleaned = "abandoned-run";

        final StartResult result = run.runAgentInExisting(CONTAINER, null, notices());

        assertThat(result).isInstanceOf(StartResult.Refused.class);
        assertThat(((StartResult.Refused) result).reason()).isEqualTo(StartRefusal.AGENT_MISSING);
        assertThat(ports.released).as("the task's name is freed").isEqualTo(1);
        assertThat(ports.cleanedUp)
                .as("its end cleans up with the code of no agent")
                .containsExactly(CONTAINER + " " + TaskLaunch.NO_AGENT);
    }

    @Test
    void aRunFromTheInboxRunsTheFixedLineAndKeepsWhatTheTasksRecordSettled(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        profile(context, "gone", TaskMode.UNATTENDED, 2, "a-model", "high");
        final Ports ports = new Ports(request(dir).build());
        final AgentRun run = run(context, dir, ports);

        final StartResult result = run.runAgentFromInbox(CONTAINER, null, notices());

        assertThat(result).isInstanceOf(StartResult.Refused.class);
        assertThat(((StartResult.Refused) result).reason()).isEqualTo(StartRefusal.AGENT_MISSING);
        assertThat(ports.inboxPrompt).isEqualTo(AgentWake.LINE);
        assertThat(ports.subagents).isEqualTo(2);
        assertThat(ports.runModel).isEqualTo("a-model");
        assertThat(ports.runEffort).isEqualTo("high");
        assertThat(ports.released).isEqualTo(1);
    }

    @Test
    void aRunFromTheInboxKeepsTheLimitItsStartRecordedAndReadsItLive(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        profile(context, "gone", TaskMode.UNATTENDED, 0, null, null);
        RunLimit.recordMinutes(List.of(context.paths().tasks().containerState(CONTAINER)), 7);
        final Ports ports = new Ports(request(dir).build());
        ports.recordedLimit = true;

        run(context, dir, ports).runAgentFromInbox(CONTAINER, null, notices());

        assertThat(ports.request.minutes()).as("the request was replaced, not copied").isEqualTo(7);
    }

    @Test
    void aRunInATaskThatExistsWithoutAPromptKeepsTheRequestsLimit(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        profile(context, "gone", TaskMode.UNATTENDED, 0, null, null);
        RunLimit.recordMinutes(List.of(context.paths().tasks().containerState(CONTAINER)), 7);
        final Ports ports = new Ports(request(dir).build());
        ports.recordedLimit = true;

        run(context, dir, ports).runAgentInExisting(CONTAINER, null, notices());

        assertThat(ports.request.minutes()).isEqualTo(30);
        assertThat(ports.inboxPrompt).isNull();
    }

    @Test
    void aTaskRunsFromItsInboxOnlyWhenItsRecordSaysItIsUnattended(@TempDir final Path dir) {
        final Ports ports = new Ports(request(dir).build());
        final AgentRun run = run(context(dir), dir, ports);

        ports.profile = null;
        assertThat(run.continuesFromInbox(CONTAINER)).as("no record").isFalse();
        ports.profile = profileOf(TaskMode.SHELL);
        assertThat(run.continuesFromInbox(CONTAINER)).as("a shell").isFalse();
        ports.profile = profileOf(TaskMode.UNATTENDED);
        assertThat(run.continuesFromInbox(CONTAINER)).as("unattended").isTrue();
    }

    private static TaskProfile profileOf(final TaskMode mode) {
        return new TaskProfile(
                TaskProfile.VERSION,
                null,
                mode,
                null,
                null,
                "2026-01-01T00:00:00Z",
                null,
                null,
                null,
                null,
                null,
                0,
                null,
                "",
                null,
                null,
                null,
                null,
                null,
                false,
                false);
    }

    @Test
    void aRunWhoseWaiterIsGoneIsEndedAsAWaitedOnRunIsAndSaysWhetherItsCleanUpWentThrough(
            @TempDir final Path dir) {
        final Ports ports = new Ports(request(dir).build());
        final AgentRun run = run(context(dir), dir, ports);

        final boolean clean =
                run.settling()
                        .settledRunEnded(
                                CONTAINER,
                                3,
                                new PrintWriter(out, true),
                                new PrintWriter(err, true));
        ports.cleanUpFailed = true;
        final boolean failed =
                run.settling()
                        .settledRunEnded(
                                CONTAINER,
                                4,
                                new PrintWriter(out, true),
                                new PrintWriter(err, true));

        assertThat(clean).isTrue();
        assertThat(failed).isFalse();
        assertThat(ports.handedOver).as("its start handed it over long ago").isTrue();
        assertThat(ports.cleanedUp).containsExactly(CONTAINER + " 3", CONTAINER + " 4");
    }

    @Test
    void aRunWhoseWaiterIsGoneAndWhoseAgentIsUnknownKeepsOnlyTheFileItHandedBack(
            @TempDir final Path dir) {
        final AgentRun run = run(context(dir), dir, new Ports(request(dir).build()));

        run.settling().settledOutcome(CONTAINER, null, new PrintWriter(err, true));

        assertThat(err.toString()).isEmpty();
    }

    @Test
    void anAgentThatIsNotInstalledHasNoDefinition(@TempDir final Path dir) {
        final AgentRun run = run(context(dir), dir, new Ports(request(dir).build()));

        assertThat(run.settling().definitionOf("gone", new PrintWriter(err, true))).isNull();
        assertThat(run.settling().definitionOf(null, new PrintWriter(err, true))).isNull();
        assertThat(err.toString()).isEmpty();
    }

    @Test
    void aTaskStartedWithNoValuesHasNoneToMask(@TempDir final Path dir) {
        assertThat(AgentRunSettling.startValues(context(dir).paths(), CONTAINER)).isEmpty();
    }

    @Test
    void aStopAtTheLimitOfATaskThatIsNotThereDoesNotGoThroughButRecordsItsEnd(
            @TempDir final Path dir) {
        runner.answering("ps", "");

        final boolean stopped = AgentRunSettling.endAtLimit(context(dir), CONTAINER, 1, notices());

        assertThat(stopped).isFalse();
        assertThat(RunLimit.endedBy(context(dir).paths().tasks().containerState(CONTAINER)))
                .as("recorded first, whether or not the stop finds the task")
                .isNotNull();
    }

    /** What the launch keeps and answers while a run goes on. */
    private static final class Ports implements AgentRunPorts {

        LaunchRequest request;

        @Nullable String inboxPrompt;

        @Nullable String runModel;

        @Nullable String runEffort;

        int subagents;

        boolean recordedLimit;

        boolean leftOpen;

        @Nullable String uncleaned;

        boolean cleanUpFailed;

        boolean handedOver;

        @Nullable String held;

        int released;

        @Nullable TaskProfile profile;

        final List<String> cleanedUp = new ArrayList<>();

        Ports(final LaunchRequest request) {
            this.request = request;
        }

        private final StartSteps steps = new StartSteps(step -> {});

        @Override
        public StartSteps steps() {
            return steps;
        }

        @Override
        public LaunchRequest request() {
            return request;
        }

        @Override
        public void request(final LaunchRequest replaced) {
            request = replaced;
        }

        @Override
        public @Nullable String inboxPrompt() {
            return inboxPrompt;
        }

        @Override
        public void inboxPrompt(final @Nullable String prompt) {
            inboxPrompt = prompt;
        }

        @Override
        public @Nullable String runModel() {
            return runModel;
        }

        @Override
        public @Nullable String runEffort() {
            return runEffort;
        }

        @Override
        public int subagents() {
            return subagents;
        }

        @Override
        public void profiled(
                final int most, final @Nullable String model, final @Nullable String effort) {
            subagents = most;
            runModel = model;
            runEffort = effort;
        }

        @Override
        public boolean recordedLimit() {
            return recordedLimit;
        }

        @Override
        public Runnable runBegins() {
            return () -> {};
        }

        @Override
        public boolean leftOpen() {
            return leftOpen;
        }

        @Override
        public void leftOpen(final boolean open) {
            leftOpen = open;
        }

        @Override
        public @Nullable String uncleaned() {
            return uncleaned;
        }

        @Override
        public void uncleaned(final @Nullable String run) {
            uncleaned = run;
        }

        @Override
        public boolean cleanUpFailed() {
            return cleanUpFailed;
        }

        @Override
        public void handOver() {
            handedOver = true;
        }

        @Override
        public @Nullable String held() {
            return held;
        }

        @Override
        public void settleStart() {}

        @Override
        public void releaseReservation() {
            released++;
        }

        @Override
        public int promptEnded(final String container, final int code, final StartNotices notices) {
            cleanedUp.add(container + " " + code);
            return code;
        }

        @Override
        public boolean reads(final String container) {
            return false;
        }

        @Override
        public @Nullable TaskProfile keptProfile(final String container) {
            return profile;
        }
    }
}
