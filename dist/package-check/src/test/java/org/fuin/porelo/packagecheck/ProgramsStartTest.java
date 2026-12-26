package org.fuin.porelo.packagecheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the install check's own shell lines against stand-ins. Harm guarded: a program that does not
 * start on the machine's processor, or an older one, passes as installed.
 */
class ProgramsStartTest {

    private static final String REFUSES =
            "[ \"$(cat)\" = '{}' ] || exit 9\n"
                    + "echo \"porelo NAME ($1): The OCI state has no 'id'\" >&2; exit CODE\n";

    @TempDir Path directory;

    @Test
    void marksTheDaemonAndEveryHookThatStarts() throws IOException {
        assertThat(probe("porelod same", REFUSES))
                .contains(
                        "DAEMON-VERSION",
                        "HOOK-STARTS-nft",
                        "HOOK-STARTS-supervisor",
                        "HOOK-STARTS-reader");
    }

    @Test
    void withholdsTheMarkerOfADaemonOfAnotherVersion() throws IOException {
        assertThat(probe("porelod older", REFUSES)).doesNotContain("DAEMON-VERSION");
    }

    @Test
    void withholdsTheMarkerOfAHookThatSaysNothing() throws IOException {
        // The supervisor and the reader never stop a container, so their exit code shows nothing.
        assertThat(probe("porelod same", "exit 0\n"))
                .noneMatch(line -> line.startsWith("HOOK-STARTS-"));
    }

    @Test
    void withholdsTheMarkerOfAHookThatFailsInside() throws IOException {
        // A hook reports every failure in the same form, a class it cannot load among them.
        assertThat(
                        probe(
                                "porelod same",
                                "echo \"porelo NAME ($1): java.lang.NoClassDefFoundError: x\" >&2;"
                                        + " exit CODE\n"))
                .noneMatch(line -> line.startsWith("HOOK-STARTS-"));
    }

    @Test
    void withholdsTheMarkerOfAHookThatEndsWithAnotherStatus() throws IOException {
        // An nft hook that lets the container start without its firewall, and two that stop it.
        assertThat(probe("porelod same", REFUSES.replace("CODE", "$((1 - CODE))")))
                .noneMatch(line -> line.startsWith("HOOK-STARTS-"));
    }

    @Test
    void withholdsTheMarkerOfAHookBuiltForAnotherProcessor() throws IOException {
        assertThat(probe("porelod same", "echo 'Exec format error' >&2; exit 126\n"))
                .noneMatch(line -> line.startsWith("HOOK-STARTS-"));
    }

    private List<String> probe(final String daemon, final String hook) throws IOException {
        executable("porelo", "[ \"$1\" = --version ] && echo 'porelo same'\n");
        executable("porelod", "echo '" + daemon + "'\n");
        for (final String name : List.of("nft", "supervisor", "reader")) {
            executable(
                    "porelo-hook-" + name,
                    hook.replace("NAME", name).replace("CODE", name.equals("nft") ? "1" : "0"));
        }
        final Commands.Result result =
                Commands.runMerged(
                        List.of(
                                "sh",
                                "-c",
                                "PATH=\"$1:$PATH\"\nhooks=$1\nexport PATH\n" + Install.PROGRAMS,
                                "programs-check",
                                directory.toString()));
        return result.output().lines().toList();
    }

    private void executable(final String name, final String body) throws IOException {
        final Path file = Files.writeString(directory.resolve(name), "#!/bin/sh\n" + body);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }
}
