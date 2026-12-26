package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOError;
import java.io.IOException;
import java.util.function.Supplier;
import org.fuin.porelo.testing.StepLines;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Tests {@link TerminalQuestions}. Harm: a question whose wait is missing from the step log, whose
 * words or answer stand in it, or a line where nobody was asked.
 */
class TerminalQuestionsTest {

    private final StepLines steps = new StepLines();

    @AfterEach
    void putBack() {
        steps.close();
    }

    private static TerminalQuestions reading(final Supplier<String> answer) {
        return new TerminalQuestions(
                () ->
                        new TerminalQuestions.Reading() {
                            @Override
                            public String line(final String question) {
                                return answer.get();
                            }

                            @Override
                            public char[] hidden(final String question) {
                                final String typed = answer.get();
                                return typed == null ? null : typed.toCharArray();
                            }
                        });
    }

    @Test
    void aQuestionAndAPassphraseEachLeaveOnePairWithoutTheirWords() {
        final TerminalQuestions terminal = reading(() -> "marker-typed");

        assertThat(terminal.ask("marker-asked")).isEqualTo("marker-typed");
        assertThat(terminal.askPassphrase("marker-asked"))
                .containsExactly("marker-typed".toCharArray());

        assertThat(steps.lines())
                .containsExactly(
                        "task=- wait-question start",
                        "task=- wait-question end result=ok",
                        "task=- wait-passphrase start",
                        "task=- wait-passphrase end result=ok");
    }

    @Test
    void theEndOfInputIsNoAnswer() {
        final TerminalQuestions terminal = reading(() -> null);

        assertThat(terminal.ask("Go on?")).isNull();
        assertThat(terminal.askPassphrase("Passphrase: ")).isNull();

        assertThat(steps.lines())
                .filteredOn(line -> line.contains(" end "))
                .containsExactly(
                        "task=- wait-question end result=canceled",
                        "task=- wait-passphrase end result=canceled");
    }

    @Test
    void aTerminalThatFailsEndsItsWait() {
        final TerminalQuestions terminal =
                reading(
                        () -> {
                            throw new IOError(new IOException("gone"));
                        });

        assertThatThrownBy(() -> terminal.ask("Go on?")).isInstanceOf(IOError.class);

        assertThat(steps.lines()).isEqualTo(StepLines.pair("-", "wait-question", "failed"));
    }

    @Test
    void withoutATerminalNobodyIsAskedAndNothingIsWritten() {
        final TerminalQuestions none = new TerminalQuestions(() -> null);

        assertThat(none.ask("Go on?")).isNull();
        assertThat(none.askPassphrase("Passphrase: ")).isNull();
        assertThat(steps.lines()).isEmpty();
    }
}
