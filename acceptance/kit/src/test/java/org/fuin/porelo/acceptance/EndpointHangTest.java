package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A call to a task's own endpoint that had no answer leaves a picture of its path. */
class EndpointHangTest {

    @TempDir Path runtime;

    @Test
    void curlsNoStatusAndAnEmptyAnswerAreNoAnswerAndAStatusIsOne() {
        // Harm: a hang goes by without its picture, or every refusal takes one.
        assertThat(EndpointHang.unanswered("\n000")).isTrue();
        assertThat(EndpointHang.unanswered("")).isTrue();
        assertThat(EndpointHang.unanswered("{\"error\":1}\n500\n")).isFalse();
        assertThat(EndpointHang.unanswered("{}\n200")).isFalse();
    }

    @Test
    void porelodIsAskedForItsThreadsAndPoreloMcpIsNeverSignalled() throws Exception {
        // Harm: a SIGQUIT ends porelo-mcp, whose image prints no thread dump, and the picture
        // shows a process the kit itself ended.
        final String container = "porelo-p_hang";
        final Path dir = Files.createDirectories(runtime.resolve("porelo/" + container));
        final Process mcp = new ProcessBuilder("sleep", "60").start();
        // porelod's stand-in: the only process the systemctl stand-in names, so the test never
        // reaches a real daemon on this machine; a sleep ends on SIGQUIT, which shows it was sent.
        final Process porelod = new ProcessBuilder("sleep", "60").start();
        try {
            Files.writeString(dir.resolve("mcp.pid"), mcp.pid() + " 1");
            final Path bin = Files.createDirectories(runtime.resolve("bin"));
            final Path systemctl = bin.resolve("systemctl");
            Files.writeString(
                    systemctl,
                    "#!/bin/sh\ncase \"$*\" in *porelod.service*) echo "
                            + porelod.pid()
                            + " ;; *) echo 0 ;; esac\n");
            Files.setPosixFilePermissions(
                    systemctl,
                    java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            final ProcessBuilder process =
                    new ProcessBuilder("sh", "-c", EndpointHang.command(container))
                            .redirectErrorStream(true);
            process.environment().put("XDG_RUNTIME_DIR", runtime.toString());
            process.environment().put("PATH", bin + ":" + process.environment().get("PATH"));
            process.environment().remove("DBUS_SESSION_BUS_ADDRESS");
            final Process started = process.start();
            final String out =
                    new String(started.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            started.waitFor();

            assertThat(porelod.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
                    .as("porelod is sent SIGQUIT, which its image answers with its threads")
                    .isTrue();
            assertThat(porelod.exitValue()).isEqualTo(128 + 3);
            assertThat(out)
                    .contains("== an endpoint call of " + container + " had no answer")
                    .contains("-- porelod.service, pid " + porelod.pid(), "thread dump asked")
                    .contains("-- porelo-mcp of " + container)
                    .containsPattern("(?m)^ *" + mcp.pid() + " ")
                    .contains("== end of the path ==");
            assertThat(mcp.isAlive()).as("porelo-mcp is looked at, never signalled").isTrue();
        } finally {
            mcp.destroy();
            porelod.destroy();
        }
    }

    @Test
    void aNameThatIsNoTasksContainerIsRefused() {
        // Harm: a name from a scenario reaches the machine's shell unchecked.
        assertThatThrownBy(() -> EndpointHang.command("x; echo marker"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
