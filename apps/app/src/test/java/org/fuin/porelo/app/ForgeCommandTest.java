package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class ForgeCommandTest {

    @TempDir Path dir;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    @Test
    void removedCommandsCannotWriteALegacyForgeFile() {
        final PoreloContext context = context();
        assertThat(execute(context, "forge", "add", "review.example", "--adapter", "stub-forge"))
                .as("removed command is refused")
                .isEqualTo(2);
        assertThat(execute(context, "forge", "comments", "review.example", "trusted"))
                .as("trust is a project setting")
                .isEqualTo(2);
        assertThat(context.paths().xdg().config().resolve("forges.yml"))
                .as("the command creates no legacy policy")
                .doesNotExist();
    }

    @Test
    void listReadsAdapterDescriptionsEvenWithAMalformedLegacyFile() throws Exception {
        final PoreloContext context = context();
        Files.createDirectories(context.paths().xdg().config());
        Files.writeString(context.paths().xdg().config().resolve("forges.yml"), "not: [yaml");
        assertThat(execute(context, "forge", "list", "--json"))
                .as("legacy policy is ignored")
                .isZero();
        final Map<?, ?> answer = (Map<?, ?>) Json.parse(out.toString().strip());
        assertThat(answer.containsKey("adapters"))
                .as("only installed adapter descriptions are listed")
                .isTrue();
        assertThat(answer.containsKey("forges")).as("there is no forge registry").isFalse();
    }

    private int execute(final PoreloContext context, final String... arguments) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        return cmd.execute(arguments);
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }
}
