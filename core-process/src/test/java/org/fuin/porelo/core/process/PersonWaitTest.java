package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Tests {@link PersonWait}. Harm: a wait without its end reads as one still running, a wrong result
 * blames a person or a service, and a question named after another start's task misleads.
 */
class PersonWaitTest {

    private final List<String> lines = new CopyOnWriteArrayList<>();

    private final StepLog.Installed installed =
            StepLog.install(
                    StepLog.of(
                            "porelo",
                            line ->
                                    lines.add(
                                            line.replaceAll("^.* (task=)", "$1")
                                                    .replaceAll(" ms=\\d+$", ""))));

    @AfterEach
    void putBack() {
        installed.close();
        Thread.interrupted();
    }

    @Test
    void anAnswerIsHandedOnAndItsWaitBeganBeforeTheQuestionWasShown() {
        final String answer =
                PersonWait.asked(
                        StepLog.Name.WAIT_QUESTION,
                        () -> {
                            assertThat(lines)
                                    .as("what stands while the question is shown")
                                    .containsExactly("task=- wait-question start");
                            return "marker-answer";
                        });

        assertThat(answer).isEqualTo("marker-answer");
        assertThat(lines)
                .containsExactly(
                        "task=- wait-question start", "task=- wait-question end result=ok");
    }

    @Test
    void noAnswerEndsTheWaitAsCanceled() {
        final String answer = PersonWait.asked(StepLog.Name.WAIT_PASSPHRASE, () -> null);

        assertThat(answer).isNull();
        assertThat(lines).last().isEqualTo("task=- wait-passphrase end result=canceled");
    }

    @Test
    void aReadThatFailsEndsTheWaitAsFailedAndPassesOnWhatItThrew() {
        final IOException failure = new IOException("marker-failure");
        final Error error = new Error("marker-error");

        assertThatThrownBy(() -> PersonWait.asked(StepLog.Name.WAIT_SECRET, () -> fail(failure)))
                .isSameAs(failure);
        assertThatThrownBy(
                        () ->
                                PersonWait.asked(
                                        StepLog.Name.WAIT_SECRET,
                                        () -> {
                                            throw error;
                                        }))
                .isSameAs(error);

        assertThat(lines)
                .containsExactly(
                        "task=- wait-secret start",
                        "task=- wait-secret end result=failed",
                        "task=- wait-secret start",
                        "task=- wait-secret end result=failed");
    }

    private static String fail(final IOException failure) throws IOException {
        throw failure;
    }

    @Test
    void aWaitLeftByAnInterruptIsCanceledAndTheInterruptStays() {
        assertThatThrownBy(
                        () ->
                                PersonWait.asked(
                                        StepLog.Name.WAIT_SIGN_IN,
                                        () -> {
                                            Thread.currentThread().interrupt();
                                            throw new IllegalStateException("called off");
                                        }))
                .isInstanceOf(IllegalStateException.class);

        assertThat(Thread.currentThread().isInterrupted()).as("still interrupted").isTrue();
        assertThat(lines).last().isEqualTo("task=- wait-sign-in end result=canceled");
    }

    @Test
    void aQuestionNamesTheTaskOfTheStartItsOwnThreadRuns() throws Exception {
        try (PersonWait.Within outer = PersonWait.start(() -> "porelo-p_one")) {
            PersonWait.asked(StepLog.Name.WAIT_QUESTION, () -> "y");
            try (PersonWait.Within inner = PersonWait.start(() -> "porelo-p_two")) {
                PersonWait.asked(StepLog.Name.WAIT_CERTIFICATE, () -> "y");
            }
            PersonWait.asked(StepLog.Name.WAIT_SECRET, () -> "y");
            final Thread other =
                    Thread.ofPlatform()
                            .start(() -> PersonWait.asked(StepLog.Name.WAIT_CLEARANCE, () -> "y"));
            other.join();
        }
        PersonWait.asked(StepLog.Name.WAIT_PASSPHRASE, () -> "y");

        assertThat(lines)
                .filteredOn(line -> line.endsWith(" start"))
                .containsExactly(
                        "task=porelo-p_one wait-question start",
                        "task=porelo-p_two wait-certificate start",
                        "task=porelo-p_one wait-secret start",
                        "task=- wait-clearance start",
                        "task=- wait-passphrase start");
    }

    @Test
    void aFailureSaidStaysOneOnAnInterruptedThread() {
        try (PersonWait wait = PersonWait.begun(StepLog.Name.WAIT_CLEARANCE)) {
            Thread.currentThread().interrupt();
            wait.failed();
        }

        assertThat(lines).last().isEqualTo("task=- wait-clearance end result=failed");
    }
}
