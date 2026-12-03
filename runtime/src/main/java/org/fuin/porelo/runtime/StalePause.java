package org.fuin.porelo.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The file of rootless podman's pause process, naming a process that is gone: every podman call
 * then fails to join its user namespace, and podman does not heal it.
 *
 * @param file The file, which a person removes and Porelo never does.
 * @param pid The process it names.
 */
public record StalePause(Path file, long pid) {

    private static final String SENTENCE =
            "cannot re-exec process to join the existing user namespace";

    private static final Pattern PID = Pattern.compile("[1-9][0-9]{0,9}");

    /** More than a process id and its line end; a longer file is not podman's. */
    private static final int MOST = 16;

    /**
     * Recognizes the state from how podman failed and what its file says. Anything that is not
     * certain is not it.
     *
     * @param standardError What podman wrote to standard error.
     * @param runtimeDirectory The account's runtime directory.
     * @param proc Where the kernel lists processes.
     * @return The file and the dead process, or empty.
     */
    static Optional<StalePause> in(
            final String standardError, final String runtimeDirectory, final Path proc) {
        if (!standardError.contains(SENTENCE)) {
            return Optional.empty();
        }
        try {
            final Path runtime = Path.of(runtimeDirectory);
            final Path libpod = runtime.resolve("libpod");
            final Path directory = libpod.resolve("tmp");
            final Path file = directory.resolve("pause.pid");
            if (!runtime.isAbsolute()
                    || !Files.isDirectory(libpod, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                    // Before it is opened: opening a pipe would wait for a writer.
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                return Optional.empty();
            }
            final byte[] read;
            try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                read = in.readNBytes(MOST + 1);
            }
            final String text = new String(read, StandardCharsets.US_ASCII).strip();
            if (read.length > MOST || !PID.matcher(text).matches()) {
                return Optional.empty();
            }
            // Process 1 always runs: a /proc that does not show it hides others too (hidepid).
            return Files.exists(proc.resolve("1"), LinkOption.NOFOLLOW_LINKS)
                            && Files.notExists(proc.resolve(text), LinkOption.NOFOLLOW_LINKS)
                    ? Optional.of(new StalePause(file, Long.parseLong(text)))
                    : Optional.empty();
        } catch (IOException | InvalidPathException ex) {
            return Optional.empty();
        }
    }

    /**
     * Says what is wrong.
     *
     * @return One line.
     */
    public String problem() {
        return "podman cannot join its user namespace: "
                + file
                + " names process "
                + pid
                + ", which does not run, and podman fails every call while the file is there";
    }

    /**
     * Says what to do about it.
     *
     * @return One line.
     */
    public String action() {
        return "remove the file " + file;
    }
}
