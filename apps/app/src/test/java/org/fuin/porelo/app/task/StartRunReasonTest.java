package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.FixtureAgent;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.TaskMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins the result a start's agent run and the checks of a start with its agents answer as a value,
 * through the notices a daemon would give: its variant, its reason and its exit code, and that it
 * is said once. The words a person reads are pinned by {@link StartRunPinTest}.
 *
 * <p>A run that went through ({@code Started}, {@code BroughtBack}) needs a container that runs the
 * agent, which no fixture here has, so it is not pinned here.
 */
@ExtendWith({OwnPorelo.class, NoPodman.class})
class StartRunReasonTest {

    private static final String CONTAINER = StartRunPinTest.CONTAINER;

    private static final String MINIMAL = StartRunPinTest.MINIMAL;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    /** Keeps what a start says and how it ended, in order. */
    private static final class Said implements StartNotices {

        private final List<Notice> notices = new ArrayList<>();

        private final List<StartResult> ended = new ArrayList<>();

        @Override
        public void notice(final Notice notice) {
            notices.add(notice);
        }

        @Override
        public void ended(final StartResult result) {
            ended.add(result);
        }
    }

    @Test
    void aRunWithoutAnAgentIsRefusedAsAgentMissing(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Said said = new Said();

        final StartResult result =
                launcher(context, request(dir).prompt("echo marker").build())
                        .runAgent(TaskRunner.of(context), null, CONTAINER, Map.of(), said);

        assertRefused(said, result, StartRefusal.AGENT_MISSING, 69, false);
    }

    @Test
    void aRunInATaskWithoutAProfileIsRefusedAsAgentMissing(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Said said = new Said();

        final StartResult result =
                launcher(context, request(dir).prompt("echo marker").build())
                        .runAgentInExisting(CONTAINER, null, said);

        assertRefused(said, result, StartRefusal.AGENT_MISSING, 69, false);
    }

    @Test
    void aRunFromTheInboxOfATaskWithoutAProfileIsRefusedAsAgentMissing(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final Said said = new Said();

        final StartResult result =
                launcher(context, request(dir).build()).runAgentFromInbox(CONTAINER, null, said);

        assertRefused(said, result, StartRefusal.AGENT_MISSING, 69, false);
    }

    @Test
    void aRunWithoutAPromptIsRefusedAsNoPrompt(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        StartRunPinTest.installStub(context);
        final Said said = new Said();

        final StartResult result;
        try (InstalledAgents agents = context.agents()) {
            result =
                    launcher(context, request(dir).build())
                            .runAgent(
                                    TaskRunner.of(context),
                                    agents.find(FixtureAgent.name()).orElseThrow(),
                                    CONTAINER,
                                    Map.of(),
                                    said);
        }

        assertRefused(said, result, StartRefusal.NO_PROMPT, 2, false);
    }

    @Test
    void aRunWhoseBinaryCannotBeCheckedIsRefusedAsBinaryRefused(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        StartRunPinTest.installStub(context);
        final Said said = new Said();

        final StartResult result;
        try (InstalledAgents agents = context.agents()) {
            result =
                    launcher(context, request(dir).prompt("echo marker").build())
                            .runAgent(
                                    TaskRunner.of(context),
                                    agents.find(FixtureAgent.name()).orElseThrow(),
                                    CONTAINER,
                                    Map.of(),
                                    said);
        }

        assertRefused(said, result, StartRefusal.BINARY_REFUSED, 70, false);
    }

    @Test
    void aRunWhoseEffortIsGoneIsRefusedAsEffortGone(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        StartRunPinTest.installStub(context);
        StartRunPinTest.profile(context, FixtureAgent.name(), "high");
        final Said said = new Said();

        final StartResult result =
                launcher(context, request(dir).prompt("echo marker").build())
                        .runAgentInExisting(CONTAINER, null, said);

        assertRefused(said, result, StartRefusal.EFFORT_GONE, 64, false);
    }

    @Test
    void aShellWhoseContainerGetsNoIdFailsAsStartFailed(@TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Said said = new Said();

        final StartResult result =
                launcher(context, request(dir).build()).launch(said, running -> failedToStart());

        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Failed.class,
                        failed -> {
                            assertThat(failed.reason()).isEqualTo(StartRefusal.START_FAILED);
                            assertThat(failed.exitCode()).isEqualTo(70);
                            assertThat(String.join("\n", failed.detail()))
                                    .contains("podman gave back no container id");
                        });
        assertThat(said.ended).as("the end is said once").containsExactly(result);
    }

    @Test
    void anAgentToAttachWhenNoneIsInstalledIsRefusedByTheStartsOwnCheckAsAgentMissing(
            @TempDir Path dir) throws Exception {
        final PoreloContext context = context(dir);
        final Said said = new Said();

        final StartResult result =
                launcher(context, request(dir).mode(TaskMode.AGENT).build())
                        .launch(said, running -> failedToStart());

        assertRefused(said, result, StartRefusal.AGENT_MISSING, 69, false);
    }

    @Test
    void anUpstreamAtAHostNeverMetIsRefusedByTheStartsOwnCheckAsHostNeverMet(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        StartRunPinTest.installStub(context);
        final Said said = new Said();

        final StartResult result =
                launcher(
                                context,
                                request(dir)
                                        .agentName(FixtureAgent.name())
                                        .upstream("ssh://git@forge.example/acme.git")
                                        .build())
                        .launch(said, running -> failedToStart());

        assertRefused(said, result, StartRefusal.HOST_NEVER_MET, 69, true);
    }

    @Test
    void aRefusedRunSaysItsRefusalBeforeItsStepFailsWithoutAnAgent(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final StringWriter shown = new StringWriter();
        final PrintWriter writer = new PrintWriter(shown, true);

        launcher(context, request(dir).prompt("echo marker").build(), stepsPrintingTo(writer))
                .runAgent(
                        TaskRunner.of(context),
                        null,
                        CONTAINER,
                        Map.of(),
                        new PrintedNotices(writer, writer));

        assertRefusalBeforeFailedStep(
                shown, "porelo: a prompt needs an agent, and none is installed");
    }

    @Test
    void aRefusedRunSaysItsRefusalBeforeItsStepFailsWhenItsBinaryIsRefused(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        StartRunPinTest.installStub(context);
        final StringWriter shown = new StringWriter();
        final PrintWriter writer = new PrintWriter(shown, true);

        try (InstalledAgents agents = context.agents()) {
            final InstalledAgent stub = agents.find(FixtureAgent.name()).orElseThrow();
            launcher(context, request(dir).prompt("echo marker").build(), stepsPrintingTo(writer))
                    .runAgent(
                            TaskRunner.of(context),
                            stub,
                            CONTAINER,
                            Map.of(),
                            new PrintedNotices(writer, writer));
        }

        assertRefusalBeforeFailedStep(
                shown, "porelo: the agent stub is not started: its binary could not be checked");
    }

    @Test
    void aRefusedRunInATaskThatExistsSaysItsRefusalBeforeItsStepFails(@TempDir Path dir)
            throws Exception {
        final PoreloContext context = context(dir);
        final StringWriter shown = new StringWriter();
        final PrintWriter writer = new PrintWriter(shown, true);

        launcher(context, request(dir).prompt("echo marker").build(), stepsPrintingTo(writer))
                .runAgentInExisting(CONTAINER, null, new PrintedNotices(writer, writer));

        assertRefusalBeforeFailedStep(
                shown, "porelo: a prompt needs an agent, and none is installed");
    }

    private static void assertRefusalBeforeFailedStep(
            final StringWriter shown, final String refusal) {
        final List<String> lines = shown.toString().lines().toList();
        final int refusalAt = lines.indexOf(refusal);
        final int failedAt =
                lines.indexOf(
                        lines.stream()
                                .filter(line -> line.startsWith("failed    "))
                                .findFirst()
                                .orElse("no failed line"));

        assertThat(refusalAt).as("the refusal is said, in %s", lines).isNotNegative();
        assertThat(failedAt).as("the step fails, in %s", lines).isNotNegative();
        assertThat(refusalAt).as("the refusal comes first, in %s", lines).isLessThan(failedAt);
        assertThat(lines.stream().filter(refusal::equals)).as("said once").hasSize(1);
    }

    private static void assertRefused(
            final Said said,
            final StartResult result,
            final StartRefusal reason,
            final int code,
            final boolean nothingCreated) {
        assertThat(result)
                .isInstanceOfSatisfying(
                        StartResult.Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(reason);
                            assertThat(refused.exitCode()).isEqualTo(code);
                            assertThat(refused.nothingCreated()).isEqualTo(nothingCreated);
                        });
        assertThat(said.ended).as("the end is said once, as the result").containsExactly(result);
    }

    private static int failedToStart() {
        throw new AssertionError("a refused or failed start must never be handed over");
    }

    private static StartSteps stepsPrintingTo(final PrintWriter writer) {
        return new StartSteps(
                step -> StartSteps.render(writer, step), new PrintWriter(new StringWriter()));
    }

    private static LaunchRequest.Builder request(final Path dir) throws IOException {
        return StartRunPinTest.request(StartRunPinTest.projectFile(dir, MINIMAL));
    }

    private PoreloContext context(final Path dir) throws IOException {
        return StartRunPinTest.context(runner, dir);
    }

    private static TaskLaunch launcher(final PoreloContext context, final LaunchRequest request) {
        return launcher(
                context, request, new StartSteps(step -> {}, new PrintWriter(new StringWriter())));
    }

    private static TaskLaunch launcher(
            final PoreloContext context, final LaunchRequest request, final StartSteps steps) {
        return new TaskLaunch(context, request, steps, new HostPerson(context), null);
    }
}
