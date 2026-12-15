package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.StartsHolds;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** Tests for {@code porelo lift restart}: the person's Go on, with no daemon and no vault. */
class LiftCommandTest {

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final FakeCommandRunner runner = new FakeCommandRunner();

    @Test
    void afterARestartTheLiftLetsTheAccountsStartsGoOn(@TempDir Path dir) throws IOException {
        final PoreloContext context = context(dir);
        final Path kept = context.paths().tasks().startsLetGo();
        Files.createDirectories(kept.getParent());
        Files.writeString(
                kept, "{\"boot\": \"66666666-7777-8888-9999-000000000000\", \"initStart\": 1}");
        assertThat(new StartsHolds(context).holds()).as("another boot holds").hasSize(1);

        assertThat(execute(context, "lift", "restart")).as("what it said: %s", err).isZero();

        assertThat(out.toString()).contains("unattended starts of this account go on");
        assertThat(new StartsHolds(context).holds()).isEmpty();
        assertThat(runner.lines())
                .as(
                        "no daemon and no vault is asked; only the journal hears it and the tasks are listed")
                .allMatch(line -> line.startsWith("logger ") || line.startsWith("podman ps "));
    }

    @Test
    void withNothingHeldItSaysSoAndEndsZero(@TempDir Path dir) {
        final PoreloContext context = context(dir);

        assertThat(execute(context, "lift", "restart")).isZero();

        assertThat(out.toString()).contains("no restart of the host holds");
    }

    @Test
    void withoutAKindItShowsItsUseAndRefuses(@TempDir Path dir) {
        assertThat(execute(context(dir), "lift")).isEqualTo(64);
    }

    private PoreloContext context(final Path dir) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private int execute(final PoreloContext context, final String... args) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        return cmd.execute(args);
    }
}
