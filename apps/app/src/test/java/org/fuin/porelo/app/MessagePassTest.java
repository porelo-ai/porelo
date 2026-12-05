package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.base.Mailbox;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.TransportDirectory;
import org.fuin.porelo.app.messaging.MessageDelivery;
import org.fuin.porelo.app.messaging.MessageDispatch;
import org.fuin.porelo.app.messaging.MessageIntake;
import org.fuin.porelo.app.messaging.MessagePass;
import org.fuin.porelo.app.messaging.Moderation;
import org.fuin.porelo.app.messaging.TransportTestRunner;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshSignature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Test for {@link MessagePass}, whose subject is the order of the steps rather than any one of
 * them.
 */
class MessagePassTest {

    /** A pass told that no task here reads another task's work. */
    private static MessagePass atOwnWork(
            final org.fuin.porelo.core.process.CommandRunner runner,
            final @org.jspecify.annotations.Nullable Path filter,
            final TransportDirectory transports,
            final org.fuin.porelo.wire.LimitFactors limits) {
        final MessagePass pass = new MessagePass(runner, filter, transports, limits);
        pass.reading(MessageDispatch.Readers.NONE);
        return pass;
    }

    private final SigningKey key = SigningKey.generate("host");

    private final FakeCommandRunner runner = new TransportTestRunner();

    private final Mail mail =
            new Mail(List.of(new Mail.Peer("reviewer", "local:/peer/inbound", "vouched")));

    private Mailbox mailbox(final Path dir) throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();
        return mailbox;
    }

    @Test
    void a_pass_over_a_removed_tasks_mailbox_makes_no_mailbox_again(@TempDir final Path dir)
            throws IOException {
        // The daemon passes over the mailboxes it found: one removed since got its root back as
        // the pass's lock, and the task's retired name stayed taken.
        final Mailbox mailbox = mailbox(dir);
        mailbox.delete(org.fuin.porelo.wire.LimitFactors.DEFAULT);

        final MessagePass.Report report =
                atOwnWork(
                                runner,
                                null,
                                new TransportDirectory(List.of(dir.resolve("none"))),
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .run(mailbox, mail, () -> key, PeerKeys.NONE, undecided(dir));

        assertThat(mailbox.root()).as("no mailbox made again").doesNotExist();
        assertThat(report.taken()).isEmpty();
        assertThat(report.delivered().delivered()).isEmpty();
        assertThat(runner.invocations()).isEmpty();
    }

    @Test
    void the_pass_hands_its_factors_to_the_filter(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = mailbox(dir);
        final Path filter = dir.resolve(PoreloPaths.MESSAGE_FILTER);
        runner.answering(PoreloPaths.MESSAGE_FILTER, "");

        atOwnWork(
                        runner,
                        filter,
                        new TransportDirectory(List.of(dir.resolve("none"))),
                        org.fuin.porelo.wire.LimitFactors.parse("machines=2"))
                .run(mailbox, mail, () -> key, PeerKeys.NONE, undecided(dir));

        assertThat(runner.invocations())
                .filteredOn(command -> command.program().equals(filter.toString()))
                .singleElement()
                .satisfies(
                        command ->
                                assertThat(command.arguments().subList(1, 3))
                                        .containsExactly(
                                                "--limits",
                                                "services=1.0,machines=2.0,polling=1.0,retries=1.0"));
    }

    /**
     * The property the order exists for: a machine whose filter is missing sends nothing at all,
     * and the message is still in the mailbox afterwards rather than lost.
     */
    @Test
    void without_a_filter_nothing_is_queued_and_nothing_is_lost(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = mailbox(dir);
        Files.writeString(
                mailbox.outboxNew().resolve("m-1.json"),
                "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"reviewer\"}}");

        final MessagePass.Report report =
                atOwnWork(
                                runner,
                                null,
                                new TransportDirectory(List.of(dir.resolve("none"))),
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .run(mailbox, mail, () -> key, PeerKeys.NONE, undecided(dir));

        assertThat(report.taken()).containsExactly("m-1.json");
        assertThat(report.filtered().ran()).isFalse();
        assertThat(report.dispatched().queued()).isEmpty();
        assertThat(report.sent()).isEmpty();
        assertThat(mailbox.incoming().resolve("m-1.json")).as("still here, and signed").exists();
        assertThat(mailbox.incoming().resolve("m-1.json.sig")).exists();
        assertThat(runner.invocations()).isEmpty();
    }

    /** Our own filter being broken is no reason to withhold what somebody else already sent. */
    @Test
    void what_arrived_is_delivered_even_when_this_machine_cannot_send(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = mailbox(dir);
        final SigningKey peerKey = SigningKey.generate("peer");
        final String json = "{\"messageId\":\"in-1\"}";
        Files.writeString(mailbox.inbound().resolve("in-1.json"), json);
        Files.writeString(
                mailbox.inbound().resolve("in-1.json.sig"),
                SshSignature.sign(
                        peerKey, json.getBytes(StandardCharsets.UTF_8), MessageIntake.NAMESPACE));

        final MessagePass.Report report =
                atOwnWork(
                                runner,
                                null,
                                new TransportDirectory(List.of(dir.resolve("none"))),
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .run(
                                mailbox,
                                mail,
                                () -> key,
                                PeerKeys.of("reviewer", peerKey),
                                undecided(dir));

        assertThat(report.filtered().ran()).isFalse();
        assertThat(report.delivered().delivered())
                .extracting(MessageDelivery.Delivered::message)
                .containsExactly("in-1.json");
        assertThat(mailbox.inboxNew().resolve("in-1.json")).exists();
    }

    @Test
    void the_filters_answers_reach_the_agent_last(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = mailbox(dir);
        Files.writeString(mailbox.feedback().resolve("answer.json"), "{\"parts\":[{\"data\":{}}]}");

        final MessagePass.Report report =
                atOwnWork(
                                runner,
                                null,
                                new TransportDirectory(List.of(dir.resolve("none"))),
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .run(mailbox, mail, () -> key, PeerKeys.NONE, undecided(dir));

        assertThat(report.bounced()).containsExactly("answer.json");
        assertThat(mailbox.inboxNew().resolve("answer.json")).exists();
    }

    /**
     * The filter's exit 2 says some file was not judged, never that {@code accepted/} holds
     * something unchecked: what it accepted before the fault goes out, and what it did not judge
     * stays in {@code incoming/} for the next pass.
     */
    @Test
    void after_a_filter_fault_what_it_accepted_is_sent_and_what_it_did_not_judge_stays(
            @TempDir final Path dir) throws IOException {
        final Mailbox mailbox = mailbox(dir);
        // Accepted by this run of the filter before it met the file it could not judge.
        Files.writeString(
                mailbox.accepted().resolve("m-1.json"),
                "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"reviewer\"}}");
        Files.writeString(
                mailbox.accepted().resolve("m-1.json.sig"), "-----BEGIN SSH SIGNATURE-----");
        // And the filter's clean receipt for it, as it answers every message it checked.
        Files.writeString(
                mailbox.feedback().resolve("receipt-m-1.json"),
                "{\"messageId\":\"r-1\","
                        + "\"metadata\":{\"inReplyToMessageId\":\"m-1\"},\"parts\":[{\"data\":{\"wouldReject\":false}}]}");
        Files.writeString(
                mailbox.outboxNew().resolve("m-2.json"),
                "{\"messageId\":\"m-2\",\"metadata\":{\"to\":\"reviewer\"}}");
        runner.failing("--mail", 2, "m-2.json could not be read");
        final Moderation moderation =
                new Moderation(dir.resolve("moderation").resolve("p.json"), sending());

        final MessagePass.Report report =
                atOwnWork(
                                runner,
                                dir.resolve("filter"),
                                new TransportDirectory(List.of(dir.resolve("none"))),
                                org.fuin.porelo.wire.LimitFactors.DEFAULT)
                        .run(mailbox, mail, () -> key, PeerKeys.NONE, moderation);

        assertThat(report.filtered().exitCode()).isEqualTo(2);
        assertThat(report.dispatched().queued())
                .as("what the filter passed")
                .containsOnlyKeys("m-1.json");
        assertThat(mailbox.incoming().resolve("m-2.json"))
                .as("not judged, so not sent and not lost")
                .exists();
        assertThat(mailbox.accepted().resolve("m-2.json")).doesNotExist();
    }

    /** A project whose file lets every peer it names be written to unwatched. */
    private Project sending() {
        return Project.builder()
                .name("p")
                .description("a project whose agents may talk unwatched")
                .securityClass(SecurityClass.GUARDED)
                .baseImage("ubuntu:24.04")
                .imageSnippet(null)
                .packageSources(Project.DEFAULT_PACKAGE_SOURCES)
                .mail(
                        new Mail(
                                mail.peers(),
                                java.util.Map.of(),
                                false,
                                new Mail.Rules(null, null, Mail.ALLOW)))
                .build();
    }

    /** A project nobody has decided anything about. */
    private static Moderation undecided(final Path dir) {
        return new Moderation(dir.resolve("moderation").resolve("p.json"));
    }

    /**
     * A copy of a message that is held is the same message: kept as a second held copy, a person
     * who released both made the agent read it twice, and only what was delivered counted as seen.
     */
    @Test
    void a_second_copy_of_a_held_message_is_a_repeat_not_a_second_held_one(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = mailbox(dir);
        final SigningKey peerKey = SigningKey.generate("peer");
        final MessageDelivery.Signers peers = PeerKeys.of("reviewer", peerKey);
        // One message a day from the reviewer: the second of the day is held.
        final Mail oneADay =
                new Mail(List.of(new Mail.Peer("reviewer", "local:/peer/inbound", "vouched", 1)));
        final MessagePass pass =
                atOwnWork(
                        runner,
                        null,
                        new TransportDirectory(List.of(dir.resolve("none"))),
                        org.fuin.porelo.wire.LimitFactors.DEFAULT);
        arrive(mailbox, peerKey, "in-1");
        arrive(mailbox, peerKey, "in-2");
        final MessagePass.Report first =
                pass.run(mailbox, oneADay, () -> key, peers, undecided(dir));
        assertThat(first.delivered().held())
                .extracting(MessageDelivery.Held::message)
                .containsExactly("in-2.json");

        arrive(mailbox, peerKey, "in-2");
        final MessagePass.Report second =
                pass.run(mailbox, oneADay, () -> key, peers, undecided(dir));

        assertThat(second.delivered().held()).as("held a second time").isEmpty();
        assertThat(second.delivered().duplicates())
                .extracting(MessageDelivery.Repeat::id)
                .containsExactly("in-2");
    }

    private static void arrive(final Mailbox mailbox, final SigningKey peerKey, final String id)
            throws IOException {
        final String json = "{\"messageId\":\"" + id + "\"}";
        Files.writeString(mailbox.inbound().resolve(id + ".json"), json);
        Files.writeString(
                mailbox.inbound().resolve(id + ".json.sig"),
                SshSignature.sign(
                        peerKey, json.getBytes(StandardCharsets.UTF_8), MessageIntake.NAMESPACE));
    }
}
