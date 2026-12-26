package org.fuin.porelo.core.process;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.util.function.Consumer;

/**
 * Tells when nobody reads this process's standard output any more, without writing to it.
 *
 * <p>The end of standard input does not say it: a client that has sent its whole request and waits
 * for the answer ends it too.
 */
public final class OutputWatch implements AutoCloseable {

    private static final int STANDARD_OUTPUT = 1;

    /** How long one question may take, so that a closed watch ends soon. */
    private static final int WAIT_MILLIS = 500;

    private static final int EINTR = 4;

    private static final int POLLERR = 0x8;

    private static final int POLLHUP = 0x10;

    private volatile boolean closed;

    private OutputWatch() {}

    /**
     * Watches this process's standard output until it has no reader or the watch is closed.
     *
     * @param gone Run once when nobody reads it any more.
     * @param refused Told why when it cannot be asked; nothing is watched then.
     * @return The watch.
     */
    public static OutputWatch start(final Runnable gone, final Consumer<String> refused) {
        return start(STANDARD_OUTPUT, gone, refused);
    }

    static OutputWatch start(
            final int descriptor, final Runnable gone, final Consumer<String> refused) {
        final OutputWatch watch = new OutputWatch();
        // A platform thread: the native call would hold a virtual thread's carrier.
        Thread.ofPlatform()
                .daemon(true)
                .name("output-watch")
                .start(() -> watch.run(descriptor, gone, refused));
        return watch;
    }

    private void run(final int descriptor, final Runnable gone, final Consumer<String> refused) {
        try {
            while (!closed) {
                if (unread(descriptor, WAIT_MILLIS)) {
                    if (!closed) gone.run();
                    return;
                }
            }
        } catch (final IOException ex) {
            if (!closed) refused.accept(String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Asks the kernel whether a descriptor's other end is gone.
     *
     * @param descriptor The descriptor.
     * @param millis How long to wait for that to happen.
     * @return Whether it is; {@code false} when the time passed.
     * @throws IOException If the descriptor cannot be asked.
     */
    static boolean unread(final int descriptor, final int millis) throws IOException {
        final int result;
        final int errno;
        final int found;
        try (Arena arena = Arena.ofConfined()) {
            // struct pollfd {int fd; short events; short revents;}, with no event asked for: an
            // error and a hang-up are reported unasked.
            final MemorySegment asked = arena.allocate(8, 4);
            asked.set(ValueLayout.JAVA_INT, 0, descriptor);
            final MemorySegment state = arena.allocate(Native.STATE);
            result = (int) Native.POLL.invokeExact(state, asked, 1L, millis);
            errno = (int) Native.ERRNO.get(state, 0L);
            found = asked.get(ValueLayout.JAVA_SHORT, 6);
        } catch (final Throwable ex) {
            throw new IOException("poll cannot be called: " + ex, ex);
        }
        if (result < 0) {
            if (errno == EINTR) return false;
            throw new IOException("poll failed, errno=" + errno);
        }
        if (result == 0) return false;
        if ((found & (POLLERR | POLLHUP)) != 0) return true;
        throw new IOException("poll does not know the descriptor");
    }

    /** Ends the watch. */
    @Override
    public void close() {
        closed = true;
    }

    /** Made at the first question, so that a system without the call refuses that alone. */
    private static final class Native {
        private static final Linker LINKER = Linker.nativeLinker();

        private static final MemoryLayout STATE = Linker.Option.captureStateLayout();

        private static final VarHandle ERRNO =
                STATE.varHandle(MemoryLayout.PathElement.groupElement("errno"));

        private static final MethodHandle POLL =
                LINKER.downcallHandle(
                        LINKER.defaultLookup().find("poll").orElseThrow(),
                        FunctionDescriptor.of(
                                ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS,
                                ValueLayout.JAVA_LONG,
                                ValueLayout.JAVA_INT),
                        Linker.Option.captureCallState("errno"));
    }
}
