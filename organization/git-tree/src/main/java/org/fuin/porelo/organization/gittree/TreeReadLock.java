package org.fuin.porelo.organization.gittree;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.fuin.porelo.core.process.ReadTimings;
import org.fuin.porelo.wire.OwnerOnlyPaths;

/** Serializes the whole read transaction, so a late old fetch cannot undo a newer trust record. */
final class TreeReadLock {
    private static final ConcurrentHashMap<Path, ReentrantLock> HELD = new ConcurrentHashMap<>();

    private TreeReadLock() {}

    @FunctionalInterface
    interface Read<T> {
        T run() throws IOException;
    }

    static <T> T holding(Path state, Read<T> read) throws IOException {
        final Path directory = state.toAbsolutePath().normalize();
        final Path path = directory.resolve("read.lock");
        final ReentrantLock local = HELD.computeIfAbsent(path, ignored -> new ReentrantLock());
        ReadTimings.measure(
                ReadTimings.Phase.WAIT,
                () -> {
                    try {
                        local.lockInterruptibly();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IOException("the organization read was interrupted", ex);
                    }
                    return Boolean.TRUE;
                });
        try {
            GitTreeStore.closed(directory);
            OwnerOnlyPaths.close(directory);
            try {
                OwnerOnlyPaths.create(path);
            } catch (FileAlreadyExistsException ex) {
                // Made by an earlier read.
            }
            try (FileChannel channel =
                            FileChannel.open(
                                    path, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                    FileLock held = ReadTimings.measure(ReadTimings.Phase.WAIT, channel::lock)) {
                return read.run();
            }
        } finally {
            local.unlock();
        }
    }
}
