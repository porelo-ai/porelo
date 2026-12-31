package org.fuin.porelo.core.hardening;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import org.jspecify.annotations.Nullable;

/** The access lists through the kernel's extended attributes, on a descriptor, never a path. */
final class LinuxDirectoryAccess implements DirectoryAccess {

    /** The most bytes an attribute has on Linux. */
    private static final int MOST_BYTES = 65_536;

    private static final int ENODATA = 61;

    private static final int EOPNOTSUPP = 95;

    private static final MemoryLayout ERRNO_LAYOUT = Linker.Option.captureStateLayout();

    private static final VarHandle ERRNO =
            ERRNO_LAYOUT.varHandle(MemoryLayout.PathElement.groupElement("errno"));

    @Override
    public @Nullable AccessList read(final LinuxReadDescriptor directory, final Kind kind)
            throws IOException {
        final byte[] bytes;
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(ERRNO_LAYOUT);
            final MemorySegment list = arena.allocate(MOST_BYTES);
            final long size =
                    (long)
                            Calls.GET.invokeExact(
                                    errno,
                                    directory.number(),
                                    arena.allocateFrom(kind.attribute()),
                                    list,
                                    (long) MOST_BYTES);
            if (size < 0) {
                if ((int) ERRNO.get(errno, 0L) == ENODATA) {
                    return null;
                }
                throw refused(errno, "read");
            }
            bytes = list.asSlice(0, size).toArray(ValueLayout.JAVA_BYTE);
        } catch (final IOException ex) {
            throw ex;
        } catch (final Throwable ex) {
            throw new HardeningException("fgetxattr could not be called", ex);
        }
        return AccessList.read(bytes);
    }

    @Override
    public void write(final LinuxReadDescriptor directory, final Kind kind, final AccessList list)
            throws IOException {
        final byte[] bytes = list.bytes();
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(ERRNO_LAYOUT);
            final int result =
                    (int)
                            Calls.SET.invokeExact(
                                    errno,
                                    directory.number(),
                                    arena.allocateFrom(kind.attribute()),
                                    arena.allocateFrom(ValueLayout.JAVA_BYTE, bytes),
                                    (long) bytes.length,
                                    0);
            if (result != 0) {
                throw refused(errno, "changed");
            }
        } catch (final IOException ex) {
            throw ex;
        } catch (final Throwable ex) {
            throw new HardeningException("fsetxattr could not be called", ex);
        }
    }

    @Override
    public void removeInherited(final LinuxReadDescriptor directory) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(ERRNO_LAYOUT);
            final int result =
                    (int)
                            Calls.REMOVE.invokeExact(
                                    errno,
                                    directory.number(),
                                    arena.allocateFrom(Kind.INHERITED.attribute()));
            if (result != 0 && (int) ERRNO.get(errno, 0L) != ENODATA) {
                throw refused(errno, "removed");
            }
        } catch (final IOException ex) {
            throw ex;
        } catch (final Throwable ex) {
            throw new HardeningException("fremovexattr could not be called", ex);
        }
    }

    private static IOException refused(final MemorySegment errno, final String what) {
        final int said = (int) ERRNO.get(errno, 0L);
        return said == EOPNOTSUPP
                ? new Unsupported()
                : new IOException("the access list cannot be " + what + ", errno=" + said);
    }

    /** Looked up with the first call, so a program that makes none needs no symbol. */
    private static final class Calls {

        private static final MethodHandle GET =
                handle(
                        "fgetxattr",
                        FunctionDescriptor.of(
                                ValueLayout.JAVA_LONG,
                                ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS,
                                ValueLayout.JAVA_LONG));

        private static final MethodHandle SET =
                handle(
                        "fsetxattr",
                        FunctionDescriptor.of(
                                ValueLayout.JAVA_INT,
                                ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS,
                                ValueLayout.JAVA_LONG,
                                ValueLayout.JAVA_INT));

        private static final MethodHandle REMOVE =
                handle(
                        "fremovexattr",
                        FunctionDescriptor.of(
                                ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));

        private static MethodHandle handle(final String name, final FunctionDescriptor shape) {
            final Linker linker = Linker.nativeLinker();
            return linker.downcallHandle(
                    linker.defaultLookup()
                            .find(name)
                            .orElseThrow(
                                    () ->
                                            new HardeningException(
                                                    "Symbol '" + name + "' not found in libc")),
                    shape,
                    Linker.Option.captureCallState("errno"));
        }
    }
}
