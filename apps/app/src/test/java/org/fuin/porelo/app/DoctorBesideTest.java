package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.runtime.CountingPodman;
import org.fuin.porelo.runtime.TestRuntimes;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Doctor's proof beside its other checks. Harm: a throwaway task or a thread left behind, a check
 * that reports the proof's own container, or a task just started named as left over.
 */
class DoctorBesideTest {

    private static final int LIMIT = 10;

    @TempDir Path dir;

    private PoreloContext context(final org.fuin.porelo.core.process.CommandRunner runner) {
        return new PoreloContext(
                        runner,
                        new PoreloPaths(
                                XdgPaths.of(
                                        name ->
                                                name.equals("XDG_RUNTIME_DIR")
                                                        ? dir.resolve("run").toString()
                                                        : null,
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(TestRuntimes.PODMAN);
    }

    @Test
    void asksEachQuestionOnceAndAPrunesListingsOnceMore() throws Exception {
        final CountingPodman runner = new CountingPodman().withImages();
        final PoreloContext context = context(runner);
        follow(context, "uc");

        new MachineReadiness(context).quick(probe -> {}, () -> {});

        assertThat(runner.asked())
                .as("the names are listed for a prune alone")
                .isEqualTo(
                        Map.of("containers", 2, "images", 2, "image", 2, "names", 1, "version", 1));
    }

    @Test
    void listsNothingWhileTheProofRuns() throws Exception {
        final CountingPodman runner = new CountingPodman().withImages();
        final PoreloContext context = context(runner);
        follow(context, "uc");
        final AtomicInteger listings = new AtomicInteger();
        final AtomicInteger commands = new AtomicInteger();

        new MachineReadiness(context)
                .quick(
                        probe -> {},
                        () -> {
                            listings.set(runner.listings());
                            commands.set(runner.lines().size());
                        });

        assertThat(listings.get()).as("listed before").isPositive();
        assertThat(runner.lines().size()).as("asked beside it").isGreaterThan(commands.get());
        assertThat(runner.listings()).as("listed beside it too").isEqualTo(listings.get());
    }

    @Test
    void theProofAsksItsOwnQuestions() {
        final CountingPodman runner = new CountingPodman().withImages();
        final DoctorCommand doctor = new DoctorCommand();
        doctor.setContext(context(runner));

        doctor.reported();

        assertThat(runner.asked())
                .as("the checks', a prune's and the proof's")
                .containsEntry("images", 3);
    }

    @Test
    void aTaskStartedAfterTheFirstListingIsNoLeftover() throws Exception {
        final String task = "porelo-uc_started";
        final CountingPodman runner = new CountingPodman().startingAfterAListing(task);
        final PoreloContext context = context(runner);
        // Long settled, as the state of a task that was resumed is.
        final Path state = Files.createDirectories(context.paths().tasks().containerState(task));
        Files.setLastModifiedTime(state, FileTime.from(Instant.now().minus(Duration.ofDays(1))));

        final List<Probe> found = new ArrayList<>();
        new MachineReadiness(context).quick(found::add, () -> {});

        assertThat(found)
                .filteredOn(probe -> "leftovers".equals(probe.name()))
                .singleElement()
                .extracting(Probe::state)
                .isEqualTo(Probe.State.OK);
    }

    @Test
    void aProofsContainerAndItsFilesChangeNoFinding() throws Exception {
        final List<Probe> without = new ArrayList<>();
        new MachineReadiness(context(new CountingPodman().withImages()))
                .quick(without::add, () -> {});
        final String proof = ContainerName.doctor(1765400000000L, 42);
        final PoreloContext context = context(new CountingPodman().withImages().running(proof));
        final Path state = Files.createDirectories(context.paths().tasks().containerState(proof));
        Files.writeString(state.resolve("sidecar.json"), "{}");
        Files.setLastModifiedTime(
                state.resolve("sidecar.json"),
                FileTime.from(Instant.now().minus(Duration.ofDays(1))));
        Files.setLastModifiedTime(state, FileTime.from(Instant.now().minus(Duration.ofDays(1))));

        final List<Probe> with = new ArrayList<>();
        new MachineReadiness(context).quick(with::add, () -> {});

        assertThat(with).isNotEmpty().isEqualTo(without);
    }

    private DoctorCommand doctor(
            final Consumer<Consumer<Probe>> beside, final Supplier<Probe> proof) {
        final DoctorCommand doctor =
                new DoctorCommand() {
                    @Override
                    void quick(final Consumer<Probe> finished, final Runnable listed) {
                        finished.accept(Probe.ok("podman", "5.7.0"));
                        listed.run();
                        beside.accept(finished);
                        finished.accept(Probe.ok("private files", "private"));
                    }

                    @Override
                    Probe proof() {
                        return proof.get();
                    }
                };
        doctor.setContext(context(new FakeCommandRunner()));
        return doctor;
    }

    private static int execute(final DoctorCommand doctor, final StringWriter out) {
        final CommandLine command = new CommandLine(doctor);
        command.setOut(new PrintWriter(out));
        command.setErr(new PrintWriter(out));
        return command.execute("--color=never");
    }

    private static void await(final CountDownLatch latch) {
        try {
            if (!latch.await(LIMIT, TimeUnit.SECONDS)) {
                throw new IllegalStateException("what the test waits for did not come");
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", ex);
        }
    }

    @Test
    void theOtherChecksGoOnWhileTheProofRuns() {
        final CountDownLatch proving = new CountDownLatch(1);
        final CountDownLatch checked = new CountDownLatch(1);
        final StringWriter out = new StringWriter();

        final int exit =
                execute(
                        doctor(
                                finished -> {
                                    await(proving);
                                    finished.accept(Probe.ok("git", "2.50"));
                                    checked.countDown();
                                },
                                () -> {
                                    proving.countDown();
                                    await(checked);
                                    return Probe.missing("network block", "reached", "look");
                                }),
                        out);

        assertThat(exit).isEqualTo(69);
        assertThat(out.toString())
                .containsSubsequence(
                        "podman              5.7.0",
                        "git                 2.50",
                        "network block       proving: starting a throwaway task",
                        "network block       MISSING - reached");
    }

    @Test
    void aProofThatThrowsFailsTheReportAsBefore() {
        final StringWriter out = new StringWriter();

        final int exit =
                execute(
                        doctor(
                                finished -> {},
                                () -> {
                                    throw new IllegalStateException("the proof broke");
                                }),
                        out);

        assertThat(exit).isEqualTo(1);
        assertThat(out.toString())
                .contains(
                        "network block       proving:",
                        "java.lang.IllegalStateException: the proof broke")
                .doesNotContain("daemon dumpable");
    }

    /** A real proof over a recording runtime, one call of it held under way. */
    private final class Held {

        private final RecordingRuntime runtime = new RecordingRuntime();

        private final String call;

        private final CountDownLatch begun = new CountDownLatch(1);

        private final CountDownLatch letGo = new CountDownLatch(1);

        private final CountDownLatch interrupted = new CountDownLatch(1);

        Held(final String call) {
            this.call = call;
        }

        private Probe proof() {
            runtime.state().images.put("porelo/uc", new RecordingRuntime.Image("porelo/uc", "1"));
            runtime.state()
                    .during
                    .put(
                            call,
                            () -> {
                                begun.countDown();
                                try {
                                    if (!letGo.await(LIMIT, TimeUnit.SECONDS)) {
                                        throw new IllegalStateException(call + " was not let go");
                                    }
                                } catch (final InterruptedException ex) {
                                    interrupted.countDown();
                                    throw new IllegalStateException(call + " was cut short", ex);
                                }
                            });
            runtime.state().probing =
                    () -> {
                        if (Thread.currentThread().isInterrupted()) {
                            throw new IllegalStateException("interrupted");
                        }
                        return new ProbeResult.Holds();
                    };
            return new NetworkBlockProof(
                            context(
                                            command -> {
                                                throw new AssertionError("no command runs here");
                                            })
                                    .withRuntimes(settings -> runtime)
                                    .withEnforcement(
                                            org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared
                                                    ::of),
                            Clock.systemUTC(),
                            new NetworkBlockProof.ShutdownHooks() {
                                @Override
                                public void add(final Thread hook) {}

                                @Override
                                public void remove(final Thread hook) {}
                            },
                            42)
                    .probe();
        }

        /** Gives an interrupt the time to arrive while the call is held, then lets it go. */
        private void letGoUncut() throws InterruptedException {
            assertThat(interrupted.await(500, TimeUnit.MILLISECONDS))
                    .as(call + " was cut short")
                    .isFalse();
            letGo.countDown();
        }

        private void leftNothing() throws Exception {
            assertThat(interrupted.getCount()).as(call + " was cut short").isOne();
            assertThat(runtime.state().asked)
                    .anyMatch(line -> line.startsWith("create "))
                    .anyMatch(line -> line.startsWith("forceRemove "));
            assertThat(runtime.state().tasks).as("containers left").isEmpty();
            try (Stream<Path> files = Files.walk(dir)) {
                assertThat(files.map(file -> file.getFileName().toString()))
                        .as("files left")
                        .noneMatch(ContainerName::isDoctor);
            }
        }
    }

    /** Waits until a thread waits for another one to end, as doctor does for its proof. */
    private static void joining(final Thread thread) throws InterruptedException {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(LIMIT);
        while (thread.getState() != Thread.State.WAITING) {
            assertThat(System.nanoTime()).as("doctor waits for its proof").isLessThan(deadline);
            Thread.sleep(5);
        }
    }

    @Test
    void aCheckThatThrowsWaitsForACreateUnderWayAndItsRemoval() throws Exception {
        final Held held = new Held("create");
        final StringWriter out = new StringWriter();
        final AtomicReference<Integer> exit = new AtomicReference<>();
        final Thread running =
                Thread.ofPlatform()
                        .start(
                                () ->
                                        exit.set(
                                                execute(
                                                        doctor(
                                                                finished -> {
                                                                    await(held.begun);
                                                                    throw new IllegalStateException(
                                                                            "the check broke");
                                                                },
                                                                held::proof),
                                                        out)));
        await(held.begun);
        joining(running);
        held.letGoUncut();
        running.join(Duration.ofSeconds(LIMIT));

        assertThat(exit).hasValue(1);
        assertThat(out.toString()).contains("the check broke").doesNotContain("proving:");
        held.leftNothing();
    }

    @Test
    void anInterruptEndsTheProofOnlyAfterItsCreateAndRemoval() throws Exception {
        final Held held = new Held("create");
        final StringWriter out = new StringWriter();
        final AtomicBoolean kept = new AtomicBoolean();
        final Thread running =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    execute(doctor(finished -> {}, held::proof), out);
                                    kept.set(Thread.currentThread().isInterrupted());
                                });
        await(held.begun);
        joining(running);
        running.interrupt();
        held.letGoUncut();
        running.join(Duration.ofSeconds(LIMIT));

        assertThat(running.isAlive()).as("doctor ended").isFalse();
        assertThat(kept).as("the interrupt is kept for the caller").isTrue();
        assertThat(out.toString())
                .contains(
                        "network block       UNKNOWN - the probe of a throwaway task was"
                                + " interrupted");
        held.leftNothing();
    }

    @Test
    void anInterruptInTheMiddleOfARemovalDoesNotCutItShort() throws Exception {
        final Held held = new Held("forceRemove");
        final StringWriter out = new StringWriter();
        final Thread running =
                Thread.ofPlatform().start(() -> execute(doctor(finished -> {}, held::proof), out));
        await(held.begun);
        joining(running);
        running.interrupt();
        held.letGoUncut();
        running.join(Duration.ofSeconds(LIMIT));

        assertThat(running.isAlive()).as("doctor ended").isFalse();
        assertThat(out.toString())
                .contains("network block       proving:")
                .doesNotContain("network block       DEGRADED", "network block       UNKNOWN");
        held.leftNothing();
    }

    @Test
    void aLineThatTheProofLogsIsNoFailureOfTheSameReport() throws Exception {
        for (final String form : List.of("--color=never", "--json")) {
            final StringWriter out = new StringWriter();
            final DoctorCommand doctor =
                    doctor(
                            finished -> {},
                            () -> {
                                try {
                                    final Path kept =
                                            context(new FakeCommandRunner()).paths().failureLog();
                                    Files.createDirectories(kept.getParent());
                                    Files.writeString(kept, "marker\n");
                                } catch (final java.io.IOException ex) {
                                    throw new java.io.UncheckedIOException(ex);
                                }
                                return Probe.ok("network block", "held");
                            });
            final CommandLine command = new CommandLine(doctor);
            command.setOut(new PrintWriter(out));
            command.execute(form);
            final Path kept = context(new FakeCommandRunner()).paths().failureLog();

            assertThat(kept).as("logged by the proof").exists();
            assertThat(out.toString())
                    .contains("held")
                    .doesNotContain("a command failed unexpectedly");
            Files.delete(kept);
        }
    }

    private void follow(final PoreloContext context, final String name) throws Exception {
        final Path file = Files.createDirectories(dir.resolve("hand")).resolve("project.yml");
        Files.writeString(file, "project: " + name + "\nimage:\n  from: \"ubuntu:24.04\"\n");
        Files.writeString(
                Files.createDirectories(context.paths().projects().projectRegistry()).resolve(name),
                file + "\n");
    }
}
