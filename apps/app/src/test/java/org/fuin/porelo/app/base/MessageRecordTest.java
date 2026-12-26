package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.messaging.MessageRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Test for {@link MessageRecord}. */
class MessageRecordTest {

    private Mailbox mailbox(final Path dir) throws IOException {
        final Mailbox mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();
        return mailbox;
    }

    /** Two lines as a record wrote them before fields were hashed by name: no schema, no caller. */
    private static final String OLD_LINES =
            "{\"at\":\"2026-11-01T10:00:00Z\",\"event\":\"held\",\"message\":\"m-1.json\","
                    + "\"id\":\"m-1\",\"peer\":\"\",\"detail\":\"it arrived without a signature\","
                    + "\"direction\":\"in\",\"mark\":\"unsigned\",\"previous\":\"\","
                    + "\"hash\":\"3ec6372b9dbf868ed83e379fa23ad961b688672f82006b36c57c2c687a7d6eae\"}\n"
                    + "{\"at\":\"2026-11-01T10:00:01Z\",\"event\":\"taken\",\"message\":\"m-2.json\","
                    + "\"id\":\"\",\"peer\":\"\",\"detail\":\"\","
                    + "\"previous\":\"3ec6372b9dbf868ed83e379fa23ad961b688672f82006b36c57c2c687a7d6eae\","
                    + "\"hash\":\"5d30f23842bc8c0ef2e139de0dc3577d7b6f7d24682328753c5d93af95e7707d\"}\n";

    private static final org.fuin.porelo.contracts.http.Caller.Owner PERSON =
            new org.fuin.porelo.contracts.http.Caller.Owner("person");

    private static Path file(final Mailbox mailbox) {
        return mailbox.record().resolve(MessageRecord.FILE);
    }

    private static java.util.Map<?, ?> line(final Mailbox mailbox, final int number)
            throws IOException {
        return (java.util.Map<?, ?>)
                org.fuin.porelo.contracts.base.Json.parse(
                        Files.readAllLines(file(mailbox)).get(number - 1));
    }

    @Test
    void a_decisions_line_names_who_made_it_and_the_record_holds(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = mailbox(dir);
        final MessageRecord record = new MessageRecord(mailbox);

        record.append(MessageRecord.HELD, "m-1.json", "m-1", "", "held", MessageRecord.OUT, "");
        record.append(
                MessageRecord.RELEASED,
                "m-1.json",
                "m-1",
                "",
                "released",
                MessageRecord.OUT,
                "",
                PERSON);

        assertThat(line(mailbox, 1).containsKey("by")).as("nobody decided a hold").isFalse();
        assertThat(line(mailbox, 2).get("by")).isEqualTo("person");
        assertThat(line(mailbox, 2).get("schema"))
                .as("the encoding it was hashed with")
                .isNotNull();
        assertThat(record.firstBrokenLine()).isZero();
    }

    @Test
    void a_record_written_before_callers_were_named_still_holds_and_goes_on(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = mailbox(dir);
        Files.writeString(file(mailbox), OLD_LINES, StandardCharsets.UTF_8);
        final MessageRecord record = new MessageRecord(mailbox);

        assertThat(record.firstBrokenLine()).as("the old lines alone").isZero();

        record.append(
                MessageRecord.REFUSED, "m-1.json", "m-1", "", "refused", "", "unsigned", PERSON);

        assertThat(record.firstBrokenLine()).as("old and new together").isZero();
    }

    @Test
    void a_caller_moved_into_another_optional_field_breaks_the_chain(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = mailbox(dir);
        final MessageRecord record = new MessageRecord(mailbox);
        record.append(MessageRecord.TAKEN, "m-0.json", "", "");
        record.append(MessageRecord.REFUSED, "m-1.json", "m-1", "", "refused", "", "", PERSON);

        Files.writeString(
                file(mailbox),
                Files.readString(file(mailbox)).replace("\"by\":\"person\"", "\"mark\":\"person\""),
                StandardCharsets.UTF_8);

        assertThat(Files.readString(file(mailbox))).contains("\"mark\":\"person\"");
        assertThat(record.firstBrokenLine()).isEqualTo(2);
    }

    @Test
    void a_caller_taken_out_or_a_line_read_as_old_breaks_the_chain(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = mailbox(dir);
        final MessageRecord record = new MessageRecord(mailbox);
        record.append(MessageRecord.REFUSED, "m-1.json", "m-1", "", "refused", "", "", PERSON);
        final String written = Files.readString(file(mailbox));

        Files.writeString(
                file(mailbox), written.replace("\"by\":\"person\",", ""), StandardCharsets.UTF_8);
        assertThat(record.firstBrokenLine()).as("the caller taken out").isEqualTo(1);

        Files.writeString(
                file(mailbox),
                written.replaceAll(",?\"schema\":[0-9]+", ""),
                StandardCharsets.UTF_8);
        assertThat(Files.readString(file(mailbox))).doesNotContain("schema");
        assertThat(record.firstBrokenLine()).as("the schema taken out").isEqualTo(1);
    }

    @Test
    void a_line_of_a_schema_this_reader_does_not_know_breaks_the_chain(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = mailbox(dir);
        final MessageRecord record = new MessageRecord(mailbox);
        record.append(MessageRecord.REFUSED, "m-1.json", "m-1", "", "refused", "", "", PERSON);
        final String written = Files.readString(file(mailbox));
        assertThat(written).contains("\"schema\":2");

        Files.writeString(
                file(mailbox),
                written.replace("\"schema\":2", "\"schema\":3"),
                StandardCharsets.UTF_8);

        assertThat(record.firstBrokenLine()).isEqualTo(1);
    }

    @Test
    void an_empty_record_holds_together(@TempDir final Path dir) throws IOException {
        assertThat(new MessageRecord(mailbox(dir)).firstBrokenLine()).isZero();
    }

    @Test
    void remembers_what_was_delivered(@TempDir final Path dir) throws IOException {
        final MessageRecord record = new MessageRecord(mailbox(dir));

        record.append(MessageRecord.TAKEN, "m-1.json", "", "");
        record.append(MessageRecord.DELIVERED, "m-2.json", "m-2", "");
        record.append(MessageRecord.HELD, "m-3.json", "", "it arrived without a signature");

        assertThat(record.delivered()).containsExactly("m-2");
        assertThat(record.size()).isEqualTo(3);
        assertThat(record.firstBrokenLine()).isZero();
    }

    @Test
    void holds_no_message_text(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = mailbox(dir);
        final MessageRecord record = new MessageRecord(mailbox);

        record.append(MessageRecord.HELD, "m-1.json", "m-1", "the filter refused it");

        assertThat(Files.readString(mailbox.record().resolve(MessageRecord.FILE)))
                .as("a record that quoted refused messages would copy what was refused")
                .doesNotContain("the secret")
                .contains("the filter refused it");
    }

    /** The point of chaining: a line changed after the fact is named, not silently accepted. */
    @Test
    void names_the_first_line_that_was_changed_afterwards(@TempDir final Path dir)
            throws IOException {
        final Mailbox mailbox = mailbox(dir);
        final MessageRecord record = new MessageRecord(mailbox);
        record.append(MessageRecord.TAKEN, "m-1.json", "", "");
        record.append(MessageRecord.HELD, "m-2.json", "", "the filter refused it");
        record.append(MessageRecord.DELIVERED, "m-3.json", "m-3", "");

        final Path file = mailbox.record().resolve(MessageRecord.FILE);
        final List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        lines.set(1, lines.get(1).replace("the filter refused it", "nothing happened"));
        Files.write(file, lines, StandardCharsets.UTF_8);

        assertThat(record.firstBrokenLine()).isEqualTo(2);
    }

    @Test
    void names_a_line_that_was_removed(@TempDir final Path dir) throws IOException {
        final Mailbox mailbox = mailbox(dir);
        final MessageRecord record = new MessageRecord(mailbox);
        record.append(MessageRecord.TAKEN, "m-1.json", "", "");
        record.append(MessageRecord.HELD, "m-2.json", "", "the filter refused it");
        record.append(MessageRecord.DELIVERED, "m-3.json", "m-3", "");

        final Path file = mailbox.record().resolve(MessageRecord.FILE);
        final List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        Files.write(file, List.of(lines.get(0), lines.get(2)), StandardCharsets.UTF_8);

        assertThat(record.firstBrokenLine())
                .as("the line after the gap no longer follows")
                .isEqualTo(2);
    }

    @org.junit.jupiter.api.Test
    void twoWritersAtOnceLeaveARecordThatStillChecksOut(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {

        // The daemon's pass and a 'talk pass' or 'talk release' wrote at once: both read the same
        // last hash, two lines shared a 'previous', and 'talk verify' said the record had been
        // changed when nobody had.
        final Mailbox mailbox = new Mailbox(dir.resolve("porelo-p-t"));
        mailbox.create();
        final java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        final java.util.List<Thread> writers = new java.util.ArrayList<>();
        for (int w = 0; w < 4; w++) {
            final int writer = w;
            writers.add(
                    Thread.ofPlatform()
                            .start(
                                    () -> {
                                        try {
                                            go.await();
                                            final MessageRecord record = new MessageRecord(mailbox);
                                            for (int i = 0; i < 100; i++) {
                                                record.append(
                                                        MessageRecord.TAKEN,
                                                        "m-" + writer + "-" + i + ".json",
                                                        "",
                                                        "",
                                                        "");
                                            }
                                        } catch (final Exception ex) {
                                            throw new IllegalStateException(ex);
                                        }
                                    }));
        }
        go.countDown();
        for (final Thread writer : writers) {
            writer.join();
        }

        org.assertj.core.api.Assertions.assertThat(new MessageRecord(mailbox).firstBrokenLine())
                .isZero();
    }

    @Test
    void an_append_to_a_deleted_mailbox_makes_no_mailbox_again(@TempDir final Path dir)
            throws IOException {
        // The daemon's read pass wrote a line into a removed task's record: the mailbox came back
        // as its record, and the task's retired name stayed taken.
        final Mailbox mailbox = mailbox(dir);
        mailbox.delete(org.fuin.porelo.wire.LimitFactors.DEFAULT);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                new MessageRecord(mailbox)
                                        .append(MessageRecord.READ, "m-1.json", "m-1", "", "", ""))
                .as("nothing is recorded for a mailbox that is gone")
                .isInstanceOf(java.nio.file.NoSuchFileException.class);
        assertThat(mailbox.root()).as("no mailbox made again").doesNotExist();
    }

    @Test
    void a_removal_between_the_check_and_the_lock_is_not_undone(@TempDir final Path dir)
            throws Exception {
        // The append found the mailbox there and went for its lock; the task was removed in
        // between, and taking the lock made mail/<container>/record again. Here the removal waits
        // in the lock's holder until the append stands at the lock, past its check.
        final Mailbox mailbox = mailbox(dir);
        final Path lock = mailbox.record().resolve(".record.lock");
        final java.util.concurrent.CountDownLatch holding =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicReference<Thread> appender =
                new java.util.concurrent.atomic.AtomicReference<>();
        final java.util.concurrent.atomic.AtomicReference<Throwable> answer =
                new java.util.concurrent.atomic.AtomicReference<>();
        final Thread remover =
                new Thread(
                        () -> {
                            try {
                                FileLocks.holding(
                                        lock,
                                        () -> {
                                            holding.countDown();
                                            Races.waitsAtTheLock(appender);
                                            mailbox.delete(
                                                    org.fuin.porelo.wire.LimitFactors.DEFAULT);
                                            return Boolean.TRUE;
                                        });
                            } catch (final IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });
        remover.start();
        holding.await();
        final Thread append =
                new Thread(
                        () -> {
                            try {
                                new MessageRecord(mailbox)
                                        .append(MessageRecord.READ, "m-1.json", "m-1", "", "", "");
                            } catch (final Throwable ex) {
                                answer.set(ex);
                            }
                        });
        appender.set(append);
        append.start();
        append.join(10_000);
        remover.join(10_000);

        assertThat(mailbox.root()).as("no mailbox made again").doesNotExist();
        assertThat(answer.get())
                .as("nothing is recorded for a mailbox that went")
                .isInstanceOf(java.nio.file.NoSuchFileException.class);
    }
}
