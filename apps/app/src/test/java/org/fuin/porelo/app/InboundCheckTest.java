package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.Mailbox;
import org.fuin.porelo.app.messaging.InboundCheck;
import org.fuin.porelo.app.messaging.MessageDelivery;
import org.fuin.porelo.app.messaging.MessageFiltering;
import org.fuin.porelo.app.messaging.MessageIntake;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshSignature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test for {@link InboundCheck}. */
class InboundCheckTest {

    private final Mail mail =
            new Mail(
                    List.of(
                            new Mail.Peer("reviewer", "local:/peer/inbound", "vouched"),
                            new Mail.Peer("ops", "local:/ops/inbound", "external")));

    private final Path filter = Path.of("/usr/libexec/porelo/adapters/a-message-filter/adapter");

    /** A filter that moves what it is given wherever the test says, the way the real one does. */
    private CommandRunner filterThat(final Mailbox mailbox, final boolean accepts) {
        return command -> {
            try (Stream<Path> waiting = Files.list(mailbox.checkIncoming())) {
                for (final Path message : waiting.toList()) {
                    final Path target = accepts ? mailbox.checkAccepted() : mailbox.checkRejected();
                    Files.move(
                            message,
                            target.resolve(message.getFileName().toString()),
                            StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (final IOException e) {
                throw new IllegalStateException(e);
            }
            return new CommandResult(
                    command,
                    accepts ? MessageFiltering.ALL_ACCEPTED : MessageFiltering.SOMETHING_REFUSED,
                    "",
                    "");
        };
    }

    private Mailbox arrived(final Path dir, final String name) throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();
        Files.writeString(mailbox.inbound().resolve(name), "{\"messageId\":\"m-1\"}");
        return mailbox;
    }

    @Test
    void a_vouched_peers_message_is_not_checked_again(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = arrived(dir, "m-1.json");
        final FakeCommandRunner runner = new FakeCommandRunner();

        final String refused =
                new InboundCheck(runner, filter, mail, org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .refuse(mailbox, mailbox.inbound().resolve("m-1.json"), "reviewer");

        assertThat(refused).isEmpty();
        assertThat(runner.invocations()).as("that machine already did it").isEmpty();
    }

    @Test
    void an_external_peers_message_goes_through_the_filter(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = arrived(dir, "m-1.json");

        final String refused =
                new InboundCheck(
                                filterThat(mailbox, true),
                                filter,
                                mail,
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .refuse(mailbox, mailbox.inbound().resolve("m-1.json"), "ops");

        assertThat(refused).isEmpty();
        assertThat(mailbox.checkIncoming()).as("nothing is left behind").isEmptyDirectory();
        assertThat(mailbox.checkAccepted()).isEmptyDirectory();
    }

    @Test
    void what_the_filter_refuses_on_the_way_in_is_not_delivered(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = arrived(dir, "m-1.json");

        final String refused =
                new InboundCheck(
                                filterThat(mailbox, false),
                                filter,
                                mail,
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .refuse(mailbox, mailbox.inbound().resolve("m-1.json"), "ops");

        assertThat(refused).contains("refused it on the way in");
    }

    /**
     * The filter's agent measured that without this only a malformed envelope is refused, so a
     * message whose text is full of base64 would be delivered with the finding in a receipt nobody
     * here reads.
     */
    /**
     * Found on the VM: the daemon walks every mailbox and cannot always find the project one
     * belongs to. It then knows no peers, and "not listed" must not mean "delivered unchecked".
     */
    @Test
    void a_peer_the_project_does_not_list_is_checked_too(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = arrived(dir, "m-1.json");

        final String refused =
                new InboundCheck(
                                filterThat(mailbox, false),
                                filter,
                                org.fuin.porelo.core.project.Mail.none(),
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .refuse(mailbox, mailbox.inbound().resolve("m-1.json"), "a-stranger");

        assertThat(refused).contains("refused it on the way in");
    }

    @Test
    void the_filter_is_asked_to_block_on_the_way_in(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = arrived(dir, "m-1.json");
        final FakeCommandRunner runner = new FakeCommandRunner();

        new InboundCheck(runner, filter, mail, org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .refuse(mailbox, mailbox.inbound().resolve("m-1.json"), "ops");

        assertThat(runner.lines())
                .singleElement()
                .satisfies(
                        line ->
                                assertThat(line)
                                        .contains("--blocking")
                                        .contains("--stabilityDelayMillis 0")
                                        .contains(mailbox.check().toString()));
    }

    @Test
    void the_filter_on_the_way_in_is_handed_the_factors_before_any_other_argument(
            @TempDir final Path dir) throws IOException {
        final Mailbox mailbox = arrived(dir, "m-1.json");
        final FakeCommandRunner runner = new FakeCommandRunner();

        new InboundCheck(runner, filter, mail, org.fuin.porelo.wire.LimitFactors.parse("polling=3"))
                .refuse(mailbox, mailbox.inbound().resolve("m-1.json"), "ops");

        assertThat(runner.invocations())
                .singleElement()
                .satisfies(
                        command ->
                                assertThat(command.arguments().subList(1, 7))
                                        .as("the filter starts without new privileges")
                                        .containsExactly(
                                                "--no-new-privs",
                                                "--",
                                                filter.toString(),
                                                "--limits",
                                                "services=1.0,machines=1.0,polling=3.0,retries=1.0",
                                                "--mail"));
    }

    /**
     * Never sent - it would tell an unvouched sender what this machine looks for - but kept,
     * because an operator deciding on a release has nothing else that says why.
     */
    @Test
    void the_filters_answer_is_kept_beside_the_held_message(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = arrived(dir, "m-1.json");
        final CommandRunner refusing =
                command -> {
                    try (Stream<Path> waiting = Files.list(mailbox.checkIncoming())) {
                        for (final Path message : waiting.toList()) {
                            Files.move(
                                    message,
                                    mailbox.checkRejected()
                                            .resolve(message.getFileName().toString()));
                        }
                        Files.writeString(
                                mailbox.checkFeedback().resolve("answer.json"),
                                "{\"messageId\":\"relay-1\"}");
                    } catch (final IOException e) {
                        throw new IllegalStateException(e);
                    }
                    return new CommandResult(command, MessageFiltering.SOMETHING_REFUSED, "", "");
                };

        new InboundCheck(refusing, filter, mail, org.fuin.porelo.wire.LimitFactors.DEFAULT)
                .refuse(mailbox, mailbox.inbound().resolve("m-1.json"), "ops");

        assertThat(mailbox.hold().resolve("m-1.json.refusal-1.json")).exists();
        assertThat(mailbox.checkFeedback()).as("and nothing is left to be sent").isEmptyDirectory();
    }

    /**
     * Fail closed, in the direction that is easy to forget: a machine that cannot check does not
     * get to skip checking.
     */
    @Test
    void without_a_filter_an_external_peers_message_is_held(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = arrived(dir, "m-1.json");

        final String refused =
                new InboundCheck(
                                new FakeCommandRunner(),
                                null,
                                mail,
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .refuse(mailbox, mailbox.inbound().resolve("m-1.json"), "ops");

        assertThat(refused).contains("no message filter is installed");
    }

    /** And the whole way through: a refusal on the way in means the agent never sees it. */
    @Test
    void delivery_holds_what_the_check_refused(@TempDir final Path dir) throws IOException {
        final SigningKey opsKey = SigningKey.generate("ops");
        final Mailbox mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();
        final String json = "{\"messageId\":\"m-1\"}";
        Files.writeString(mailbox.inbound().resolve("m-1.json"), json);
        Files.writeString(
                mailbox.inbound().resolve("m-1.json.sig"),
                SshSignature.sign(
                        opsKey, json.getBytes(StandardCharsets.UTF_8), MessageIntake.NAMESPACE));

        final MessageDelivery.Outcome outcome =
                new MessageDelivery()
                        .deliver(
                                mailbox,
                                PeerKeys.of("ops", opsKey),
                                java.util.Set.of(),
                                new InboundCheck(
                                        filterThat(mailbox, false),
                                        filter,
                                        mail,
                                        org.fuin.porelo.wire.LimitFactors.DEFAULT));

        assertThat(outcome.delivered()).isEmpty();
        assertThat(outcome.held())
                .singleElement()
                .satisfies(held -> assertThat(held.reason()).contains("refused it on the way in"));
        assertThat(mailbox.inboxNew()).isEmptyDirectory();
        assertThat(mailbox.hold().resolve("m-1.json")).exists();
    }
}
