package org.fuin.porelo.app.model;

import java.nio.file.Path;
import org.fuin.porelo.wire.RootOwnedFile;

/**
 * Makes the host's central-state reader on another directory and reader of owners in a test, from
 * the reader's own package, so the constructor that takes them stays out of reach of other
 * packages.
 */
public final class HostCentralSeams {

    private HostCentralSeams() {}

    /**
     * Makes a reader of central state.
     *
     * @param directory Where the test publishes {@code <project>.json}.
     * @param attributes Reads each file's owner and mode in place of the file system's.
     * @return The reader.
     */
    public static HostCentral at(final Path directory, final RootOwnedFile.Attributes attributes) {
        return new HostCentral(directory, attributes);
    }
}
