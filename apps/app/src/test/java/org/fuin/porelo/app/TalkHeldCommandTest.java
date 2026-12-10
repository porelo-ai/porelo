package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.Mailbox;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.app.messaging.TalkHeldCommand;
import org.fuin.porelo.app.model.TrustMark;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Test for {@link TalkHeldCommand}: the terminal's view of the list the daemon's {@code Held}
 * answers.
 */
class TalkHeldCommandTest {

    private static final String TASK = "porelo-p-t";

    private final StringWriter out = new StringWriter();

    @Test
    void listsWhereEachMessageStandsAndWhyWithoutWhatItSays(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = context(dir);
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(TASK));
        mailbox.create();
        Files.writeString(
                mailbox.hold().resolve("m-1.json"),
                """
                {"messageId":"m-1","role":"ROLE_AGENT","parts":[{"text":"the secret plan"}],"metadata":{"to":"reviewer"}}
                """);
        new MessageRecord(mailbox)
                .append(
                        MessageRecord.HELD,
                        "m-1.json",
                        "m-1",
                        "rev\u001b[2Jiewer",
                        "held for a person");

        assertThat(execute(context)).isEqualTo(0);

        assertThat(out.toString())
                .contains("m-1.json   held   rev\\x1b[2Jiewer   held for a person")
                .doesNotContain("the secret plan");
    }

    @Test
    void showsTheVerdictAMessageWasHeldWith(@TempDir final Path dir) throws IOException {
        // An unsigned message claiming a person wrote it is never listed as an ordinary hold.
        final PoreloContext context = context(dir);
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(TASK));
        mailbox.create();
        Files.writeString(
                mailbox.hold().resolve("m-1.json"),
                "{\"messageId\":\"m-1\",\"role\":\"ROLE_USER\"}");
        new MessageRecord(mailbox)
                .append(
                        MessageRecord.HELD,
                        "m-1.json",
                        "",
                        "",
                        "it was not sent: no key of its own",
                        MessageRecord.OUT,
                        TrustMark.UNSIGNED);

        assertThat(execute(context)).isEqualTo(0);

        assertThat(out.toString()).contains("m-1.json   held   unsigned   out");
    }

    @Test
    void saysSoWhenNothingIsHeld(@TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        new Mailbox(context.paths().messaging().mailbox(TASK)).create();

        assertThat(execute(context)).isEqualTo(0);
        assertThat(out.toString()).contains("nothing held");
    }

    private int execute(final PoreloContext context) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(new StringWriter()));
        return cmd.execute("talk", "held", TASK);
    }

    private static PoreloContext context(final Path dir) {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }
}
