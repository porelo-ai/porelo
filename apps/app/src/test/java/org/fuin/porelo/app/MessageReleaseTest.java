package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.Mailbox;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.messaging.BounceDelivery;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.app.messaging.MessageRelease;
import org.fuin.porelo.app.messaging.PersonNote;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test for {@link MessageRelease}. */
class MessageReleaseTest {

    private final MessageRelease release = new MessageRelease();

    private Mailbox held(final Path dir, final String name, final String json) throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();
        Files.writeString(mailbox.hold().resolve(name), json);
        Files.writeString(mailbox.hold().resolve(name + ".sig"), "-----BEGIN SSH SIGNATURE-----");
        return mailbox;
    }

    @Test
    void a_decision_for_a_removed_task_makes_no_mailbox_again(@TempDir final Path dir)
            throws IOException {
        // Its lock beside the pass's made the root of a removed task's mailbox again.
        final Mailbox mailbox = held(dir, "m-9.json", "{\"messageId\":\"m-9\"}");
        mailbox.delete(org.fuin.porelo.wire.LimitFactors.DEFAULT);

        final MessageRelease.Result result = release.decide(mailbox, "m-9", false);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NO_SUCH_MESSAGE);
        assertThat(mailbox.root()).as("no mailbox made again").doesNotExist();
    }

    @Test
    void a_released_message_goes_back_where_the_filter_left_it(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = held(dir, "m-1.json", "{\"messageId\":\"m-1\"}");

        final MessageRelease.Result result = release.decide(mailbox, "m-1", false);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.RELEASED);
        assertThat(result.id()).isEqualTo("m-1");
        assertThat(mailbox.accepted().resolve("m-1.json")).exists();
        assertThat(mailbox.accepted().resolve("m-1.json.sig"))
                .as("its signature travels with it")
                .exists();
        assertThat(mailbox.hold().resolve("m-1.json")).doesNotExist();
    }

    @Test
    void a_refused_message_is_kept_and_its_sender_told(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = held(dir, "m-2.json", "{\"messageId\":\"m-2\"}");

        final MessageRelease.Result result = release.decide(mailbox, "m-2.json", true);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.REFUSED);
        assertThat(mailbox.rejected().resolve("m-2.json")).exists();
        assertThat(mailbox.feedback()).isNotEmptyDirectory();
        assertThat(new BounceDelivery().deliver(mailbox)).hasSize(1);
        assertThat(Files.list(mailbox.inboxNew()).toList()).hasSize(1);
    }

    @Test
    void a_person_who_says_why_they_refused_has_the_sender_told_their_words(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = held(dir, "m-3.json", "{\"messageId\":\"m-3\"}");

        new MessageRelease().because("  it names the customer  ").decide(mailbox, "m-3", true);
        new BounceDelivery().deliver(mailbox);

        final String told = Files.readString(Files.list(mailbox.inboxNew()).toList().get(0));
        assertThat(told).contains("a person refused to send it. They said: it names the customer");
    }

    @Test
    void a_person_note_reaches_the_inbox_as_a_persons_words_never_a_peers(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();

        new PersonNote().tell(mailbox, "look at the failing test first", null);
        new PersonNote().rejected(mailbox, "t", "the migration drops a column");

        final java.util.List<String> notes =
                Files.list(mailbox.inboxNew())
                        .sorted()
                        .map(
                                each -> {
                                    try {
                                        return Files.readString(each);
                                    } catch (IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                })
                        .toList();
        assertThat(notes)
                .hasSize(2)
                .allSatisfy(
                        each ->
                                assertThat(each)
                                        .contains("\"role\":\"ROLE_USER\"")
                                        .contains("\"from\":\"person\""));
        assertThat(notes)
                .anySatisfy(each -> assertThat(each).contains("look at the failing test first"));
        assertThat(notes)
                .anySatisfy(
                        each ->
                                assertThat(each)
                                        .contains("\"verdict\":\"rejected\"")
                                        .contains("They said: the migration drops a column"));
        assertThat(mailbox.inboxTmp()).as("nothing half-written left behind").isEmptyDirectory();
    }

    @Test
    void rejected_work_is_told_to_the_task_it_is_named_after_and_nothing_is_told_when_it_is_gone(
            @TempDir final Path dir) throws IOException {
        final org.fuin.porelo.core.config.XdgPaths xdg =
                org.fuin.porelo.core.config.XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(
                                new org.fuin.porelo.testing.FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final org.fuin.porelo.core.project.Project project =
                org.fuin.porelo.core.project.ProjectReader.read(
                        new java.io.StringReader(
                                "project:\n  name: \"p\"\n  security_class: \"guarded\"\n"
                                        + "image:\n  from: \"ubuntu:24.04\"\n"),
                        "project.yml");
        final Mailbox mailbox =
                new Mailbox(
                        context.paths()
                                .messaging()
                                .mailbox(context.tasks().containerName(project, "t")));
        mailbox.create();
        TaskIdentityFixture.record(context.paths(), "porelo-p_t", "p", "t", "a".repeat(64));

        assertThat(
                        PersonNote.rejectedWork(
                                context,
                                project,
                                "t",
                                "not this way",
                                recorded -> null,
                                UnassembledReview.STORE,
                                UnassembledReview.WRITER))
                .isTrue();
        assertThat(Files.readString(Files.list(mailbox.inboxNew()).toList().get(0)))
                .contains("rejected the work you handed over as 't'")
                .contains("They said: not this way");
        assertThat(
                        PersonNote.rejectedWork(
                                context,
                                project,
                                "enroll-porelo-host",
                                null,
                                recorded -> null,
                                UnassembledReview.STORE,
                                UnassembledReview.WRITER))
                .as("a pending push no task made - an enrolment - tells nobody")
                .isFalse();
    }

    @Test
    void says_so_when_nothing_held_is_called_that(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = held(dir, "m-3.json", "{\"messageId\":\"m-3\"}");

        assertThat(release.decide(mailbox, "m-9", false).outcome())
                .isEqualTo(MessageRelease.Outcome.NO_SUCH_MESSAGE);
    }

    @Test
    void asks_which_one_when_two_answer_to_the_same_id(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = held(dir, "m-4.json", "{\"messageId\":\"m-4\"}");
        Files.writeString(mailbox.hold().resolve("m-4-again.json"), "{\"messageId\":\"m-4\"}");

        assertThat(release.decide(mailbox, "m-4", false).outcome())
                .isEqualTo(MessageRelease.Outcome.AMBIGUOUS);
        assertThat(mailbox.accepted()).as("nothing was moved on a guess").isEmptyDirectory();
    }

    @Test
    void a_message_held_on_its_way_in_is_released_to_this_task_never_out(@TempDir final Path dir)
            throws IOException {

        // Found: released, it turned outgoing and was held as "may not address" its own task.
        final Mailbox mailbox =
                held(dir, "m-7.json", "{\"messageId\":\"m-7\",\"metadata\":{\"to\":\"t\"}}");
        new MessageRecord(mailbox)
                .append(
                        MessageRecord.HELD,
                        "m-7.json",
                        "m-7",
                        "",
                        "it is signed by a key no" + " peer is allowed to use",
                        MessageRecord.IN);

        final MessageRelease.Result result = release.decide(mailbox, "m-7", false);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.RELEASED);
        assertThat(result.detail()).isEqualTo(MessageRelease.INWARD);
        assertThat(mailbox.inbound().resolve("m-7.json")).exists();
        assertThat(mailbox.inbound().resolve("m-7.json.sig")).exists();
        assertThat(mailbox.accepted().resolve("m-7.json")).as("never out").doesNotExist();
    }

    @Test
    void a_message_from_a_task_outside_the_conversation_is_not_released(@TempDir final Path dir)
            throws IOException {

        // Released, queued, run without the task's account and held again, for ever: each release
        // was for nothing.
        final Mailbox mailbox =
                held(dir, "m-1.json", "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"alice\"}}");
        final org.fuin.porelo.core.project.Mail mail =
                new org.fuin.porelo.core.project.Mail(
                        java.util.List.of(
                                new org.fuin.porelo.core.project.Mail.Peer(
                                        "alice", "chat:", "external")),
                        java.util.Map.of("chat", java.util.Map.of()));

        final MessageRelease.Result result =
                new MessageRelease()
                        .enrolledIn(java.util.Set.of())
                        .decide(mailbox, "m-1", false, mail);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NOT_DELIVERABLE);
        assertThat(result.code()).isEqualTo(MessageRelease.NotDeliverable.NOT_IN_CONVERSATION);
        assertThat(result.detail())
                .contains("not in the project's chat conversation")
                .contains("start it again");
        assertThat(mailbox.hold().resolve("m-1.json")).as("still there to decide about").exists();

        assertThat(
                        new MessageRelease()
                                .enrolledIn(java.util.Set.of("chat"))
                                .decide(mailbox, "m-1", false, mail)
                                .outcome())
                .isEqualTo(MessageRelease.Outcome.RELEASED);
    }

    // A client said what to do by matching the English sentence, which is no contract: each case
    // where a release cannot go carries a code of its own.

    private static final org.fuin.porelo.core.project.Mail REVIEWER =
            new org.fuin.porelo.core.project.Mail(
                    java.util.List.of(
                            new org.fuin.porelo.core.project.Mail.Peer(
                                    "reviewer", "local:reviewer-box", "vouched")));

    private Mailbox refused(final Path dir, final String json, final boolean signed)
            throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();
        Files.createDirectories(mailbox.rejected());
        Files.writeString(mailbox.rejected().resolve("m-1.json"), json);
        if (signed) {
            Files.writeString(
                    mailbox.rejected().resolve("m-1.json.sig"), "-----BEGIN SSH SIGNATURE-----");
        }
        return mailbox;
    }

    @Test
    void a_message_a_person_refused_for_good_says_so_by_its_code(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = held(dir, "m-1.json", "{\"messageId\":\"m-1\"}");
        assertThat(release.decide(mailbox, "m-1", true).code())
                .as("a refusal carries none")
                .isNull();

        final MessageRelease.Result result = release.decide(mailbox, "m-1", false, REVIEWER);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NOT_DELIVERABLE);
        assertThat(result.code()).isEqualTo(MessageRelease.NotDeliverable.REFUSED_BEFORE);
    }

    @Test
    void a_message_the_filter_could_not_check_says_so_by_its_code(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();
        Files.createDirectories(mailbox.error());
        Files.write(mailbox.error().resolve("broken.json"), new byte[] {(byte) 0xff, 'x'});

        final MessageRelease.Result result =
                release.decide(mailbox, "broken.json", false, REVIEWER);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NOT_DELIVERABLE);
        assertThat(result.code()).isEqualTo(MessageRelease.NotDeliverable.UNCHECKED);
    }

    @Test
    void a_refused_message_that_addresses_nobody_says_so_by_its_code(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = refused(dir, "{\"messageId\":\"m-1\"}", true);

        final MessageRelease.Result result = release.decide(mailbox, "m-1", false, REVIEWER);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NOT_DELIVERABLE);
        assertThat(result.code()).isEqualTo(MessageRelease.NotDeliverable.NO_ADDRESSEE);
        assertThat(result.detail()).isEqualTo("it addresses nobody this host can send to");
    }

    @Test
    void a_refused_message_to_a_peer_the_project_may_not_address_says_so_by_its_code(
            @TempDir final Path dir) throws IOException {
        final Mailbox mailbox =
                refused(dir, "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"mallory\"}}", true);

        final MessageRelease.Result result = release.decide(mailbox, "m-1", false, REVIEWER);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NOT_DELIVERABLE);
        assertThat(result.code()).isEqualTo(MessageRelease.NotDeliverable.PEER_NOT_ALLOWED);
        assertThat(result.detail()).isEqualTo("this project may not address 'mallory'");
        assertThat(mailbox.rejected().resolve("m-1.json")).as("still refused").exists();
    }

    @Test
    void a_refused_message_without_its_signature_says_so_by_its_code(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox =
                refused(dir, "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"reviewer\"}}", false);

        final MessageRelease.Result result = release.decide(mailbox, "m-1", false, REVIEWER);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NOT_DELIVERABLE);
        assertThat(result.code()).isEqualTo(MessageRelease.NotDeliverable.SIGNATURE_MISSING);
    }

    @Test
    void no_outcome_but_not_deliverable_carries_a_code(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox =
                refused(dir, "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"reviewer\"}}", true);
        Files.writeString(mailbox.hold().resolve("m-2.json"), "{\"messageId\":\"m-2\"}");

        final MessageRelease.Result despite = release.decide(mailbox, "m-1", false, REVIEWER);
        final MessageRelease.Result released = release.decide(mailbox, "m-2", false);
        final MessageRelease.Result none = release.decide(mailbox, "m-9", false);

        assertThat(despite.outcome()).isEqualTo(MessageRelease.Outcome.DELIVERED_DESPITE_FILTER);
        assertThat(released.outcome()).isEqualTo(MessageRelease.Outcome.RELEASED);
        assertThat(none.outcome()).isEqualTo(MessageRelease.Outcome.NO_SUCH_MESSAGE);
        assertThat(java.util.List.of(despite, released, none))
                .allSatisfy(result -> assertThat(result.code()).isNull());
    }

    // The codes are written twice, in the contract and here; a value added to one alone would be
    // a code a client was never told of, or one it waits for in vain.
    @Test
    void the_codes_are_the_contracts_own() throws IOException {
        final String contract;
        try (java.io.InputStream in =
                MessageReleaseTest.class
                        .getClassLoader()
                        .getResourceAsStream(
                                "varlink/org.fuin.porelo.Tasks1/45-messaging.varlink")) {
            assertThat(in).as("the messaging contract is on the class path").isNotNull();
            contract = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        final java.util.regex.Matcher type =
                java.util.regex.Pattern.compile("(?s)\ntype NotDeliverable \\((.*?)\\)")
                        .matcher(contract);
        assertThat(type.find()).as("the contract declares NotDeliverable").isTrue();
        final java.util.List<String> declared =
                type.group(1)
                        .lines()
                        .map(String::strip)
                        .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                        .map(line -> line.replace(",", ""))
                        .toList();

        assertThat(declared)
                .containsExactlyElementsOf(
                        java.util.Arrays.stream(MessageRelease.NotDeliverable.values())
                                .map(Enum::name)
                                .toList());
    }
}
