package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.shield.recording.RecordingEnforcement;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Doctor's proof of the network block over a recording runtime: a throwaway task is made, probed
 * and removed with its files whether the probe held, reached something, showed nothing or was
 * interrupted, and its answer is told in the finding form of every other check.
 */
class NetworkBlockProofTest {

    /** The time every proof here is made at. */
    private static final long NOW = 1765400000000L;

    private static final long PID = 4242L;

    private static final String CONTAINER = ContainerName.doctor(NOW, PID);

    private static final String IMAGE = "porelo/uc";

    @TempDir Path dir;

    private final RecordingRuntime runtime = new RecordingRuntime();

    /** The hooks registered for an ended process, and those taken back, in order. */
    private final List<Thread> added = new ArrayList<>();

    private final List<Thread> removed = new ArrayList<>();

    private final NetworkBlockProof.ShutdownHooks hooks =
            new NetworkBlockProof.ShutdownHooks() {
                @Override
                public void add(final Thread hook) {
                    added.add(hook);
                }

                @Override
                public void remove(final Thread hook) {
                    removed.add(hook);
                }
            };

    private PoreloContext context;

    @BeforeEach
    void machine() {
        context =
                new PoreloContext(
                                command -> {
                                    throw new AssertionError("no command runs here");
                                },
                                new PoreloPaths(
                                        XdgPaths.of(
                                                name ->
                                                        "XDG_RUNTIME_DIR".equals(name)
                                                                ? dir.resolve("run").toString()
                                                                : null,
                                                dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> runtime);
        // No network namespace is there to list; the rules loaded are the ones prepared.
        context = RulesLoadedAsPrepared.on(context);
        runtime.state().images.put(IMAGE, new RecordingRuntime.Image(IMAGE, "sha256:1"));
    }

    @Test
    void aBlockThatHeldIsOkAndTheThrowawayTaskIsGone() {
        final Probe found = proof().probe();

        assertThat(found.name()).isEqualTo("network block");
        assertThat(found.state()).isEqualTo(Probe.State.OK);
        assertThat(found.detail()).contains(IMAGE);
        assertMadeProbedAndRemoved();
    }

    @Test
    void rulesThatAreNotPorelosAreSaidAndTheProbeDoesNotRun() {
        final RecordingEnforcement loaded = new RecordingEnforcement(dir.resolve("states"));
        loaded.differences = List.of("not decided: udp dport 53 accept");
        context = context.withEnforcement(any -> loaded);

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.MISSING);
        assertThat(found.detail()).contains("not decided: udp dport 53 accept");
        assertThat(loaded.calls)
                .contains("verify " + CONTAINER)
                .doesNotContain("probe " + CONTAINER);
        assertThat(runtime.state().tasks).as("no container is left").doesNotContainKey(CONTAINER);
    }

    @Test
    void aProbeThatReachedSomethingIsMissingAndTheThrowawayTaskIsGone() {
        runtime.state().probe = new ProbeResult.Open("169.254.1.2:41234");

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.MISSING);
        assertThat(found.detail()).contains("169.254.1.2:41234", "does not hold");
        assertMadeProbedAndRemoved();
    }

    @Test
    void aProbeThatShowedNothingIsUnknownAndTheThrowawayTaskIsGone() {
        runtime.state().probe = new ProbeResult.Unreadable("the probe did not end within 6 s");

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.UNKNOWN);
        assertThat(found.detail()).contains("did not end within 6 s");
        assertMadeProbedAndRemoved();
    }

    @Test
    void anInterruptedProbeStillRemovesTheThrowawayTaskAndKeepsTheInterrupt() {
        runtime.state().probing =
                () -> {
                    Thread.currentThread().interrupt();
                    throw new ContainerException("Interrupted while running the probe");
                };
        try {
            final Probe found = proof().probe();

            assertThat(found.state()).isEqualTo(Probe.State.UNKNOWN);
            assertThat(found.detail()).contains("interrupted");
            assertMadeProbedAndRemoved();
            assertThat(Thread.currentThread().isInterrupted()).as("kept for after").isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aMachineThatAnswersAnotherAddressIsMissingAndMakesNoThrowawayTask() {
        // Harm: doctor calls a machine ready whose every start is refused.
        runtime.state().hostAddress = "10.1.0.194";

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.MISSING);
        assertThat(found.detail()).contains("10.1.0.194", "169.254.1.2");
        assertThat(found.action()).contains("passt");
        assertThat(runtime.state().asked).noneMatch(line -> line.startsWith("create "));
    }

    @Test
    void aMachineWithoutATaskImageMakesNothingAndSaysWhatToDo() {
        runtime.state().images.clear();

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.UNKNOWN);
        assertThat(found.action()).contains("start a task once");
        assertThat(runtime.state().asked).noneMatch(line -> line.startsWith("create "));
    }

    @Test
    void aRuntimeWithoutImagesOrAHostLeavesTheProofOutAndSaysWhichRole() {
        final org.fuin.porelo.runtime.recording.BareRuntime bare =
                new org.fuin.porelo.runtime.recording.BareRuntime();
        final PoreloContext without = context.withRuntimes(settings -> bare);

        final Probe found =
                new NetworkBlockProof(
                                without,
                                Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC),
                                hooks,
                                PID)
                        .probe();

        assertThat(found.state()).isEqualTo(Probe.State.UNKNOWN);
        assertThat(found.detail())
                .isEqualTo(
                        "left out: this machine's container runtime has no image and host roles,"
                                + " so no throwaway task could be made to probe");
        assertThat(bare.state().asked).as("nothing made").isEmpty();
        assertThat(added).as("no removal registered").isEmpty();
    }

    @Test
    void aRuntimeWithImagesButNoHostLeavesTheProofOutAndNamesTheHostRole() {
        final org.fuin.porelo.runtime.recording.LackingRuntime lacking =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutHost();
        lacking.state()
                .images
                .put(
                        "porelo/demo",
                        new org.fuin.porelo.runtime.recording.RecordingRuntime.Image(
                                "porelo/demo", "built-here"));
        final PoreloContext without = context.withRuntimes(settings -> lacking);

        final Probe found =
                new NetworkBlockProof(
                                without,
                                Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC),
                                hooks,
                                PID)
                        .probe();

        assertThat(found.state()).isEqualTo(Probe.State.UNKNOWN);
        assertThat(found.detail())
                .isEqualTo(
                        "left out: this machine's container runtime has no host role, so no"
                                + " throwaway task could be made to probe");
        assertThat(lacking.state().asked)
                .as("nothing made")
                .noneMatch(line -> line.startsWith("create "));
        assertThat(added).as("no removal registered").isEmpty();
    }

    @Test
    void theThrowawayTaskGetsTheRulesetAndSidecarATaskGets() {
        runtime.state().probing =
                () -> {
                    final Path state = context.paths().tasks().containerState(CONTAINER);
                    assertThat(state.resolve("ruleset.nft")).isRegularFile();
                    assertThat(state.resolve("sidecar.json")).isRegularFile();
                    try {
                        assertThat(Files.readString(state.resolve("ruleset.nft")))
                                .contains("169.254.1.2");
                    } catch (java.io.IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                    return new ProbeResult.Holds();
                };

        assertThat(proof().probe().state()).isEqualTo(Probe.State.OK);
    }

    private NetworkBlockProof proof() {
        return proof(PID);
    }

    private NetworkBlockProof proof(final long pid) {
        return new NetworkBlockProof(
                context, Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC), hooks, pid);
    }

    private Path state(final String container) {
        return context.paths().tasks().containerState(container);
    }

    @Test
    void aCreateThatFailsIsUnknownAndRemovesNoContainer() {
        runtime.state().refusing.put("create", "the image is gone");

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.UNKNOWN);
        assertThat(found.detail()).contains("the image is gone").doesNotContain("is left");
        assertThat(runtime.state().asked)
                .as("nothing was made, so nothing is removed")
                .noneMatch(line -> line.startsWith("forceRemove "));
        assertThat(state(CONTAINER)).as("its files are gone").doesNotExist();
    }

    @Test
    void anIdThatCouldNotBeRecordedRemovesTheContainerByThatId() throws IOException {
        // The id's file cannot be written where a directory stands.
        Files.createDirectories(state(CONTAINER).resolve("." + Sidecar.RECORDED_ID + ".tmp/x"));

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.UNKNOWN);
        final String id =
                runtime.state().asked.stream()
                        .filter(line -> line.startsWith("forceRemove "))
                        .findFirst()
                        .orElseThrow()
                        .substring("forceRemove ".length());
        assertThat(id).as("the id the runtime gave").isNotEqualTo(CONTAINER).hasSize(64);
        assertThat(runtime.state().tasks).doesNotContainKey(CONTAINER);
        assertThat(state(CONTAINER)).doesNotExist();
    }

    @Test
    void aStartThatIsRefusedIsUnknownAndTheThrowawayTaskIsGone() {
        runtime.state().refusing.put("start", "no hooks are registered");

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.UNKNOWN);
        assertThat(found.detail()).contains("no hooks are registered").doesNotContain("is left");
        assertThat(runtime.state().asked)
                .containsSubsequence("create " + CONTAINER, "forceRemove " + CONTAINER);
        assertThat(runtime.state().tasks).doesNotContainKey(CONTAINER);
        assertThat(state(CONTAINER)).doesNotExist();
    }

    @Test
    void aRemovalThatIsRefusedIsDegradedAndKeepsTheFiles() {
        runtime.state().refusing.put("forceRemove", "the container is in use");

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.DEGRADED);
        assertThat(found.detail())
                .contains("held in a throwaway task")
                .contains(CONTAINER + " is left: the container is in use");
        assertThat(found.action()).contains("podman rm -f " + CONTAINER);
        assertThat(state(CONTAINER).resolve("sidecar.json"))
                .as("its files are kept, since they say what it was")
                .isRegularFile();
    }

    @Test
    void theProofReturnsOnlyAfterEveryRecordedHelperHasEnded() throws Exception {
        final List<Process> helpers = new ArrayList<>();
        try {
            final Process reader = new ProcessBuilder("sleep", "300").start();
            helpers.add(reader);
            final Process resolver = new ProcessBuilder("sleep", "300").start();
            helpers.add(resolver);
            Files.createDirectories(state(CONTAINER));
            HelperPid.record(state(CONTAINER).resolve("reader.pid"), reader.toHandle());
            HelperPid.record(state(CONTAINER).resolve("port-relay.pid"), resolver.toHandle());

            final Probe found = proof().probe();

            assertThat(reader.isAlive()).as("the throwaway task's reader is gone").isFalse();
            assertThat(resolver.isAlive()).as("the throwaway task's resolver is gone").isFalse();
            assertThat(found.state()).isEqualTo(Probe.State.OK);
            assertThat(state(CONTAINER)).doesNotExist();
        } finally {
            helpers.forEach(Process::destroyForcibly);
            for (final Process helper : helpers) {
                assertThat(helper.waitFor(5, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aHelperThatRefusesToEndIsNamedWithItsPidAfterTheScaledGrace(final boolean shutdown)
            throws IOException {
        context = context.withLimits(LimitFactors.parse("machines=0.1,polling=0.1"));
        final Path record = state(CONTAINER).resolve("reader.pid");
        Files.createDirectories(record.getParent());
        Files.writeString(record, "a verified helper's record");
        final Path resolverRecord = state(CONTAINER).resolve("port-relay.pid");
        Files.writeString(resolverRecord, "another verified helper's record");
        final EndRefused helper = new EndRefused(record, 9876L);
        final EndRefused resolver = new EndRefused(resolverRecord, 9877L);
        final NetworkBlockProof proof =
                new NetworkBlockProof(
                        context,
                        Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC),
                        hooks,
                        PID,
                        file -> {
                            assertThat(runtime.state().tasks)
                                    .as("helper handles are captured before container removal")
                                    .containsKey(CONTAINER);
                            assertThat(file).isRegularFile();
                            if (file.equals(record)) {
                                return Optional.of(helper);
                            }
                            if (file.equals(resolverRecord)) {
                                return Optional.of(resolver);
                            }
                            return HelperPid.verified(file);
                        });
        if (shutdown) {
            runtime.state().probing =
                    () -> {
                        added.getFirst().run();
                        return new ProbeResult.Holds();
                    };
        }

        final Probe found = proof.probe();

        assertThat(found.state()).isEqualTo(Probe.State.DEGRADED);
        assertThat(found.detail())
                .contains("helper reader of the throwaway task still runs")
                .contains("helper port-relay of the throwaway task still runs");
        assertThat(found.action())
                .contains("stop it by its pid " + helper.pid())
                .contains("stop it by its pid " + resolver.pid());
        for (final EndRefused refused : List.of(helper, resolver)) {
            assertThat(refused.asked).as("asked to end through its handle").isTrue();
            assertThat(refused.killed)
                    .as("killed through that same handle after the grace")
                    .isTrue();
            assertThat(refused.grace).isGreaterThanOrEqualTo(Duration.ofMillis(500));
            assertThat(refused.grace).isLessThan(Duration.ofSeconds(4));
        }
        assertThat(runtime.state().tasks).doesNotContainKey(CONTAINER);
        assertThat(record).as("a failed cleanup keeps its records").isRegularFile();
    }

    /**
     * A record whose pid runs with another start time, or with none recorded, may be a helper that
     * still runs, or a process that took its pid since: it is named with that pid and the state is
     * kept, and the process is never signalled.
     */
    @ParameterizedTest
    @ValueSource(strings = {"%d 1", "%d"})
    void aRecordWhosePidRunsUnverifiedIsNamedAndItsProcessNeverSignalled(final String record)
            throws Exception {
        final Process unrelated = new ProcessBuilder("sleep", "300").start();
        try {
            Files.createDirectories(state(CONTAINER));
            final Path file = state(CONTAINER).resolve("reader.pid");
            Files.writeString(file, record.formatted(unrelated.pid()));

            final Probe found = proof().probe();

            assertThat(found.state()).isEqualTo(Probe.State.DEGRADED);
            assertThat(found.detail())
                    .contains("held in a throwaway task")
                    .contains("record reader.pid could not be verified; its helper may still run");
            assertThat(found.action()).contains("check pid " + unrelated.pid() + " and stop it");
            assertThat(unrelated.isAlive()).as("an unverified pid is never signalled").isTrue();
            assertThat(runtime.state().tasks).doesNotContainKey(CONTAINER);
            assertThat(file).as("the state is kept while its helper may run").isRegularFile();
        } finally {
            unrelated.destroyForcibly();
            assertThat(unrelated.waitFor(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    /** A record that cannot be read or parsed names no pid, so its file is named instead. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aRecordThatCannotBeReadOrParsedIsNamedAndTheStateKept(final boolean readable)
            throws IOException {
        final Path file = state(CONTAINER).resolve("reader.pid");
        if (readable) {
            Files.createDirectories(state(CONTAINER));
            Files.writeString(file, "not a helper's record");
        } else {
            // A directory where the record stands: listed as one, read as none.
            Files.createDirectories(file);
        }

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.DEGRADED);
        assertThat(found.detail())
                .contains("record reader.pid could not be verified; its helper may still run");
        assertThat(found.action()).contains("check " + file + " and stop its helper");
        assertThat(runtime.state().tasks).doesNotContainKey(CONTAINER);
        assertThat(file).as("the state is kept").exists();
    }

    @Test
    void aRecordWhosePidIsGoneIsQuietAndTheStateRemoved() throws Exception {
        final Process ended = new ProcessBuilder("echo", "marker").start();
        assertThat(ended.waitFor(5, TimeUnit.SECONDS)).isTrue();
        Files.createDirectories(state(CONTAINER));
        Files.writeString(state(CONTAINER).resolve("reader.pid"), ended.pid() + " 1");

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.OK);
        assertThat(state(CONTAINER)).doesNotExist();
    }

    @Test
    void aRefusedRemovalStillEndsTheRecordedHelpersBeforeItAnswers() throws Exception {
        runtime.state().refusing.put("forceRemove", "the container is in use");
        final Process reader = new ProcessBuilder("sleep", "300").start();
        try {
            Files.createDirectories(state(CONTAINER));
            HelperPid.record(state(CONTAINER).resolve("reader.pid"), reader.toHandle());

            final Probe found = proof().probe();

            assertThat(reader.isAlive()).as("the throwaway task's reader is gone").isFalse();
            assertThat(found.state()).isEqualTo(Probe.State.DEGRADED);
            assertThat(found.detail())
                    .contains(CONTAINER + " is left: the container is in use")
                    .doesNotContain("still runs");
            assertThat(found.action()).contains("podman rm -f " + CONTAINER);
            assertThat(state(CONTAINER).resolve("sidecar.json")).isRegularFile();
        } finally {
            reader.destroyForcibly();
            assertThat(reader.waitFor(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    /** A verified helper whose handle refuses both signals; no real process is signalled. */
    private static final class EndRefused implements ProcessHandle {

        private final Path record;

        private final long processId;

        private boolean asked;

        private boolean killed;

        private long askedAt;

        private Duration grace = Duration.ZERO;

        EndRefused(final Path record, final long processId) {
            this.record = record;
            this.processId = processId;
        }

        @Override
        public long pid() {
            return processId;
        }

        @Override
        public Optional<ProcessHandle> parent() {
            return Optional.empty();
        }

        @Override
        public Stream<ProcessHandle> children() {
            return Stream.empty();
        }

        @Override
        public Stream<ProcessHandle> descendants() {
            return Stream.empty();
        }

        @Override
        public Info info() {
            throw new AssertionError("the handle is already verified");
        }

        @Override
        public CompletableFuture<ProcessHandle> onExit() {
            return CompletableFuture.failedFuture(new IllegalStateException("still running"));
        }

        @Override
        public boolean supportsNormalTermination() {
            return true;
        }

        @Override
        public boolean destroy() {
            assertThat(record).as("state is kept until the helper ends").isRegularFile();
            asked = true;
            askedAt = System.nanoTime();
            return false;
        }

        @Override
        public boolean destroyForcibly() {
            assertThat(record).as("state is kept through the grace").isRegularFile();
            killed = true;
            grace = Duration.ofNanos(System.nanoTime() - askedAt);
            return false;
        }

        @Override
        public boolean isAlive() {
            return true;
        }

        @Override
        public int compareTo(final ProcessHandle other) {
            return Long.compare(pid(), other.pid());
        }
    }

    @Test
    void aThrowawayTaskAnEndedDoctorLeftIsRemovedByTheNextOneAndARunningOnesIsKept()
            throws IOException {
        final long longAgo = NOW - NetworkBlockProof.DEADLINE.toMillis() - 1;
        final String stale = ContainerName.doctor(longAgo, 7L);
        final String orphan = ContainerName.doctor(longAgo, 8L);
        final String running = ContainerName.doctor(NOW - 1_000L, 9L);
        for (final String name : List.of(stale, running)) {
            runtime.state().tasks.put(name, new RecordingRuntime.Task(name, "f".repeat(64)));
        }
        for (final String name : List.of(stale, orphan, running)) {
            Files.createDirectories(state(name));
            Files.writeString(state(name).resolve("sidecar.json"), "{}");
        }

        assertThat(proof().probe().state()).isEqualTo(Probe.State.OK);

        assertThat(runtime.state().asked).contains("forceRemove " + stale);
        assertThat(runtime.state().tasks).doesNotContainKey(stale).containsKey(running);
        assertThat(state(stale)).doesNotExist();
        assertThat(state(orphan)).as("files with no container left").doesNotExist();
        assertThat(state(running)).as("a doctor beside this one keeps its own").exists();
    }

    @Test
    void theRemovalIsRegisteredForAnEndedProcessAndTakenBackAtTheEnd() {
        runtime.state().probing =
                () -> {
                    assertThat(added).as("registered before the probe").hasSize(1);
                    assertThat(removed).as("not yet taken back").isEmpty();
                    // The process is ended here: the hook removes the throwaway task.
                    added.get(0).run();
                    assertThat(runtime.state().tasks).doesNotContainKey(CONTAINER);
                    return new ProbeResult.Holds();
                };

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.OK);
        assertThat(removed).as("taken back at the end").containsExactlyElementsOf(added);
        assertThat(runtime.state().asked.stream().filter(line -> line.startsWith("forceRemove ")))
                .as("removed once")
                .containsExactly("forceRemove " + CONTAINER);
        assertThat(state(CONTAINER)).doesNotExist();
    }

    @Test
    void ofTwoImagesTheOneBuiltLastIsProbed() {
        runtime.state().images.clear();
        final RecordingRuntime.Image older = new RecordingRuntime.Image("porelo/a", "sha256:a");
        older.built = "2026-01-01T00:00:00Z";
        final RecordingRuntime.Image newer = new RecordingRuntime.Image("porelo/z", "sha256:z");
        newer.built = "2026-06-01T00:00:00Z";
        runtime.state().images.put(newer.name, newer);
        runtime.state().images.put(older.name, older);

        final Probe found = proof().probe();

        assertThat(found.detail()).contains("porelo/z");
        assertThat(runtime.state().described)
                .singleElement()
                .extracting(d -> d.image())
                .isEqualTo("porelo/z");
    }

    @Test
    void theThrowawayTaskGetsTheLimitsATaskGetsByDefault() {
        proof().probe();

        final Limits limits = Limits.defaults();
        assertThat(runtime.state().described)
                .singleElement()
                .satisfies(
                        described -> {
                            assertThat(described.memory()).isEqualTo(limits.memory());
                            assertThat(described.cpus()).isEqualTo(limits.cpus());
                            assertThat(described.pids()).isEqualTo(limits.pids());
                        });
    }

    // Harm: doctor calls a block shown under gVisor that it only looked at under the standard one.
    @Test
    void theGvisorProofRunsItsThrowawayTaskUnderGvisor() {
        runtime.state().probing =
                () -> {
                    assertThat(state(CONTAINER).resolve("sidecar.json"))
                            .content()
                            .contains("\"offline\"");
                    return new ProbeResult.Holds();
                };
        assertThat(proof().probe(TaskRuntime.GVISOR).state()).isEqualTo(Probe.State.OK);

        assertThat(runtime.state().probed.proxied()).as("an offline task has no proxy").isFalse();

        assertThat(runtime.state().described)
                .extracting(described -> described.runtime())
                .containsExactly(TaskRuntime.GVISOR);
        assertMadeProbedAndRemoved();
    }

    @Test
    void twoDoctorsAtOnceNeverShareANameOrStateDirectory() {
        final List<Path> states = new ArrayList<>();
        runtime.state().probing =
                () -> {
                    final String made = runtime.state().described.getLast().name();
                    states.add(state(made));
                    assertThat(state(made)).isDirectory();
                    return new ProbeResult.Holds();
                };

        proof(41L).probe();
        proof(42L).probe();

        assertThat(runtime.state().described)
                .extracting(d -> d.name())
                .containsExactly(ContainerName.doctor(NOW, 41L), ContainerName.doctor(NOW, 42L));
        assertThat(states).doesNotHaveDuplicates();
    }

    private void assertMadeProbedAndRemoved() {
        assertThat(runtime.state().asked)
                .as("made, started, probed and removed, in that order")
                .containsSubsequence(
                        "create " + CONTAINER,
                        "start " + CONTAINER,
                        "network.probe " + CONTAINER,
                        "forceRemove " + CONTAINER);
        assertThat(runtime.state().tasks).as("no container is left").doesNotContainKey(CONTAINER);
        assertThat(context.paths().tasks().containerState(CONTAINER))
                .as("nor its files")
                .doesNotExist();
    }
}
