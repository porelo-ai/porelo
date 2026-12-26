package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

/** Gives a folder a default access list, as an administrator does, for the tests. */
final class AccessLists {

    private AccessLists() {}

    /** What is made in the folder is then readable by everybody, whatever the umask. */
    static void openToAll(final Path folder) throws Exception {
        final Process process =
                new ProcessBuilder("setfacl", "-d", "-m", "u::rwx,g::rwx,o::rwx", folder.toString())
                        .inheritIO()
                        .start();
        assertThat(process.waitFor()).as("setfacl").isZero();
    }

    /** The mode a new file gets in a folder without a list. */
    static String modeByUmask(final Path folder) throws Exception {
        final Path file = Files.writeString(folder.resolve("by-umask"), "x");
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(file));
    }
}
