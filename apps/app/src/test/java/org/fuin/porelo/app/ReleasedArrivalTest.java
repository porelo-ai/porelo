package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.TransportDirectory;
import org.fuin.porelo.app.messaging.MessageFiltering;
import org.fuin.porelo.app.messaging.MessageIntake;
import org.fuin.porelo.app.messaging.MessagePass;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.app.messaging.MessageRelease;
import org.fuin.porelo.app.messaging.MessageSigners;
import org.fuin.porelo.app.messaging.Moderation;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshSignature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests that a person's release of a stopped arrival brings it to the task. */
class ReleasedArrivalTest {

    @TempDir Path dir;

    private Mailbox mailbox;

    /** How many messages a day the sender may hand this task. */
    private int perDay = 100;

    private final SigningKey sender = SigningKey.generate("ops");

    /** Refuses whatever it is given, as the real filter does with a finding. */
    private CommandResult refusing(final org.fuin.porelo.core.process.Command command) {
        try (Stream<Path> waiting = Files.list(mailbox.checkIncoming())) {
            for (final Path message : waiting.toList()) {
                Files.move(
                        message,
                        mailbox.checkRejected().resolve(message.getFileName().toString()),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (final IOException ex) {
            throw new IllegalStateException(ex);
        }
        return new CommandResult(command, MessageFiltering.SOMETHING_REFUSED, "", "");
    }

    private void pass() throws IOException {
        final CommandRunner runner = this::refusing;
        final MessagePass pass =
                new MessagePass(
                        runner,
                        Path.of("/opt/a-message-filter/adapter"),
                        new TransportDirectory(List.of(dir.resolve("none"))),
                        org.fuin.porelo.wire.LimitFactors.DEFAULT);
        pass.reading(container -> false);
        pass.run(
                mailbox,
                new Mail(
                        List.of(
                                new Mail.Peer(
                                        "ops", "local:/ops/inbound", "external", perDay, null))),
                () -> {
                    throw new MessageSigners.Unsigned("no key of its own", false);
                },
                PeerKeys.of("ops", sender),
                new Moderation(dir.resolve("moderation").resolve("p.json")));
    }

    private void arrive(final String name, final String json, final SigningKey key)
            throws IOException {
        Files.writeString(mailbox.inbound().resolve(name), json);
        Files.writeString(
                mailbox.inbound().resolve(name + ".sig"),
                SshSignature.sign(
                        key, json.getBytes(StandardCharsets.UTF_8), MessageIntake.NAMESPACE));
    }

    private void release(final String id) throws IOException {
        assertThat(
                        new MessageRelease()
                                .decide(
                                        mailbox,
                                        id,
                                        false,
                                        new org.fuin.porelo.contracts.http.Caller.Owner("person"))
                                .outcome())
                .isEqualTo(MessageRelease.Outcome.RELEASED);
    }

    /** One message the filter stopped, released by a person and not yet delivered. */
    private void releasedArrival() throws IOException {
        mailbox = new Mailbox(dir.resolve("mail").resolve("porelo-p-review"));
        mailbox.create();
        arrive("m-1.json", "{\"messageId\":\"m-1\"}", sender);
        pass();
        assertThat(mailbox.hold().resolve("m-1.json")).as("stopped first").exists();
        assertThat(new org.fuin.porelo.app.messaging.MessageRead().read(mailbox, "m-1").cause())
                .isEqualTo("filter");
        assertThat(new MessageRecord(mailbox).firstBrokenLine()).isZero();
        release("m-1");
    }

    @Test
    void anArrivalTheFilterStoppedReachesTheTaskOnceAPersonReleasesIt() throws IOException {
        // Harm: a person releases a message, and it is lost without a word.
        releasedArrival();

        pass();

        assertThat(mailbox.inboxNew().resolve("m-1.json"))
                .as("%s", new MessageRecord(mailbox).entries())
                .hasContent("{\"messageId\":\"m-1\"}");
        assertThat(new MessageRecord(mailbox).entries())
                .as("the record names who let it in, before it was delivered")
                .extracting(line -> line.get("event"), line -> line.get("by"))
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(MessageRecord.HELD, null),
                        org.assertj.core.groups.Tuple.tuple(MessageRecord.RELEASED, "person"),
                        org.assertj.core.groups.Tuple.tuple(MessageRecord.DELIVERED, null));
    }

    @Test
    void anotherContentUnderAReleasedNameIsStillStopped() throws IOException {
        // Harm: a sender gets past the filter with what no person read.
        releasedArrival();
        arrive("m-1.json", "{\"messageId\":\"m-1\",\"changed\":true}", sender);

        pass();

        assertThat(mailbox.inboxNew()).isEmptyDirectory();
        assertThat(mailbox.hold().resolve("m-1.json")).exists();
    }

    @Test
    void aReleaseCountsForOneArrivalOnly() throws IOException {
        // Harm: one release opens the way for everything the sender writes after it.
        releasedArrival();
        pass();
        arrive("m-2.json", "{\"messageId\":\"m-2\"}", sender);
        arrive("m-1.json", "{\"messageId\":\"m-3\"}", sender);

        pass();

        assertThat(mailbox.inboxNew().resolve("m-2.json")).doesNotExist();
        assertThat(mailbox.inboxNew().resolve("m-1.json")).hasContent("{\"messageId\":\"m-1\"}");
    }

    @Test
    void aSecondCopyBesideAReleasedMessageIsTheRepeat() throws IOException {
        // Harm: the copy is stopped first, and the message a person let in goes as its repeat.
        releasedArrival();
        arrive("a-copy.json", "{\"messageId\":\"m-1\"}", sender);

        pass();

        assertThat(mailbox.inboxNew().resolve("m-1.json")).exists();
        assertThat(mailbox.inboxNew().resolve("a-copy.json")).doesNotExist();
        assertThat(mailbox.hold().resolve("a-copy.json")).doesNotExist();
    }

    @Test
    void aMessageHeldForItsSignatureIsStillReadByTheFilterOnceReleased() throws IOException {
        // Harm: a message the filter never saw reaches the task unchecked.
        mailbox = new Mailbox(dir.resolve("mail").resolve("porelo-p-review"));
        mailbox.create();
        final String json = "{\"messageId\":\"m-1\"}";
        Files.writeString(mailbox.inbound().resolve("m-1.json"), json);
        pass();
        assertThat(mailbox.hold().resolve("m-1.json")).as("held, unsigned").exists();
        release("m-1");
        arrive("m-1.json", json, sender);

        pass();

        assertThat(mailbox.inboxNew()).isEmptyDirectory();
        assertThat(mailbox.hold().resolve("m-1.json")).exists();
    }

    @Test
    void aReleaseOutlastsAFullBudget() throws IOException {
        // Harm: a message a person let in is stopped by the filter after all, on every release.
        releasedArrival();
        perDay = 1;
        new MessageRecord(mailbox)
                .append(MessageRecord.DELIVERED, "earlier.json", "earlier", "ops", "");
        pass();
        assertThat(mailbox.hold().resolve("m-1.json")).as("over the day's budget").exists();

        perDay = 100;
        release("m-1");
        pass();

        assertThat(mailbox.inboxNew().resolve("m-1.json")).exists();
    }

    @Test
    void aReleaseInterruptedHalfwayIsFinishedByTheNextOne() throws IOException {
        // Harm: the signature is lost, and the message can never be delivered.
        releasedArrival();
        // As a stop between the two moves leaves it: the signature gone ahead, the message not.
        Files.move(mailbox.inbound().resolve("m-1.json"), mailbox.hold().resolve("m-1.json"));

        release("m-1");
        pass();

        assertThat(mailbox.inboxNew().resolve("m-1.json")).exists();
    }
}
