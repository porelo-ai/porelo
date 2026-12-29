package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.BounceDelivery;
import org.fuin.porelo.app.messaging.MessageDispatch;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.fuin.porelo.app.messaging.MessageRelease;
import org.fuin.porelo.app.messaging.PersonNote;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Test for {@link MessageRelease}. */
class MessageReleaseTest {

    /** The account's owner, who decides about a held message. */
    private static final org.fuin.porelo.contracts.http.Caller.Owner PERSON =
            new org.fuin.porelo.contracts.http.Caller.Owner("person");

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

        final MessageRelease.Result result = release.decide(mailbox, "m-9", false, PERSON);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NO_SUCH_MESSAGE);
        assertThat(mailbox.root()).as("no mailbox made again").doesNotExist();
    }

    @Test
    void a_released_message_goes_back_where_the_filter_left_it(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = held(dir, "m-1.json", "{\"messageId\":\"m-1\"}");

        final MessageRelease.Result result = release.decide(mailbox, "m-1", false, PERSON);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.RELEASED);
        assertThat(result.id()).isEqualTo("m-1");
        assertThat(mailbox.accepted().resolve("m-1.json")).exists();
        assertThat(mailbox.accepted().resolve("m-1.json.sig"))
                .as("its signature travels with it")
                .exists();
        assertThat(mailbox.hold().resolve("m-1.json")).doesNotExist();
    }

    /** The record's lines of one event, as written. */
    private static java.util.List<java.util.Map<?, ?>> lines(
            final Mailbox mailbox, final String event) throws IOException {
        return Files.readAllLines(mailbox.record().resolve(MessageRecord.FILE)).stream()
                .map(org.fuin.porelo.contracts.base.Json::parse)
                .<java.util.Map<?, ?>>map(line -> (java.util.Map<?, ?>) line)
                .filter(line -> event.equals(line.get("event")))
                .toList();
    }

    @Test
    void a_release_out_names_who_released_it_before_a_pass_can_send_it(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = held(dir, "m-1.json", "{\"messageId\":\"m-1\"}");

        release.decide(mailbox, "m-1", false, PERSON);

        assertThat(lines(mailbox, MessageRecord.RELEASED))
                .singleElement()
                .satisfies(
                        line -> {
                            assertThat(line.get("by")).isEqualTo("person");
                            assertThat(line.get("direction")).isEqualTo(MessageRecord.OUT);
                            assertThat(line.get("message")).isEqualTo("m-1.json");
                        });
        assertThat(new MessageRecord(mailbox).firstBrokenLine()).isZero();
    }

    @Test
    void a_release_in_names_who_let_it_in_to_this_task(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = held(dir, "m-4.json", "{\"messageId\":\"m-4\"}");
        new MessageRecord(mailbox)
                .append(MessageRecord.HELD, "m-4.json", "m-4", "", "held", MessageRecord.IN);

        final MessageRelease.Result result = release.decide(mailbox, "m-4", false, PERSON);

        assertThat(result.detail()).isEqualTo(MessageRelease.INWARD);
        assertThat(lines(mailbox, MessageRecord.RELEASED))
                .singleElement()
                .satisfies(
                        line -> {
                            assertThat(line.get("by")).isEqualTo("person");
                            assertThat(line.get("direction")).isEqualTo(MessageRecord.IN);
                        });
    }

    @Test
    void a_refusal_names_who_refused_it(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = held(dir, "m-5.json", "{\"messageId\":\"m-5\"}");

        release.decide(mailbox, "m-5", true, PERSON);

        assertThat(lines(mailbox, MessageRecord.REFUSED))
                .singleElement()
                .extracting(line -> line.get("by"))
                .isEqualTo("person");
    }

    @Test
    void a_refusal_cut_short_before_its_move_stays_final(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = held(dir, "m-6.json", "{\"messageId\":\"m-6\"}");
        // What stands where the message would go makes the move fail after the record.
        Files.createDirectories(mailbox.rejected().resolve("m-6.json").resolve("in-the-way"));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> release.decide(mailbox, "m-6", true, PERSON))
                .isInstanceOf(IOException.class);
        assertThat(mailbox.hold().resolve("m-6.json")).as("it never moved").exists();
        assertThat(lines(mailbox, MessageRecord.REFUSED))
                .as("the refusal was recorded before the move")
                .singleElement()
                .extracting(line -> line.get("by"))
                .isEqualTo("person");

        final MessageRelease.Result again = release.decide(mailbox, "m-6", false, PERSON);

        assertThat(again.outcome()).isEqualTo(MessageRelease.Outcome.NOT_DELIVERABLE);
        assertThat(again.code()).isEqualTo(MessageRelease.NotDeliverable.REFUSED_BEFORE);
        assertThat(mailbox.accepted().resolve("m-6.json")).as("never let out").doesNotExist();
        assertThat(mailbox.hold().resolve("m-6.json")).exists();
    }

    /** Every event of the record, in order. */
    private static java.util.List<Object> events(final Mailbox mailbox) throws IOException {
        return Files.readAllLines(mailbox.record().resolve(MessageRecord.FILE)).stream()
                .map(org.fuin.porelo.contracts.base.Json::parse)
                .<Object>map(line -> ((java.util.Map<?, ?>) line).get("event"))
                .toList();
    }

    /** The answers waiting for the local task, written whole. */
    private static long answers(final Mailbox mailbox) throws IOException {
        try (java.util.stream.Stream<Path> files = Files.list(mailbox.feedback())) {
            return files.filter(file -> !file.getFileName().toString().startsWith(".")).count();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {MessageRecord.IN, MessageRecord.OUT})
    void a_persons_refusal_tells_the_local_task_which_way_the_message_was_going(
            final String direction, @TempDir final Path dir) throws IOException {
        final Mailbox mailbox = heldForRefusal(dir, direction);

        final MessageRelease.Result result =
                new MessageRelease().because("keep it here").decide(mailbox, "m-1", true, PERSON);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.REFUSED);
        assertThat(lines(mailbox, MessageRecord.REFUSED))
                .singleElement()
                .extracting(line -> line.get("detail"))
                .isEqualTo(
                        MessageRecord.IN.equals(direction)
                                ? "a person refused a message addressed to this task"
                                : "a person refused to send it");
        assertRefusalNotice(mailbox, direction);
    }

    @ParameterizedTest
    @ValueSource(strings = {MessageRecord.IN, MessageRecord.OUT})
    void finishing_a_recorded_refusal_tells_the_local_task_which_way_the_message_was_going(
            final String direction, @TempDir final Path dir) throws IOException {
        final Mailbox mailbox = heldForRefusal(dir, direction);
        new MessageRecord(mailbox)
                .append(MessageRecord.REFUSED, "m-1.json", "m-1", "", "refused", "", "", PERSON);

        final MessageRelease.Result result =
                new MessageRelease().because("keep it here").decide(mailbox, "m-1", true, PERSON);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.REFUSED);
        assertThat(lines(mailbox, MessageRecord.REFUSED)).hasSize(1);
        assertRefusalNotice(mailbox, direction);
    }

    private Mailbox heldForRefusal(final Path dir, final String direction) throws IOException {
        final Mailbox mailbox =
                held(dir, "m-1.json", "{\"messageId\":\"m-1\",\"contextId\":\"conversation\"}");
        new MessageRecord(mailbox)
                .append(MessageRecord.HELD, "m-1.json", "m-1", "", "held", direction);
        return mailbox;
    }

    private static void assertRefusalNotice(final Mailbox mailbox, final String direction)
            throws IOException {
        assertThat(mailbox.rejected().resolve("m-1.json")).isRegularFile();
        assertThat(mailbox.rejected().resolve("m-1.json"))
                .hasContent("{\"messageId\":\"m-1\",\"contextId\":\"conversation\"}");
        assertThat(mailbox.rejected().resolve("m-1.json.sig"))
                .hasContent("-----BEGIN SSH SIGNATURE-----");
        assertThat(mailbox.hold()).isEmptyDirectory();
        assertThat(mailbox.accepted()).isEmptyDirectory();
        assertThat(mailbox.inbound().resolve("m-1.json")).doesNotExist();
        assertThat(mailbox.sent()).isEmptyDirectory();
        assertThat(mailbox.root().resolve("queue")).doesNotExist();
        assertThat(new BounceDelivery().deliver(mailbox)).hasSize(1);
        final Path notice;
        try (java.util.stream.Stream<Path> files = Files.list(mailbox.inboxNew())) {
            notice = files.toList().getFirst();
        }
        final java.util.Map<?, ?> answer =
                (java.util.Map<?, ?>)
                        org.fuin.porelo.contracts.base.Json.parse(Files.readString(notice));
        assertThat(answer.get("contextId")).isEqualTo("conversation");
        final java.util.List<?> parts = (java.util.List<?>) answer.get("parts");
        final java.util.Map<?, ?> text = (java.util.Map<?, ?>) parts.getFirst();
        final java.util.Map<?, ?> data =
                (java.util.Map<?, ?>) ((java.util.Map<?, ?>) parts.get(1)).get("data");
        assertThat(data.get("verdict")).isEqualTo("refused");
        assertThat(((java.util.Map<?, ?>) data.get("tool")).get("name")).isEqualTo("porelo");
        final String expected =
                MessageRecord.IN.equals(direction)
                        ? "a person refused a message addressed to you. They said: keep it here"
                        : "a person refused to send it. They said: keep it here";
        assertThat(text.get("text")).isEqualTo(expected);
        assertThat(data.get("reason")).isEqualTo(expected);
        if (MessageRecord.IN.equals(direction)) {
            assertThat(data.containsKey("rejectedMessageId")).isFalse();
            assertThat(data.get("messageId")).isEqualTo("m-1");
            assertThat(answer.containsKey("metadata")).isFalse();
        } else {
            assertThat(data.get("rejectedMessageId")).isEqualTo("m-1");
            assertThat(((java.util.Map<?, ?>) answer.get("metadata")).get("inReplyToMessageId"))
                    .isEqualTo("m-1");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {MessageRecord.IN, MessageRecord.OUT})
    void an_interrupted_refusal_is_finished_by_the_next_with_no_second_answer_or_line(
            final String direction, @TempDir final Path dir) throws IOException {
        final Mailbox mailbox = held(dir, "m-6.json", "{\"messageId\":\"m-6\"}");
        new MessageRecord(mailbox)
                .append(MessageRecord.HELD, "m-6.json", "m-6", "", "held", direction);
        final Path inTheWay = mailbox.rejected().resolve("m-6.json");
        Files.createDirectories(inTheWay.resolve("in-the-way"));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> release.decide(mailbox, "m-6", true, PERSON))
                .isInstanceOf(IOException.class);
        Files.delete(inTheWay.resolve("in-the-way"));
        Files.delete(inTheWay);
        assertThat(new BounceDelivery().deliver(mailbox)).hasSize(1);

        final MessageRelease.Result finished = release.decide(mailbox, "m-6", true, PERSON);

        assertThat(finished.outcome()).isEqualTo(MessageRelease.Outcome.REFUSED);
        assertThat(mailbox.rejected().resolve("m-6.json")).isRegularFile();
        assertThat(mailbox.hold().resolve("m-6.json")).doesNotExist();
        assertThat(answers(mailbox)).as("the local task was told once").isZero();
        assertThat(new BounceDelivery().deliver(mailbox)).as("no second notice").isEmpty();
        assertThat(lines(mailbox, MessageRecord.REFUSED)).as("one refusal, one line").hasSize(1);
    }

    @Test
    void a_refusal_recorded_before_its_answer_is_finished_with_the_answer(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = held(dir, "m-9.json", "{\"messageId\":\"m-9\"}");
        new MessageRecord(mailbox)
                .append(
                        MessageRecord.REFUSED,
                        "m-9.json",
                        "m-9",
                        "",
                        "a person refused to send it",
                        "",
                        "",
                        PERSON);

        final MessageRelease.Result finished = release.decide(mailbox, "m-9", true, PERSON);

        assertThat(finished.outcome()).isEqualTo(MessageRelease.Outcome.REFUSED);
        assertThat(mailbox.rejected().resolve("m-9.json")).isRegularFile();
        assertThat(mailbox.rejected().resolve("m-9.json.sig")).as("with its signature").exists();
        assertThat(answers(mailbox)).as("its missing answer written").isEqualTo(1);
        assertThat(lines(mailbox, MessageRecord.REFUSED)).hasSize(1);
    }

    @Test
    void a_new_message_under_a_refused_messages_name_is_held_not_refused(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = held(dir, "m-10.json", "{\"messageId\":\"new\"}");
        new MessageRecord(mailbox)
                .append(
                        MessageRecord.REFUSED,
                        "m-10.json",
                        "old",
                        "",
                        "a person refused to send it",
                        "",
                        "",
                        PERSON);

        assertThat(release.decide(mailbox, "m-10.json", false, PERSON).outcome())
                .as("held, so a person may release it")
                .isEqualTo(MessageRelease.Outcome.RELEASED);
        assertThat(mailbox.accepted().resolve("m-10.json")).exists();
    }

    @Test
    void a_release_whose_move_fails_records_that_it_failed_and_leaves_the_message_held(
            @TempDir final Path dir) throws IOException {
        final Mailbox mailbox = held(dir, "m-7.json", "{\"messageId\":\"m-7\"}");
        final Path inTheWay = mailbox.accepted().resolve("m-7.json");
        Files.createDirectories(inTheWay.resolve("in-the-way"));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> release.decide(mailbox, "m-7", false, PERSON))
                .isInstanceOf(IOException.class);

        assertThat(events(mailbox))
                .as("the release, then that it did not happen")
                .containsExactly(MessageRecord.RELEASED, MessageRecord.FAILED);
        assertThat(lines(mailbox, MessageRecord.FAILED))
                .singleElement()
                .satisfies(
                        line -> {
                            assertThat(line.get("by")).isEqualTo("person");
                            assertThat(line.get("message")).isEqualTo("m-7.json");
                        });
        assertThat(new MessageRecord(mailbox).firstBrokenLine()).isZero();
        assertThat(mailbox.hold().resolve("m-7.json")).as("still held").isRegularFile();
        assertThat(mailbox.hold().resolve("m-7.json.sig")).as("its signature too").exists();
        assertThat(mailbox.accepted().resolve("m-7.json" + MessageDispatch.RELEASED_SUFFIX))
                .as("no release marker left for a later file of that name")
                .doesNotExist();
    }

    @Test
    void a_refused_message_is_kept_and_its_sender_told(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = held(dir, "m-2.json", "{\"messageId\":\"m-2\"}");

        final MessageRelease.Result result = release.decide(mailbox, "m-2.json", true, PERSON);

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

        new MessageRelease()
                .because("  it names the customer  ")
                .decide(mailbox, "m-3", true, PERSON);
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
                org.fuin.porelo.core.project.file.ProjectReader.read(
                        new java.io.StringReader(
                                "project:\n  name: \"p\"\n  security_class: \"guarded\"\n"
                                        + "image:\n  from: \"ubuntu:24.04\"\n"),
                        "project.yml");
        final Mailbox mailbox =
                new Mailbox(
                        context.paths()
                                .messaging()
                                .mailbox(TaskRunner.of(context).containerName(project, "t")));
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

        assertThat(release.decide(mailbox, "m-9", false, PERSON).outcome())
                .isEqualTo(MessageRelease.Outcome.NO_SUCH_MESSAGE);
    }

    @Test
    void asks_which_one_when_two_answer_to_the_same_id(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = held(dir, "m-4.json", "{\"messageId\":\"m-4\"}");
        Files.writeString(mailbox.hold().resolve("m-4-again.json"), "{\"messageId\":\"m-4\"}");

        assertThat(release.decide(mailbox, "m-4", false, PERSON).outcome())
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

        final MessageRelease.Result result = release.decide(mailbox, "m-7", false, PERSON);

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
                        .decide(mailbox, "m-1", false, mail, PERSON);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NOT_DELIVERABLE);
        assertThat(result.code()).isEqualTo(MessageRelease.NotDeliverable.NOT_IN_CONVERSATION);
        assertThat(result.detail())
                .contains("not in the project's chat conversation")
                .contains("start it again");
        assertThat(mailbox.hold().resolve("m-1.json")).as("still there to decide about").exists();

        assertThat(
                        new MessageRelease()
                                .enrolledIn(java.util.Set.of("chat"))
                                .decide(mailbox, "m-1", false, mail, PERSON)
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
        assertThat(release.decide(mailbox, "m-1", true, PERSON).code())
                .as("a refusal carries none")
                .isNull();

        final MessageRelease.Result result =
                release.decide(mailbox, "m-1", false, REVIEWER, PERSON);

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
                release.decide(mailbox, "broken.json", false, REVIEWER, PERSON);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NOT_DELIVERABLE);
        assertThat(result.code()).isEqualTo(MessageRelease.NotDeliverable.UNCHECKED);
    }

    @Test
    void a_refused_message_that_addresses_nobody_says_so_by_its_code(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = refused(dir, "{\"messageId\":\"m-1\"}", true);

        final MessageRelease.Result result =
                release.decide(mailbox, "m-1", false, REVIEWER, PERSON);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NOT_DELIVERABLE);
        assertThat(result.code()).isEqualTo(MessageRelease.NotDeliverable.NO_ADDRESSEE);
        assertThat(result.detail()).isEqualTo("it addresses nobody this host can send to");
    }

    @Test
    void a_refused_message_to_a_peer_the_project_may_not_address_says_so_by_its_code(
            @TempDir final Path dir) throws IOException {
        final Mailbox mailbox =
                refused(dir, "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"mallory\"}}", true);

        final MessageRelease.Result result =
                release.decide(mailbox, "m-1", false, REVIEWER, PERSON);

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

        final MessageRelease.Result result =
                release.decide(mailbox, "m-1", false, REVIEWER, PERSON);

        assertThat(result.outcome()).isEqualTo(MessageRelease.Outcome.NOT_DELIVERABLE);
        assertThat(result.code()).isEqualTo(MessageRelease.NotDeliverable.SIGNATURE_MISSING);
    }

    @Test
    void no_outcome_but_not_deliverable_carries_a_code(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox =
                refused(dir, "{\"messageId\":\"m-1\",\"metadata\":{\"to\":\"reviewer\"}}", true);
        Files.writeString(mailbox.hold().resolve("m-2.json"), "{\"messageId\":\"m-2\"}");

        final MessageRelease.Result despite =
                release.decide(mailbox, "m-1", false, REVIEWER, PERSON);
        final MessageRelease.Result released = release.decide(mailbox, "m-2", false, PERSON);
        final MessageRelease.Result none = release.decide(mailbox, "m-9", false, PERSON);

        assertThat(despite.outcome()).isEqualTo(MessageRelease.Outcome.DELIVERED_DESPITE_FILTER);
        assertThat(released.outcome()).isEqualTo(MessageRelease.Outcome.RELEASED);
        assertThat(none.outcome()).isEqualTo(MessageRelease.Outcome.NO_SUCH_MESSAGE);
        assertThat(java.util.List.of(despite, released, none))
                .allSatisfy(result -> assertThat(result.code()).isNull());
    }

    // The codes are written twice, in the contract and here; a value added to one alone would be
    // a code a client was never told of, or one it waits for in vain.
    @Test
    void the_codes_are_the_contracts_own() {
        final java.util.List<String> declared =
                java.util.Arrays.stream(
                                org.fuin.porelo.contracts.daemon.messaging.NotDeliverable.class
                                        .getFields())
                        .map(java.lang.reflect.Field::getName)
                        .toList();

        assertThat(declared)
                .containsExactlyInAnyOrderElementsOf(
                        java.util.Arrays.stream(MessageRelease.NotDeliverable.values())
                                .map(Enum::name)
                                .toList());
    }
}
