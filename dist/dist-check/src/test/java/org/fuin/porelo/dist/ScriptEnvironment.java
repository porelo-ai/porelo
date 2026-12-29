package org.fuin.porelo.dist;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;

/**
 * The environment a tested setup script runs in: nothing of the account that runs the tests. The
 * script takes accounts, homes and packages off, so a faulty one must find neither a real home nor
 * a real program that removes, stops or installs something.
 */
final class ScriptEnvironment {

    /** Programs that only read, or write where the script's own fixed paths point. */
    private static final List<String> HARMLESS =
            List.of(
                    "awk",
                    "basename",
                    "cat",
                    "cksum",
                    "comm",
                    "cut",
                    "date",
                    "df",
                    "dirname",
                    "env",
                    "false",
                    "flock",
                    "getconf",
                    "getent",
                    "grep",
                    "head",
                    "id",
                    "ls",
                    "mkdir",
                    "mktemp",
                    "nproc",
                    "od",
                    "paste",
                    "printf",
                    "readlink",
                    "sed",
                    "seq",
                    "sh",
                    "sha256sum",
                    "sleep",
                    "sort",
                    "stat",
                    "sync",
                    "tail",
                    "tee",
                    "test",
                    "timeout",
                    "touch",
                    "tr",
                    "true",
                    "uname",
                    "uniq",
                    "wc");

    /** Programs that remove or replace what they are given, let through inside the folder alone. */
    private static final List<String> HELD = List.of("cp", "mv", "rm", "rmdir");

    private final Path folder;

    private final Path tools;

    private final Path refused;

    /**
     * Makes the programs a script finds beside its stand-ins.
     *
     * @param folder The test's own folder.
     */
    ScriptEnvironment(final Path folder) throws IOException {
        this.folder = folder;
        tools = Files.createDirectories(folder.resolve("tools"));
        refused = folder.resolve("refused");
        Files.createDirectories(folder.resolve("caller"));
        Files.createDirectories(folder.resolve("tmp"));
        for (final String name : HARMLESS) {
            final Path link = tools.resolve(name);
            if (!Files.isSymbolicLink(link)) {
                Files.createSymbolicLink(link, real(name));
            }
        }
        for (final String name : HELD) {
            final Path held = tools.resolve(name);
            Files.writeString(
                    held,
                    """
                    #!/bin/sh
                    for each; do
                        case "$each" in
                        -*) ;;
                        */../* | */..) echo "%2$s $*" >>'%3$s'; exit 99 ;;
                        '%1$s'/?*) ;;
                        *) echo "%2$s $*" >>'%3$s'; exit 99 ;;
                        esac
                    done
                    exec '%4$s' "$@"
                    """
                            .formatted(folder, name, refused, real(name)));
            Files.setPosixFilePermissions(held, PosixFilePermissions.fromString("rwx------"));
        }
    }

    private static Path real(final String name) {
        final Path program = Path.of("/usr/bin", name);
        assertThat(program).as("a program the script needs").exists();
        return program;
    }

    /**
     * The path of programs: the stand-ins, then the tools here, and nothing of the machine.
     *
     * @param standIns The folder of the stand-ins.
     */
    String path(final Path standIns) {
        return standIns + ":" + tools;
    }

    /**
     * Gives a run this environment in place of the caller's.
     *
     * @param builder The run.
     * @param standIns The folder of the stand-ins.
     */
    void give(final ProcessBuilder builder, final Path standIns) {
        final Map<String, String> environment = builder.environment();
        environment.clear();
        environment.put("PATH", path(standIns));
        environment.put("HOME", folder.resolve("caller").toString());
        environment.put("TMPDIR", folder.resolve("tmp").toString());
        environment.put("LC_ALL", "C.UTF-8");
        builder.directory(folder.toFile());
    }

    /** Fails when a run tried to remove or replace something outside the folder. */
    void requireNothingRefused() throws IOException {
        assertThat(Files.exists(refused) ? Files.readString(refused) : "")
                .as("what the script would have removed outside the test's folder")
                .isEmpty();
    }
}
