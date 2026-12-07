package org.fuin.porelo.build.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDirectory;

/** Catalogs of installed adapters for tests that hold a stand-in adapter's executable. */
public final class Catalogs {

    private Catalogs() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns a catalog holding one adapter: a copy of an executable placed as {@code
     * <root>/<name>/adapter}, in a root of its own beside the file.
     *
     * @param executable A stand-in adapter's executable.
     * @param name The adapter's name, which is its directory's.
     * @return The catalog.
     */
    public static AdapterDirectory of(final Path executable, final String name) {
        try {
            final Path root =
                    Files.createTempDirectory(
                            executable.toAbsolutePath().getParent(),
                            "catalog-",
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rwx------")));
            final Path home =
                    Files.createDirectories(
                            root.resolve(name),
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rwx------")));
            final Path file = home.resolve(AdapterDirectory.EXECUTABLE);
            Files.copy(executable, file, StandardCopyOption.REPLACE_EXISTING);
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
            return new AdapterDirectory(List.of(root));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
