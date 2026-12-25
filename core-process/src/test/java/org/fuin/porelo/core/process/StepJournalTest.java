package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Tests {@link StepJournal} over a program that is never started. Harm: a journal that hangs or is
 * not there holds a start up or ends it, and the last line of a canceled step is lost.
 */
class StepJournalTest {

    private final List<Fake> started = new ArrayList<>();

    private final AtomicLong nanos = new AtomicLong(Long.MAX_VALUE - 10);

    private boolean hangs;

    private boolean missing;

    private final StepJournal journal =
            new StepJournal(
                    () -> {
                        final Fake program = new Fake(hangs);
                        started.add(program);
                        if (missing) {
                            throw new IOException("no such program");
                        }
                        return program;
                    },
                    nanos::get);

    @AfterEach
    void leaveNoInterrupt() {
        Thread.interrupted();
    }

    @Test
    void aLineIsOneEntryOfTheLevelDebugUnderItsOwnIdentifier() {
        journal.accept("a line");

        assertThat(started)
                .singleElement()
                .satisfies(
                        one ->
                                assertThat(one.taken())
                                        .isEqualTo(
                                                "MESSAGE=a line\nSYSLOG_IDENTIFIER=porelo-steps\nPRIORITY=7\n"));
    }

    @Test
    void aLineOfAnInterruptedThreadIsWrittenAndTheThreadStaysInterrupted() {
        Thread.currentThread().interrupt();

        journal.accept("the end");

        assertThat(Thread.currentThread().isInterrupted()).as("still interrupted").isTrue();
        assertThat(started.getFirst().waitedInterrupted).as("its wait was cut short").isFalse();
        assertThat(started.getFirst().killed).isFalse();
        assertThat(started.getFirst().taken()).startsWith("MESSAGE=the end\n");
    }

    @Test
    void aProgramThatHangsIsEndedAndNoLineIsTriedForAMinute() {
        hangs = true;

        journal.accept("first");
        assertThat(started.getFirst().killed).as("the program that hung is ended").isTrue();
        assertThat(started.getFirst().waited)
                .as("and waited for no longer than the limit")
                .isLessThanOrEqualTo(StepJournal.LIMIT.toNanos());

        journal.accept("second");
        nanos.addAndGet(StepJournal.PAUSE.toNanos() - 1);
        journal.accept("third");
        assertThat(started).as("no line is tried meanwhile").hasSize(1);

        hangs = false;
        nanos.incrementAndGet();
        journal.accept("fourth");
        journal.accept("fifth");
        assertThat(started).as("each line again after a minute").hasSize(3);
    }

    @Test
    void aMissingProgramFailsNothingAndIsNotTriedForAMinute() {
        missing = true;

        journal.accept("first");
        journal.accept("second");

        assertThat(started).hasSize(1);
    }

    /** A program that takes its input, and ends at once or never. */
    private final class Fake extends Process {

        private final boolean hanging;

        private final ByteArrayOutputStream input = new ByteArrayOutputStream();

        private boolean killed;

        private boolean waitedInterrupted;

        private long waited;

        Fake(final boolean hanging) {
            this.hanging = hanging;
        }

        String taken() {
            return input.toString(StandardCharsets.UTF_8);
        }

        @Override
        public OutputStream getOutputStream() {
            return input;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public boolean waitFor(final long timeout, final TimeUnit unit)
                throws InterruptedException {
            if (Thread.interrupted()) {
                waitedInterrupted = true;
                throw new InterruptedException();
            }
            waited = unit.toNanos(timeout);
            return !hanging;
        }

        @Override
        public int waitFor() {
            throw new AssertionError("a wait without a limit");
        }

        @Override
        public int exitValue() {
            return 0;
        }

        @Override
        public boolean isAlive() {
            return hanging && !killed;
        }

        @Override
        public void destroy() {
            killed = true;
        }

        @Override
        public Process destroyForcibly() {
            killed = true;
            return this;
        }
    }
}
