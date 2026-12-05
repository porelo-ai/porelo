package org.fuin.porelo.agent.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.agent.support.LogText.TrueText;
import org.junit.jupiter.api.Test;

/** Tests for {@link LogText}, with the cases the adapters' formatters held. */
class LogTextTest {

    @Test
    void aLineBreakOfAnyKindCannotForgeALineOfTheLog() {

        // Prevents a tool's input or an error from starting a line that reads as Porelo's own.
        assertThat(LogText.oneLine("first\n[error] forged x y\u0085z\r\nw"))
                .isEqualTo("first [error] forged x y z w")
                .doesNotContain("\n", "\r", " ", " ", "\u0085");
    }

    @Test
    void theInvisibleMarksThatTurnTextAroundAreDropped() {

        // Prevents a right-to-left override from showing a command other than the one run.
        assertThat(LogText.oneLine("a‮b​c")).isEqualTo("abc");
    }

    @Test
    void noControlCharacterReachesTheTerminal() {

        // Prevents an escape sequence from clearing the screen, moving the cursor or ringing.
        assertThat(LogText.oneLine("a\u001b[2Jb\u009bc")).isEqualTo("a[2Jbc");
        assertThat(LogText.oneLine("a\u0007b\bc\u0000d")).isEqualTo("abcd");
    }

    @Test
    void oneLineStripsAndFoldsBlanks() {
        assertThat(LogText.oneLine("  a \t  b  ")).isEqualTo("a b");
        assertThat(LogText.oneLine(" \n ")).isEmpty();
    }

    @Test
    void aLongTextIsCutAtTheLimitAndMarked() {

        // Prevents a whole file in one event from filling the log.
        assertThat(LogText.cut("x".repeat(5000))).isEqualTo("x".repeat(LogText.LIMIT) + "…");
        assertThat(LogText.cut("x".repeat(LogText.LIMIT)))
                .as("exactly at the limit")
                .isEqualTo("x".repeat(LogText.LIMIT));
        assertThat(LogText.cut("")).isEmpty();
    }

    @Test
    void aCutNeverSplitsACharacterOutsideTheBmp() {

        // Prevents half of a surrogate pair from reaching the log as a broken character.
        final String face = "😀";
        final String cut = LogText.cut(face.repeat(LogText.LIMIT + 1));

        assertThat(cut).isEqualTo(face.repeat(LogText.LIMIT) + LogText.CUT);
        assertThat(LogText.cut("ab" + face + "cd", 3)).isEqualTo("ab" + face + LogText.CUT);
    }

    @Test
    void aCutKeepsAtLeastOneCodePoint() {
        assertThatThrownBy(() -> LogText.cut("abc", 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theFirstLineIsTheFirstThatIsNotBlank() {
        assertThat(LogText.firstLine("\n  \n  second  \nthird")).isEqualTo("second");
        assertThat(LogText.firstLine("only")).isEqualTo("only");
        assertThat(LogText.firstLine("a\r\nb")).isEqualTo("a");
    }

    @Test
    void aTextOfBlankLinesHasNoFirstLine() {
        assertThat(LogText.firstLine("")).isNull();
        assertThat(LogText.firstLine(" \n\t\n")).isNull();
    }

    @Test
    void aFlagIsSetByTrueInEitherForm() {
        for (final TrueText form : TrueText.values()) {
            assertThat(LogText.marked(Boolean.TRUE, form)).as("%s", form).isTrue();
            assertThat(LogText.marked("true", form)).as("%s", form).isTrue();
            assertThat(LogText.marked(Boolean.FALSE, form)).as("%s", form).isFalse();
            assertThat(LogText.marked(null, form)).as("%s", form).isFalse();
            assertThat(LogText.marked(1, form)).as("%s", form).isFalse();
            assertThat(LogText.marked("yes", form)).as("%s", form).isFalse();
        }
    }

    @Test
    void onlyTheLenientFormTakesAnotherCaseOrBlanks() {

        // The two families of adapters read a flag written as text differently; each keeps its own.
        assertThat(LogText.marked("TRUE", TrueText.EXACT)).isFalse();
        assertThat(LogText.marked(" true ", TrueText.EXACT)).isFalse();
        assertThat(LogText.marked("TRUE", TrueText.ANY_CASE)).isTrue();
        assertThat(LogText.marked(" True ", TrueText.ANY_CASE)).isTrue();
    }
}
