package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.jspecify.annotations.Nullable;

/**
 * What the tests of the steps that make something share: an account over a temporary directory, a
 * fake podman, the clean-up a start would take back with and the flags a launch keeps for it.
 *
 * <p>A step records what it made through the same ports the launch gives it; the world's clean-up
 * is then asked to take it back, and the commands the fake runner was given, in order, say what it
 * took back.
 */
final class StepWorld {

    static final String CONTAINER = "porelo-uc-t";

    static final String MADE = "c0ffeec0ffee";

    final FakeCommandRunner runner;

    final RecordedNotices notices = new RecordedNotices();

    final PoreloContext context;

    final LaunchCleanup cleanup;

    final Flags flags = new Flags();

    /** The progress marks the start kept, as stage and state. */
    final List<String> progress = new ArrayList<>();

    final StartSteps steps = new StartSteps(step -> progress.add(step.step() + " " + step.state()));

    StepWorld(final Path dir) {
        this(
                dir,
                new FakeCommandRunner()
                        .failing("container inspect", 1, "Error: no such container"));
    }

    /** A world whose podman is the test's own. */
    StepWorld(final Path dir, final FakeCommandRunner podman) {
        runner = podman.answering("podman version", "5.8.1");
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        context =
                new PoreloContext(
                                runner,
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> {
                                    throw new AssertionError("a clean-up must never attach");
                                })
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        cleanup = new LaunchCleanup(context, flags);
        cleanup.begin();
    }

    /** The commands podman was given, in order. */
    List<String> podmanCommands() {
        return runner.lines().stream().filter(line -> line.contains("podman")).toList();
    }

    /** Takes back what the start made, as a start that failed does. */
    int takeBack() {
        return cleanup.cleanUp(CONTAINER, 64, false, notices);
    }

    /** The flags of the launch the clean-up reads, and what it tells back. */
    static final class Flags implements LaunchCleanup.Port {

        @Nullable Project enrolledIn;

        boolean enrolledInConversations;

        final List<Boolean> forgotten = new ArrayList<>();

        int failedCleanUps;

        @Override
        public boolean keep() {
            return false;
        }

        @Override
        public boolean reads(final String container) {
            return false;
        }

        @Override
        public boolean discarding() {
            return false;
        }

        @Override
        public @Nullable Project enrolledIn() {
            return enrolledIn;
        }

        @Override
        public boolean enrolledInConversations() {
            return enrolledInConversations;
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
