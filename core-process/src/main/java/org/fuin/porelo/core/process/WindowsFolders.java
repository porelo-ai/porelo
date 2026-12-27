package org.fuin.porelo.core.process;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/** Folders as Windows itself names them, which no variable of the environment changes. */
public final class WindowsFolders {

    /** {@code FOLDERID_ProgramFiles}, as Windows keeps an identifier in memory. */
    private static final byte[] PROGRAMS = {
        (byte) 0xb6,
        0x63,
        0x5e,
        (byte) 0x90,
        (byte) 0xbf,
        (byte) 0xc1,
        0x4e,
        0x49,
        (byte) 0xb2,
        (byte) 0x9c,
        0x65,
        (byte) 0xb7,
        0x32,
        (byte) 0xd3,
        (byte) 0xd2,
        0x1a
    };

    /** {@code FOLDERID_System}, as Windows keeps an identifier in memory. */
    private static final byte[] SYSTEM = {
        0x77,
        0x4e,
        (byte) 0xc1,
        0x1a,
        (byte) 0xe7,
        0x02,
        0x5d,
        0x4e,
        (byte) 0xb7,
        0x44,
        0x2e,
        (byte) 0xb1,
        (byte) 0xae,
        0x51,
        (byte) 0x98,
        (byte) 0xb7
    };

    private WindowsFolders() {}

    /** Looked up at the first question, so that no other system has to have the functions. */
    private static final class Native {

        static final MethodHandle KNOWN =
                Linker.nativeLinker()
                        .downcallHandle(
                                SymbolLookup.libraryLookup("shell32.dll", Arena.global())
                                        .find("SHGetKnownFolderPath")
                                        .orElseThrow(),
                                FunctionDescriptor.of(
                                        ValueLayout.JAVA_INT,
                                        ValueLayout.ADDRESS,
                                        ValueLayout.JAVA_INT,
                                        ValueLayout.ADDRESS,
                                        ValueLayout.ADDRESS));

        static final MethodHandle FREE =
                Linker.nativeLinker()
                        .downcallHandle(
                                SymbolLookup.libraryLookup("ole32.dll", Arena.global())
                                        .find("CoTaskMemFree")
                                        .orElseThrow(),
                                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
    }

    /**
     * Returns the folder programs are installed in for every account.
     *
     * @return The folder.
     * @throws IOException If Windows does not name it.
     */
    public static Path programs() throws IOException {
        return known(PROGRAMS, "program folder");
    }

    /**
     * Returns the folder of Windows' own programs.
     *
     * @return The folder.
     * @throws IOException If Windows does not name it.
     */
    public static Path system() throws IOException {
        return known(SYSTEM, "system folder");
    }

    private static Path known(final byte[] folder, final String what) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment named = arena.allocate(ValueLayout.ADDRESS);
            final int code =
                    (int)
                            Native.KNOWN.invokeExact(
                                    arena.allocateFrom(ValueLayout.JAVA_BYTE, folder),
                                    0,
                                    MemorySegment.NULL,
                                    named);
            final MemorySegment path = named.get(ValueLayout.ADDRESS, 0);
            try {
                if (code != 0) {
                    throw new IOException("Windows does not name its " + what + " (" + code + ")");
                }
                return Path.of(
                        path.reinterpret(Long.MAX_VALUE).getString(0, StandardCharsets.UTF_16LE));
            } finally {
                Native.FREE.invokeExact(path);
            }
        } catch (IOException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IOException("Windows could not be asked for its " + what + ": " + ex, ex);
        }
    }
}
