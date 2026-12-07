package org.fuin.porelo.testing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDirectory;

/** Places stand-in adapters where Porelo finds them: {@code <root>/<name>/adapter}. */
public final class Adapters {

    private Adapters() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the file of an adapter's directory, which it makes with the file in it, empty and
     * runnable by its owner alone, as Porelo takes an adapter only that way whatever the umask is.
     *
     * @param root An {@code adapters} directory.
     * @param name The adapter's name, which is its directory's.
     * @return {@code <root>/<name>/adapter}.
     */
    public static Path file(final Path root, final String name) {
        try {
            final Path directory = Files.createDirectories(root.resolve(name));
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
            final Path file = directory.resolve("adapter");
            if (!Files.exists(file)) {
                Files.createFile(
                        file,
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
            }
            return file;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /**
     * Writes an executable stand-in adapter.
     *
     * @param root An {@code adapters} directory.
     * @param name The adapter's name.
     * @param script The script's text, with its first line.
     * @return The file.
     */
    public static Path install(final Path root, final String name, final String script) {
        final Path file = file(root, name);
        try {
            Files.writeString(file, script);
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return file;
    }

    /**
     * Returns a catalog holding one adapter: a copy of an executable placed as {@code
     * <root>/<name>/adapter}, in a root of its own beside the file.
     *
     * @param executable A stand-in adapter's executable.
     * @param name The adapter's name, which is its directory's.
     * @return The catalog.
     */
    public static AdapterDirectory catalogOf(final Path executable, final String name) {
        try {
            final Path root =
                    Files.createTempDirectory(
                            executable.toAbsolutePath().getParent(),
                            "catalog-",
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rwx------")));
            final Path file = file(root, name);
            Files.copy(executable, file, StandardCopyOption.REPLACE_EXISTING);
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
            return new AdapterDirectory(List.of(root));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
