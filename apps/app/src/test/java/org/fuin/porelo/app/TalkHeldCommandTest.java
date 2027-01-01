package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.app.messaging.TalkHeldCommand;
import org.fuin.porelo.app.model.TrustMark;
import org.fuin.porelo.contracts.base.Json;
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

    private final StringWriter err = new StringWriter();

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

        assertThat(out.toString()).contains("m-1.json   held   unsigned   weaker   out");
    }

    @Test
    void saysSoWhenNothingIsHeld(@TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        new Mailbox(context.paths().messaging().mailbox(TASK)).create();

        assertThat(execute(context)).isEqualTo(0);
        assertThat(out.toString()).contains("nothing held");
    }

    @Test
    void answersEachHeldMessageAsOneJsonEntryWithoutItsText(@TempDir final Path dir)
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
                        "reviewer",
                        "held for a person",
                        MessageRecord.OUT,
                        TrustMark.UNSIGNED);

        assertThat(execute(context, "talk", "held", TASK, "--json")).isEqualTo(0);

        assertThat(out.toString()).doesNotContain("the secret plan");
        final java.util.List<?> entries = (java.util.List<?>) Json.parse(out.toString());
        assertThat(entries).hasSize(1);
        final java.util.Map<Object, Object> entry =
                new java.util.LinkedHashMap<>((java.util.Map<?, ?>) entries.getFirst());
        assertThat(entry)
                .as("every field of a held message but its text, under fixed names")
                .containsOnlyKeys(
                        "message",
                        "standing",
                        "id",
                        "role",
                        "peer",
                        "kind",
                        "at",
                        "reason",
                        "cause",
                        "explanations",
                        "direction",
                        "mark",
                        "weaker")
                .containsEntry("message", "m-1.json")
                .containsEntry("standing", "held")
                .containsEntry("id", "m-1")
                .containsEntry("role", "ROLE_AGENT")
                .containsEntry("peer", "reviewer")
                .containsEntry("cause", "")
                .containsEntry("reason", "held for a person")
                .containsEntry("direction", "out")
                .containsEntry("mark", "unsigned");
        assertThat((java.util.List<?>) entry.get("explanations")).hasSize(1);
        assertThat(entry.get("kind")).isInstanceOf(String.class);
        assertThat(entry.get("at")).isInstanceOf(String.class);
    }

    @Test
    void answersAnEmptyArrayWhenNothingIsHeld(@TempDir final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        new Mailbox(context.paths().messaging().mailbox(TASK)).create();

        assertThat(execute(context, "talk", "held", TASK, "--json")).isEqualTo(0);
        assertThat(out.toString().strip()).isEqualTo("[]");
    }

    @Test
    void aTaskWithNoMailboxStaysExitOneWithNothingOnStandardOutputUnderJson(
            @TempDir final Path dir) {
        final PoreloContext context = context(dir);

        assertThat(execute(context, "talk", "held", TASK, "--json")).isEqualTo(1);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).contains("has no mailbox");
    }

    private int execute(final PoreloContext context) {
        return execute(context, "talk", "held", TASK);
    }

    private int execute(final PoreloContext context, final String... args) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out, true));
        cmd.setErr(new PrintWriter(err, true));
        return cmd.execute(args);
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
