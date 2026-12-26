package org.fuin.porelo.core.hardening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.fuin.porelo.wire.WindowsCalls;
import org.junit.jupiter.api.Test;

/** Harm: an entry that lets everybody in is left out, and a program others changed is started. */
class LibraryWindowsCallsTest {

    private static final int IDENTIFIER = 12;

    private static ByteBuffer list(final int count, final int size) {
        return ByteBuffer.allocate(size)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put((byte) 2)
                .put((byte) 0)
                .putShort((short) size)
                .putShort((short) count)
                .putShort((short) 0);
    }

    private static void entry(
            final ByteBuffer list, final int type, final int flags, final int size, final int id) {
        final int from = list.position();
        list.put((byte) type)
                .put((byte) flags)
                .putShort((short) size)
                .putInt(0x1F01FF)
                .put((byte) id);
        list.position(from + size);
    }

    private static List<WindowsCalls.Entry> read(final ByteBuffer list) throws Throwable {
        return LibraryWindowsCalls.entries(
                MemorySegment.ofArray(list.array()),
                sid -> "S-" + sid.get(java.lang.foreign.ValueLayout.JAVA_BYTE, 0));
    }

    @Test
    void everyEntryIsReadAlsoOneWithACondition() throws Throwable {
        final int plain = 8 + IDENTIFIER;
        final ByteBuffer list = list(3, 8 + plain + 40 + plain);
        entry(list, 0, 3, plain, 7);
        entry(list, 9, 0, 40, 8);
        entry(list, 1, 0x80, plain, 9);

        assertThat(read(list))
                .containsExactly(
                        new WindowsCalls.Entry(0, 3, 0x1F01FF, "S-7"),
                        new WindowsCalls.Entry(9, 0, 0x1F01FF, ""),
                        new WindowsCalls.Entry(1, 0x80, 0x1F01FF, "S-9"));
    }

    @Test
    void aListOutOfShapeIsRefused() {
        final ByteBuffer empty = list(1, 8 + 20);
        entry(empty, 0, 0, 0, 0);
        assertThatThrownBy(() -> read(empty)).isInstanceOf(IOException.class);

        final ByteBuffer longer = list(2, 8 + 20);
        entry(longer, 0, 0, 20, 1);
        assertThatThrownBy(() -> read(longer)).isInstanceOf(IndexOutOfBoundsException.class);
    }
}
