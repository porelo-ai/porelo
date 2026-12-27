package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link LaunchCleanup} alone: what a start that failed takes back, as the commands its fake
 * runner is given in order, the lines said and the answer, once per point the start failed at.
 */
class LaunchCleanupTest {

    private static final String CONTAINER = "porelo-p-work";

    private static final String MADE = "c0ffeec0ffee";

    private static final int FAILED = 64;

    private final FakeCommandRunner runner =
            new FakeCommandRunner()
                    .failing("container inspect", 1, "Error: no such container")
                    .answering("podman version", "5.8.1");

    private final RecordedNotices notices = new RecordedNotices();

    private final Port port = new Port();

    private LaunchCleanup cleanup(final Path dir) {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> {
                                    throw new AssertionError("a clean-up must never attach");
                                })
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        return new LaunchCleanup(context, port);
    }

    private List<String> podmanCommands() {
        return runner.lines().stream().filter(line -> line.contains("podman")).toList();
    }

    @Test
    void aStartThatFailedBeforeItsContainerExistedRemovesNothingAndSaysNothing(
            @TempDir final Path dir) {
        final LaunchCleanup cleanup = cleanup(dir);
        cleanup.begin();

        final int answer = cleanup.cleanUp(CONTAINER, FAILED, false, notices);

        assertThat(answer).as("the start's own failure").isEqualTo(FAILED);
        assertThat(podmanCommands()).as("podman is never asked to remove anything").isEmpty();
        assertThat(notices.lines).as("nothing is said").isEmpty();
        assertThat(port.forgotten).as("what the start made is gone again").containsExactly(true);
        assertThat(port.failedCleanUps).isZero();
    }

    @Test
    void aStartThatFailedAfterItsContainerWasCreatedRemovesItByTheIdItsCreateGave(
            @TempDir final Path dir) {
        final LaunchCleanup cleanup = cleanup(dir);
        cleanup.begin();
        cleanup.created(MADE);

        final int answer = cleanup.cleanUp(CONTAINER, FAILED, false, notices);

        assertThat(answer).isEqualTo(FAILED);
        assertThat(podmanCommands())
                .as("stopped, removed and asked about, by the id, in this order")
                .satisfiesExactly(
                        stop -> assertThat(stop).contains("stop").endsWith(MADE),
                        runtime -> assertThat(runtime).contains("OCIRuntime").endsWith(MADE),
                        remove -> assertThat(remove).contains("rm").endsWith(MADE),
                        asked -> assertThat(asked).contains("container inspect").endsWith(MADE));
        assertThat(notices.lines).as("it is gone, so nothing is said").isEmpty();
        assertThat(port.forgotten).containsExactly(true);
    }

    @Test
    void aStartThatFailedAfterItsHelpersStartedEndsThemAndRemovesItsContainerByItsId(
            @TempDir final Path dir) throws Exception {
        final LaunchCleanup cleanup = cleanup(dir);
        final Process helper = new ProcessBuilder("sleep", "30").start();
        try {
            cleanup.begin();
            cleanup.helperStarted(helper.toHandle());
            cleanup.created(MADE);
            assertThat(helper.isAlive()).as("the helper runs before the clean-up").isTrue();

            final int answer = cleanup.cleanUp(CONTAINER, FAILED, false, notices);

            assertThat(answer).isEqualTo(FAILED);
            assertThat(helper.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
                    .as("the helper the start started has ended")
                    .isTrue();
            assertThat(podmanCommands())
                    .as("its container went by the id its create gave")
                    .anyMatch(line -> line.contains("rm") && line.endsWith(MADE));
            assertThat(notices.lines).as("nothing survived, so nothing is said").isEmpty();
        } finally {
            helper.destroyForcibly();
        }
    }

    // Harm: what the start made is removed under a task or a helper that still uses it.
    @Test
    void aStartIsUndoneOnlyOnceItsContainerAndItsHelpersAreSeenGone(@TempDir final Path dir)
            throws Exception {
        final LaunchCleanup cleanup = cleanup(dir);
        final Process helper = new ProcessBuilder("sleep", "30").start();
        try {
            cleanup.begin();
            cleanup.created(MADE);
            cleanup.helperStarted(helper.toHandle());
            assertThat(cleanup.undone()).as("before its clean-up").isFalse();

            cleanup.cleanUp(CONTAINER, FAILED, false, notices);

            assertThat(cleanup.undone()).as("after it").isTrue();
            cleanup.helperStarted(helper.toHandle());
            assertThat(cleanup.undone()).as("with a helper started since").isFalse();
        } finally {
            helper.destroyForcibly();
        }
    }

    // Harm: the gate's repository is removed under a gate helper that still serves it.
    @Test
    void aStartWhoseHelperWasNotSeenToEndIsNotUndone(@TempDir final Path dir) {
        final LaunchCleanup cleanup = cleanup(dir);
        cleanup.begin();
        cleanup.created(MADE);
        cleanup.helperStarted(unending());

        cleanup.cleanUp(CONTAINER, FAILED, false, notices);

        assertThat(notices.lines).anyMatch(line -> line.contains("still running: a helper of"));
        assertThat(cleanup.undone()).isFalse();
    }

    /** A process no signal ends. */
    private static ProcessHandle unending() {
        return (ProcessHandle)
                java.lang.reflect.Proxy.newProxyInstance(
                        LaunchCleanupTest.class.getClassLoader(),
                        new Class<?>[] {ProcessHandle.class},
                        (proxy, method, arguments) ->
                                switch (method.getName()) {
                                    case "pid" -> Long.MAX_VALUE;
                                    case "isAlive", "destroy", "destroyForcibly" -> true;
                                    case "children", "descendants" ->
                                            java.util.stream.Stream.empty();
                                    case "parent" -> java.util.Optional.empty();
                                    case "onExit" ->
                                            new java.util.concurrent.CompletableFuture<
                                                    ProcessHandle>();
                                    case "info" -> ProcessHandle.current().info();
                                    case "equals" -> proxy == arguments[0];
                                    case "hashCode" -> 1;
                                    case "toString" -> "unending";
                                    default -> throw new AssertionError(method.getName());
                                });
    }

    @Test
    void aHelperOfATaskHandedOnOutlivesTheProcessThatStartedIt(@TempDir final Path dir)
            throws Exception {
        final LaunchCleanup cleanup = cleanup(dir);
        cleanup.begin();
        final Process helper = cleanup.startHelper(new ProcessBuilder("sleep", "30"));
        try {
            cleanup.handOver();

            cleanup.interrupted();

            assertThat(helper.isAlive()).as("the task's, no longer the start's").isTrue();
        } finally {
            helper.destroyForcibly();
        }
    }

    @Test
    void aStartThatIsInterruptedEndsItsHelpersAndStartsNoFurtherOne(@TempDir final Path dir)
            throws Exception {
        final LaunchCleanup cleanup = cleanup(dir);
        cleanup.begin();
        final Process helper = cleanup.startHelper(new ProcessBuilder("sleep", "30"));
        try {
            cleanup.interrupted();

            assertThat(helper.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
                    .as("no signal of the terminal reaches it, so the start ended it")
                    .isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> cleanup.startHelper(new ProcessBuilder("sleep", "30")))
                    .as("one started after that would be ended by nobody")
                    .isInstanceOf(java.io.IOException.class)
                    .hasMessageContaining("interrupted");
        } finally {
            helper.destroyForcibly();
        }
    }

    @Test
    void aLaunchThatEndsWithoutHandingItsTaskOnEndsItsHelpers(@TempDir final Path dir)
            throws Exception {
        final LaunchCleanup cleanup = cleanup(dir);
        cleanup.begin();
        final Process helper = cleanup.startHelper(new ProcessBuilder("sleep", "30"));
        try {
            cleanup.endUnhanded();

            assertThat(helper.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
                    .as("whatever it ended with, nobody else would end it")
                    .isTrue();
        } finally {
            helper.destroyForcibly();
        }
    }

    @Test
    void aRefusalForTheBlockRemovesNoContainerThisStartDidNotMake(@TempDir final Path dir)
            throws Exception {
        final LaunchCleanup cleanup = cleanup(dir);
        recordedRunning(dir, "0ddba110ddba");
        cleanup.begin();
        cleanup.removeOnRefusal();

        cleanup.cleanUp(CONTAINER, 69, false, notices);

        assertThat(podmanCommands())
                .as("another start's container is neither stopped nor removed")
                .noneMatch(line -> line.contains(" rm ") || line.contains(" stop "));
    }

    /** Records an id for the name, as a start does after its create, and says it runs. */
    private void recordedRunning(final Path dir, final String id) throws Exception {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        final Path state =
                new PoreloPaths(xdg, dir.resolve("bin")).tasks().containerState(CONTAINER);
        org.fuin.porelo.wire.Sidecar.recordId(java.nio.file.Files.createDirectories(state), id);
        runner.answering("container inspect", "running");
    }

    @Test
    void aStartThatFailedAfterItsHandOverIsHeldAsItWasAskedAndNothingIsRemoved(
            @TempDir final Path dir) {
        final LaunchCleanup cleanup = cleanup(dir);
        cleanup.begin();
        cleanup.created(MADE);
        cleanup.handOver();
        cleanup.handOver();
        port.keep = true;

        assertThat(cleanup.handedOver()).isTrue();
        assertThat(cleanup.keptIfHanded()).as("handed over and asked to be kept").isTrue();

        final int answer = cleanup.cleanUp(CONTAINER, FAILED, cleanup.keptIfHanded(), notices);

        assertThat(answer).isEqualTo(FAILED);
        assertThat(podmanCommands())
                .as("no recorded container is stopped or removed by the name's record")
                .noneMatch(line -> line.contains(" rm ") || line.contains(" stop "));
        assertThat(notices.lines).isEmpty();
        assertThat(port.forgotten).as("nothing of the kept task is forgotten").isEmpty();
    }

    @Test
    void aCleanUpThatThrowsIsSaidKeptAndAnswersSeventyForARunThatSucceeded(
            @TempDir final Path dir) {
        final LaunchCleanup cleanup = cleanup(dir);
        cleanup.begin();
        cleanup.created(MADE);
        runner.missing("podman");

        final int answer = cleanup.cleanUp(CONTAINER, 0, false, notices);

        assertThat(answer).as("a clean-up that failed is no success").isEqualTo(70);
        assertThat(notices.lines)
                .singleElement()
                .asString()
                .contains("cleaning up after it failed: ");
        assertThat(port.failedCleanUps).isEqualTo(1);
    }

    @Test
    void aLaunchThatNeverBeganHandsOverNothingAndKeepsNothing(@TempDir final Path dir) {
        final LaunchCleanup cleanup = cleanup(dir);

        assertThat(cleanup.handedOver()).isFalse();
        assertThat(cleanup.keptIfHanded()).isFalse();

        cleanup.handOver();

        assertThat(cleanup.handedOver()).as("a launch that never began can be handed on").isTrue();
    }

    /** What the launch keeps for the clean-up, and what the clean-up tells it. */
    // Harm: the record says that the task waits for its comments, nobody can read that, and the
    // removal deletes them unsent.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 1})
    void aTaskWhoseStartsRecordDoesNotReadIsNeitherStoppedNorRemovedAndThatIsSaid(
            final int code, @TempDir final Path dir) throws Exception {
        final LaunchCleanup cleanup = cleanup(dir);
        final org.fuin.porelo.app.kernel.TaskPaths tasks =
                new PoreloPaths(
                                new XdgPaths(
                                        dir.resolve("config"),
                                        dir.resolve("data"),
                                        dir.resolve("state"),
                                        dir.resolve("run"),
                                        dir),
                                dir.resolve("bin"))
                        .tasks();
        final Path state = tasks.containerState(CONTAINER);
        for (final Path own : List.of(tasks.taskRecord(CONTAINER), state)) {
            java.nio.file.Files.createDirectories(own);
            org.fuin.porelo.wire.Sidecar.recordId(own, "c0ffee".repeat(10) + "abcd");
            new org.fuin.porelo.wire.Sidecar(
                            org.fuin.porelo.wire.Sidecar.VERSION,
                            "p",
                            "guarded",
                            "ruleset.nft",
                            "porelo",
                            state.toString(),
                            "work",
                            null,
                            null,
                            org.fuin.porelo.wire.LimitFactors.DEFAULT,
                            org.fuin.porelo.wire.Sidecar.NETWORK)
                    .writeTo(own.resolve("sidecar.json"));
        }
        java.nio.file.Files.writeString(
                state.resolve(org.fuin.porelo.wire.TaskProfile.FILE), "no record");
        runner.answering("container inspect", "running");
        port.reading = true;

        final int answer = cleanup.cleanUp(CONTAINER, code, false, notices);

        assertThat(podmanCommands())
                .noneMatch(line -> line.contains(" stop ") || line.contains(" rm "));
        assertThat(answer).isEqualTo(code);
        assertThat(notices.lines)
                .singleElement()
                .asString()
                .contains(CONTAINER, "the record of its start does not read");
    }

    private static final class Port implements LaunchCleanup.Port {

        boolean reading;

        boolean keep;

        final List<Boolean> forgotten = new ArrayList<>();

        int failedCleanUps;

        @Override
        public boolean keep() {
            return keep;
        }

        @Override
        public boolean reads(final String container) {
            return reading;
        }

        @Override
        public boolean discarding() {
            return false;
        }

        @Override
        public @Nullable Project enrolledIn() {
            return null;
        }

        @Override
        public boolean enrolledInConversations() {
            return false;
        }

        @Override
        public void cleanUpFailed() {
            failedCleanUps++;
        }

        @Override
        public void forgotten(final boolean all) {
            forgotten.add(all);
        }

        @Override
        public void writeResumeRecord(final String container, final StartNotices notices) {}
    }
}
