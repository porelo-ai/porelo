package org.fuin.porelo.core.process;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import org.fuin.porelo.wire.WindowsCalls;

/**
 * A named pipe of Windows that offers some bytes once, to one process of this account on this
 * computer: a name nobody can guess, one instance, closed to every other account and computer.
 * Nothing waits for ever: opening it, telling who opened it and writing each return at once.
 */
public final class OfferedPipe implements AutoCloseable {

    private static final ValueLayout.OfInt WORD = ValueLayout.JAVA_INT;

    private static final MemoryLayout POINTER = ValueLayout.ADDRESS;

    /** Written by us alone, and only the first of its name. */
    private static final int OUTBOUND_FIRST = 0x2 | 0x80000;

    /** Bytes, answering at once, for no other computer. */
    private static final int AT_ONCE_LOCAL = 0x1 | 0x8;

    private static final int CONNECTED = 535;

    private static final int LISTENING = 536;

    private static final long REFUSED = -1;

    private static final StructLayout ERROR = Linker.Option.captureStateLayout();

    private static final long ERROR_AT =
            ERROR.byteOffset(MemoryLayout.PathElement.groupElement("GetLastError"));

    private final String name;

    private final int room;

    private final MemorySegment handle;

    private boolean closed;

    /** Looked up at the first pipe, so that no other system has to have the functions. */
    private static final class Native {

        private static final SymbolLookup KERNEL =
                SymbolLookup.libraryLookup("kernel32.dll", Arena.global());

        private static final SymbolLookup ACCOUNTS =
                SymbolLookup.libraryLookup("advapi32.dll", Arena.global());

        static final MethodHandle DESCRIPTOR =
                of(
                        ACCOUNTS,
                        "ConvertStringSecurityDescriptorToSecurityDescriptorW",
                        FunctionDescriptor.of(WORD, POINTER, WORD, POINTER, POINTER));

        static final MethodHandle FREE =
                of(KERNEL, "LocalFree", FunctionDescriptor.of(ValueLayout.ADDRESS, POINTER));

        static final MethodHandle CREATE =
                of(
                        KERNEL,
                        "CreateNamedPipeW",
                        FunctionDescriptor.of(
                                ValueLayout.ADDRESS,
                                POINTER,
                                WORD,
                                WORD,
                                WORD,
                                WORD,
                                WORD,
                                WORD,
                                POINTER));

        static final MethodHandle CONNECT =
                of(KERNEL, "ConnectNamedPipe", FunctionDescriptor.of(WORD, POINTER, POINTER));

        static final MethodHandle CLIENT =
                of(
                        KERNEL,
                        "GetNamedPipeClientProcessId",
                        FunctionDescriptor.of(WORD, POINTER, POINTER));

        static final MethodHandle WRITE =
                of(
                        KERNEL,
                        "WriteFile",
                        FunctionDescriptor.of(WORD, POINTER, POINTER, WORD, POINTER, POINTER));

        static final MethodHandle CLOSE =
                of(KERNEL, "CloseHandle", FunctionDescriptor.of(WORD, POINTER));

        private static MethodHandle of(
                final SymbolLookup library, final String name, final FunctionDescriptor shape) {
            return Linker.nativeLinker()
                    .downcallHandle(
                            library.find(name).orElseThrow(),
                            shape,
                            Linker.Option.captureCallState("GetLastError"));
        }
    }

    private OfferedPipe(final String name, final int room, final MemorySegment handle) {
        this.name = name;
        this.room = room;
        this.handle = handle;
    }

    /**
     * Makes a pipe of a new name.
     *
     * @param room The most bytes it is going to offer.
     * @return The pipe.
     * @throws IOException If Windows refuses.
     */
    public static OfferedPipe open(final int room) throws IOException {
        final byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        final String name = "\\\\.\\pipe\\porelo-" + HexFormat.of().formatHex(random);
        final String own = WindowsCalls.brought().account();
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment error = arena.allocate(ERROR);
            final MemorySegment descriptor = arena.allocate(ValueLayout.ADDRESS);
            // One entry, for this account alone, and nothing taken over.
            final int read =
                    (int)
                            Native.DESCRIPTOR.invokeExact(
                                    error,
                                    wide(arena, "O:" + own + "D:P(A;;GA;;;" + own + ")"),
                                    1,
                                    descriptor,
                                    MemorySegment.NULL);
            require(read != 0, "an access list", error);
            final MemorySegment list = descriptor.get(ValueLayout.ADDRESS, 0);
            try {
                final MemorySegment security = arena.allocate(24, 8);
                security.set(WORD, 0, 24);
                security.set(ValueLayout.ADDRESS, 8, list);
                final MemorySegment handle =
                        (MemorySegment)
                                Native.CREATE.invokeExact(
                                        error,
                                        wide(arena, name),
                                        OUTBOUND_FIRST,
                                        AT_ONCE_LOCAL,
                                        1,
                                        room,
                                        0,
                                        0,
                                        security);
                require(handle.address() != REFUSED, "a pipe", error);
                return new OfferedPipe(name, room, handle);
            } finally {
                final MemorySegment left = (MemorySegment) Native.FREE.invokeExact(error, list);
                assert left.address() == 0;
            }
        } catch (IOException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IOException("Windows could not be asked for a pipe: " + ex, ex);
        }
    }

    /**
     * Returns the pipe's name, which a program opens like a file.
     *
     * @return The name.
     */
    public String name() {
        return name;
    }

    /**
     * Tells which process has opened the pipe.
     *
     * @return Its number; 0 while none has.
     * @throws IOException If Windows does not say.
     */
    public long opener() throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment error = arena.allocate(ERROR);
            final int connected =
                    (int) Native.CONNECT.invokeExact(error, handle, MemorySegment.NULL);
            final int code = error.get(WORD, ERROR_AT);
            if (connected != 0 || code == LISTENING) {
                return 0;
            }
            require(code == CONNECTED, "who opened the pipe", error);
            final MemorySegment process = arena.allocate(WORD);
            final int told = (int) Native.CLIENT.invokeExact(error, handle, process);
            require(told != 0, "who opened the pipe", error);
            return Integer.toUnsignedLong(process.get(WORD, 0));
        } catch (IOException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IOException("Windows could not be asked for the pipe: " + ex, ex);
        }
    }

    /**
     * Gives the bytes to the process that opened the pipe and closes it: it reads them to their
     * end, and nobody after it.
     *
     * @param bytes The bytes, no more than the room asked for.
     * @throws IOException If Windows does not take them all at once.
     */
    public void give(final byte[] bytes) throws IOException {
        if (bytes.length > room) {
            throw new IOException("the pipe has room for " + room + " bytes only");
        }
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment error = arena.allocate(ERROR);
            final MemorySegment written = arena.allocate(WORD);
            final MemorySegment held = arena.allocate(bytes.length);
            MemorySegment.copy(bytes, 0, held, ValueLayout.JAVA_BYTE, 0, bytes.length);
            try {
                final int done =
                        (int)
                                Native.WRITE.invokeExact(
                                        error,
                                        handle,
                                        held,
                                        bytes.length,
                                        written,
                                        MemorySegment.NULL);
                require(done != 0 && written.get(WORD, 0) == bytes.length, "the pipe", error);
            } finally {
                held.fill((byte) 0);
            }
        } catch (IOException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IOException("Windows could not be asked for the pipe: " + ex, ex);
        }
        close();
    }

    /** Closes the pipe; what was given is still read by the process that opened it. */
    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment error = arena.allocate(ERROR);
            require((int) Native.CLOSE.invokeExact(error, handle) != 0, "the pipe's end", error);
        } catch (IOException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IOException("Windows could not be asked for the pipe: " + ex, ex);
        }
    }

    private static MemorySegment wide(final Arena arena, final String text) {
        return arena.allocateFrom(text, StandardCharsets.UTF_16LE);
    }

    private static void require(final boolean done, final String what, final MemorySegment error)
            throws IOException {
        if (!done) {
            throw new IOException(
                    "Windows refused " + what + " (error " + error.get(WORD, ERROR_AT) + ")");
        }
    }
}
