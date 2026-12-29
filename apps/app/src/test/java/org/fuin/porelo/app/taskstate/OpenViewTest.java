package org.fuin.porelo.app.taskstate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link OpenView}: that a view which is open is never said to be closed, that closing
 * one ends the right process, and that a killed one does not stay open.
 */
class OpenViewTest {

    @TempDir private Path state;

    private final List<Process> started = new ArrayList<>();

    @AfterEach
    void endTheHolders() {
        started.forEach(Process::destroyForcibly);
    }

    /** A process that holds the lock as a view's command does. */
    static final class Holder {

        public static void main(final String[] arguments) throws Exception {
            final Path state = Path.of(arguments[0]);
            final long recordedAfter = Long.parseLong(arguments[1]);
            try (FileChannel channel =
                            FileChannel.open(
                                    OpenView.lockFile(state),
                                    StandardOpenOption.CREATE,
                                    StandardOpenOption.WRITE);
                    FileLock held = channel.lock()) {
                if (recordedAfter == 0) {
                    HelperPid.record(OpenView.record(state));
                }
                System.out.println("held");
                if (recordedAfter > 0) {
                    Thread.sleep(recordedAfter);
                    HelperPid.record(OpenView.record(state));
                }
                Thread.sleep(60_000);
            }
        }
    }

    /** Starts a holder; a negative delay never records its process. */
    private Process holder(final long recordedAfterMillis) throws Exception {
        final Process holder =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                Holder.class.getName(),
                                state.toString(),
                                String.valueOf(recordedAfterMillis))
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
        started.add(holder);
        final BufferedReader said =
                new BufferedReader(
                        new InputStreamReader(holder.getInputStream(), StandardCharsets.UTF_8));
        assertThat(said.readLine()).isEqualTo("held");
        return holder;
    }

    @Test
    void closingEndsTheProcessThatHoldsTheViewAndNoOther() throws Exception {
        final Process bystander = new ProcessBuilder("sleep", "60").start();
        started.add(bystander);
        final Process holder = holder(0);
        assertThat(OpenView.isOpen(state)).isTrue();

        assertThat(OpenView.close(state, LimitFactors.DEFAULT)).isEqualTo(OpenView.Closed.CLOSED);

        assertThat(holder.isAlive()).isFalse();
        assertThat(bystander.isAlive()).isTrue();
        assertThat(OpenView.isOpen(state)).isFalse();
    }

    @Test
    void closingBetweenTheLockAndItsRecordWaitsForTheRecordAndEndsTheView() throws Exception {
        final Process holder = holder(700);

        assertThat(OpenView.close(state, LimitFactors.DEFAULT)).isEqualTo(OpenView.Closed.CLOSED);

        assertThat(holder.isAlive()).isFalse();
    }

    @Test
    void aViewWhoseProcessIsNeverRecordedIsSaidNotToHaveClosed() throws Exception {
        final Process holder = holder(-1);
        // A record left by an earlier view names a process that is not this one.
        Files.writeString(OpenView.record(state), ProcessHandle.current().pid() + " 1");

        assertThat(OpenView.close(state, Duration.ofMillis(300), LimitFactors.DEFAULT))
                .isEqualTo(OpenView.Closed.NOT_CLOSED);

        assertThat(holder.isAlive()).isTrue();
    }

    @Test
    void aKilledViewIsClosedThoughItsRecordIsLeft() throws Exception {
        final Process holder = holder(0);
        holder.destroyForcibly().waitFor();

        assertThat(OpenView.record(state)).exists();
        assertThat(OpenView.isOpen(state)).isFalse();
        assertThat(OpenView.close(state, LimitFactors.DEFAULT))
                .isEqualTo(OpenView.Closed.NONE_OPEN);
    }

    @Test
    void questionsAskedAtOnceNeverTakeEachOtherForAnOpenView() throws Exception {
        Files.createFile(OpenView.lockFile(state));
        try (var threads = Executors.newFixedThreadPool(8)) {
            final List<Future<Boolean>> answers = new ArrayList<>();
            for (int i = 0; i < 2000; i++) {
                answers.add(threads.submit(() -> OpenView.isOpen(state)));
            }
            for (final Future<Boolean> answer : answers) {
                assertThat(answer.get()).isFalse();
            }
        }
    }
}
