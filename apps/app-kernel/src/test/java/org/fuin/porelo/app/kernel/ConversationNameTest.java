package org.fuin.porelo.app.kernel;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests {@link ConversationName}. Harm: a name that reads as an option, a path or another line
 * reaches a transport's command line.
 */
class ConversationNameTest {

    private static final String LONGEST = "a" + "b".repeat(47);

    @ParameterizedTest
    @ValueSource(
            strings = {"a", "plan-7", "default", "a-", "plan-0123456789abcdef0123456789abcdef0123"})
    void aNameOfLowerCaseLettersDigitsAndHyphensIsTaken(final String name) {
        assertThatCode(() -> ConversationName.check(name)).as(name).doesNotThrowAnyException();
    }

    @Test
    void theLongestNameIsTakenAndOneCharacterMoreIsRefused() {
        assertThatCode(() -> ConversationName.check(LONGEST))
                .as("48 characters")
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> ConversationName.check(LONGEST + "b"))
                .as("49 characters")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at most 48 characters");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "", "-a", "--task", "7a", "Plan", "a_b", "a/b", "../a", "a b", "a\n", "a:b", "ä"
            })
    void anyOtherTextIsRefusedWithoutRepeatingIt(final String name) {
        assertThatThrownBy(() -> ConversationName.check(name))
                .as("'%s'", name)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(
                        "a conversation's name starts with a lower-case letter and holds at most"
                                + " 48 characters, each a lower-case letter, a digit or a hyphen");
    }
}
