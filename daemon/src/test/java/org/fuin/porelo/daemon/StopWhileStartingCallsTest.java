package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.BranchReviewsRig;
import org.fuin.porelo.app.gate.HeldRuns;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.WorkOrigin;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartReviewAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartReviewRequest;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.gate.review.Pinned;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.Run;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/** {@code Stop} of a task whose {@code Start} or {@code StartReview} the daemon still answers. */
@ExtendWith(WatcherStandIn.class)
@Timeout(120)
class StopWhileStartingCallsTest {

    private static final String PROJECT = "uc";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    /** Open once the task's container is up and its helpers run. */
    private final CountDownLatch preparing = new CountDownLatch(1);

    private PoreloContext context;

    @BeforeEach
    void aMachineWhoseStartIsSlow() throws IOException {
        context = hooked(dir);
        projectFile(dir);
        runtime.state().version = "5.8.1";
        runtime.state().probing =
                () -> {
                    preparing.countDown();
                    try {
                        new CountDownLatch(1).await();
                    } catch (final InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new CalledOff(ex);
                    }
                    return new ProbeResult.Holds();
                };
    }

    // Harm: the window's Stop is refused with "choose another task name" while a task starts.
    @Test
    void stopEndsAStartThatIsStillAnswered() throws Exception {
        stoppedWhile(
                "porelo-uc_t1",
                socket -> {
                    final Map<String, Object> reply = started(socket, "t1");
                    assertThat(reply)
                            .containsEntry("exitCode", 70L)
                            .containsEntry("reason", "start_failed");
                    assertThat(String.valueOf(reply.get("output")))
                            .contains("t1 was stopped while it was being started");
                    return null;
                });
    }

    // Harm: the same for a review, whose pull request then counts as being reviewed for good.
    @Test
    void stopEndsAReviewThatIsStillBeingStarted() throws Exception {
        final BranchReviewsRig rig = new BranchReviewsRig();
        rig.names.add("review-7");
        final List<StartReviewAnswer> told = new ArrayList<>();
        stoppedWhile(
                "porelo-uc_review-7-2",
                socket -> {
                    review(rig, told, socket);
                    return null;
                });
        assertThat(told).hasSize(1);
        assertThat(told.getFirst().task()).isEqualTo("review-7-2");
        assertThat(told.getFirst().start().reason()).isEqualTo("start_failed");
        assertThat(String.valueOf(told.getFirst().start().output()))
                .contains("review-7-2 was stopped while it was being started");
    }

    // Harm: the review somebody started anew counts as over, and what it submits is refused.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void stopEndsTheReviewRunOfTheStartItCalledOffAndNoLaterOne(final boolean laterRun)
            throws Exception {
        final String container = "porelo-uc_t1";
        final HeldRuns runs = new HeldRuns();
        final String head = "a".repeat(40);
        final Pinned pinned =
                new Pinned(new Push(PROJECT, PROJECT, "main", head, head, "0123456789ab"), null);
        final Run first = new Run("place", pinned, 1);
        final Run second = new Run("place", pinned, 2);
        final TaskReservations reservations = new TaskReservations(context);
        final CountDownLatch held = new CountDownLatch(1);
        final CountDownLatch answered = new CountDownLatch(1);
        final FutureTask<Void> starts =
                new FutureTask<>(
                        () -> {
                            final var lease = reservations.start(PROJECT, "t1", container);
                            runs.begin(container, first);
                            held.countDown();
                            try {
                                new CountDownLatch(1).await();
                            } catch (final InterruptedException ex) {
                                lease.settle();
                            }
                            // The stop awaits the first start's end, and then this lock.
                            final var later =
                                    reservations.locked(
                                            () -> {
                                                lease.close();
                                                final var taken =
                                                        reservations.start(
                                                                PROJECT, "t1", container);
                                                if (laterRun) {
                                                    runs.begin(container, second);
                                                }
                                                return taken;
                                            });
                            answered.await(60, TimeUnit.SECONDS);
                            later.close();
                            return null;
                        });
        Thread.ofPlatform().start(starts);
        assertThat(held.await(60, TimeUnit.SECONDS)).isTrue();

        final var answer =
                TaskLifecycleMethods.stop(
                        new TaskControl(context), ReviewParts.of(context, runs), container);
        answered.countDown();

        starts.get(60, TimeUnit.SECONDS);
        assertThat(answer.outcome()).isEqualTo("STOPPED");
        assertThat(runs.of(container))
                .isEqualTo(laterRun ? java.util.Optional.of(second) : java.util.Optional.empty());
    }

    /** Stops the task over the socket while the work given has it started, and awaits both. */
    private void stoppedWhile(final String container, final Starting starting) throws Exception {
        final Path socket = dir.resolve("porelod.sock");
        try (DaemonSocket server = PoreloDaemon.serving(context, socket)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(socket)) {
                final FutureTask<Void> start = new FutureTask<>(() -> starting.start(socket));
                Thread.ofVirtual().start(start);
                assertThat(preparing.await(60, TimeUnit.SECONDS)).isTrue();

                final Map<String, Object> stopped = client.call("Stop", Map.of("task", container));

                assertThat(stopped)
                        .containsEntry("outcome", "STOPPED")
                        .containsEntry("surviving", List.of());
                start.get(60, TimeUnit.SECONDS);
                assertThat(runtime.state().tasks.values()).noneMatch(task -> task.running);
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    /** What has the task started, until its answer is there. */
    @FunctionalInterface
    private interface Starting {
        Void start(Path socket) throws Exception;
    }

    private static Map<String, Object> started(final Path socket, final String task)
            throws Exception {
        try (DaemonClient client = new DaemonClient(socket)) {
            return client.call(
                    "Start",
                    Map.of(
                            "project",
                            PROJECT,
                            "task",
                            task,
                            "repository",
                            PROJECT,
                            "noGate",
                            true,
                            "noAgent",
                            true));
        }
    }

    /** Starts a review whose task the daemon starts, at no pull request: no forge is there. */
    private static void review(
            final BranchReviewsRig rig, final List<StartReviewAnswer> told, final Path socket)
            throws IOException {
        final CheckoutReviewMethods reviews =
                new CheckoutReviewMethods(
                        new CheckoutReviewMethods.Parts(
                                rig.reviews(),
                                () -> List.of("agent-a"),
                                () -> {},
                                top -> {},
                                (top, pullRequest, rights) ->
                                        new WorkOrigin.Choice(PROJECT, PROJECT, "added"),
                                (request, settled, answers, caller) ->
                                        answers.last(
                                                answer(() -> started(socket, request.task())))));
        reviews.start(
                ContractCalls.call(
                        new Caller.Owner("person"),
                        StartReviewRequest::read,
                        Map.of("checkout", "/shop", "url", BranchReviewsRig.SHOP + "/pull/7")),
                new Answers<>() {
                    @Override
                    public boolean streaming() {
                        return false;
                    }

                    @Override
                    public void more(final StartReviewAnswer answer) {
                        told.add(answer);
                    }

                    @Override
                    public void last(final StartReviewAnswer answer) {
                        told.add(answer);
                    }

                    @Override
                    public boolean open() {
                        return true;
                    }
                });
    }

    private static StartAnswer answer(final Callable<Map<String, Object>> start) {
        try {
            return StartAnswer.read(start.call()).orThrow();
        } catch (final Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private PoreloContext hooked(final Path dir) throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(settings -> runtime)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        Files.createDirectories(dir.resolve("bin"));
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = dir.resolve("bin").resolve(name);
            Files.writeString(binary, "#!/bin/sh\n");
            binary.toFile().setExecutable(true);
        }
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
        return context;
    }

    private static void projectFile(final Path dir) throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """);
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(
                dir.resolve("data/porelo/projects").resolve(PROJECT), file.toAbsolutePath() + "\n");
    }
}
