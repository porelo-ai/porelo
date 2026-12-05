package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.PeerKeys;
import org.fuin.porelo.app.base.Mailbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A person's words in the room reach every task, a direct chat reaches one task, and a task's
 * message to the persons reaches no task.
 */
class EveryoneReadsTheRoomTest {

    @TempDir private Path dir;

    private Mailbox mailbox(final String container) throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("mail").resolve(container));
        mailbox.create();
        return mailbox;
    }

    private List<TransportConversations.Member> members(
            final Mailbox writer, final Mailbox review) {
        return List.of(
                member("porelo-p-writer", writer, "p", "matrix"),
                member("porelo-p-review", review, "p", "matrix"));
    }

    private static final Map<String, String> ACCOUNTS =
            Map.of(
                    "porelo-p-writer",
                    "@porelo-p-writer:localhost",
                    "porelo-p-review",
                    "@porelo-p-review:localhost");

    private static final Map<String, String> PEOPLE = Map.of("alice", "@alice:localhost");

    private static void person(final Path inbound, final String name, final String json)
            throws IOException {
        Files.createDirectories(inbound);
        Files.writeString(inbound.resolve(name), json, StandardCharsets.UTF_8);
    }

    @Test
    void aPersonsWordsInTheRoomReachEveryTaskAsTheirsAndNameWhomTheyAreFor() throws IOException {
        final Mailbox writer = mailbox("porelo-p-writer");
        final Mailbox review = mailbox("porelo-p-review");
        final Path inbound = dir.resolve("inbound");
        person(
                inbound,
                "t1--matrix-person-a.json",
                "{\"sender\":\"@alice:localhost\","
                        + "\"to\":[\"@porelo-p-writer:localhost\"],\"body\":\"look at the failing test\",\"eventId\":\"$e1\","
                        + "\"at\":\"2026-10-04T07:30:00Z\"}");
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<String> said = new java.util.ArrayList<>();

        TransportConversations.handOut(
                inbound, members(writer, review), ACCOUNTS, PEOPLE, handed, said);

        for (final Mailbox each : List.of(writer, review)) {
            final Path arrived = each.inbound().resolve("t1--matrix-person-a.json");
            assertThat(arrived).as("every agent reads the room").exists();
            assertThat(
                            each.inbound()
                                    .resolve(
                                            "t1--matrix-person-a.json"
                                                    + MessageDelivery.PERSON_SUFFIX))
                    .hasContent("alice");
            assertThat(arrived)
                    .content()
                    .contains("\"role\":\"ROLE_USER\"")
                    .contains("look at the failing test")
                    .contains("\"from\":\"alice\"")
                    .contains("\"to\":[\"writer\"]")
                    .contains("\"via\":\"room\"");
        }
        try (var left = Files.list(inbound)) {
            assertThat(left).isEmpty();
        }
    }

    @Test
    void aDirectChatReachesOnlyTheTaskItIsWith() throws IOException {
        final Mailbox writer = mailbox("porelo-p-writer");
        final Mailbox review = mailbox("porelo-p-review");
        final Path inbound = dir.resolve("inbound");
        person(
                inbound,
                "t2--matrix-person-b.json",
                "{\"sender\":\"@alice:localhost\",\"direct\":true,"
                        + "\"to\":[\"@porelo-p-writer:localhost\"],\"body\":\"just between us\",\"eventId\":\"$e2\"}");

        TransportConversations.handOut(
                inbound,
                members(writer, review),
                ACCOUNTS,
                PEOPLE,
                new LinkedHashMap<>(),
                new java.util.ArrayList<>());

        assertThat(writer.inbound().resolve("t2--matrix-person-b.json"))
                .content()
                .contains("\"direct\":true")
                .contains("\"via\":\"direct\"");
        assertThat(review.inbound().resolve("t2--matrix-person-b.json")).doesNotExist();
    }

    @Test
    void somebodyWhoIsNotInTheProjectsConversationReachesNobody() throws IOException {
        final Mailbox writer = mailbox("porelo-p-writer");
        final Mailbox review = mailbox("porelo-p-review");
        final Path inbound = dir.resolve("inbound");
        person(
                inbound,
                "t3--matrix-person-c.json",
                "{\"sender\":\"@stranger:localhost\",\"to\":[],\"body\":\"hello\",\"eventId\":\"$e3\"}");
        final List<String> said = new java.util.ArrayList<>();

        TransportConversations.handOut(
                inbound, members(writer, review), ACCOUNTS, PEOPLE, new LinkedHashMap<>(), said);

        assertThat(writer.inbound().resolve("t3--matrix-person-c.json")).doesNotExist();
        assertThat(said)
                .singleElement()
                .asString()
                .contains("@stranger:localhost")
                .contains("not in the project's conversation");
    }

    // The people rule's reading: "to" as a list or with spaces still reached every task; a person's
    // own
    // words to people, and a message without a signature, must not vanish.
    @Test
    void peopleIsKnownInEveryFormADispatchTakesAndOnlyInATasksOwnSignedMessage()
            throws IOException {
        final Mailbox writer = mailbox("porelo-p-writer");
        final Mailbox review = mailbox("porelo-p-review");
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        final String agent = "\"role\":\"ROLE_AGENT\",";
        Files.writeString(
                inbound.resolve("$a.json"),
                "{" + agent + "\"metadata\":{\"to\":[\"people\", \"\"]}}");
        Files.writeString(
                inbound.resolve("$b.json"), "{" + agent + "\"metadata\":{\"to\":\" people \"}}");
        Files.writeString(
                inbound.resolve("$c.json"),
                "{\"role\":\"ROLE_USER\",\"metadata\":{\"to\":\"people\"}}");
        for (final String name : List.of("$a.json", "$b.json", "$c.json")) {
            Files.writeString(inbound.resolve(name + ".sig"), "sig");
            Files.writeString(inbound.resolve(name + ".sender"), "@porelo-p-writer:localhost");
        }
        Files.writeString(
                inbound.resolve("$d.json"), "{" + agent + "\"metadata\":{\"to\":\"people\"}}");

        TransportConversations.handOut(
                inbound,
                members(writer, review),
                ACCOUNTS,
                PEOPLE,
                new LinkedHashMap<>(),
                new java.util.ArrayList<>());

        assertThat(review.inbound().resolve("$a.json")).as("a list of one").doesNotExist();
        assertThat(review.inbound().resolve("$b.json")).as("with spaces").doesNotExist();
        assertThat(review.inbound().resolve("$c.json"))
                .as("a person's words through talk say reach the tasks as before")
                .exists();
        assertThat(review.inbound().resolve("$d.json"))
                .as("unsigned: handed on to be held there, not taken away")
                .exists();
    }

    // An unaddressed third task must not receive another task's private work or answer to people.
    @Test
    void aTasksMessageToPeopleReachesNoTaskAndOneToATaskReachesItsRecipientButNotItsSender()
            throws IOException {
        final Mailbox writer = mailbox("porelo-p-writer");
        final Mailbox review = mailbox("porelo-p-review");
        final Mailbox build = mailbox("porelo-p-build");
        final Path inbound = Files.createDirectories(dir.resolve("inbound"));
        Files.writeString(
                inbound.resolve("$m.json"),
                "{\"role\":\"ROLE_AGENT\",\"metadata\":{\"to\":\"people\"}}");
        Files.writeString(inbound.resolve("$m.json.sig"), "sig");
        Files.writeString(inbound.resolve("$m.json.sender"), "@porelo-p-writer:localhost");
        Files.writeString(
                inbound.resolve("$n.json"),
                "{\"role\":\"ROLE_AGENT\",\"metadata\":{\"to\":\"porelo-p-review\"}}");
        Files.writeString(inbound.resolve("$n.json.sig"), "sig");
        Files.writeString(inbound.resolve("$n.json.sender"), "@porelo-p-writer:localhost");
        final List<String> said = new java.util.ArrayList<>();

        final int dropped =
                TransportConversations.handOut(
                        inbound,
                        List.of(
                                member("porelo-p-writer", writer, "p", "matrix"),
                                member("porelo-p-review", review, "p", "matrix"),
                                member("porelo-p-build", build, "p", "matrix")),
                        ACCOUNTS,
                        PEOPLE,
                        new LinkedHashMap<>(),
                        said);

        assertThat(review.inbound().resolve("$m.json")).as("meant for the persons").doesNotExist();
        assertThat(inbound.resolve("$m.json")).as("taken, not left").doesNotExist();
        assertThat(review.inbound().resolve("$n.json")).exists();
        assertThat(review.inbound().resolve("$n.json.sig")).exists();
        assertThat(writer.inbound().resolve("$n.json")).as("its own, back").doesNotExist();
        assertThat(build.inbound().resolve("$n.json"))
                .as("an unaddressed third task receives no task message")
                .doesNotExist();
        assertThat(build.inbound().resolve("$m.json"))
                .as("people reaches no third task either")
                .doesNotExist();
        assertThat(dropped).as("the room has it; nothing was lost").isZero();
        assertThat(said).noneMatch(line -> line.startsWith("dropped"));
    }

    @Test
    void aPersonsWordsReachTheAgentUnsignedAndUnfilteredAndAreRecordedAsTheirs()
            throws IOException {
        final Mailbox writer = mailbox("porelo-p-writer");
        Files.writeString(
                writer.inbound().resolve("t1--matrix-person-a.json"),
                "{\"messageId\":\"person-e1\","
                        + "\"role\":\"ROLE_USER\",\"parts\":[{\"text\":\"hi\"}],\"metadata\":{\"from\":\"alice\"}}");
        Files.writeString(
                writer.inbound()
                        .resolve("t1--matrix-person-a.json" + MessageDelivery.PERSON_SUFFIX),
                "alice");
        // A filter that would refuse anything: a person's words never meet it.
        final org.fuin.porelo.testing.FakeCommandRunner refusing =
                new org.fuin.porelo.testing.FakeCommandRunner().failing("", 1, "refused");

        final MessageDelivery.Outcome outcome =
                new MessageDelivery()
                        .deliver(
                                writer,
                                PeerKeys.NONE,
                                java.util.Set.of(),
                                new InboundCheck(
                                        refusing,
                                        dir.resolve("filter"),
                                        org.fuin.porelo.core.project.Mail.none(),
                                        org.fuin.porelo.wire.LimitFactors.DEFAULT));

        assertThat(outcome.held()).isEmpty();
        assertThat(outcome.delivered())
                .singleElement()
                .satisfies(
                        delivered -> {
                            assertThat(delivered.peer()).isEqualTo("alice");
                            assertThat(delivered.id()).isEqualTo("person-e1");
                        });
        assertThat(writer.inboxNew().resolve("t1--matrix-person-a.json")).exists();
        assertThat(refusing.invocations()).isEmpty();
        assertThat(
                        writer.inbound()
                                .resolve(
                                        "t1--matrix-person-a.json" + MessageDelivery.PERSON_SUFFIX))
                .doesNotExist();
    }

    @Test
    void aMessageWithoutASignatureThatNoTransportAttestedAsAPersonsIsHeldAsBefore()
            throws IOException {
        final Mailbox writer = mailbox("porelo-p-writer");
        Files.writeString(writer.inbound().resolve("m-1.json"), "{\"messageId\":\"m-1\"}");

        final MessageDelivery.Outcome outcome =
                new MessageDelivery().deliver(writer, PeerKeys.NONE);

        assertThat(outcome.held())
                .singleElement()
                .extracting(MessageDelivery.Held::reason)
                .asString()
                .contains("without a signature");
    }

    private static TransportConversations.Member member(
            String container, Mailbox mailbox, String project, String scheme) {
        return member(container, mailbox, project, scheme, null);
    }

    private static TransportConversations.Member member(
            String container,
            Mailbox mailbox,
            String project,
            String scheme,
            @org.jspecify.annotations.Nullable String display) {
        return new TransportConversations.Member(
                container,
                mailbox,
                project,
                scheme,
                display,
                org.fuin.porelo.runtime.ContainerName.taskIn(project, container));
    }
}
