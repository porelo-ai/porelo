package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import org.fuin.porelo.testing.StepLines;
import org.junit.jupiter.api.Test;

/**
 * Tests the question of {@link ApproveCommand}. Harm: a read that failed is taken as no answer, and
 * the step log is the one place that tells the two apart.
 */
class ApproveCommandWaitTest {

    @Test
    void anAnswerTheEndOfInputAndAFailedReadEachEndTheirOwnWait() {
        final StringWriter shown = new StringWriter();
        final Reader failing =
                new Reader() {
                    @Override
                    public int read(final char[] into, final int from, final int length)
                            throws IOException {
                        throw new IOException("gone");
                    }

                    @Override
                    public void close() {}
                };
        try (StepLines steps = new StepLines()) {
            final PrintWriter out = new PrintWriter(shown);
            final BufferedReader one = new BufferedReader(new StringReader("no\n"));

            assertThat(ApproveCommand.asked("Approve?", out, one)).isEqualTo("no");
            assertThat(ApproveCommand.asked("Approve?", out, one)).isNull();
            assertThat(ApproveCommand.asked("Approve?", out, new BufferedReader(failing))).isNull();

            assertThat(shown).hasToString("Approve? Approve? Approve? ");
            assertThat(steps.lines())
                    .containsExactly(
                            "task=- wait-question start",
                            "task=- wait-question end result=ok",
                            "task=- wait-question start",
                            "task=- wait-question end result=canceled",
                            "task=- wait-question start",
                            "task=- wait-question end result=failed");
        }
    }
}
