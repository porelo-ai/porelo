package org.fuin.porelo.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs the session's start script in a real shell over a stand-in for tmux. */
class SessionStartScriptTest {

    /** Keeps its session as a file; making it takes as long as a slow machine needs. */
    private static final String TMUX =
            """
            #!/bin/sh
            case "$*" in
              *has-session*) [ -e "$STATE/session" ] ;;
              *kill-server*) echo killed >> "$STATE/log"; rm -f "$STATE/session" ;;
              *new-session*) sleep 0.3
                [ -e "$STATE/session" ] || echo made >> "$STATE/log"
                : > "$STATE/session" ;;
            esac
            """;

    // Harm: of two terminals that go in at the same moment, one ends the other's session.
    @Test
    void ofTwoThatFindNoSessionOneMakesItAndTheOtherJoins(@TempDir final Path dir)
            throws Exception {
        final Path tmux = dir.resolve("tmux");
        Files.writeString(tmux, TMUX);
        Files.setPosixFilePermissions(tmux, PosixFilePermissions.fromString("rwx------"));
        // The check of root's own files is another's; the rest runs as it stands.
        final String script =
                PodmanSessions.SESSION_START
                        .replace(PodmanSessions.ROOT_ALONE, "porelo_owned() { :; }")
                        .replace(Containerfile.TMUX_DIRECTORY, dir.resolve("run").toString());
        final List<Process> both = new ArrayList<>();
        for (int each = 0; each < 2; each++) {
            final ProcessBuilder shell =
                    new ProcessBuilder("sh", "-c", script, "porelo-session")
                            .redirectErrorStream(true)
                            .redirectOutput(dir.resolve("out-" + each).toFile());
            shell.environment().put("PATH", dir + ":/usr/bin:/bin");
            shell.environment().put("STATE", dir.toString());
            both.add(shell.start());
        }
        for (final Process each : both) {
            assertThat(each.waitFor(20, TimeUnit.SECONDS)).isTrue();
            assertThat(each.exitValue()).isZero();
        }

        assertThat(Files.readAllLines(dir.resolve("log"))).containsExactly("killed", "made");
    }
}
