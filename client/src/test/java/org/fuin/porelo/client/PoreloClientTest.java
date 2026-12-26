package org.fuin.porelo.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import org.fuin.porelo.core.config.XdgPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** The program's own answers. */
class PoreloClientTest {

    @TempDir Path directory;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private int run(final String... arguments) {
        final ClientPaths paths =
                new ClientPaths(
                        XdgPaths.of(name -> null, directory),
                        directory.resolve("adapters"),
                        directory.resolve("porelo-host"),
                        directory.resolve("host"));
        final CommandLine line = PoreloClient.commandLine(paths);
        line.setOut(new PrintWriter(out, true)).setErr(new PrintWriter(err, true));
        return line.execute(arguments);
    }

    @Test
    void theVersionIsTheBuildsOwn() {
        assertThat(run("--version")).isZero();
        assertThat(out.toString()).matches("porelo-client [0-9]+\\.[0-9]+\\.[0-9]+\\S*\\R");
        assertThat(err.toString()).isEmpty();
    }

    @Test
    void aCallWithoutACommandFailsAndSaysHowItIsUsed() {
        assertThat(run()).isEqualTo(2);
        assertThat(err.toString()).startsWith("Usage: porelo-client");
        assertThat(out.toString()).isEmpty();
    }
}
