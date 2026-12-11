package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.Probe;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.wire.Sidecar;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
    void aMachineWithoutATaskImageMakesNothingAndSaysWhatToDo() {
        runtime.state().images.clear();

        final Probe found = proof().probe();

        assertThat(found.state()).isEqualTo(Probe.State.UNKNOWN);
        assertThat(found.action()).contains("start a task once");
        assertThat(runtime.state().asked).noneMatch(line -> line.startsWith("create "));
    }

    @Test
    void theThrowawayTaskGetsTheRulesetAndSidecarATaskGets() {
        runtime.state().probing =
                () -> {
                    final Path state = context.paths().tasks().containerState(CONTAINER);
                    assertThat(state.resolve("ruleset.nft")).isRegularFile();
                    assertThat(state.resolve("dns.conf")).isRegularFile();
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
