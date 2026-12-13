package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.wire.RootOwnedFile;

/**
 * A machine's installation record laid out as the test's own account and read as root's, so a test
 * makes a host, a local installation or a minimal one without root.
 */
public final class HostKinds {

    /** Every path that is there reads as root's, 0755 or 0644; a missing one is missing. */
    public static final RootOwnedFile.Attributes AS_ROOTS =
            path -> {
                if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                    throw new NoSuchFileException(path.toString());
                }
                return Map.of(
                        "uid",
                        0,
                        "mode",
                        Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) ? 0040755 : 0100644);
            };

    private HostKinds() {}

    /**
     * Writes the installation's record of its kind under a host's configuration directory.
     *
     * @param hostDirectory The directory, made where it is missing.
     * @param kind {@code host} or {@code local}, or any other text a test reads as unread.
     * @return The record.
     * @throws IOException When it cannot be written.
     */
    public static Path record(Path hostDirectory, String kind) throws IOException {
        Files.createDirectories(hostDirectory);
        return Files.writeString(hostDirectory.resolve("host.yml"), "installation: " + kind + "\n");
    }

    /**
     * The host's helper of a context whose installation records a kind, read as root's.
     *
     * @param context The machine; its host directory takes the record.
     * @param kind As {@link #record}.
     * @return The helper, at the context's own program path.
     * @throws IOException When the record cannot be written.
     */
    public static HostPerson recorded(PoreloContext context, String kind) throws IOException {
        record(context.paths().hostDirectory(), kind);
        return reading(context, context.paths().hostProgram());
    }

    /**
     * The helper at a path, reading the context's host directory as root's.
     *
     * @param context The machine.
     * @param program The helper.
     * @return It.
     */
    public static HostPerson reading(PoreloContext context, Path program) {
        return new HostPerson(context, program, context.paths().hostDirectory(), AS_ROOTS);
    }
}
