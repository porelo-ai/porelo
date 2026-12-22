package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link JoinGate}: a helper that entered a task's network is released only when its
 * starter, asked after the helper joined, finds the run still going on; a run that ended or was
 * replaced in the meantime, one the runtime cannot answer for and a helper that never joins are
 * refused, and the helper is ended before it opens anything.
 */
class JoinGateTest {

    private static final String CONTAINER = "porelo-uc-shell";

    private static final Instant FIRST = Instant.parse("2026-01-01T00:00:00Z");

    private static final Duration PATIENCE = Duration.ofSeconds(10);

    private final RecordingRuntime runtime = new RecordingRuntime();

    @TempDir Path dir;

    @BeforeEach
    void running() {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(CONTAINER, "c0ffee");
        task.running = true;
        task.pid = 4711;
        task.started = FIRST;
        runtime.state().tasks.put(CONTAINER, task);
    }

    private TaskEntry current() {
        return TaskEntry.current(runtime.containers(), runtime.processes().orElseThrow(), CONTAINER)
                .orElseThrow();
    }

    private void startedAgain() {
        runtime.containers().stop(CONTAINER);
        runtime.state().tasks.get(CONTAINER).pid = 4712;
        runtime.state().tasks.get(CONTAINER).started = FIRST.plusSeconds(90);
        runtime.containers().start(CONTAINER);
    }

    /** A helper that says it joined, then opens something only when it is released. */
    private Process helper(final Path log) throws Exception {
        final String script =
                "printf '%s\\n' '"
                        + JoinGate.JOINED
                        + "'; read -r go; [ \"$go\" = "
                        + JoinGate.RELEASE
                        + " ] || exit "
                        + JoinGate.REFUSED
                        + "; echo opened";
        return new ProcessBuilder("sh", "-c", script)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
                .start();
    }

    @Test
    void aHelperIsReleasedOnlyOnceTheRunIsConfirmedAfterItJoined() throws Exception {
        final TaskEntry entry = current();
        final Path log = dir.resolve("relay.log");
        final BooleanSupplier joined = JoinGate.inLog(log);
        final Process helper = helper(log);

        assertThat(JoinGate.release(entry, helper, joined, PATIENCE, LimitFactors.DEFAULT))
                .isEmpty();
        assertThat(helper.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(helper.exitValue()).isZero();
        assertThat(Files.readString(log)).contains("opened");
    }

    @Test
    void aRunReplacedAfterTheCheckBeforeTheStartIsNeverReleased() throws Exception {
        final TaskEntry entry = current();
        // Confirmed before the start, as every starter does; then the run ends and its process
        // id goes to another run while nsenter starts.
        assertThat(entry.inNetwork(java.util.List.of("true"), name -> Path.of("/usr/bin", name)))
                .isPresent();
        final Path log = dir.resolve("relay.log");
        final BooleanSupplier inLog = JoinGate.inLog(log);
        final AtomicBoolean replaced = new AtomicBoolean();
        final BooleanSupplier joined =
                () -> {
                    final boolean said = inLog.getAsBoolean();
                    if (said && replaced.compareAndSet(false, true)) {
                        startedAgain();
                    }
                    return said;
                };
        final Process helper = helper(log);

        assertThat(JoinGate.release(entry, helper, joined, PATIENCE, LimitFactors.DEFAULT))
                .hasValueSatisfying(
                        why -> assertThat(why.why()).contains("ended or is another run"));
        assertThat(helper.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(helper.exitValue()).as("never ended cleanly").isNotZero();
        assertThat(Files.readString(log)).doesNotContain("opened");
    }

    @Test
    void aRunTheRuntimeCannotAnswerForOnceTheHelperJoinedIsNeverReleased() throws Exception {
        final TaskEntry entry = current();
        assertThat(entry.mark()).isPresent();
        final Path log = dir.resolve("relay.log");
        final BooleanSupplier inLog = JoinGate.inLog(log);
        final BooleanSupplier joined =
                () -> {
                    final boolean said = inLog.getAsBoolean();
                    if (said) {
                        runtime.state().refusing.put("ask", "runtime is offline");
                    }
                    return said;
                };
        final Process helper = helper(log);

        assertThat(JoinGate.release(entry, helper, joined, PATIENCE, LimitFactors.DEFAULT))
                .hasValueSatisfying(why -> assertThat(why.why()).contains("could not be asked"));
        assertThat(helper.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(Files.readString(log)).doesNotContain("opened");
    }

    @Test
    void aHelperThatNeverJoinsIsEndedWhenItsPatienceRunsOut() throws Exception {
        final Path log = dir.resolve("silent.log");
        final Process helper =
                new ProcessBuilder("sleep", "60")
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()))
                        .start();

        assertThat(
                        JoinGate.release(
                                current(),
                                helper,
                                JoinGate.inLog(log),
                                Duration.ofMillis(300),
                                LimitFactors.DEFAULT))
                .hasValueSatisfying(
                        why -> assertThat(why.why()).contains("did not enter the task"));
        assertThat(helper.waitFor(10, TimeUnit.SECONDS)).as("ended").isTrue();
    }

    @Test
    void aJoinedLineFromAnEarlierRunOfTheLogIsNotTheHelpersOwn() throws Exception {
        final Path log = Files.writeString(dir.resolve("relay.log"), JoinGate.JOINED + "\n");
        final BooleanSupplier joined = JoinGate.inLog(log);

        assertThat(joined.getAsBoolean()).isFalse();
        Files.writeString(
                log,
                "starting\n" + JoinGate.JOINED + "\n",
                java.nio.file.StandardOpenOption.APPEND);
        assertThat(joined.getAsBoolean()).isTrue();
    }

    @Test
    void aHeldHelperGoesOnOnlyForTheReleaseLineAndLeavesWhatFollowsUnread() throws Exception {
        final StringWriter out = new StringWriter();
        final InputStream in =
                new ByteArrayInputStream(
                        (JoinGate.RELEASE + "\nafter").getBytes(StandardCharsets.UTF_8));

        assertThat(JoinGate.held(in, new PrintWriter(out))).isTrue();
        assertThat(out.toString()).isEqualTo(JoinGate.JOINED + System.lineSeparator());
        assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("after");
    }

    @Test
    void aHeldHelperWhoseInputEndsOrSaysAnythingElseIsNotReleased() throws Exception {
        final PrintWriter out = new PrintWriter(java.io.Writer.nullWriter());

        assertThat(JoinGate.held(new ByteArrayInputStream(new byte[0]), out)).isFalse();
        assertThat(JoinGate.held(bytes(JoinGate.RELEASE), out)).as("no line end").isFalse();
        assertThat(JoinGate.held(bytes("released\n"), out)).isFalse();
        assertThat(JoinGate.held(bytes("x".repeat(200) + "\n"), out)).isFalse();
    }

    private static InputStream bytes(final String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aRefusedHelperThatEndedSaysSo() throws Exception {
        final Path log = dir.resolve("relay.log");
        final BooleanSupplier joined = JoinGate.inLog(log);
        final Process helper = helper(log);
        runtime.state().refusing.put("ask", "runtime is offline");

        assertThat(JoinGate.release(current(), helper, joined, PATIENCE, LimitFactors.DEFAULT))
                .hasValueSatisfying(refused -> assertThat(refused.ended()).isTrue());
    }

    @Test
    void aProgramThatRunsInTheNetworkIsReached() throws Exception {
        final Process started = new ProcessBuilder("sleep", "60").start();
        try {
            assertThat(
                            JoinGate.reached(
                                    started,
                                    List.of("nsenter", "--target", "1", "--net", "/usr/bin/sleep"),
                                    PATIENCE,
                                    LimitFactors.DEFAULT))
                    .as("the known case the refusals below are told apart from")
                    .isTrue();
        } finally {
            started.destroyForcibly().waitFor();
        }
    }

    @Test
    void aStartThatEndsBecauseTheProgramIsAbsentIsNotReached() throws Exception {
        // nsenter finds no dnsmasq and ends at once.
        final Process started = new ProcessBuilder("sh", "-c", "exit 3").start();

        assertThat(
                        JoinGate.reached(
                                started,
                                List.of("nsenter", "--target", "1", "--net", "/usr/sbin/dnsmasq"),
                                PATIENCE,
                                LimitFactors.DEFAULT))
                .isFalse();
    }

    @Test
    void aProgramWhoseNamesCannotBeReadIsNotReachedWithinItsPatience() throws Exception {
        final Process started = new ProcessBuilder("sleep", "60").start();
        try {
            assertThat(
                            JoinGate.reached(
                                    started,
                                    List.of("nsenter", "--target", "1", "--net", "/usr/bin/sleep"),
                                    Duration.ofMillis(300),
                                    LimitFactors.DEFAULT,
                                    process -> List.of()))
                    .isFalse();
        } finally {
            started.destroyForcibly().waitFor();
        }
    }

    @Test
    void anotherProgramRunningUntilThePatienceRunsOutIsNotReached() throws Exception {
        final Process started = new ProcessBuilder("sleep", "60").start();
        try {
            assertThat(
                            JoinGate.reached(
                                    started,
                                    List.of(
                                            "nsenter",
                                            "--target",
                                            "1",
                                            "--net",
                                            "/usr/sbin/dnsmasq"),
                                    Duration.ofMillis(300),
                                    LimitFactors.DEFAULT))
                    .isFalse();
        } finally {
            started.destroyForcibly().waitFor();
        }
    }
}
