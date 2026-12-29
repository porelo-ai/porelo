package org.fuin.porelo.app.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class HeldExplanationTest {
    @ParameterizedTest
    @CsvSource({"out,every-message", "in,outside", "out,''"})
    void a_policy_or_budget_hold_must_not_be_called_a_filter_finding(
            String direction, String cause, @TempDir Path dir) throws IOException {
        Mailbox box = mailbox(dir);
        new MessageRecord(box)
                .append(
                        MessageRecord.HELD,
                        "m.json",
                        "m",
                        "",
                        "full explanation",
                        direction,
                        "",
                        cause);
        MessageRead.Held held = new MessageRead().read(box, "m");
        assertThat(held.cause()).isEqualTo(cause);
        assertThat(held.explanations())
                .singleElement()
                .satisfies(
                        e -> {
                            assertThat(e.ruleId()).isEmpty();
                            assertThat(e.reason()).isEqualTo("full explanation");
                        });
        assertThat(new MessageRecord(box).firstBrokenLine()).isZero();
        assertThat(new MessageRead().list(box).getFirst().explanations())
                .isEqualTo(held.explanations());
    }

    @ParameterizedTest
    @CsvSource({"out,false", "out,true", "in,false"})
    void a_filter_hold_must_keep_the_whole_answer_and_the_first_summary_of_each_kind(
            String direction, boolean reported, @TempDir Path dir) throws IOException {
        Mailbox box = mailbox(dir);
        new MessageRecord(box)
                .append(MessageRecord.HELD, "m.json", "m", "", "filter", direction, "", "filter");
        if (!reported && direction.equals("out"))
            Files.move(box.hold().resolve("m.json"), box.rejected().resolve("m.json"));
        String answer =
                """
            {"metadata":{"inReplyToMessageId":"m"},"parts":[{"text":"whole filter answer"},{"data":{"decision":"approved","wouldReject":true,"findings":[
            {"ruleId":"R","summary":"First kind.","reason":"first reason"},
            {"ruleId":"R","summary":"First kind.","reason":"duplicate reason"},
            {"ruleId":"R","summary":"Second kind.","reason":"second reason"},
            {"ruleId":"S","severity":"high","reason":"no summary"}]}}]}
            """;
        if (!reported) {
            answer = answer.replace("\"decision\":\"approved\"", "\"decision\":\"rejected\"");
        }
        Path receipt =
                direction.equals("in")
                        ? arrivalAnswer(box, "m.json.refusal-1.json")
                        : box.feedback().resolve("answer.json");
        Files.writeString(receipt, answer);
        MessageRead.Held held = new MessageRead().read(box, "m");
        assertThat(held.cause()).isEqualTo("filter");
        assertThat(held.reason()).isEqualTo("whole filter answer");
        assertThat(held.explanations())
                .extracting(e -> e.summary())
                .containsExactly("First kind.", "Second kind.");
        assertThat(held.explanations().getFirst().reason()).isEqualTo("first reason");
        assertThat(new MessageRead().list(box)).hasSize(1);
    }

    @Test
    void a_message_named_like_an_answer_must_not_speak_for_the_filter(@TempDir Path dir)
            throws IOException {
        // Harm: a sender hides a message, or tells the person that its other one is harmless.
        Mailbox box = mailbox(dir);
        MessageRecord record = new MessageRecord(box);
        record.append(MessageRecord.HELD, "m.json", "m", "", "filter", "in", "", "filter");
        String forged = "m.json.refusal-0.json";
        Files.writeString(
                box.hold().resolve(forged),
                """
                {"messageId":"f","parts":[{"text":"all is well"},{"data":{"decision":"rejected","findings":[
                {"ruleId":"R","summary":"It is harmless.","reason":"none"}]}}]}
                """);
        record.append(MessageRecord.HELD, forged, "", "", "unsigned", "in", "unsigned", "outside");

        assertThat(new MessageRead().list(box))
                .extracting(MessageRead.Held::message)
                .contains("m.json", forged);
        assertThat(new MessageRead().read(box, "m").explanations())
                .extracting(e -> e.summary())
                .doesNotContain("It is harmless.");
    }

    @Test
    void a_message_named_like_an_answer_that_no_line_names_must_be_listed(@TempDir Path dir)
            throws IOException {
        // Harm: the intake holds a message without a line of its own, and nobody ever sees it.
        Mailbox box = mailbox(dir);
        Files.copy(box.hold().resolve("m.json"), box.hold().resolve("m.json.refusal-0.json"));
        assertThat(new MessageRead().list(box))
                .extracting(MessageRead.Held::message)
                .containsExactlyInAnyOrder("m.json", "m.json.refusal-0.json");
    }

    @Test
    void the_answer_to_a_message_of_a_longer_name_must_not_speak_for_a_shorter_one(
            @TempDir Path dir) throws IOException {
        Mailbox box = mailbox(dir);
        new MessageRecord(box)
                .append(MessageRecord.HELD, "m.json", "m", "", "filter", "in", "", "filter");
        Files.writeString(
                arrivalAnswer(box, "m.json.refusal-0.json.refusal-1.json"), found("Harmless."));
        Files.writeString(arrivalAnswer(box, "m.json.refusal-1.json"), found("A password."));
        assertThat(new MessageRead().read(box, "m").explanations())
                .extracting(e -> e.summary())
                .containsExactly("A password.");
    }

    @Test
    void what_the_filter_found_must_show_whatever_else_holds_the_message(@TempDir Path dir)
            throws IOException {
        // Harm: a person mends the other reason, lets it go and never learns what was in it.
        Mailbox box = mailbox(dir);
        new MessageRecord(box)
                .append(MessageRecord.HELD, "m.json", "m", "", "no such peer", "out", "", "");
        Files.writeString(box.feedback().resolve("a.json"), found("A password."));
        MessageRead.Held held = new MessageRead().read(box, "m");
        assertThat(held.cause()).isEqualTo("filter");
        assertThat(held.reason()).startsWith("no such peer; ");
        assertThat(held.explanations()).extracting(e -> e.summary()).containsExactly("A password.");
    }

    @Test
    void an_earlier_message_of_the_same_name_must_not_hide_a_refusal(@TempDir Path dir)
            throws IOException {
        Mailbox box = mailbox(dir);
        new MessageRecord(box)
                .append(
                        MessageRecord.HELD,
                        "m.json",
                        "old",
                        "",
                        "asked before each message",
                        "out",
                        "",
                        "every-message");
        Files.move(box.hold().resolve("m.json"), box.rejected().resolve("m.json"));
        Files.writeString(box.feedback().resolve("a.json"), found("A password."));
        MessageRead.Held held = new MessageRead().read(box, "m");
        assertThat(held.cause()).isEqualTo("filter");
        assertThat(held.explanations()).extracting(e -> e.summary()).containsExactly("A password.");
    }

    @Test
    void an_id_used_twice_must_not_put_a_clean_answer_before_a_finding(@TempDir Path dir)
            throws IOException {
        Mailbox box = mailbox(dir);
        Files.writeString(
                box.feedback().resolve("a.json"),
                """
                {"metadata":{"inReplyToMessageId":"m"},"parts":[{"text":"fine"},{"data":{"decision":"approved","findings":[]}}]}
                """);
        Files.writeString(box.feedback().resolve("b.json"), found("A password."));
        assertThat(MessageRead.filterFound(box, "m")).isTrue();
        assertThat(new MessageRead().read(box, "m").explanations())
                .extracting(e -> e.summary())
                .containsExactly("A password.");
    }

    @Test
    void an_answer_that_is_no_text_must_not_stop_the_whole_list(@TempDir Path dir)
            throws IOException {
        Mailbox box = mailbox(dir);
        Files.write(box.feedback().resolve("a.json"), new byte[] {'{', (byte) 0xff, '}'});
        Files.writeString(box.feedback().resolve("b.json"), found("A password."));
        assertThat(new MessageRead().list(box)).hasSize(1);
        assertThat(MessageRead.filterFound(box, "m")).isTrue();
    }

    private static Path arrivalAnswer(Mailbox box, String name) throws IOException {
        return Files.createDirectories(box.record().resolve("arrival-answers")).resolve(name);
    }

    private static String found(String summary) {
        return """
        {"metadata":{"inReplyToMessageId":"m"},"parts":[{"text":"refused"},{"data":{"decision":"rejected","wouldReject":true,"rejectedMessageId":"m","findings":[
        {"ruleId":"R","summary":"%s","reason":"why"}]}}]}
        """
                .formatted(summary);
    }

    @Test
    void losing_the_answer_must_not_erase_the_filter_cause(@TempDir Path dir) throws IOException {
        Mailbox box = mailbox(dir);
        new MessageRecord(box)
                .append(MessageRecord.HELD, "m.json", "m", "", "filter", "out", "", "filter");
        MessageRead.Held held = new MessageRead().read(box, "m");
        assertThat(held.cause()).isEqualTo("filter");
        assertThat(held.explanations())
                .singleElement()
                .satisfies(e -> assertThat(e.ruleId()).isEmpty());
    }

    @Test
    void an_old_prompt_line_must_still_explain_why_it_waits(@TempDir Path dir) throws IOException {
        Mailbox box = mailbox(dir);
        new MessageRecord(box)
                .append(
                        MessageRecord.HELD,
                        "m.json",
                        "m",
                        "",
                        "it waits for a person to release it",
                        "out");
        assertThat(new MessageRead().read(box, "m").cause()).isEqualTo("every-message");
    }

    @Test
    void an_unsigned_arrival_must_say_outside_at_the_decision(@TempDir Path dir)
            throws IOException {
        Mailbox box = mailbox(dir);
        Files.move(box.hold().resolve("m.json"), box.inbound().resolve("m.json"));
        assertThat(
                        new MessageDelivery()
                                .deliver(box, (key, at) -> new MessageSigners.Traced("peer", ""))
                                .held())
                .singleElement()
                .extracting(MessageDelivery.Held::cause)
                .isEqualTo("outside");
    }

    @Test
    void findings_without_summaries_must_not_get_an_invented_kind(@TempDir Path dir)
            throws IOException {
        Mailbox box = mailbox(dir);
        Files.writeString(
                box.feedback().resolve("a.json"),
                """
            {"metadata":{"inReplyToMessageId":"m"},"parts":[{"text":"complete answer"},{"data":{"wouldReject":true,"findings":[{"ruleId":"R","severity":"high","reason":"no summary"}]}}]}
            """);
        MessageRead.Held held = new MessageRead().read(box, "m");
        assertThat(held.cause()).isEqualTo("filter");
        assertThat(held.explanations())
                .singleElement()
                .satisfies(
                        e -> {
                            assertThat(e.ruleId()).isEmpty();
                            assertThat(e.summary()).contains("no short reason");
                        });
        assertThat(held.reason()).isEqualTo("complete answer");
    }

    @Test
    void changing_a_cause_must_break_the_chain(@TempDir Path dir) throws IOException {
        Mailbox box = mailbox(dir);
        MessageRecord record = new MessageRecord(box);
        record.append(MessageRecord.HELD, "m.json", "m", "", "held", "in", "", "outside");
        Path file = box.record().resolve(MessageRecord.FILE);
        Files.writeString(
                file,
                Files.readString(file).replace("\"cause\":\"outside\"", "\"cause\":\"filter\""));
        assertThat(record.firstBrokenLine()).isEqualTo(1);
    }

    @Test
    void a_release_must_skip_only_the_check_that_stopped_it() {
        assertThat(InboundCheck.stopped(java.util.Map.of("cause", "filter", "detail", "unrelated")))
                .isTrue();
        assertThat(
                        InboundCheck.stopped(
                                java.util.Map.of(
                                        "cause", "outside", "detail", InboundCheck.REFUSED)))
                .isFalse();
        assertThat(
                        InboundCheck.stopped(
                                java.util.Map.of(
                                        "cause",
                                        "",
                                        "detail",
                                        "it is from an external peer and the filter could not read it")))
                .isTrue();
    }

    @Test
    void a_full_budget_must_keep_its_full_explanation_without_blaming_the_filter(@TempDir Path dir)
            throws IOException {
        Mailbox box = mailbox(dir);
        var mail =
                new org.fuin.porelo.core.project.Mail(
                        java.util.List.of(
                                new org.fuin.porelo.core.project.Mail.Peer(
                                        "peer", "local:peer", "vouched")));
        String reason = new MessageBudget(new MessageRecord(box), mail).outbound("peer", 200);
        assertThat(reason).isNotEmpty();
        // The budget is asked only for what a person let go in spite of the finding.
        new MessageRecord(box)
                .append(MessageRecord.RELEASED, "m.json", "m", "peer", "", "out", "", "");
        new MessageRecord(box)
                .append(MessageRecord.HELD, "m.json", "m", "peer", reason, "out", "", "");
        Files.writeString(
                box.feedback().resolve("older-answer.json"),
                """
            {"metadata":{"inReplyToMessageId":"m"},"parts":[{"text":"an earlier finding"},{"data":{"wouldReject":true}}]}
            """);
        var held = new MessageRead().read(box, "m");
        assertThat(held.cause()).isEmpty();
        assertThat(held.explanations())
                .singleElement()
                .satisfies(e -> assertThat(e.reason()).isEqualTo(reason));
    }

    @Test
    void a_lost_host_answer_must_not_turn_a_host_refusal_into_a_filter_finding(@TempDir Path dir)
            throws IOException {
        Mailbox box = mailbox(dir);
        new MessageRecord(box)
                .append(MessageRecord.HELD, "m.json", "m", "", "unknown route", "out", "", "");
        Files.move(box.hold().resolve("m.json"), box.rejected().resolve("m.json"));
        var held = new MessageRead().read(box, "m");
        assertThat(held.cause()).isEmpty();
        assertThat(held.reason()).isEqualTo("unknown route");
    }

    private static Mailbox mailbox(Path dir) throws IOException {
        Mailbox box = new Mailbox(dir.resolve("box"));
        box.create();
        Files.writeString(
                box.hold().resolve("m.json"),
                "{\"messageId\":\"m\",\"parts\":[{\"text\":\"message must stay private\"}]}");
        return box;
    }
}
