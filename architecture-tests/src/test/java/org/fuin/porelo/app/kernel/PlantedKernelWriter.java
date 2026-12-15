package org.fuin.porelo.app.kernel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A kernel class that writes a file, as no kernel class may; read only by {@code KernelScanTest}.
 */
final class PlantedKernelWriter {

    private PlantedKernelWriter() {}

    static void write(final Path file) throws IOException {
        Files.writeString(file, "planted");
    }
}
