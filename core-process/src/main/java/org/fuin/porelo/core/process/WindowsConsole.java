package org.fuin.porelo.core.process;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.time.Duration;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * The console of a Windows process, and one hidden line read from it. The keys are taken as Windows
 * records them, which it never echoes: no setting of the console is changed, so none is left behind
 * by a limit, an interrupt or a killed program.
 */
public final class WindowsConsole {

    private static final ValueLayout.OfInt WORD = ValueLayout.JAVA_INT;

    private static final MemoryLayout POINTER = ValueLayout.ADDRESS;

    /** What {@code GetStdHandle} takes for descriptor 0; the next ones follow below it. */
    private static final int STANDARD_INPUT = -10;

    /** How long one look for a key may last, so that an interrupt is seen. */
    private static final int LOOK_MILLIS = 100;

    private static final int TIMED_OUT = 0x102;

    private WindowsConsole() {}

    /** Looked up at the first question, so that no other system has to have the functions. */
    private static final class Native {

        private static final SymbolLookup KERNEL =
                SymbolLookup.libraryLookup("kernel32.dll", Arena.global());

        static final MethodHandle STANDARD =
                of("GetStdHandle", FunctionDescriptor.of(ValueLayout.ADDRESS, WORD));

        static final MethodHandle MODE =
                of("GetConsoleMode", FunctionDescriptor.of(WORD, POINTER, POINTER));

        static final MethodHandle WAIT =
                of("WaitForSingleObject", FunctionDescriptor.of(WORD, POINTER, WORD));

        static final MethodHandle READ =
                of(
                        "ReadConsoleInputW",
                        FunctionDescriptor.of(WORD, POINTER, POINTER, WORD, POINTER));

        private static MethodHandle of(final String name, final FunctionDescriptor shape) {
            return Linker.nativeLinker().downcallHandle(KERNEL.find(name).orElseThrow(), shape);
        }
    }

    /**
     * Tells whether a descriptor of this process is a console.
     *
     * @param descriptor 0, 1 or 2.
     * @return Whether it is.
     */
    public static boolean is(final int descriptor) {
        try (Arena arena = Arena.ofConfined()) {
            return is(standard(descriptor), arena);
        } catch (Throwable ex) {
            return false;
        }
    }

    private static MemorySegment standard(final int descriptor) throws Throwable {
        return (MemorySegment) Native.STANDARD.invokeExact(STANDARD_INPUT - descriptor);
    }

    private static boolean is(final MemorySegment handle, final Arena arena) throws Throwable {
        return (int) Native.MODE.invokeExact(handle, arena.allocate(WORD)) != 0;
    }

    /**
     * Reads one line without showing it.
     *
     * @param limit How long the person has.
     * @return The line, which the caller clears; {@code null} when it was not ended in time or the
     *     thread was interrupted, and then nothing of it is kept.
     * @throws IOException If standard input is no console or Windows does not read it.
     */
    public static char @Nullable [] hidden(final Duration limit) throws IOException {
        final HiddenLine line = new HiddenLine();
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment input = standard(0);
            if (!is(input, arena)) {
                throw new IOException("standard input is not a console");
            }
            final MemorySegment record = arena.allocate(HiddenLine.RECORD, WORD.byteAlignment());
            final MemorySegment count = arena.allocate(WORD);
            final long end = System.nanoTime() + limit.toNanos();
            try {
                while (System.nanoTime() < end && !Thread.currentThread().isInterrupted()) {
                    final int waited = (int) Native.WAIT.invokeExact(input, LOOK_MILLIS);
                    if (waited == TIMED_OUT) {
                        continue;
                    }
                    if (waited != 0
                            || (int) Native.READ.invokeExact(input, record, 1, count) == 0) {
                        throw new IOException("Windows does not read the console");
                    }
                    if (count.get(WORD, 0) == 1 && line.ends(record)) {
                        return line.typed();
                    }
                }
                return null;
            } finally {
                record.fill((byte) 0);
            }
        } catch (IOException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IOException("Windows could not be asked for the console: " + ex, ex);
        } finally {
            line.clear();
        }
    }

    /** The keys of one line, as Windows records them. */
    static final class HiddenLine {

        /** The size of an {@code INPUT_RECORD}. */
        static final long RECORD = 20;

        private static final short KEY = 1;

        private static final long DOWN_AT = 4;

        private static final long REPEATS_AT = 8;

        private static final long CODE_AT = 10;

        private static final long LETTER_AT = 14;

        /** The Alt key: on its release Windows gives the letter typed by its number. */
        private static final short ALT = 0x12;

        /** Longer than any password; a longer line is refused rather than cut. */
        private static final int MOST = 4096;

        private final char[] typed = new char[MOST];

        private int length;

        /**
         * Takes one record.
         *
         * @return Whether it ended the line.
         * @throws IOException If the line is too long.
         */
        boolean ends(final MemorySegment record) throws IOException {
            if (record.get(ValueLayout.JAVA_SHORT, 0) != KEY) {
                return false;
            }
            final char letter = record.get(ValueLayout.JAVA_CHAR, LETTER_AT);
            final boolean down = record.get(WORD, DOWN_AT) != 0;
            final boolean byNumber = record.get(ValueLayout.JAVA_SHORT, CODE_AT) == ALT;
            if (letter == 0 || !(down || byNumber)) {
                return false;
            }
            if (letter == '\r' || letter == '\n') {
                return true;
            }
            final int repeats = down ? record.get(ValueLayout.JAVA_SHORT, REPEATS_AT) : 1;
            for (int count = 0; count < repeats; count++) {
                if (letter == '\b') {
                    rubOut();
                } else if (length == MOST) {
                    throw new IOException("the line typed is longer than " + MOST + " letters");
                } else {
                    typed[length++] = letter;
                }
            }
            return false;
        }

        private void rubOut() {
            if (length > 0) {
                typed[--length] = 0;
                // A letter outside the first plane is two units.
                if (length > 0 && Character.isHighSurrogate(typed[length - 1])) {
                    typed[--length] = 0;
                }
            }
        }

        char[] typed() {
            return Arrays.copyOf(typed, length);
        }

        void clear() {
            Arrays.fill(typed, (char) 0);
            length = 0;
        }
    }
}
