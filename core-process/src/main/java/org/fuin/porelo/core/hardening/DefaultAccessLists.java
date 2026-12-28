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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The default access list a folder hands on to what is made in it.
 *
 * <p>Where a folder has one, the kernel ignores the umask {@link OwnerOnlyFiles} sets, for this
 * process and for every child such as git, and a folder made there gets the list as well. So the
 * list is taken from Porelo's own folders, and only from them: one on a folder above is the
 * person's.
 */
public final class DefaultAccessLists {

    private static final String NAME = "system.posix_acl_default";

    /** The most bytes an attribute has on Linux. */
    private static final int MOST_BYTES = 65_536;

    /** The bytes of one entry of a list. */
    private static final int ENTRY = 8;

    /** The tag of the owning group's entry. */
    private static final int GROUP = 0x04;

    /** The tag of the entry that bounds every named account and group, and the owning one. */
    private static final int MASK = 0x10;

    /** The tag of everybody else's entry. */
    private static final int OTHERS = 0x20;

    /** The right to write, in an entry's rights. */
    private static final int WRITE = 2;

    private static final int ENOENT = 2;

    private static final int ENODATA = 61;

    private static final int EOPNOTSUPP = 95;

    private static final MemoryLayout ERRNO_LAYOUT = Linker.Option.captureStateLayout();

    private static final VarHandle ERRNO =
            ERRNO_LAYOUT.varHandle(MemoryLayout.PathElement.groupElement("errno"));

    private DefaultAccessLists() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Takes the list from each of Porelo's own folders. One that is missing below a folder with a
     * list is made first, since its first writer may be any program and would get the list with it;
     * without such a list nothing is made.
     *
     * @param folders Porelo's own folders.
     * @throws IOException If a list cannot be read or removed, or a folder cannot be made, naming
     *     the folder.
     */
    public static void removeFrom(final List<Path> folders) throws IOException {
        // The outer first: one that lies in another would else make that one open to others.
        final List<Path> outerFirst =
                folders.stream()
                        .map(folder -> folder.toAbsolutePath().normalize())
                        .sorted(Comparator.comparingInt(Path::getNameCount))
                        .toList();
        for (final Path folder : outerFirst) {
            if (!Files.exists(folder)) {
                final Path above = standing(folder);
                if (above == null || !on(above.toRealPath())) {
                    continue;
                }
                make(folder);
            }
            // A person may have put the folder elsewhere by a link; the calls follow none.
            remove(folder.toRealPath());
        }
    }

    /**
     * Tells whether a folder hands a list on.
     *
     * @param folder The folder; a link is not followed.
     * @return False also where the file system knows no such list or the folder is gone.
     * @throws IOException If the system does not say.
     */
    public static boolean on(final Path folder) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(ERRNO_LAYOUT);
            final long size =
                    (long)
                            Calls.GET.invokeExact(
                                    errno,
                                    arena.allocateFrom(folder.toString()),
                                    arena.allocateFrom(NAME),
                                    MemorySegment.NULL,
                                    0L);
            return size >= 0 || !none(errno, "read", folder);
        } catch (final IOException ex) {
            throw ex;
        } catch (final Throwable ex) {
            throw new HardeningException("lgetxattr could not be called", ex);
        }
    }

    /**
     * Tells whether a folder hands on a list that lets others than the owner write: what is made in
     * it is then open to them, whatever the umask.
     *
     * @param folder The folder; a link is not followed.
     * @return False also where there is no list.
     * @throws IOException If the system does not say.
     */
    public static boolean letsOthersWrite(final Path folder) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(ERRNO_LAYOUT);
            final MemorySegment list = arena.allocate(MOST_BYTES);
            final long size =
                    (long)
                            Calls.GET.invokeExact(
                                    errno,
                                    arena.allocateFrom(folder.toString()),
                                    arena.allocateFrom(NAME),
                                    list,
                                    (long) MOST_BYTES);
            if (size < 0) {
                none(errno, "read", folder);
                return false;
            }
            return letsOthersWrite(list.asSlice(0, size).asByteBuffer());
        } catch (final IOException ex) {
            throw ex;
        } catch (final Throwable ex) {
            throw new HardeningException("lgetxattr could not be called", ex);
        }
    }

    /**
     * Reads a list as the kernel stores it: a version of four bytes, then for each entry its tag
     * and rights, two bytes each, and an id of four. A mask, where there is one, takes the group's
     * place in the mode of what is made, and bounds every named account and group.
     */
    private static boolean letsOthersWrite(final ByteBuffer list) {
        list.order(ByteOrder.LITTLE_ENDIAN).position(Integer.BYTES);
        int group = 0;
        int others = 0;
        int mask = -1;
        while (list.remaining() >= ENTRY) {
            final int tag = list.getShort();
            final int rights = list.getShort();
            list.getInt();
            switch (tag) {
                case GROUP -> group = rights;
                case MASK -> mask = rights;
                case OTHERS -> others = rights;
                default -> {}
            }
        }
        return (((mask < 0 ? group : mask) | others) & WRITE) != 0;
    }

    /**
     * Takes the list from a folder. None there is no error.
     *
     * @param folder The folder; a link is not followed.
     * @throws IOException If it cannot be removed.
     */
    public static void remove(final Path folder) throws IOException {
        // Asked first: a file system mounted read-only refuses the removal of a list that is
        // absent.
        if (!on(folder)) {
            return;
        }
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(ERRNO_LAYOUT);
            final int result =
                    (int)
                            Calls.REMOVE.invokeExact(
                                    errno,
                                    arena.allocateFrom(folder.toString()),
                                    arena.allocateFrom(NAME));
            if (result != 0) {
                none(errno, "removed", folder);
            }
        } catch (final IOException ex) {
            throw ex;
        } catch (final Throwable ex) {
            throw new HardeningException("lremovexattr could not be called", ex);
        }
    }

    private static boolean none(final MemorySegment errno, final String what, final Path folder)
            throws IOException {
        final int said = (int) ERRNO.get(errno, 0L);
        if (said == ENODATA || said == EOPNOTSUPP || said == ENOENT) {
            return true;
        }
        throw new IOException(
                "the default access list of " + folder + " cannot be " + what + ", errno=" + said);
    }

    private static @Nullable Path standing(final Path folder) {
        Path at = folder.toAbsolutePath().getParent();
        while (at != null && !Files.exists(at)) {
            at = at.getParent();
        }
        return at;
    }

    private static void make(final Path folder) throws IOException {
        Directories.create(folder.toAbsolutePath().getParent());
        try {
            Files.createDirectory(
                    folder,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
        } catch (final FileAlreadyExistsException ex) {
            // Another program of Porelo made it meanwhile.
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
                throw ex;
            }
        }
    }

    /** Looked up with the first call, so a program that makes none needs neither symbol. */
    private static final class Calls {

        private static final MethodHandle GET =
                handle(
                        "lgetxattr",
                        FunctionDescriptor.of(
                                ValueLayout.JAVA_LONG,
                                ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS,
                                ValueLayout.JAVA_LONG));

        private static final MethodHandle REMOVE =
                handle(
                        "lremovexattr",
                        FunctionDescriptor.of(
                                ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));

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
