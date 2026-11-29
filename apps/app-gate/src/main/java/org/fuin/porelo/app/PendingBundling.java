package org.fuin.porelo.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.gate.GitGate;

/** Takes pending work through a private, bounded bundle and removes its scratch files. */
public final class PendingBundling {
    /** The pending ref and the branch it is compared with. */
    public record Request(String name, String branch) {}

    /** The bundle bytes, owned by the caller, and the size reported by its writer. */
    public record Result(byte[] bytes, long size) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Result that
                    && size == that.size
                    && java.util.Arrays.equals(bytes, that.bytes);
        }

        @Override
        public int hashCode() {
            return 31 * java.util.Arrays.hashCode(bytes) + Long.hashCode(size);
        }

        @Override
        public String toString() {
            return "Result[bytes=" + bytes.length + " bytes, size=" + size + "]";
        }
    }

    /** Pending work exceeds the bundle bound. */
    public static final class TooLarge extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final long bytes;

        /** Reports the size the writer gave, which is above the bound. */
        public TooLarge(long bytes) {
            this.bytes = bytes;
        }

        /** Returns the size the writer reported. */
        public long bytes() {
            return bytes;
        }
    }

    /** Scratch space could not be allocated, before bundling started. */
    public static final class NoScratch extends IOException {
        private static final long serialVersionUID = 1L;

        private final IOException failure;

        /** Wraps the failure that refused the scratch space. */
        public NoScratch(IOException cause) {
            super(cause.getMessage(), cause);
            this.failure = cause;
        }

        /** Returns the failure that refused the scratch space. */
        public IOException failure() {
            return failure;
        }
    }

    @FunctionalInterface
    interface Writer {
        long write(String name, String branch, Path file) throws IOException;
    }

    @FunctionalInterface
    interface Scratch {
        Path create() throws IOException;
    }

    private final Writer writer;
    private final Scratch scratch;

    /** Uses the gate and an owner-only temporary directory. */
    public PendingBundling(GitGate gate) {
        this(gate::bundle);
    }

    PendingBundling(Writer writer) {
        this(writer, () -> Files.createTempDirectory("porelo-pending-"));
    }

    PendingBundling(Writer writer, Scratch scratch) {
        this.writer = writer;
        this.scratch = scratch;
    }

    /** Writes, bounds and reads the bundle while keeping its private directory reserved. */
    public Result bundle(Request request) throws IOException {
        final Path file;
        try {
            file = scratch.create().resolve("pending.bundle");
        } catch (IOException ex) {
            throw new NoScratch(ex);
        }
        try {
            final long size = writer.write(request.name(), request.branch(), file);
            if (size > GitGate.BUNDLE_LIMIT) throw new TooLarge(size);
            return new Result(Files.readAllBytes(file), size);
        } finally {
            try {
                Files.deleteIfExists(file);
                Files.deleteIfExists(file.getParent());
            } catch (IOException ex) {
                /* A temporary file left behind harms nothing. */
            }
        }
    }
}
