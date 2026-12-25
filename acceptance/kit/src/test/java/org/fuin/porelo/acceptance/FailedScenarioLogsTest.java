package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A failed scenario's output carries the helper logs a start names by a path on the machine. */
class FailedScenarioLogsTest {

    @TempDir Path runtime;

    /** The command reads the runtime directory from the environment, as on the machine. */
    private ProcessBuilder in(final ProcessBuilder builder) {
        builder.environment().put("XDG_RUNTIME_DIR", runtime.toString());
        return builder;
    }

    private String run() throws Exception {
        final Process process =
                in(new ProcessBuilder("sh", "-c", FailedScenarioLogs.command()))
                        .redirectErrorStream(true)
                        .start();
        final String out =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).isZero();
        return out;
    }

    @Test
    void printsTheLastLinesOfEachRecentHelperLogAndNoOtherFile() throws Exception {
        final Path task = Files.createDirectories(runtime.resolve("porelo/porelo-p_t"));
        final StringBuilder lines = new StringBuilder();
        for (int line = 1; line <= FailedScenarioLogs.LINES + 5; line++) {
            lines.append("gate line ").append(line).append('\n');
        }
        Files.writeString(task.resolve("gate.log"), lines);
        Files.writeString(task.resolve("proxy.log"), "proxy up\n");
        Files.writeString(task.resolve("state.json"), "{\"not\":\"a log\"}\n");
        final Path old = task.resolve("old.log");
        Files.writeString(old, "from an earlier run\n");
        Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(2, ChronoUnit.HOURS)));

        final String out = run();

        assertThat(out)
                .contains("-- " + task.resolve("gate.log"))
                .contains("gate line " + (FailedScenarioLogs.LINES + 5))
                .as("only the last lines")
                .doesNotContain("gate line 5\n")
                .contains("-- " + task.resolve("proxy.log"), "proxy up")
                .as("no other file, and no log an earlier run left")
                .doesNotContain("state.json", "from an earlier run");
    }

    @Test
    void anAccountWithoutRunDirectoriesPrintsNothing() throws Exception {
        assertThat(run()).isEmpty();
    }

    @Test
    void aTasksPoreloMcpIsShownWithItsReadyLineItsRecordAndWhetherItStillRuns() throws Exception {
        // Harm: an endpoint call that hangs gives no sign whether porelo-mcp was still there.
        final Path running = Files.createDirectories(runtime.resolve("porelo/porelo-p_running"));
        final Process live = new ProcessBuilder("sleep", "60").start();
        try {
            Files.writeString(running.resolve("mcp.pid"), live.pid() + " 123");
            Files.writeString(running.resolve("mcp.out"), "ready\n");
            Files.writeString(running.resolve("mcp.json"), "{\"state\":\"serving\"}\n");
            final Path gone = Files.createDirectories(runtime.resolve("porelo/porelo-p_gone"));
            final Process ended = new ProcessBuilder("true").start();
            ended.waitFor();
            Files.writeString(gone.resolve("mcp.pid"), ended.pid() + " 456");
            final Path none = Files.createDirectories(runtime.resolve("porelo/porelo-p_none"));
            Files.writeString(none.resolve("mcp.out"), "not yet\n");

            final String out = run();

            assertThat(out)
                    .contains("-- " + running + " porelo-mcp", "mcp.out:", "ready")
                    .contains("mcp.json:", "{\"state\":\"serving\"}")
                    .contains("running: " + live.pid() + "\n")
                    .contains("-- " + gone + " porelo-mcp", "gone: " + ended.pid())
                    .contains("-- " + none + " porelo-mcp", "not yet", "no pid file");
        } finally {
            live.destroy();
        }
    }

    @Test
    void aSecretTheScenarioKnowsIsShownByItsNameOnly() {
        // Harm: a daemon's journal or porelo-mcp's record carries a secret into the build's output.
        final World world = new World();
        world.remember("PORELO_ACCEPTANCE_FAKE_CREDENTIAL", "s3cr3t-value");

        final String shown =
                FailedScenarioLogs.shown(
                        world, "a scenario", "porelod: refused key s3cr3t-value for the task\n");

        assertThat(shown)
                .doesNotContain("s3cr3t-value")
                .contains("<value of PORELO_ACCEPTANCE_FAKE_CREDENTIAL>")
                .startsWith("== helper logs of the failed scenario 'a scenario' ==")
                .endsWith("== end of the helper logs ==");
    }

    @Test
    void aPidFileThatNamesNoNumberIsShownAsGone() throws Exception {
        // Harm: a broken pid file reads as a porelo-mcp still running.
        final Path task = Files.createDirectories(runtime.resolve("porelo/porelo-p_junk"));
        Files.writeString(task.resolve("mcp.pid"), "not-a-pid 1");

        assertThat(run()).contains("gone: not-a-pid").doesNotContain("running:");
    }

    @Test
    void theJournalOfBothDaemonsIsAskedFromTheScenariosStart() {
        // Harm: the daemon's side of a failed call is left out, or a whole day of it is printed.
        assertThat(FailedScenarioLogs.journalCommand(1_700_000_000L))
                .contains("journalctl --user")
                .contains(" -u porelod.service", " -u porelo-acceptance-porelod.service")
                .contains("--since @1700000000")
                .contains("-n " + FailedScenarioLogs.JOURNAL_LINES);
    }

    @Test
    void theStepsAreAskedForApartFromTheDaemonsUnits() {
        // Harm: both in one question show neither the steps of a command nor the daemon's lines.
        assertThat(FailedScenarioLogs.stepsCommand(1_700_000_000L))
                .contains("journalctl --user -t porelo-steps --since @1700000000")
                .doesNotContain(" -u ");
        assertThat(FailedScenarioLogs.journalCommand(1_700_000_000L)).doesNotContain(" -t ");
    }

    @Test
    void aMachineWithoutJournalctlSaysSoAndKeepsTheRest() throws Exception {
        // Harm: a machine without a journal ends the hook's output before the logs are read.
        final Path bin = Files.createDirectories(runtime.resolve("bin"));
        for (final String tool : new String[] {"sh", "echo"}) {
            Files.createSymbolicLink(bin.resolve(tool), Path.of("/bin", tool));
        }
        final Process process =
                in(new ProcessBuilder(
                                "/bin/sh",
                                "-c",
                                "PATH="
                                        + bin
                                        + "; "
                                        + FailedScenarioLogs.journalCommand(1L)
                                        + "; echo after"))
                        .redirectErrorStream(true)
                        .start();
        final String out =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertThat(process.waitFor()).isZero();
        assertThat(out).contains("no journalctl on this machine", "after");
    }
}
