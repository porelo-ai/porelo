package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.config.XdgPaths;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests how a message's sender was held, by this machine's record of it. Harm: a message of a task
 * without a gate reads as an ordinary task's, or a stranger's as one of this machine.
 */
class MessageSendersTest {

    private static final String READER = "porelo-web-reader";

    private static final String WRITER = "porelo-web-writer";

    private static final TaskProtection ORDINARY = TaskProtection.of("standard", List.of());

    private static final TaskProtection NO_GATE = TaskProtection.of("standard", List.of("gate"));

    @TempDir Path dir;

    private Mailbox mailbox;

    private MessageRecord record;

    private PoreloPaths paths() {
        return new PoreloPaths(
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir),
                dir.resolve("bin"));
    }

    @BeforeEach
    void twoTasks() throws Exception {
        TaskIdentityFixture.record(paths(), READER, "web", "reader", "a".repeat(64));
        TaskIdentityFixture.record(paths(), WRITER, "web", "writer", "b".repeat(64));
        record(READER, ORDINARY);
        record(WRITER, NO_GATE);
        mailbox = new Mailbox(paths().messaging().mailbox(READER));
        mailbox.create();
        record = new MessageRecord(mailbox, new MessageSenders(paths(), READER));
    }

    private void record(final String container, final TaskProtection held) throws Exception {
        Files.createDirectories(paths().tasks().workRecords());
        Files.writeString(paths().tasks().workRecord(container), Json.write(held.members()));
    }

    private List<@Nullable TaskProtection> said() throws Exception {
        final List<@Nullable TaskProtection> said = new ArrayList<>();
        new MessageRecord(mailbox).entries().forEach(line -> said.add(MessageSenders.said(line)));
        return said;
    }

    @Test
    void aMessageKeepsHowItsSenderWasHeldWhenThatTaskIsGoneAndItsNameTakenAgain() throws Exception {
        record.append(MessageRecord.DELIVERED, "a", "a", "writer", "");
        record.append(MessageRecord.DELIVERED, "b", "b", "task:web:writer", "");
        record.append(MessageRecord.TAKEN, "c", "c", "", "");

        record(WRITER, ORDINARY);
        Files.delete(paths().tasks().workRecord(READER));
        // A release knows no peer: it takes over what its message's line kept.
        new MessageRecord(mailbox).append(MessageRecord.RELEASED, "a", "a", "", "");

        assertThat(said()).containsExactly(NO_GATE, NO_GATE, ORDINARY, NO_GATE);
        assertThat(record.firstBrokenLine()).as("the record still verifies").isZero();
    }

    @Test
    void aStrangersMessageSaysNothingAndATaskWithoutARecordIsUnknown() throws Exception {
        record.append(MessageRecord.DELIVERED, "a", "a", "task:web:gone", "");
        record.append(MessageRecord.DELIVERED, "b", "b", "somebody", "");
        record.append(MessageRecord.HELD, "c", "", "", "no signature", MessageRecord.IN);
        Files.delete(paths().tasks().workRecord(READER));
        record.append(MessageRecord.TAKEN, "d", "d", "", "");
        // Written where nobody can say how the task is held.
        new MessageRecord(mailbox).append(MessageRecord.TAKEN, "e", "e", "", "");

        assertThat(said())
                .containsExactly(null, null, null, TaskProtection.UNKNOWN, TaskProtection.UNKNOWN);
    }

    // Harm: somebody takes the mark off a line and the record still verifies.
    @Test
    void theKeptFactsAreUnderTheLinesHash() throws Exception {
        record.append(MessageRecord.DELIVERED, "a", "a", "writer", "");
        final Path file = mailbox.record().resolve(MessageRecord.FILE);
        final String line = Files.readString(file);

        Files.writeString(file, line.replace("\"weaker\":true", "\"weaker\":false"));
        assertThat(record.firstBrokenLine()).as("changed").isEqualTo(1);
        Files.writeString(file, line.replace(",\"weaker\":true", ""));
        assertThat(record.firstBrokenLine()).as("taken off").isEqualTo(1);
    }

    @Test
    void aHeldMessageSaysHowItsSenderWasHeldWhenItWasFirstRecorded() throws Exception {
        Files.writeString(mailbox.hold().resolve("a.json"), "{\"messageId\":\"a\"}");
        record.append(MessageRecord.HELD, "a.json", "a", "writer", "full", MessageRecord.IN);
        record(WRITER, ORDINARY);
        record.append(MessageRecord.HELD, "a.json", "a", "writer", "full", MessageRecord.IN);

        assertThat(new MessageRead().list(mailbox).getFirst().sender()).isEqualTo(NO_GATE);
    }

    // Harm: once a person releases it, a removed weaker task's message shows as its better
    // protected
    // successor's.
    @Test
    void everyLaterLineKeepsHowTheSenderWasHeldWhenAnotherTaskHasItsName() throws Exception {
        final MessageSenders senders = new MessageSenders(paths(), READER);
        record(READER, NO_GATE);
        for (final String name : List.of("a", "b", "c")) {
            Files.writeString(
                    mailbox.hold().resolve(name + ".json"), "{\"messageId\":\"" + name + "\"}");
        }
        record.append(MessageRecord.HELD, "a.json", "a", "writer", "full", MessageRecord.IN);
        record.append(MessageRecord.HELD, "b.json", "b", "", "asked", MessageRecord.OUT);
        record.append(MessageRecord.HELD, "c.json", "c", "writer", "full", MessageRecord.IN);

        for (final String container : List.of(READER, WRITER)) {
            Files.delete(paths().tasks().workRecord(container));
            record(container, ORDINARY);
        }
        decide("a", false);
        decide("b", false);
        decide("c", true);
        // The next pass hands a to this task and sends b.
        final MessageRecord next = new MessageRecord(mailbox, senders);
        next.append(MessageRecord.DELIVERED, "a.json", "a", "writer", "");
        next.append(MessageRecord.SENT, "b.json", "", "", "room");
        next.append(MessageRecord.READ, "b.json", "b", "writer", "", MessageRecord.OUT);

        final List<Map<String, Object>> lines = new MessageRecord(mailbox).entries();
        assertThat(lines)
                .extracting(line -> line.get("event"))
                .containsExactly(
                        MessageRecord.HELD,
                        MessageRecord.HELD,
                        MessageRecord.HELD,
                        MessageRecord.RELEASED,
                        MessageRecord.RELEASED,
                        MessageRecord.REFUSED,
                        MessageRecord.DELIVERED,
                        MessageRecord.SENT,
                        MessageRecord.READ);
        org.assertj.core.api.SoftAssertions.assertSoftly(
                softly ->
                        lines.forEach(
                                line ->
                                        softly.assertThat(MessageSenders.said(line))
                                                .as("%s", line)
                                                .isEqualTo(NO_GATE)));
        assertThat(record.firstBrokenLine()).isZero();
    }

    private void decide(final String id, final boolean refuse) throws Exception {
        new MessageRelease().decide(mailbox, id, refuse, new Caller.Owner("person"));
    }

    // Harm: a weaker task's message names its file like an earlier one and shows as that one's.
    @Test
    void anotherMessageUnderAFileNameUsedBeforeSaysHowItsOwnSenderIsHeld() throws Exception {
        TaskIdentityFixture.record(paths(), "porelo-web-other", "web", "other", "c".repeat(64));
        record("porelo-web-other", ORDINARY);
        record.append(MessageRecord.DELIVERED, "a", "1", "other", "");
        record.append(MessageRecord.DELIVERED, "a", "2", "writer", "");
        record.append(MessageRecord.HELD, "b.json", "", "other", "full", MessageRecord.IN);
        record.append(MessageRecord.HELD, "b.json", "", "writer", "full", MessageRecord.IN);
        record.append(MessageRecord.TAKEN, "c", "", "", "");
        record(READER, NO_GATE);
        record.append(MessageRecord.TAKEN, "c", "", "", "");
        record.append(MessageRecord.SENT, "c", "", "", "room");
        record(READER, ORDINARY);
        record.append(MessageRecord.HELD, "c", "", "", "unsigned", MessageRecord.OUT);

        assertThat(said())
                .containsExactly(
                        ORDINARY, NO_GATE, ORDINARY, NO_GATE, ORDINARY, NO_GATE, NO_GATE, ORDINARY);
        Files.writeString(mailbox.hold().resolve("b.json"), "{\"messageId\":\"b\"}");
        assertThat(new MessageRead().list(mailbox).getFirst().sender())
                .as("the one held now")
                .isEqualTo(NO_GATE);
    }
}
