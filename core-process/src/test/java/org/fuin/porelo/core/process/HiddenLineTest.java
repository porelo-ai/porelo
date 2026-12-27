package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import org.junit.jupiter.api.Test;

/** Harm: a password typed on Windows opens no database, since a letter of it was read wrongly. */
class HiddenLineTest {

    private final WindowsConsole.HiddenLine line = new WindowsConsole.HiddenLine();

    /** Takes one key as Windows records it; answers whether the line has ended. */
    private boolean key(final boolean down, final int repeats, final int code, final char letter)
            throws IOException {
        return record(1, down, repeats, code, letter);
    }

    private boolean record(
            final int type,
            final boolean down,
            final int repeats,
            final int code,
            final char letter)
            throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment record = arena.allocate(WindowsConsole.HiddenLine.RECORD, 4);
            record.set(ValueLayout.JAVA_SHORT, 0, (short) type);
            record.set(ValueLayout.JAVA_INT, 4, down ? 1 : 0);
            record.set(ValueLayout.JAVA_SHORT, 8, (short) repeats);
            record.set(ValueLayout.JAVA_SHORT, 10, (short) code);
            record.set(ValueLayout.JAVA_CHAR, 14, letter);
            return line.ends(record);
        }
    }

    private void type(final String text) throws IOException {
        for (final char letter : text.toCharArray()) {
            assertThat(key(true, 1, 0, letter)).isFalse();
            assertThat(key(false, 1, 0, letter)).as("the key let go").isFalse();
        }
    }

    @Test
    void theLettersOfAKeyboardAreTakenOnceEachAndEnterEndsTheLine() throws IOException {
        type("aß€");
        key(true, 1, 0x10, (char) 0);
        type("\uD83D\uDD11");

        assertThat(key(true, 1, 0x0D, '\r')).isTrue();
        assertThat(line.typed()).containsExactly("aß€\uD83D\uDD11".toCharArray());
    }

    @Test
    void aHeldKeyCountsAsOftenAsItRepeatsAndBackspaceTakesOneLetterBack() throws IOException {
        key(true, 3, 0x41, 'a');
        type("\uD83D\uDD11\b\b");

        assertThat(line.typed()).containsExactly('a', 'a');

        type("\b\b\b");
        assertThat(line.typed()).as("no further back than the line's start").isEmpty();
    }

    @Test
    void aLetterTypedByItsNumberComesAsAltIsLetGo() throws IOException {
        key(true, 1, 0x12, (char) 0);
        key(false, 1, 0x12, 'ü');

        assertThat(line.typed()).containsExactly('ü');
    }

    @Test
    void aMouseOrAWindowIsNoKey() throws IOException {
        assertThat(record(2, true, 1, 0, '\r')).isFalse();
        assertThat(line.typed()).isEmpty();
    }

    @Test
    void aLineTooLongIsRefusedRatherThanCut() throws IOException {
        key(true, 4096, 0x41, 'a');

        assertThatThrownBy(() -> key(true, 1, 0x41, 'a'))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("longer");
    }

    @Test
    void nothingIsLeftOnceItIsCleared() throws IOException {
        type("secret");
        line.clear();

        assertThat(line.typed()).isEmpty();
        key(true, 1, 0x0D, '\r');
        assertThat(line.typed()).isEmpty();
    }
}
