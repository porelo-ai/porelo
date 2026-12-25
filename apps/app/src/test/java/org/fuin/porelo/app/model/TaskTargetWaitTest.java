package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.testing.StepLines;
import org.junit.jupiter.api.Test;

/** Tests that asking which task is meant is one wait, begun before the question is shown. */
class TaskTargetWaitTest {

    @Test
    void theQuestionWhichTaskIsOneWaitBegunBeforeItIsShown() throws Exception {
        try (StepLines steps = new StepLines()) {
            final List<String> atShowing = new ArrayList<>();
            final StringWriter shown =
                    new StringWriter() {
                        @Override
                        public void write(final String text, final int from, final int length) {
                            atShowing.addAll(steps.lines());
                            super.write(text, from, length);
                        }
                    };

            final String answer =
                    TaskTarget.asking(new PrintWriter(shown), () -> "2").ask("Which one?");

            assertThat(answer).isEqualTo("2");
            assertThat(shown).hasToString("Which one? ");
            assertThat(atShowing).contains("task=- wait-question start");
            assertThat(steps.lines()).isEqualTo(StepLines.pair("-", "wait-question", "ok"));
        }
    }
}
