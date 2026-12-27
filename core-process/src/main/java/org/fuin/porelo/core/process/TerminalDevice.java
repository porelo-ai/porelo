package org.fuin.porelo.core.process;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import org.fuin.porelo.core.hardening.HardeningException;
import org.jspecify.annotations.Nullable;

/** Which terminal a descriptor of this process is, on a system that has no {@code /proc}. */
public final class TerminalDevice {

    private TerminalDevice() {}

    /** Looked up at the first question, so that no other system has to have the function. */
    private static final class Native {

        private static final MethodHandle TTYNAME =
                Linker.nativeLinker()
                        .downcallHandle(
                                Linker.nativeLinker().defaultLookup().find("ttyname").orElseThrow(),
                                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
    }

    /**
     * Asks the system for a descriptor's terminal.
     *
     * @param descriptor The descriptor, 0 for standard input.
     * @return The terminal's device; {@code null} when the descriptor is no terminal.
     */
    public static @Nullable Path of(final int descriptor) {
        // The answer lies in memory the function writes anew at each call.
        synchronized (TerminalDevice.class) {
            try {
                final MemorySegment name = (MemorySegment) Native.TTYNAME.invokeExact(descriptor);
                return name.address() == 0
                        ? null
                        : Path.of(name.reinterpret(Long.MAX_VALUE).getString(0));
            } catch (Throwable ex) {
                throw new HardeningException("Cannot ask which terminal this is", ex);
            }
        }
    }
}
