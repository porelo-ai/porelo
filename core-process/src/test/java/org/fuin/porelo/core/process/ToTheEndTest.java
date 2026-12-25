package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What is written is written whole, and being called off is never taken for an answer. */
class ToTheEndTest {

    @AfterEach
    void notInterruptedAnyMore() {
        Thread.interrupted();
    }

    @Test
    void theWorkIsNotInterruptedAndWhoeverAskedStillIs() throws Exception {
        final Thread asking = Thread.currentThread();
        final AtomicBoolean ended = new AtomicBoolean();

        final String answer =
                ToTheEnd.of(
                        InterruptedException.class,
                        () -> {
                            asking.interrupt();
                            // Would throw on a thread the interrupt reaches.
                            Thread.sleep(200);
                            ended.set(true);
                            return "done";
                        });

        assertThat(answer).isEqualTo("done");
        assertThat(ended).isTrue();
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    @Test
    void whatTheWorkThrowsComesAsItIs() {
        assertThatThrownBy(
                        () ->
                                ToTheEnd.of(
                                        IOException.class,
                                        () -> {
                                            throw new IOException("no room");
                                        }))
                .isExactlyInstanceOf(IOException.class)
                .hasMessage("no room");
        assertThatThrownBy(
                        () ->
                                ToTheEnd.of(
                                        IOException.class,
                                        () -> {
                                            throw new IllegalStateException("unchecked");
                                        }))
                .isExactlyInstanceOf(IllegalStateException.class);
    }

    @Test
    void aProgramEndedByAnInterruptIsCalledOffAndAFailureIsNot() {
        final RuntimeException failure = new IllegalStateException("no");
        assertThatCode(() -> CalledOff.passOn(failure)).doesNotThrowAnyException();

        Thread.currentThread().interrupt();
        try {
            new ProcessCommandRunner().run(Command.of("sleep", "30"));
        } catch (final CommandException ex) {
            // Told by what it was ended with, whatever became of the flag.
            Thread.interrupted();
            assertThatThrownBy(() -> CalledOff.passOn(new IllegalStateException(ex)))
                    .isInstanceOf(CalledOff.class);
        }
        assertThatCode(CalledOff::check).doesNotThrowAnyException();
        Thread.currentThread().interrupt();
        assertThatThrownBy(CalledOff::check).isInstanceOf(CalledOff.class);
        assertThatThrownBy(() -> CalledOff.passOn(failure)).isInstanceOf(CalledOff.class);
    }
}
