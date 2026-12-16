package org.fuin.porelo.core.feature;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/**
 * One open file description of a feature's lock file, opened read-only with {@code O_CLOEXEC}, and
 * the {@code flock(2)} on it. Never {@code fcntl}: on Linux the two kinds do not see each other.
 */
final class FeatureFlock implements AutoCloseable {
    static final int LOCK_SH = 1, LOCK_EX = 2, LOCK_NB = 4;
    static final int ENOENT = 2, EINTR = 4, EAGAIN = 11;

    private static final int O_RDONLY = 0;
    private static final int O_CLOEXEC = 0x80000;
    private static final int O_NONBLOCK = 0x800;

    private static final Linker LINKER = Linker.nativeLinker();
    private static final MemoryLayout ERRNO = Linker.Option.captureStateLayout();
    private static final VarHandle ERROR =
            ERRNO.varHandle(MemoryLayout.PathElement.groupElement("errno"));
    private static final MethodHandle OPEN =
            LINKER.downcallHandle(
                    LINKER.defaultLookup().find("open").orElseThrow(),
                    FunctionDescriptor.of(
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT),
                    Linker.Option.captureCallState("errno"));
    private static final MethodHandle FLOCK =
            LINKER.downcallHandle(
                    LINKER.defaultLookup().find("flock").orElseThrow(),
                    FunctionDescriptor.of(
                            ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT),
                    Linker.Option.captureCallState("errno"));
    private static final MethodHandle CLOSE =
            LINKER.downcallHandle(
                    LINKER.defaultLookup().find("close").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

    private final int descriptor;
    private boolean closed;

    private FeatureFlock(int descriptor) {
        this.descriptor = descriptor;
    }

    /**
     * Opens a lock file read-only.
     *
     * @param path The lock file.
     * @return The open description.
     * @throws NoSuchFileException When the file does not exist: the feature is not installed.
     * @throws IOException When it cannot be opened for another reason, with its errno.
     */
    static FeatureFlock open(Path path) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            final var state = arena.allocate(ERRNO);
            final int fd =
                    (int)
                            OPEN.invokeExact(
                                    state,
                                    arena.allocateFrom(path.toString()),
                                    O_RDONLY | O_CLOEXEC | O_NONBLOCK | noFollow());
            if (fd >= 0) return new FeatureFlock(fd);
            final int error = (int) ERROR.get(state, 0L);
            if (error == ENOENT) throw new NoSuchFileException(path.toString());
            throw new IOException("Cannot open " + path + " (errno " + error + ")");
        } catch (IOException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IOException("Cannot open " + path, ex);
        }
    }

    /** The no-follow bit, which the AArch64 ABI places elsewhere; refused on any other machine. */
    private static int noFollow() throws IOException {
        return switch (System.getProperty("os.arch")) {
            case "amd64", "x86_64" -> 0x20000;
            case "aarch64" -> 0x8000;
            default -> throw new IOException("No no-follow flag known for this architecture");
        };
    }

    /**
     * Tries one {@code flock} without waiting, again after an interruption by a signal.
     *
     * @param operation {@link #LOCK_SH} or {@link #LOCK_EX}; {@link #LOCK_NB} is added.
     * @return 0 when taken, {@link #EAGAIN} when another description holds a lock that excludes it,
     *     any other errno otherwise.
     * @throws IOException When the call itself cannot be made.
     */
    int tryLock(int operation) throws IOException {
        int error;
        do {
            error = attempt(operation | LOCK_NB);
        } while (error == EINTR);
        return error;
    }

    private int attempt(int operation) throws IOException {
        try (Arena arena = Arena.ofConfined()) {
            final var state = arena.allocate(ERRNO);
            if ((int) FLOCK.invokeExact(state, descriptor, operation) == 0) return 0;
            return (int) ERROR.get(state, 0L);
        } catch (Throwable ex) {
            throw new IOException("Cannot call flock", ex);
        }
    }

    /**
     * The device and inode of the file this description is open on, which stay its own after the
     * path is unlinked.
     */
    FileIdentity identity() throws IOException {
        return FileIdentity.of(Path.of("/proc/self/fd/" + descriptor));
    }

    /** The device and inode of a path, without following a symbolic link. */
    static FileIdentity identity(Path path) throws IOException {
        return FileIdentity.of(path, LinkOption.NOFOLLOW_LINKS);
    }

    /** Lets the lock go with the description. */
    @Override
    public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        try {
            if ((int) CLOSE.invokeExact(descriptor) != 0)
                throw new IOException("Cannot close a feature's lock file");
        } catch (IOException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw new IOException("Cannot close a feature's lock file", ex);
        }
    }

    /** A file's device and inode, as {@code stat} gives them and {@code /proc/locks} names them. */
    record FileIdentity(long device, long inode) {
        static FileIdentity of(Path path, LinkOption... options) throws IOException {
            final var attributes = Files.readAttributes(path, "unix:dev,ino", options);
            return new FileIdentity(
                    (Long) java.util.Objects.requireNonNull(attributes.get("dev"), "unix:dev"),
                    (Long) java.util.Objects.requireNonNull(attributes.get("ino"), "unix:ino"));
        }

        /** The device's major number, from glibc's encoding of {@code dev_t}. */
        long major() {
            return ((device >>> 8) & 0xfffL) | ((device >>> 32) & 0xfffff000L);
        }

        /** The device's minor number, from glibc's encoding of {@code dev_t}. */
        long minor() {
            return (device & 0xffL) | ((device >>> 12) & 0xffffff00L);
        }
    }
}
