package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.HostStartsCommands;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Runs the account's real hold steps and reads their answers with the host program's own parser, so
 * the two sides of the host's hold cannot drift apart.
 */
class HostStartsAnswerTest {

    // Harm: the host misreads its persons' holds and starts a manager it believes is held.
    @Test
    void theHostReadsTheAccountsRealAnswers(@TempDir Path directory) {
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(
                                XdgPaths.of(name -> null, directory), directory.resolve("bin")),
                        arguments -> 0);

        assertThat(
                        HostStarts.answered(
                                "hold-starts",
                                step(context, new HostStartsCommands.Hold(), "lock", "down"),
                                Set.of("lock", "down"),
                                Set.of()))
                .as("a first hold changed it")
                .isTrue();
        assertThat(
                        HostStarts.answered(
                                "hold-starts",
                                step(context, new HostStartsCommands.Hold(), "down"),
                                Set.of("down"),
                                Set.of()))
                .as("a second changed nothing")
                .isFalse();
        assertThat(
                        HostStarts.answered(
                                "release-starts",
                                step(
                                        context,
                                        new HostStartsCommands.Release(),
                                        "lock",
                                        "--hold",
                                        "down"),
                                Set.of("down"),
                                Set.of("lock")))
                .isTrue();
        assertThatThrownBy(
                        () ->
                                HostStarts.answered(
                                        "hold-starts",
                                        step(context, new HostStartsCommands.Hold(), "down"),
                                        Set.of("lock"),
                                        Set.of()))
                .as("an answer without a reason asked for is refused")
                .isInstanceOf(HostRefusal.class);
    }

    private static String step(
            final PoreloContext context, final Object command, final String... arguments) {
        ((org.fuin.porelo.app.base.PoreloFactory.ContextAware) command).setContext(context);
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final CommandLine line = new CommandLine(command);
        line.setOut(new PrintWriter(out, true));
        line.setErr(new PrintWriter(err, true));
        assertThat(line.execute(arguments)).as(err.toString()).isZero();
        return out.toString();
    }
}
