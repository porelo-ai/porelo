package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.mailbox.MessageFile;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.messaging.filter.Finding;
import org.fuin.porelo.contracts.messaging.filter.Verdict;

/**
 * Finds a message a person is asked to decide about, by id or file name, and says where it stands.
 *
 * <p><strong>One lookup for reading and deciding</strong>, so what a person read is what they
 * decide about: the same message, named the same way, with no window in which the two could
 * disagree.
 *
 * <p>Three places, and no others: {@code hold/}, what the filter refused ({@code rejected/}) and
 * what it could not check at all ({@code error/}). A refused original holds what was refused in
 * clear text, secrets included; it was decided that a person may read it in full and still deliver
 * it, so it is found here - by a person asking, never by the stream or the record, which stay
 * without content.
 */
public final class MessageLookup {
    static final String FILTER_FINDING = "the filter would have refused it: ";

    /** Where a message stands. */
    enum Standing {

        /** Held for a person: the filter passed it, something on this host stopped it. */
        HELD,

        /** Refused by the filter, and deliverable after all by a person who read it. */
        REFUSED_BY_FILTER,

        /**
         * Refused by Porelo's own check, the review's profile for one; answered by Porelo, not the
         * filter, and deliverable after all like the filter's.
         */
        REFUSED_BY_PORELO,

        /** Refused for good by a person. Final: the local task was told. */
        REFUSED_BY_PERSON,

        /** The filter could not check it at all. Readable, never deliverable. */
        UNCHECKED
    }

    /**
     * One message found.
     *
     * @param file The message.
     * @param standing Where it stands.
     */
    record Found(Path file, Standing standing) {}

    private MessageLookup() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Finds every message that answers to an id or a file name.
     *
     * @param mailbox The task's mailbox.
     * @param id The message id or the file name.
     * @return What answers to it, in any of the three places.
     * @throws IOException Reading failed.
     */
    static List<Found> find(final Mailbox mailbox, final String id) throws IOException {
        final List<Found> found = new ArrayList<>();
        for (final Found each : all(mailbox)) {
            if (answers(each.file(), id)) {
                found.add(each);
            }
        }
        return found;
    }

    /**
     * Returns every message a person may be asked about, in the three places, in that order.
     *
     * <p>The one enumeration a list, a read and a decision share: what a list shows is exactly what
     * {@link #find} can find, standing included.
     *
     * @param mailbox The task's mailbox.
     * @return Every message, held first, then refused, then unchecked; each by file name.
     * @throws IOException Reading failed.
     */
    public static List<Found> all(final Mailbox mailbox) throws IOException {
        final List<Found> found = new ArrayList<>();
        final java.util.Set<String> refusedByPerson = refusedByPerson(mailbox);
        for (final Path held : messages(mailbox.hold())) {
            // A person's refusal is recorded before the message moves: one still here after an
            // interruption is refused all the same, never held again for a release.
            found.add(
                    new Found(
                            held,
                            refusedByPerson.contains(refusal(held))
                                    ? Standing.REFUSED_BY_PERSON
                                    : Standing.HELD));
        }
        for (final Path refused : messages(mailbox.rejected())) {
            final Standing standing;
            if (refusedByPerson.contains(refusal(refused))) {
                standing = Standing.REFUSED_BY_PERSON;
            } else if (!answer(mailbox, idOf(refused), true).isEmpty()) {
                standing = Standing.REFUSED_BY_PORELO;
            } else {
                standing = Standing.REFUSED_BY_FILTER;
            }
            found.add(new Found(refused, standing));
        }
        for (final Path unchecked : messages(mailbox.error())) {
            found.add(new Found(unchecked, Standing.UNCHECKED));
        }
        return found;
    }

    /**
     * Returns the filter's own answer to a message it refused - why, in its words, without the
     * text.
     *
     * @param mailbox The task's mailbox.
     * @param id The refused message's id.
     * @return The answer's text, or "" when it is not on this machine any more.
     * @throws IOException Reading failed.
     */
    static String filterAnswer(final Mailbox mailbox, final String id) throws IOException {
        return answer(mailbox, id, false);
    }

    /**
     * Returns Porelo's own answer to a message it refused - why, in its words, without the text.
     *
     * @param mailbox The task's mailbox.
     * @param id The refused message's id.
     * @return The answer's text, or "" when it is not on this machine any more.
     * @throws IOException Reading failed.
     */
    static String poreloAnswer(final Mailbox mailbox, final String id) throws IOException {
        return answer(mailbox, id, true);
    }

    private static String answer(final Mailbox mailbox, final String id, final boolean porelo)
            throws IOException {
        if (id.isEmpty()) {
            return "";
        }
        // Waiting in feedback/, or the host's copy of one handed over - never the agent's inbox,
        // which the agent writes: an answer forged there was shown to the person as the filter's.
        for (final Path directory : List.of(mailbox.feedback(), answers(mailbox))) {
            for (final Path answer : messages(directory)) {
                final String text = answerText(answer, id, porelo);
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return "";
    }

    /**
     * Returns where the host keeps its copy of every answer the filter gave, out of the agent's
     * reach.
     *
     * @param mailbox The task's mailbox.
     * @return Directory.
     */
    static Path answers(final Mailbox mailbox) {
        return mailbox.record().resolve("answers");
    }

    /**
     * Returns where the host keeps what the filter answered to a message on its way in. Never
     * beside the message: a sender names its files as it likes, one like an answer too.
     *
     * @param mailbox The task's mailbox.
     * @return Directory.
     */
    static Path arrivalAnswers(final Mailbox mailbox) {
        return mailbox.record().resolve("arrival-answers");
    }

    /**
     * Returns the filter's answers to one message on its way in.
     *
     * @param mailbox The task's mailbox.
     * @param name The message's file name.
     * @return The files, by name.
     * @throws IOException Listing failed.
     */
    static List<Path> answersTo(final Mailbox mailbox, final String name) throws IOException {
        final java.util.regex.Pattern named =
                java.util.regex.Pattern.compile(
                        java.util.regex.Pattern.quote(name) + "\\.refusal-\\d+\\.json");
        return messages(arrivalAnswers(mailbox)).stream()
                .filter(file -> named.matcher(file.getFileName().toString()).matches())
                .toList();
    }

    /**
     * Says whether a message may leave, from the filter's answer to it as the host keeps it.
     *
     * <p><strong>Fail closed</strong> (2026-10-04): an answer that is missing - a filter defect, a
     * receipt lost in a crash - holds the message, as a flagged one is held, never reads as clean.
     * And only the host's copies are asked, never the agent's box, which the agent can empty.
     *
     * @param mailbox The task's mailbox.
     * @param id The message's id.
     * @return "" when the filter answered and flagged nothing, otherwise why it waits for a person;
     *     an answer that cannot be read holds it too, naming the member.
     * @throws IOException Reading failed.
     */
    static String heldBack(final Mailbox mailbox, final String id) throws IOException {
        boolean answered = false;
        for (final Path directory : List.of(mailbox.feedback(), answers(mailbox))) {
            for (final Path answer : messages(directory)) {
                if (!answersTo(answer, id)) {
                    continue;
                }
                answered = true;
                final String verdict = verdict(answer, id);
                if (!verdict.isEmpty()) {
                    return verdict;
                }
            }
        }
        // A message whose id cannot be read is no exception: after the filter every accepted
        // message has one, so an empty one means Porelo could not read it, and that holds too
        // (2026-10-04).
        return answered
                ? ""
                : id.isEmpty()
                        ? "its id cannot be read, so it waits for a person"
                        : "the filter's answer to it is missing, so it waits for a person";
    }

    private static boolean answersTo(final Path answer, final String id) {
        try {
            return Json.parse(Files.readString(answer, StandardCharsets.UTF_8))
                            instanceof Map<?, ?> document
                    && document.get("metadata") instanceof Map<?, ?> metadata
                    && id.equals(metadata.get("inReplyToMessageId"));
        } catch (final IOException | RuntimeException ex) {
            return false;
        }
    }

    /**
     * Says what the filter would have refused in a message it let through only because it reports,
     * from its receipt.
     *
     * <p>Only the rule and the excerpts the filter masked: the message itself holds the original,
     * and a person reads that on purpose or not at all.
     *
     * @param mailbox The task's mailbox.
     * @param id The message's id.
     * @return "the filter would have refused it: RULE (excerpt, ...)", or "" when it would not, or
     *     its receipt is gone; for a receipt that cannot be read the words {@link #heldBack} holds
     *     it with.
     * @throws IOException Reading failed.
     */
    static String wouldRefuse(final Mailbox mailbox, final String id) throws IOException {
        if (id.isEmpty()) {
            return "";
        }
        for (final Path directory : List.of(mailbox.feedback(), answers(mailbox))) {
            for (final Path answer : messages(directory)) {
                final String verdict = verdict(answer, id);
                if (!verdict.isEmpty()) {
                    return verdict;
                }
            }
        }
        return "";
    }

    private static String verdict(final Path answer, final String id) {
        try {
            if (!(Json.parse(Files.readString(answer, StandardCharsets.UTF_8))
                            instanceof Map<?, ?> document)
                    || !(document.get("metadata") instanceof Map<?, ?> metadata)
                    || !id.equals(metadata.get("inReplyToMessageId"))) {
                return "";
            }
            for (final FilterAnswer each : FilterAnswer.of(document)) {
                switch (each) {
                    case FilterAnswer.Judged(var said)
                            when Boolean.TRUE.equals(said.wouldReject()) -> {
                        return wouldHaveRefused(said);
                    }
                    case FilterAnswer.Unreadable unreadable -> {
                        return "the filter's answer to it cannot be read: "
                                + unreadable.member()
                                + ", so it waits for a person";
                    }
                    case FilterAnswer.Judged _,
                            FilterAnswer.Unprocessable _,
                            FilterAnswer.Own _ -> {}
                }
            }
            return "";
        } catch (final IOException | RuntimeException ex) {
            return "";
        }
    }

    private static String wouldHaveRefused(final Verdict said) {
        final List<Finding> findings = said.findings();
        final List<String> excerpts =
                findings == null
                        ? List.of()
                        : findings.stream()
                                .map(Finding::redactedExcerpt)
                                .filter(java.util.Objects::nonNull)
                                .filter(excerpt -> !excerpt.isEmpty())
                                .toList();
        final String rule = said.decidingRule();
        return FILTER_FINDING
                + (rule == null ? "a rule" : rule)
                + (excerpts.isEmpty() ? "" : " (" + String.join(", ", excerpts) + ")");
    }

    /** Whether an answer is about a message it refused, Porelo's own or the filter's as asked. */
    private static boolean rejects(
            final FilterAnswer answer, final String id, final boolean porelo) {
        return switch (answer) {
            case FilterAnswer.Judged(var said) -> !porelo && id.equals(said.rejectedMessageId());
            case FilterAnswer.Own(var data) ->
                    porelo
                            && (id.equals(data.get(REJECTED))
                                    || ("refused".equals(data.get("verdict"))
                                            && id.equals(data.get("messageId"))));
            // Its words are the filter's all the same, and the person is shown them.
            case FilterAnswer.Unreadable unreadable ->
                    !porelo && id.equals(unreadable.data().get(REJECTED));
            case FilterAnswer.Unprocessable _ -> false;
        };
    }

    /** The message an answer refuses, in Porelo's own answer as in the filter's. */
    private static final String REJECTED = "rejectedMessageId";

    private static String answerText(final Path answer, final String id, final boolean porelo) {
        try {
            if (!(Json.parse(Files.readString(answer, StandardCharsets.UTF_8))
                            instanceof Map<?, ?> document)
                    || !(document.get("parts") instanceof List<?> parts)) {
                return "";
            }
            String text = "";
            for (final Object part : parts) {
                if (part instanceof Map<?, ?> each
                        && each.get("text") instanceof String words
                        && text.isEmpty()) {
                    text = words;
                }
            }
            return FilterAnswer.of(document).stream().anyMatch(each -> rejects(each, id, porelo))
                    ? text
                    : "";
        } catch (final IOException | RuntimeException ex) {
            return "";
        }
    }

    /**
     * Every message a person refused, by file name and message id together: a later message that
     * takes a refused one's file name is not refused with it.
     */
    private static java.util.Set<String> refusedByPerson(final Mailbox mailbox) throws IOException {
        final java.util.Set<String> refusals = new java.util.HashSet<>();
        for (final Map<String, Object> line : new MessageRecord(mailbox).entries()) {
            if (MessageRecord.REFUSED.equals(line.get("event"))) {
                refusals.add(
                        refusal(
                                String.valueOf(line.get("message")),
                                line.get("id") instanceof String id ? id : ""));
            }
        }
        return refusals;
    }

    private static String refusal(final Path message) {
        return refusal(message.getFileName().toString(), idOf(message));
    }

    private static String refusal(final String name, final String id) {
        // A file name never holds a line break.
        return name + "\n" + id;
    }

    private static boolean answers(final Path message, final String id) throws IOException {
        return message.getFileName().toString().equals(id) || id.equals(idOf(message));
    }

    private static String idOf(final Path message) {
        try {
            return MessageFile.id(message);
        } catch (final IOException | RuntimeException ex) {
            // What the filter could not check may not parse at all; it still answers to its file
            // name.
            return "";
        }
    }

    static List<Path> messages(final Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        }
    }
}
