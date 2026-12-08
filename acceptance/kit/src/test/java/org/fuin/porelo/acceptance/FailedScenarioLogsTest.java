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
}
