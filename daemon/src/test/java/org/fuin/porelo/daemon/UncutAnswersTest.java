package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.http.Answers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Tests {@link UncutAnswers}: a stopped start's caller must hear that it was stopped. */
@Timeout(60)
class UncutAnswersTest {

    private final CountDownLatch writing = new CountDownLatch(1);

    /** One for each answer the caller reads. */
    private final Semaphore read = new Semaphore(0);

    private final AtomicBoolean cut = new AtomicBoolean();

    @AfterEach
    void forgetTheInterrupt() {
        Thread.interrupted();
    }

    @Test
    void anInterruptWhileAnAnswerIsWrittenLeavesTheWriteAlone() throws Exception {
        final Thread start = Thread.currentThread();
        Thread.ofVirtual()
                .start(
                        () -> {
                            await(writing);
                            start.interrupt();
                            // The write goes on for a while after the interrupt.
                            pause();
                            read.release();
                        });
        try (UncutAnswers<StartAnswer> answers = answers(Duration.ofSeconds(50))) {
            answers.more(StartAnswer.builder().line("a step").build());

            assertThat(cut).as("the write was interrupted").isFalse();
            assertThat(Thread.currentThread().isInterrupted()).as("the stop is heard").isTrue();
        }
    }

    @Test
    void aCallerThatReadsNothingHoldsUpAStoppedCallOnlyForAWhile() {
        Thread.currentThread().interrupt();
        try (UncutAnswers<StartAnswer> answers = answers(Duration.ofMillis(200))) {
            assertThatThrownBy(() -> answers.last(StartAnswer.builder().line("over").build()))
                    .isInstanceOf(IOException.class)
                    .hasCauseInstanceOf(TimeoutException.class);
            assertThat(Thread.currentThread().isInterrupted()).as("the stop is heard").isTrue();
        }
    }

    // Harm: a stopped start hangs for good on a caller that stopped reading.
    @Test
    void anAnswerAfterTheCleanupClearedTheInterruptIsLimitedToo() throws Exception {
        read.release();
        try (UncutAnswers<StartAnswer> answers = answers(Duration.ofSeconds(1))) {
            Thread.currentThread().interrupt();
            answers.more(StartAnswer.builder().line("a step").build());
            assertThat(Thread.interrupted()).as("cleared, as the cleanup does").isTrue();

            assertThatThrownBy(() -> answers.last(StartAnswer.builder().line("over").build()))
                    .isInstanceOf(IOException.class)
                    .hasCauseInstanceOf(TimeoutException.class);
        }
    }

    private UncutAnswers<StartAnswer> answers(final Duration unread) {
        return new UncutAnswers<>(
                new Answers<StartAnswer>() {
                    @Override
                    public boolean streaming() {
                        return true;
                    }

                    @Override
                    public void more(final StartAnswer answer) throws IOException {
                        writing.countDown();
                        try {
                            read.acquire();
                        } catch (final InterruptedException ex) {
                            cut.set(true);
                            throw new IOException(ex);
                        }
                    }

                    @Override
                    public void last(final StartAnswer answer) throws IOException {
                        more(answer);
                    }

                    @Override
                    public boolean open() {
                        return true;
                    }
                },
                unread);
    }

    private static void await(final CountDownLatch latch) {
        try {
            latch.await();
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static void pause() {
        try {
            Thread.sleep(200);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
