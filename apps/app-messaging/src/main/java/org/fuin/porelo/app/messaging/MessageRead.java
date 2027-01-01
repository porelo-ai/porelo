package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.messaging.HeldExplanation;
import org.jspecify.annotations.Nullable;

/**
 * Shows a person one held message before they decide about it.
 *
 * <p><strong>Without it, releasing is a formality.</strong> A message held for a person is waiting
 * for somebody to read it, and an interface that reaches the machine through a forwarded socket has
 * no file to read - so a person would release it unread, and {@code prompt} would decide nothing.
 *
 * <p><strong>Looked up exactly as a release looks it up</strong>, in {@code hold/}, among what the
 * filter refused and what it could not check. A refused one is shown in full at the operator's
 * word, so a person can still decide to deliver it; the list leaves every text out.
 */
public final class MessageRead {

    /** What a read found. */
    public enum Outcome {

        /** One held message, returned. */
        FOUND,

        /** Nothing held is called that. */
        NO_SUCH_MESSAGE,

        /** Several held messages answer to that name, so a person says which. */
        AMBIGUOUS
    }

    /**
     * One held message, as a person decides about it.
     *
     * @param outcome What the read found.
     * @param standing Where it stands: {@code held}, {@code refused-by-filter}, {@code
     *     refused-by-porelo}, {@code refused-by-person} or {@code unchecked}, or "" when nothing
     *     was found.
     * @param message The file, or "".
     * @param id Its message id, or "".
     * @param role {@code ROLE_USER} when a person wrote it, {@code ROLE_AGENT} when a task did, or
     *     "".
     * @param peer The peer it was going to or came from, as the record names it, or "".
     * @param kind What it is - question, answer, status, review-request or handover - or "".
     * @param at When this host first recorded it, RFC 3339, or "" when the record does not name it.
     * @param text Its text parts, in order; a part that is not text is named by its media type.
     * @param reason Why it is held; for a filter cause, its full answer while available.
     * @param cause The recorded cause, or an empty string.
     * @param explanations The ordered explanations for a person.
     * @param direction {@code out} when this task was sending it, {@code in} when it was reaching
     *     this task, or "" when the record is older than the directions it keeps.
     * @param mark This machine's own verdict on its sender as the record keeps it, {@code
     *     unsigned}, {@code unverified} or ""; never read from the message.
     * @param sender How the task that sent it was held when this host first recorded it; {@code
     *     null} for a sender that is no task of this machine.
     */
    public record Held(
            Outcome outcome,
            String standing,
            String message,
            String id,
            String role,
            String peer,
            String kind,
            String at,
            List<String> text,
            String reason,
            String cause,
            List<HeldExplanation> explanations,
            String direction,
            String mark,
            @Nullable TaskProtection sender) {

        /**
         * Constructor with a copy of the parts.
         *
         * @param outcome What the read found.
         * @param standing Where it stands.
         * @param message The file.
         * @param id Its id.
         * @param role Who wrote it.
         * @param peer The peer.
         * @param kind What it is.
         * @param at When it was first recorded.
         * @param text Its parts.
         * @param reason Why it is held.
         * @param cause The cause.
         * @param explanations The explanations.
         * @param direction Which way it was going.
         * @param mark The verdict on its sender.
         * @param sender How its sender was held.
         */
        public Held {
            text = List.copyOf(text);
            explanations = List.copyOf(explanations);
        }

        static Held none(final Outcome outcome) {
            return new Held(
                    outcome, "", "", "", "", "", "", "", List.of(), "", "", List.of(), "", "",
                    null);
        }
    }

    /**
     * Reads one held message.
     *
     * @param mailbox The task's mailbox.
     * @param id The message id or the file name, as a release takes it.
     * @return The message, or why there is none to show.
     * @throws IOException Reading failed.
     */
    public Held read(final Mailbox mailbox, final String id) throws IOException {
        final List<MessageLookup.Found> found = MessageLookup.find(mailbox, id);
        if (found.size() != 1) {
            return Held.none(found.isEmpty() ? Outcome.NO_SUCH_MESSAGE : Outcome.AMBIGUOUS);
        }
        return describe(mailbox, found.get(0), new MessageRecord(mailbox).entries(), true);
    }

    /**
     * Lists every message a person may be asked about in one mailbox, without what they say.
     *
     * <p><strong>So an interface that starts late still knows what waits.</strong> The stream says
     * what happens from the moment somebody listens; this says what is there. Each entry is exactly
     * what {@link #read} would answer for it, text left out: a list that quoted refused messages
     * would be a second copy of what was refused, and reading one is a person's deliberate act.
     *
     * @param mailbox The task's mailbox.
     * @return Every held, refused and unchecked message, held first; {@code text} is empty in each.
     * @throws IOException Reading failed.
     */
    public List<Held> list(final Mailbox mailbox) throws IOException {
        final List<Map<String, Object>> record = new MessageRecord(mailbox).entries();
        final List<Held> listed = new ArrayList<>();
        for (final MessageLookup.Found found : MessageLookup.all(mailbox)) {
            listed.add(describe(mailbox, found, record, false));
        }
        return listed;
    }

    private static Held describe(
            final Mailbox mailbox,
            final MessageLookup.Found found,
            final List<Map<String, Object>> record,
            final boolean withText)
            throws IOException {
        final Path held = found.file();
        final MessageLookup.Standing standing = found.standing();
        final String name = held.getFileName().toString();
        // What the filter could not check may not be JSON at all; then it is shown as the text it
        // is.
        Object parsed;
        try {
            parsed = Json.parse(lenient(held));
        } catch (final RuntimeException notJson) {
            parsed = Map.of("parts", List.of(Map.of("text", lenient(held))));
        }
        final Map<?, ?> document = parsed instanceof Map<?, ?> map ? map : Map.of();
        final Map<?, ?> metadata =
                document.get("metadata") instanceof Map<?, ?> map ? map : Map.of();
        final List<String> text = new ArrayList<>();
        if (document.get("parts") instanceof List<?> parts) {
            for (final Object part : parts) {
                if (part instanceof Map<?, ?> each && each.get("text") instanceof String words) {
                    text.add(words);
                } else if (part instanceof Map<?, ?> each) {
                    text.add(
                            "["
                                    + (each.get("mediaType") instanceof String type
                                            ? type
                                            : "a part that is not text")
                                    + "]");
                }
            }
        }
        // Why and with whom from the record, which the pass wrote as it held it: the message itself
        // says whom a task meant, the record says what this host made of it.
        String peer = "";
        String reason = "";
        String at = "";
        boolean heldLine = false;
        String direction = "";
        String mark = "";
        Map<String, Object> last = null;
        String cause = "";
        boolean causeRecorded = false;
        // A person who let this very message go knew what the filter found.
        boolean letGo = false;
        for (final Map<String, Object> line : record) {
            if (!name.equals(line.get("message"))) {
                continue;
            }
            last = line;
            // When: the first line that names it, which is when this host took it in.
            if (at.isEmpty()) {
                at = String.valueOf(line.getOrDefault("at", ""));
            }
            if (MessageRecord.TAKEN.equals(line.get("event"))) {
                letGo = false;
            }
            if (MessageRecord.RELEASED.equals(line.get("event"))) {
                letGo = text(document.get("messageId")).equals(line.get("id"));
            }
            if (MessageRecord.HELD.equals(line.get("event"))) {
                peer = String.valueOf(line.getOrDefault("peer", ""));
                reason = String.valueOf(line.getOrDefault("detail", ""));
                heldLine = true;
                causeRecorded = line.get("cause") instanceof String;
                cause = line.get("cause") instanceof String value ? value : legacyCause(line);
                direction = line.get("direction") instanceof String recorded ? recorded : "";
                // The pass's own verdicts when it held it; what the message says is never read. A
                // later line adds to a kept verdict and never erases it: held again on its way out,
                // a message intake held unsigned is still unsigned.
                if (line.get("mark") instanceof String recorded) {
                    mark = joined(mark, recorded);
                }
            }
        }
        if (peer.isEmpty() && metadata.get("to") instanceof String to) {
            peer = to;
        }
        final String messageId = text(document.get("messageId"));
        reason =
                switch (standing) {
                    case HELD -> {
                        final String verdict =
                                letGo ? "" : MessageLookup.wouldRefuse(mailbox, messageId);
                        yield verdict.isEmpty() ? reason : reason + "; " + verdict;
                    }
                    case REFUSED_BY_FILTER -> {
                        final String answer = MessageLookup.filterAnswer(mailbox, messageId);
                        if (answer.isEmpty() && causeRecorded && !"filter".equals(cause)) {
                            yield reason;
                        }
                        yield answer.isEmpty()
                                ? "the filter refused it; its answer is not on this machine any more"
                                : answer;
                    }
                    case REFUSED_BY_PORELO -> {
                        final String answer = MessageLookup.poreloAnswer(mailbox, messageId);
                        yield answer.isEmpty()
                                ? "Porelo refused it; its answer is not on this machine any more"
                                : answer;
                    }
                    case REFUSED_BY_PERSON -> "a person refused it for good";
                    case UNCHECKED -> "the filter could not check it at all";
                };
        // Held with no line of its own is intake's, which holds only this task's own messages; what
        // the filter refused or could not check was on its way out, since the filter checks what a
        // task sends.
        if (standing != MessageLookup.Standing.HELD || !heldLine) {
            direction = MessageRecord.OUT;
        }
        final Receipt receipt =
                receipt(mailbox, name, messageId, MessageRecord.IN.equals(direction));
        final boolean heldOtherwise =
                standing == MessageLookup.Standing.HELD && causeRecorded && !"filter".equals(cause);
        final boolean waiting =
                standing != MessageLookup.Standing.REFUSED_BY_PERSON
                        && standing != MessageLookup.Standing.UNCHECKED;
        if (!waiting) {
            cause = "";
        } else if ((standing == MessageLookup.Standing.REFUSED_BY_FILTER
                        && (!causeRecorded || "filter".equals(cause)))
                || (receipt.found()
                        && !letGo
                        && (!causeRecorded || !MessageRecord.IN.equals(direction)))) {
            // Whatever else holds it, or held an earlier message of its name: whoever lets it go
            // has to know what the filter found.
            cause = "filter";
        }
        final List<HeldExplanation> explanations;
        if (!waiting) {
            explanations = List.of();
        } else if ("filter".equals(cause)) {
            if (!receipt.text().isEmpty() && !heldOtherwise) {
                reason = receipt.text();
            }
            explanations =
                    receipt.explanations().isEmpty()
                            ? List.of(
                                    new HeldExplanation(
                                            "",
                                            receipt.present()
                                                    ? "The filter gave no short reason."
                                                    : "The filter stopped it, and its answer is no longer on this machine.",
                                            reason))
                            : receipt.explanations();
        } else {
            explanations =
                    List.of(
                            new HeldExplanation(
                                    "",
                                    switch (cause) {
                                        case "outside" ->
                                                "It comes from outside, and its sender is not trusted here.";
                                        case "every-message" ->
                                                "A person releases every message to this receiver.";
                                        default -> "It waits for a person to decide.";
                                    },
                                    reason));
        }
        return new Held(
                Outcome.FOUND,
                standing.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-'),
                name,
                messageId,
                text(document.get("role")),
                peer,
                text(metadata.get("kind")),
                at,
                withText ? text : List.of(),
                reason,
                cause,
                explanations,
                direction,
                mark,
                sender(last, direction));
    }

    /**
     * As every line of the message keeps it from its first one on: the last line of the file's name
     * is this message's, an earlier one may be another's.
     */
    private static @Nullable TaskProtection sender(
            final @Nullable Map<String, Object> last, final String direction) {
        final TaskProtection kept = last == null ? null : MessageSenders.said(last);
        return kept == null && MessageRecord.OUT.equals(direction) ? TaskProtection.UNKNOWN : kept;
    }

    static String legacyCause(final Map<String, Object> line) {
        final String detail = String.valueOf(line.getOrDefault("detail", ""));
        final String direction = String.valueOf(line.getOrDefault("direction", ""));
        if (InboundCheck.REFUSED.equals(detail)
                || detail.startsWith(MessageLookup.FILTER_FINDING)) {
            return "filter";
        }
        if (MessageRecord.OUT.equals(direction)
                && (Moderation.PROMPT_REASON.equals(detail)
                        || matches(detail, Moderation.HELD_REASON))) {
            return "every-message";
        }
        if (MessageRecord.IN.equals(direction)
                && (MessageDelivery.NO_SIGNATURE.equals(detail)
                        || MessageDelivery.BAD_SIGNATURE.equals(detail)
                        || MessageDelivery.MISMATCH_SIGNATURE.equals(detail)
                        || matches(detail, MessageDelivery.WRONG_NAME)
                        || MessageSigners.legacyRefusal(detail)
                        || OwnerAttestation.legacyRefusal(detail))) {
            return "outside";
        }
        return "";
    }

    static boolean matches(final String detail, final String template) {
        final String regex =
                java.util.Arrays.stream(template.split("%s", -1))
                        .map(java.util.regex.Pattern::quote)
                        .collect(java.util.stream.Collectors.joining(".+"));
        return detail.matches(regex);
    }

    private record Receipt(
            boolean present, boolean found, String text, List<HeldExplanation> explanations) {}

    private static final Receipt NO_RECEIPT = new Receipt(false, false, "", List.of());

    static boolean filterFound(final Mailbox mailbox, final String id) throws IOException {
        return receipt(mailbox, "", id, false).found();
    }

    private static Receipt receipt(
            final Mailbox mailbox, final String name, final String id, final boolean inward)
            throws IOException {
        if (!inward && id.isEmpty()) {
            return NO_RECEIPT;
        }
        final List<Path> candidates = new ArrayList<>();
        if (inward) {
            candidates.addAll(MessageLookup.answersTo(mailbox, name));
        } else {
            candidates.addAll(MessageLookup.messages(mailbox.feedback()));
            candidates.addAll(MessageLookup.messages(MessageLookup.answers(mailbox)));
        }
        Receipt clean = NO_RECEIPT;
        for (final Path file : candidates) {
            final Object parsed;
            try {
                parsed = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
            } catch (final IOException | RuntimeException ex) {
                // Handed over meanwhile by a pass, or no text: another copy may still say it.
                continue;
            }
            if (!(parsed instanceof Map<?, ?> document)) {
                continue;
            }
            final List<FilterAnswer> answers = FilterAnswer.of(document);
            final boolean correlated =
                    inward
                            || (document.get("metadata") instanceof Map<?, ?> meta
                                    && id.equals(meta.get("inReplyToMessageId")))
                            || answers.stream()
                                    .anyMatch(
                                            a ->
                                                    a instanceof FilterAnswer.Judged j
                                                            && (id.equals(j.verdict().messageId())
                                                                    || id.equals(
                                                                            j.verdict()
                                                                                    .rejectedMessageId())));
            if (!correlated) {
                continue;
            }
            boolean found = false;
            boolean filter = false;
            final List<HeldExplanation> explained = new ArrayList<>();
            final java.util.Set<List<String>> seen = new java.util.HashSet<>();
            for (final FilterAnswer answer : answers) {
                if (answer instanceof FilterAnswer.Judged judged) {
                    filter = true;
                    final var verdict = judged.verdict();
                    found |=
                            Boolean.TRUE.equals(verdict.wouldReject())
                                    || "rejected".equals(verdict.decision());
                    final var findings = verdict.findings();
                    if (findings != null) {
                        for (final var finding : findings) {
                            final String summary = finding.summary();
                            if (summary != null) {
                                final String rule = text(finding.ruleId());
                                if (seen.add(List.of(rule, summary))) {
                                    explained.add(
                                            new HeldExplanation(
                                                    rule, summary, text(finding.reason())));
                                }
                            }
                        }
                    }
                }
            }
            if (filter) {
                final List<String> words = new ArrayList<>();
                if (document.get("parts") instanceof List<?> parts) {
                    for (final Object part : parts) {
                        if (part instanceof Map<?, ?> map
                                && map.get("text") instanceof String value) {
                            words.add(value);
                        }
                    }
                }
                final Receipt receipt =
                        new Receipt(true, found, String.join("\n", words), List.copyOf(explained));
                // A sender may use an id twice: an answer that found nothing never hides one that
                // did.
                if (found || inward) {
                    return receipt;
                }
                clean = receipt;
            }
        }
        return clean;
    }

    /**
     * Reads a file as UTF-8, showing a byte that is not as the replacement character rather than
     * failing.
     */
    private static String lenient(final Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private static String text(final @org.jspecify.annotations.Nullable Object value) {
        return value instanceof String string ? string : "";
    }

    /**
     * Joins two marks, each a {@code ", "} separated set read as given, keeping each word once.
     *
     * @param kept What was kept so far.
     * @param more What a later line says.
     * @return Both, in the order first seen; "" for neither.
     */
    static String joined(final String kept, final String more) {
        final java.util.Set<String> words = new java.util.LinkedHashSet<>();
        for (final String each : (kept + ", " + more).split(",")) {
            if (!each.isBlank()) {
                words.add(each.strip());
            }
        }
        return String.join(", ", words);
    }
}
