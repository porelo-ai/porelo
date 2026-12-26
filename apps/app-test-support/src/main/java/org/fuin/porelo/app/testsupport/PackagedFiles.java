package org.fuin.porelo.app.testsupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/** Stands in for the files a package installs below {@code /usr}, until it is closed. */
public final class PackagedFiles implements AutoCloseable {

    /** The property {@code AccountPaths.packaged} reads. */
    private static final String ROOT = "porelo.packaged.root";

    private final Path root;

    private final @Nullable String previous;

    private PackagedFiles(final Path root) {
        this.root = root;
        this.previous = System.getProperty(ROOT);
        System.setProperty(ROOT, root.toString());
    }

    /**
     * Makes a directory the one packages are installed under.
     *
     * @param root The directory.
     * @return What ends it.
     */
    public static PackagedFiles under(final Path root) {
        return new PackagedFiles(root);
    }

    /**
     * Installs one file.
     *
     * @param path Where, below the file system's root, such as {@code usr/share/porelo/x.yaml}.
     * @param text Its text.
     * @return The file.
     * @throws IOException If it cannot be written.
     */
    public Path install(final String path, final String text) throws IOException {
        final Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    @Override
    public void close() {
        if (previous == null) {
            System.clearProperty(ROOT);
        } else {
            System.setProperty(ROOT, previous);
        }
    }
}
