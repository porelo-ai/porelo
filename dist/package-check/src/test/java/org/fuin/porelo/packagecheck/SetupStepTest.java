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
 * Runs the step that calls the packaged setup script. Harm guarded: a mirror that hangs ends the
 * whole container's time, and the report cannot say what it waited for.
 */
class SetupStepTest {

    private static final String STEP = "echo \"STEP: running the packaged setup script\"";

    private static final String KEEPING = "echo \"STEP: keeping the fetched packages\"";

    private static final String SAYS = "echo '   as the installed porelo 1'\n";

    @TempDir Path dir;

    @Test
    void aSetupScriptThatRunsIsMarked() throws IOException {
        assertThat(step(SAYS)).contains("SETUP-SCRIPT-RUNS").doesNotContain("FAILED");
    }

    @Test
    void aSetupScriptThatHangsIsEndedNamingTheCommandAndTheTime() throws IOException {
        final String said = step(SAYS + "echo 'dnf: no answer' >&2\nsleep 30\n");

        assertThat(said).doesNotContain("SETUP-SCRIPT-RUNS");
        assertThat(said)
                .containsPattern("FAILED: .* ended at its limit after [1-9] s during: \\+ sleep 30")
                .contains("FAILED:   dnf: no answer");
    }

    // The container's own limit may run out first, and what is in a file then goes with it.
    @Test
    void theRunningCommandIsSaidBeforeTheScriptEnds() throws IOException {
        final String said = step(SAYS + "echo 'dnf: no answer' >&2\nsleep 1\n");

        assertThat(said.substring(0, said.indexOf("SETUP-SCRIPT-RUNS")))
                .contains("+ sleep 1", "dnf: no answer");
    }

    @Test
    void dnfAnswersFromTheListsTheInstallUsed() throws IOException {
        final Path conf = dir.resolve("conf");
        final String script = install().fedora();
        final String functions =
                script.substring(script.indexOf("cache=" + Install.CACHE), script.indexOf(KEEPING));
        final String ending = script.substring(script.indexOf(KEEPING), script.indexOf(STEP));

        run(
                "rpm() { :; }\ndnf_conf="
                        + conf
                        + "\n"
                        + functions
                                .substring(0, functions.indexOf("echo \"STEP: adding"))
                                .replace("cache=" + Install.CACHE, "cache=" + dir)
                        + ending.substring(0, ending.indexOf("echo \"STEP: porelo --version\"")));

        assertThat(Files.readString(conf.resolve("99-porelo-kept.conf")))
                .as("neither a fresh copy of the lists nor a mirror is needed")
                .isEqualTo(
                        "[main]\ncacheonly=metadata\nsystem_cachedir=" + dir.resolve("dnf") + "\n");
    }

    private String step(final String setup) throws IOException {
        final Path script =
                Files.writeString(dir.resolve("porelo-setup.sh"), "#!/bin/sh\n" + setup);
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
        final String whole = install().fedora();
        return run(
                "porelo() { echo 'porelo 1'; }\nsetup_limit=2\n"
                        + whole.substring(0, whole.indexOf("cache=" + Install.CACHE))
                        + whole.substring(whole.indexOf(STEP))
                                .replace(
                                        "/usr/share/porelo/setup/porelo-setup.sh",
                                        script.toString()));
    }

    /** The step's own files go into the test's folder, which may itself lie under {@code /tmp}. */
    private String run(final String script) {
        return Commands.runMerged(
                        List.of(
                                "sh",
                                "-c",
                                script.replace("/tmp/step.", dir + "/step.")
                                        .replace("/tmp/setup.", dir + "/setup.")
                                        .replace("/tmp/installed.", dir + "/installed.")))
                .output();
    }

    private static Install install() {
        return new Install(
                Path.of("/d/porelo.deb"),
                Path.of("/r/porelo.rpm"),
                Path.of("/a/stub.deb"),
                Path.of("/c/porelo-client.deb"),
                Lists.SAMPLE);
    }
}
