package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.OwnPorelo;
import org.fuin.porelo.app.task.ClearanceWiring;
import org.fuin.porelo.app.task.RunningClearance;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for changing enforcement on a task that is already running.
 *
 * <p>The state used to be chosen when a task started and never again, so what is asserted here is
 * mostly what must <em>not</em> happen: a change recorded for a task that is not running, a watcher
 * left behind when enforcement is turned off, and a resume that would bring back the mode somebody
 * just changed away from.
 */
@org.junit.jupiter.api.extension.ExtendWith(OwnPorelo.class)
class RunningClearanceTest {

    /** Who changes the mode. */
    private static final org.fuin.porelo.wire.varlink.Caller.Owner OWNER =
            new org.fuin.porelo.wire.varlink.Caller.Owner("person");

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final StringWriter out = new StringWriter();

    private static final String CONTAINER = "porelo-demo-shell-1";

    private PoreloContext context(Path dir) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), command -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    /** A task that exists, with a profile and a sidecar, as a started one has. */
    private Path task(Path dir, String clearance) throws Exception {
        final PoreloContext context = context(dir);
        final Path state = context.paths().tasks().containerState(CONTAINER);
        Files.createDirectories(state);
        Sidecar.recordId(state, "a".repeat(64));
        new TaskProfile(
                        1,
                        "agent-a",
                        TaskMode.SHELL,
                        null,
                        null,
                        java.time.Instant.now().toString(),
                        clearance)
                .writeTo(state);
        new Sidecar(
                        Sidecar.VERSION,
                        "demo",
                        "guarded",
                        state.resolve("ruleset.nft").toString(),
                        state.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
        return state;
    }

    private RunningClearance.Result set(Path dir, String mode, boolean dryRun) {
        return RunningClearance.set(
                context(dir), CONTAINER, mode, dryRun, new PrintWriter(out, true), OWNER);
    }

    @Test
    void aModeNobodyKnowsIsRefusedAndNamesTheOnesThatExist(@TempDir Path dir) throws Exception {

        task(dir, "prompt");

        final RunningClearance.Result result = set(dir, "quiet", false);

        assertThat(result.outcome()).isEqualTo(RunningClearance.Outcome.UNKNOWN_MODE);
        assertThat(result.detail()).contains("prompt").contains("off");
    }

    @Test
    void changingToTheModeItIsAlreadyInRestartsNothing(@TempDir Path dir) throws Exception {

        // Restarting a watcher to arrive at the mode it was already in would put a gap in
        // enforcement for no reason at all.
        task(dir, "prompt");

        assertThat(set(dir, "prompt", false).outcome())
                .isEqualTo(RunningClearance.Outcome.UNCHANGED);
    }

    @Test
    void turningItOffStopsTheWatcherAndTakesItOutOfWhatAResumeWouldRestart(@TempDir Path dir)
            throws Exception {

        // The second half is the one that would have been missed: a resume rebuilds helpers from
        // resume.json, so leaving the watcher there would bring back the mode somebody just turned
        // off - silently, and only after a restart.
        final Path state = task(dir, "prompt");
        // A real process, recorded as a helper records itself: a bare id is no longer enough to be
        // signalled, because an id on its own names whatever holds it now.
        final Process watcher = new ProcessBuilder("sleep", "120").start();
        try {
            org.fuin.porelo.wire.HelperPid.record(state.resolve("watcher.pid"), watcher.toHandle());
            new TaskHelpers(
                            java.util.List.of(
                                    new TaskHelpers.Helper(
                                            "watcher",
                                            java.util.List.of("porelo", "shield", "watch"),
                                            java.util.Map.of(),
                                            TaskHelpers.AFTER)))
                    .writeTo(state);

            final RunningClearance.Result result = set(dir, "off", false);

            assertThat(result.outcome()).isEqualTo(RunningClearance.Outcome.CHANGED);
            assertThat(result.was()).isEqualTo("prompt");
            assertThat(java.nio.file.Files.readString(context(dir).paths().eventLog()))
                    .as("a change of what the task may reach is in the account's event log")
                    .contains("\"kind\":\"clearance\"")
                    .contains("mode prompt to off")
                    .as("named as the change of whoever made it")
                    .contains("\"by\":\"person\"");
            assertThat(runner.invocations())
                    .anySatisfy(
                            command ->
                                    assertThat(command.arguments())
                                            .containsExactly(
                                                    "kill", String.valueOf(watcher.pid())));
            assertThat(TaskHelpers.readFrom(state).helpers()).isEmpty();
            assertThat(TaskProfile.readFrom(state).clearance()).isEqualTo("off");
        } finally {
            watcher.destroyForcibly().waitFor();
        }
    }

    @Test
    void aPreviewChangesNothingAtAll(@TempDir Path dir) throws Exception {

        final Path state = task(dir, "prompt");
        // A real process, recorded as a helper records itself: a bare id is no longer enough to be
        // signalled, because an id on its own names whatever holds it now.
        final Process watcher = new ProcessBuilder("sleep", "120").start();
        try {
            org.fuin.porelo.wire.HelperPid.record(state.resolve("watcher.pid"), watcher.toHandle());

            final RunningClearance.Result result = set(dir, "off", true);

            assertThat(result.outcome()).isEqualTo(RunningClearance.Outcome.PREVIEWED);
            assertThat(state.resolve("watcher.pid")).exists();
            assertThat(TaskProfile.readFrom(state).clearance()).isEqualTo("prompt");
            assertThat(runner.invocations())
                    .noneSatisfy(command -> assertThat(command.arguments()).contains("kill"));
        } finally {
            watcher.destroyForcibly().waitFor();
        }
    }

    @Test
    void aTaskNothingKnowsIsRefusedRatherThanCreated(@TempDir Path dir) {

        assertThat(set(dir, "off", false).outcome())
                .isEqualTo(RunningClearance.Outcome.NO_SUCH_TASK);
    }

    @Test
    void aTaskStartedByAPoreloThatRecordedNoProfileSaysSo(@TempDir Path dir) throws Exception {

        // Changing it without a profile would mean inventing the rest of one, which would claim a
        // mode and a start time nobody recorded.
        Files.createDirectories(context(dir).paths().tasks().containerState(CONTAINER));

        assertThat(set(dir, "off", false).outcome())
                .isEqualTo(RunningClearance.Outcome.NOT_RECORDED);
    }

    @Test
    void theWatcherIsToldWhereTheTaskReachesTheHost(@TempDir Path dir) throws Exception {

        // It never asks about that address: an allow there would open every port of the host.
        final Path state = task(dir, "prompt");
        Files.writeString(state.resolve(TaskRunner.HOST_ADDRESS_FILE), "192.0.2.5");

        assertThat(
                        ClearanceWiring.watcherCommand(
                                context(dir), "demo", "shell", 42, CONTAINER, "deny"))
                .as("the watcher is started knowing the host")
                .containsSequence("--host-address", "192.0.2.5");
    }

    @Test
    void aWatcherKeepsTheWholeVerifiedTaskName(@TempDir Path dir) throws Exception {
        // Numeric suffixes belong to the task; dropping one directs its prompts elsewhere.
        final var context = context(dir);
        runner.answering("{{.State.Pid}}", "123");
        for (String actual :
                java.util.List.of("porelo-my-app-review-1", "porelo-my-app_review-1")) {
            final Path state = context.paths().tasks().containerState(actual);
            Sidecar.recordId(state, "a".repeat(64));
            new TaskProfile(
                            1,
                            "example",
                            TaskMode.SHELL,
                            null,
                            null,
                            "2026-11-10T00:00:00Z",
                            "allow")
                    .writeTo(state);
            new Sidecar(
                            Sidecar.VERSION,
                            "my-app",
                            "guarded",
                            "/rules",
                            "/dns",
                            "/porelo",
                            state.toString(),
                            actual.contains("_") ? "review-1" : null,
                            null,
                            null,
                            org.fuin.porelo.wire.LimitFactors.DEFAULT)
                    .writeTo(state.resolve("sidecar.json"));
            assertThat(
                            RunningClearance.set(
                                            context,
                                            actual,
                                            "deny",
                                            false,
                                            new PrintWriter(out, true),
                                            OWNER)
                                    .outcome())
                    .as(out.toString())
                    .isEqualTo(RunningClearance.Outcome.CHANGED);
            assertThat(TaskHelpers.readFrom(state).helpers())
                    .singleElement()
                    .satisfies(
                            helper ->
                                    assertThat(helper.command())
                                            .containsSequence("--task", "review-1"));
        }
    }
}
