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
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Looks at the files below one folder with that folder as the root of every path, for a tree
 * somebody else fills: no link in it leads out, wherever it points.
 *
 * <p>Every lookup starts at the root's own descriptor and is held in it by the kernel ({@code
 * openat2} with {@code RESOLVE_IN_ROOT}); a descriptor is never turned back into a path. A link is
 * read and gone on with here, and the kernel is asked for paths without any, so where a path ended
 * is known by its name in the tree, and a folder exchanged for a link meanwhile is refused.
 *
 * <p>Nothing but a folder is ever opened to be read, so neither a pipe nor a device can block or do
 * anything. Names and paths hold one character for each byte, since a name need not be text.
 */
public final class RootedFiles implements AutoCloseable {

    /** The most links one path may lead over, as the kernel's own bound. */
    private static final int MOST_LINKS = 40;

    /** The most bytes a path has on Linux, its end included. */
    private static final int LONGEST_PATH = 4096;

    private static final int CURRENT_FOLDER = -100;

    private static final int CLOSE_ON_EXEC = 0x80000;

    /** Names a file without opening it. */
    private static final int NAME_ONLY = 0x200000;

    private static final long NO_MAGIC_LINKS = 0x02;

    private static final long NO_LINKS = 0x04;

    private static final long IN_ROOT = 0x10;

    /** The same number on every architecture. */
    private static final long OPENAT2 = 437;

    private static final int EMPTY_PATH = 0x1000;

    /** Asks for the type, the mode and the size. */
    private static final int TYPE_MODE_SIZE = 0x203;

    private static final int STAT_BYTES = 256;

    private static final int STAT_MODE = 28;

    private static final int STAT_SIZE = 40;

    private static final int NAMES_BYTES = 64 * 1024;

    private static final int ENTRY_LENGTH = 16;

    private static final int ENTRY_NAME = 19;

    private static final int EPERM = 1;

    private static final int ENOENT = 2;

    private static final int EACCES = 13;

    private static final int ENOTDIR = 20;

    private static final int ENAMETOOLONG = 36;

    private static final int ELOOP = 40;

    private static final MemoryLayout STATE = Linker.Option.captureStateLayout();

    private static final VarHandle ERRNO =
            STATE.varHandle(MemoryLayout.PathElement.groupElement("errno"));

    private final int root;

    /** Folders that stand at a place of the tree, over what the tree has there. */
    private final Map<String, Integer> mounted = new HashMap<>();

    /** What a file is. */
    public enum Kind {
        /** A plain file. */
        FILE,
        /** A folder. */
        FOLDER,
        /** A symbolic link. */
        LINK,
        /** A pipe, a socket or a device. */
        OTHER
    }

    /**
     * Where a path ends.
     *
     * @param path Its place in the tree, without a link, {@code .} or {@code ..} in it.
     * @param kind What is there; never a link.
     * @param bytes A plain file's size, 0 for all else.
     */
    public record Place(String path, Kind kind, long bytes) {}

    /** Nothing is at a path, or it cannot be got to. */
    public static final class NotThere extends IOException {

        private static final long serialVersionUID = 1L;

        NotThere(final String why) {
            super(why);
        }
    }

    /** Something is at a path that this account may not look at. */
    public static final class NoAccess extends IOException {

        private static final long serialVersionUID = 1L;

        NoAccess(final String why) {
            super(why);
        }
    }

    private RootedFiles(final int root) {
        this.root = root;
    }

    /**
     * Takes a folder of this machine as the root.
     *
     * @param folder The folder, by a path of this machine.
     * @return The files in it.
     * @throws IOException When it cannot be opened, or the kernel lacks the call.
     */
    public static RootedFiles in(final Path folder) throws IOException {
        if (!System.getProperty("os.name").equals("Linux")) {
            throw new IOException("a folder is taken as a root on Linux alone");
        }
        return new RootedFiles(
                open(
                        CURRENT_FOLDER,
                        folder.toAbsolutePath().toString().getBytes(StandardCharsets.UTF_8),
                        NAME_ONLY | CLOSE_ON_EXEC | folderOnly(),
                        NO_MAGIC_LINKS));
    }

    /**
     * Puts another folder of this machine at a place of the tree, as a mount does: a path goes on
     * in it, and neither a link nor {@code ..} in it leads anywhere but to a place of the tree.
     *
     * @param place The place, absolute and without a link in it.
     * @param folder The folder, by a path of this machine without a link in it.
     * @param identity Which folder it has to be.
     * @throws NotThere When another one stands there.
     * @throws NoAccess When it may not be looked at.
     * @throws IOException When it cannot be opened.
     */
    public void mount(
            final String place, final Path folder, final ClosedDirectories.Identity identity)
            throws IOException {
        final int fd =
                open(
                        CURRENT_FOLDER,
                        folder.toString().getBytes(StandardCharsets.UTF_8),
                        NAME_ONLY | CLOSE_ON_EXEC | folderOnly(),
                        NO_LINKS | NO_MAGIC_LINKS);
        boolean taken = false;
        try {
            // What was opened is judged, not the path, which can lead elsewhere by now.
            if (!ClosedDirectories.Identity.of(Path.of("/proc/self/fd/" + fd)).equals(identity)) {
                throw new NotThere("another folder stands there");
            }
            final Integer before = mounted.put(place, fd);
            taken = true;
            if (before != null) {
                close(before);
            }
        } finally {
            if (!taken) {
                close(fd);
            }
        }
    }

    /**
     * Finds where a path ends, over every link in it.
     *
     * @param path The path from the root, one character for each byte.
     * @param closed Tells of a place, by its path, that nothing below it is looked at.
     * @return The place.
     * @throws NotThere When it leads nowhere or in a ring.
     * @throws NoAccess When it leads below a closed place or may not be looked at.
     * @throws IOException When the kernel refuses for another reason.
     */
    public Place find(final String path, final Predicate<String> closed) throws IOException {
        final Deque<String> left = new ArrayDeque<>(Arrays.asList(path.split("/")));
        String at = "";
        Kind kind = Kind.FOLDER;
        long bytes = 0;
        int links = 0;
        while (!left.isEmpty()) {
            final String part = left.pop();
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (part.equals("..")) {
                at = at.isEmpty() ? "" : at.substring(0, at.lastIndexOf('/'));
                kind = Kind.FOLDER;
                bytes = 0;
                continue;
            }
            if (closed.test(at.isEmpty() ? "/" : at)) {
                throw new NoAccess("below a closed place");
            }
            final String next = at + "/" + part;
            final int fd = named(next);
            try {
                final Place found = stat(fd, next);
                if (found.kind() == Kind.LINK) {
                    if (++links > MOST_LINKS) {
                        throw new NotThere("too many links");
                    }
                    final String target = target(fd);
                    if (target.startsWith("/")) {
                        at = "";
                    }
                    final String[] parts = target.split("/");
                    for (int i = parts.length - 1; i >= 0; i--) {
                        left.push(parts[i]);
                    }
                    kind = Kind.FOLDER;
                    bytes = 0;
                    continue;
                }
                if (found.kind() != Kind.FOLDER && !left.isEmpty()) {
                    throw new NotThere("a file is no folder");
                }
                at = next;
                kind = found.kind();
                bytes = found.bytes();
            } finally {
                close(fd);
            }
        }
        return new Place(at.isEmpty() ? "/" : at, kind, bytes);
    }

    /**
     * Tells whether a link is at a place, without following it.
     *
     * @param path A path without a link before its last name.
     * @return Whether it is one.
     * @throws NotThere When nothing is there.
     * @throws IOException When it cannot be looked at.
     */
    public boolean link(final String path) throws IOException {
        final int fd = named(path);
        try {
            return stat(fd, path).kind() == Kind.LINK;
        } finally {
            close(fd);
        }
    }

    /** Takes the names in a folder, one after the other. */
    @FunctionalInterface
    public interface Names {

        /**
         * Takes one.
         *
         * @param name It, one character for each byte.
         * @throws IOException To end the reading.
         */
        void take(String name) throws IOException;
    }

    /**
     * Reads the names in a folder, in no order.
     *
     * @param path The folder's place, as {@link #find} gave it.
     * @param names Takes each but {@code .} and {@code ..}.
     * @throws NotThere When no folder is there any more.
     * @throws NoAccess When it may not be read.
     * @throws IOException When it cannot be read, or what takes the names ended it.
     */
    public void names(final String path, final Names names) throws IOException {
        final int fd = open(path, CLOSE_ON_EXEC | folderOnly());
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(STATE);
            final MemorySegment buffer = arena.allocate(NAMES_BYTES, Long.BYTES);
            while (true) {
                final long read = Calls.names(errno, fd, buffer);
                if (read < 0) {
                    throw refused(errno);
                }
                if (read == 0) {
                    return;
                }
                for (long at = 0; at < read; ) {
                    final int length =
                            Short.toUnsignedInt(
                                    buffer.get(ValueLayout.JAVA_SHORT, at + ENTRY_LENGTH));
                    final String name =
                            buffer.getString(at + ENTRY_NAME, StandardCharsets.ISO_8859_1);
                    if (!name.equals(".") && !name.equals("..")) {
                        names.take(name);
                    }
                    at += length;
                }
            }
        } finally {
            close(fd);
        }
    }

    @Override
    public void close() throws IOException {
        try {
            for (final int fd : mounted.values()) {
                close(fd);
            }
        } finally {
            close(root);
        }
    }

    /** What the kernel is held to below the root. */
    private static final long INSIDE = IN_ROOT | NO_LINKS | NO_MAGIC_LINKS;

    /** Names what is at a path, a link itself where one is there. */
    private int named(final String path) throws IOException {
        return open(path, NAME_ONLY | CLOSE_ON_EXEC | NoFollowFlag.here());
    }

    /** Opens a place without a link in it, in the folder that stands there. */
    private int open(final String path, final int flags) throws IOException {
        for (final Map.Entry<String, Integer> each : mounted.entrySet()) {
            final String place = each.getKey();
            if (path.equals(place) || path.startsWith(place + "/")) {
                return open(
                        each.getValue(),
                        bytes("/" + path.substring(place.length())),
                        flags,
                        INSIDE);
            }
        }
        return open(root, bytes(path), flags, INSIDE);
    }

    private static byte[] bytes(final String path) {
        return path.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static int folderOnly() {
        // The AArch64 ABI assigns the bit differently.
        return System.getProperty("os.arch").equals("aarch64") ? 0x4000 : 0x10000;
    }

    private static int open(
            final int from, final byte[] path, final int flags, final long resolving)
            throws IOException {
        if (path.length >= LONGEST_PATH) {
            throw new NotThere("the path is too long");
        }
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(STATE);
            final MemorySegment name = arena.allocate(path.length + 1L);
            MemorySegment.copy(path, 0, name, ValueLayout.JAVA_BYTE, 0, path.length);
            final MemorySegment how = arena.allocate(ValueLayout.JAVA_LONG, 3);
            how.setAtIndex(ValueLayout.JAVA_LONG, 0, flags);
            how.setAtIndex(ValueLayout.JAVA_LONG, 2, resolving);
            final long fd = Calls.open(errno, from, name, how);
            if (fd < 0) {
                throw refused(errno);
            }
            return (int) fd;
        }
    }

    private static Place stat(final int fd, final String path) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(STATE);
            final MemorySegment found = arena.allocate(STAT_BYTES, Long.BYTES);
            if (Calls.stat(errno, fd, arena.allocateFrom(""), found) != 0) {
                throw refused(errno);
            }
            final Kind kind =
                    switch (found.get(ValueLayout.JAVA_SHORT, STAT_MODE) >> 12 & 0xf) {
                        case 010 -> Kind.FILE;
                        case 004 -> Kind.FOLDER;
                        case 012 -> Kind.LINK;
                        default -> Kind.OTHER;
                    };
            return new Place(
                    path,
                    kind,
                    kind == Kind.FILE ? found.get(ValueLayout.JAVA_LONG, STAT_SIZE) : 0);
        }
    }

    private static String target(final int link) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment errno = arena.allocate(STATE);
            final MemorySegment buffer = arena.allocate(LONGEST_PATH);
            final long length = Calls.target(errno, link, arena.allocateFrom(""), buffer);
            if (length < 0) {
                throw refused(errno);
            }
            if (length == 0 || length == LONGEST_PATH) {
                throw new NotThere("the link names no path");
            }
            return new String(
                    buffer.asSlice(0, length).toArray(ValueLayout.JAVA_BYTE),
                    StandardCharsets.ISO_8859_1);
        }
    }

    /** What the kernel said, without the path, which is somebody else's text. */
    private static IOException refused(final MemorySegment errno) {
        final int said = (int) ERRNO.get(errno, 0L);
        return switch (said) {
            case ENOENT, ENOTDIR, ELOOP, ENAMETOOLONG -> new NotThere("errno=" + said);
            case EACCES, EPERM -> new NoAccess("errno=" + said);
            default -> new IOException("the kernel refused a file, errno=" + said);
        };
    }

    private static void close(final int fd) throws IOException {
        if (Calls.close(fd) != 0) {
            throw new IOException("a file could not be closed");
        }
    }

    /** Looked up with the first call, so a program that makes none needs no symbol. */
    private static final class Calls {

        private static final MethodHandle SYSCALL =
                handle(
                        "syscall",
                        FunctionDescriptor.of(
                                ValueLayout.JAVA_LONG,
                                ValueLayout.JAVA_LONG,
                                ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS,
                                ValueLayout.JAVA_LONG));

        private static final MethodHandle STATX =
                handle(
                        "statx",
                        FunctionDescriptor.of(
                                ValueLayout.JAVA_INT,
                                ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS,
                                ValueLayout.JAVA_INT,
                                ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS));

        private static final MethodHandle READLINKAT =
                handle(
                        "readlinkat",
                        FunctionDescriptor.of(
                                ValueLayout.JAVA_LONG,
                                ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS,
                                ValueLayout.JAVA_LONG));

        private static final MethodHandle GETDENTS =
                handle(
                        "getdents64",
                        FunctionDescriptor.of(
                                ValueLayout.JAVA_LONG,
                                ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS,
                                ValueLayout.JAVA_LONG));

        private static final MethodHandle CLOSE =
                Linker.nativeLinker()
                        .downcallHandle(
                                symbol("close"),
                                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

        private static MethodHandle handle(final String name, final FunctionDescriptor shape) {
            return Linker.nativeLinker()
                    .downcallHandle(symbol(name), shape, Linker.Option.captureCallState("errno"));
        }

        private static MemorySegment symbol(final String name) {
            return Linker.nativeLinker()
                    .defaultLookup()
                    .find(name)
                    .orElseThrow(
                            () ->
                                    new HardeningException(
                                            "Symbol '" + name + "' not found in libc"));
        }

        static long open(
                final MemorySegment errno,
                final int from,
                final MemorySegment path,
                final MemorySegment how) {
            try {
                return (long) SYSCALL.invokeExact(errno, OPENAT2, from, path, how, how.byteSize());
            } catch (final Throwable ex) {
                throw new HardeningException("openat2 could not be called", ex);
            }
        }

        static int stat(
                final MemorySegment errno,
                final int fd,
                final MemorySegment empty,
                final MemorySegment found) {
            try {
                return (int) STATX.invokeExact(errno, fd, empty, EMPTY_PATH, TYPE_MODE_SIZE, found);
            } catch (final Throwable ex) {
                throw new HardeningException("statx could not be called", ex);
            }
        }

        static long target(
                final MemorySegment errno,
                final int link,
                final MemorySegment empty,
                final MemorySegment buffer) {
            try {
                return (long) READLINKAT.invokeExact(errno, link, empty, buffer, buffer.byteSize());
            } catch (final Throwable ex) {
                throw new HardeningException("readlinkat could not be called", ex);
            }
        }

        static long names(final MemorySegment errno, final int folder, final MemorySegment buffer) {
            try {
                return (long) GETDENTS.invokeExact(errno, folder, buffer, buffer.byteSize());
            } catch (final Throwable ex) {
                throw new HardeningException("getdents64 could not be called", ex);
            }
        }

        static int close(final int fd) {
            try {
                return (int) CLOSE.invokeExact(fd);
            } catch (final Throwable ex) {
                throw new HardeningException("close could not be called", ex);
            }
        }
    }
}
