package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** Test for {@link TalkPeersCommand}: whom a project's tasks reach, including each other. */
class TalkPeersCommandTest {

    @Test
    void peersForDefaultSayItsTasksReachEachOtherThroughTheConversationTheirStartsName(
            @TempDir Path dir) {
        // Its tasks are in a conversation as any others are, and it has no file, so pointing at a
        // mail.transports would name a setting it cannot have.
        final FakeCommandRunner runner = new FakeCommandRunner();
        final PoreloContext context =
                new PoreloContext(
                        runner,
                        new PoreloPaths(
                                XdgPaths.of(
                                        name ->
                                                switch (name) {
                                                    case "XDG_CONFIG_HOME" ->
                                                            dir.resolve("config").toString();
                                                    case "XDG_DATA_HOME" ->
                                                            dir.resolve("data").toString();
                                                    case "XDG_STATE_HOME" ->
                                                            dir.resolve("state").toString();
                                                    case "XDG_RUNTIME_DIR" ->
                                                            dir.resolve("run").toString();
                                                    default -> null;
                                                },
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0);
        final StringWriter out = new StringWriter();
        final StringWriter err = new StringWriter();
        final CommandLine cli = new CommandLine(new TalkCommand(), new PoreloFactory(context));
        cli.setOut(new PrintWriter(out));
        cli.setErr(new PrintWriter(err));

        assertThat(cli.execute("peers", "-p", DefaultProject.NAME)).as(err.toString()).isZero();
        assertThat(out.toString())
                .contains("reach each other", "the same conversation")
                .doesNotContain("mail.transports");
        assertThat(runner.invocations()).as("no transport was run").isEmpty();
    }

    @Test
    void listsThePeopleOfTheConversationBesideTheFilesPeers() {
        // 'people' works as an address, so a list without it hides whom a task reaches.
        final List<Mail.Peer> listed =
                TalkPeersCommand.listed(
                        new Mail(
                                List.of(
                                        new Mail.Peer(
                                                "ops", "mail:ops@example.org", Mail.Peer.EXTERNAL)),
                                Map.of("chat", Map.of())));

        assertThat(listed).extracting(Mail.Peer::name).containsExactly("ops", Mail.PEOPLE);
    }
}
