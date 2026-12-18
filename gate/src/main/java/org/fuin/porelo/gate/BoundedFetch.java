package org.fuin.porelo.gate;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.fuin.porelo.core.process.CommandException;
import org.jspecify.annotations.Nullable;

/** A fetch from a source that may send more than this machine should take. */
final class BoundedFetch {

    private BoundedFetch() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Runs a fetch and calls it off when its folder grows past the bound.
     *
     * @param folder The folder it fetches into.
     * @param most The most bytes the folder may hold.
     * @param large Set when it was called off for its size.
     * @param fetch The fetch.
     * @return What the source answered, or {@code null} when there is no answer.
     */
    static SourceRemote.@Nullable Reply run(
            final Path folder,
            final long most,
            final boolean[] large,
            final java.util.function.Supplier<SourceRemote.Reply> fetch) {
        final List<SourceRemote.Reply> reply = new ArrayList<>();
        final List<RuntimeException> failed = new ArrayList<>();
        final Thread fetching =
                Thread.ofVirtual()
                        .name("source-fetch")
                        .start(
                                () -> {
                                    try {
                                        reply.add(fetch.get());
                                    } catch (final RuntimeException ex) {
                                        failed.add(ex);
                                    }
                                });
        try {
            while (!fetching.join(java.time.Duration.ofMillis(500))) {
                if (!large[0] && size(folder) > most) {
                    large[0] = true;
                    fetching.interrupt();
                }
            }
        } catch (final InterruptedException ex) {
            fetching.interrupt();
            Thread.currentThread().interrupt();
            throw new GateException("the fetch was called off", ex);
        }
        if (!large[0] && !failed.isEmpty()) {
            // A command that failed to run names its arguments, the address among them.
            if (failed.getFirst() instanceof CommandException) {
                return null;
            }
            throw failed.getFirst();
        }
        return reply.isEmpty() ? null : reply.getFirst();
    }

    static long size(final Path folder) {
        final long[] bytes = new long[1];
        walk(
                folder,
                file -> {
                    try {
                        bytes[0] += Files.size(file);
                    } catch (final IOException ex) {
                        // Git moves its files while they are counted.
                    }
                });
        return bytes[0];
    }

    private static void walk(final Path folder, final Consumer<Path> files) {
        try {
            Files.walkFileTree(
                    folder,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(
                                final Path file, final BasicFileAttributes attributes) {
                            files.accept(file);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(
                                final Path file, final IOException failed) {
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(
                                final Path directory, final @Nullable IOException failed) {
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (final IOException ex) {
            throw new UncheckedIOException("Cannot look into " + folder, ex);
        }
    }
}
