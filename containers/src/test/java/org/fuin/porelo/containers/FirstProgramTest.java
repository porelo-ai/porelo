package org.fuin.porelo.containers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The shell a container begins with, and what it becomes. */
class FirstProgramTest {

    @TempDir Path dir;

    private CarriedTools tools;

    @BeforeEach
    void carry() {
        tools = LocalTools.carried(dir.resolve("carrier"), "bash", "sleep", "tar");
    }

    /** The waiting shell, with a folder of this machine's for the container's. */
    private Process waiting(final String... program) throws Exception {
        final List<String> command = new ArrayList<>();
        for (final String each : LocalTools.here(FirstProgram.waiting(tools))) {
            command.add(
                    each.replace(FirstProgram.MOUNT, dir.toString())
                            .replace(
                                    CarriedTools.MOUNT
                                            + "/"
                                            + LocalTools.LOADER
                                            + " --library-path "
                                            + CarriedTools.MOUNT
                                            + " "
                                            + CarriedTools.MOUNT
                                            + "/",
                                    ""));
        }
        command.addAll(List.of(program));
        final ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        final Path planted = Files.writeString(dir.resolve("planted"), "echo planted\n");
        builder.environment().keySet().retainAll(List.of("PATH"));
        builder.environment().put("ENV", planted.toString());
        builder.environment().put("BASH_ENV", planted.toString());
        builder.environment().put("a.b", "dotted");
        return builder.start();
    }

    @Test
    void theProgramRunsOnlyAfterTheWordAndAsTheSameProcess() throws Exception {
        // Harm: PostgreSQL starts before the script it is to run is there.
        final Process process = waiting("/bin/sh", "-c", "echo $$ \"$1\"", "sh", "two  words");
        assertThat(process.waitFor(500, TimeUnit.MILLISECONDS)).isFalse();
        assertThat(process.getInputStream().available()).isZero();

        Files.createFile(dir.resolve(FirstProgram.GO));

        assertThat(new String(process.getInputStream().readAllBytes()))
                .isEqualTo(process.pid() + " two  words\n");
        assertThat(process.waitFor()).isZero();
    }

    // Harm: a search engine that is told discovery.type by a variable starts as a cluster.
    @Test
    void theProgramHasEveryVariableAndTheShellReadsNoFileTheyName() throws Exception {
        final Process process = waiting("env");
        Files.createFile(dir.resolve(FirstProgram.GO));

        assertThat(new String(process.getInputStream().readAllBytes()).lines())
                .contains("a.b=dotted")
                .doesNotContain("planted")
                .noneMatch(each -> each.startsWith("PWD=") || each.startsWith("OLDPWD="));
    }

    @Test
    void aStopEndsItWhileItWaits() throws Exception {
        final Process process = waiting("true");
        assertThat(process.waitFor(300, TimeUnit.MILLISECONDS)).isFalse();

        process.destroy();

        assertThat(process.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).isEqualTo(143);
    }

    private int check(final String program) throws Exception {
        final LocalTools.Local local = LocalTools.Local.of(FirstProgram.check(tools, program));
        return local.exitCode();
    }

    @Test
    void aProgramIsLookedForAsTheSystemWould() throws Exception {
        final Path plain = Files.writeString(dir.resolve("plain"), "marker");

        assertThat(check("sleep")).isZero();
        assertThat(check("/bin/sh")).isZero();
        assertThat(check("no-such-program")).isEqualTo(FirstProgram.MISSING);
        assertThat(check(dir.resolve("none").toString())).isEqualTo(FirstProgram.MISSING);
        assertThat(check(plain.toString())).isEqualTo(FirstProgram.NO_PROGRAM);
        assertThat(check(dir.toString())).isEqualTo(FirstProgram.NO_PROGRAM);
    }

    // Harm: a script with the line ends of another system starts well and is gone at once.
    @Test
    void aScriptWhoseInterpreterIsNotThereIsToldBeforeItStarts() throws Exception {
        final Path script = dir.resolve("script");
        for (final String good :
                List.of(
                        "#!/bin/sh\n",
                        "#! /bin/sh -e\n",
                        "echo marker\n",
                        "#!/bin/sh",
                        "",
                        "\0\1\n")) {
            Files.writeString(script, good);
            Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
            assertThat(check(script.toString())).as(good).isZero();
        }
        for (final String bad : List.of("#!/nowhere/sh\n", "#!/bin/sh\r\n", "#! /nowhere/sh -e")) {
            Files.writeString(script, bad);
            assertThat(check(script.toString())).as(bad).isEqualTo(44);
        }
        assertThatThrownBy(() -> FirstProgram.require(44, "/run.sh"))
                .isInstanceOf(EngineException.class)
                .hasMessageContaining("/run.sh")
                .hasMessageContaining("interpreter");
    }

    @Test
    void aProgramThatIsNotThereIsToldInPodmansWords() {
        FirstProgram.require(0, "x");
        assertThatThrownBy(() -> FirstProgram.require(127, "nothere"))
                .isInstanceOf(EngineException.class)
                .hasMessageContaining(
                        "executable file `nothere` not found in $PATH: No such file or directory");
        assertThatThrownBy(() -> FirstProgram.require(126, "/etc/passwd"))
                .hasMessageContaining("the path `/etc/passwd` exists but it is not executable");
        assertThatThrownBy(() -> FirstProgram.require(255, "x"))
                .hasMessageContaining("could not be found out");
    }

    @Test
    void onlyThePlainShellDropsAVariableWithADot() {
        final List<String> names = List.of("PATH", "discovery.type", "a-b");

        assertThat(FirstProgram.dropped(tools, names)).isEmpty();
        assertThat(FirstProgram.dropped(LocalTools.carried(dir.resolve("two"), "busybox"), names))
                .isEmpty();
        assertThat(FirstProgram.dropped(LocalTools.carried(dir.resolve("three"), "sh"), names))
                .containsExactly("a-b", "discovery.type");
    }

    // Harm: a program is not told the folder or the depth its image or its build gave it.
    @Test
    void whatTheShellSetsForItselfIsNoVariableToWaitWith() {
        for (final String each : List.of("PWD", "OLDPWD", "SHLVL")) {
            assertThat(FirstProgram.dropped(tools, List.of("PATH", each))).containsExactly(each);
        }
    }

    @Test
    void aBusyboxIsCalledByTheNameOfItsProgram() {
        final CarriedTools busybox = LocalTools.carried(dir.resolve("busy"), "busybox");
        final String loader = CarriedTools.MOUNT + "/" + LocalTools.LOADER;

        assertThat(busybox.tar(List.of("-x")))
                .containsExactly(
                        loader, "--library-path", "/.porelo", "/.porelo/busybox", "tar", "-x");
        assertThat(busybox.shell("text"))
                .containsExactly(
                        loader,
                        "--library-path",
                        "/.porelo",
                        "/.porelo/busybox",
                        "sh",
                        "-c",
                        "text",
                        "sh");
        assertThatThrownBy(() -> LocalTools.carried(dir.resolve("none"), "sh").tar(List.of()))
                .isInstanceOf(Refused.class)
                .hasMessageContaining("add tar to the image");
    }
}
