package org.fuin.porelo.app.messaging;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.messaging.filter.Refusal;
import org.fuin.porelo.contracts.messaging.filter.Verdict;

/**
 * What one data part of an answer in a mailbox is. The filter writes two documents, its verdict on
 * a message and its refusal of a file it could not read, and Porelo's own answers lie beside them;
 * they are told apart before one is read, so a good document of one kind never counts as an
 * unreadable one of another.
 */
sealed interface FilterAnswer {

    /**
     * The filter's verdict on a message.
     *
     * @param verdict What it says.
     */
    record Judged(Verdict verdict) implements FilterAnswer {}

    /**
     * The filter's refusal of a file it could not read, which is no verdict on a message.
     *
     * @param refusal What it says.
     */
    record Unprocessable(Refusal refusal) implements FilterAnswer {}

    /**
     * Porelo's own answer about a message it stopped, as {@link HostBounce} writes it.
     *
     * @param data The answer's data.
     */
    record Own(Map<?, ?> data) implements FilterAnswer {}

    /**
     * A filter's answer with a member of a wrong type.
     *
     * @param member The member's name; its value is never told.
     * @param data The answer's data, empty when that is what cannot be read.
     */
    record Unreadable(String member, Map<?, ?> data) implements FilterAnswer {}

    /**
     * Reads every data part of an answer; its envelope is the message's own and no document of the
     * filter's.
     *
     * @param answer The whole answer.
     * @return One for each data part, in order.
     */
    static List<FilterAnswer> of(final Map<?, ?> answer) {
        if (!(answer.get("parts") instanceof List<?> parts)) {
            return List.of(new Unreadable("parts", Map.of()));
        }
        final List<FilterAnswer> found = new ArrayList<>();
        for (final Object part : parts) {
            if (!(part instanceof Map<?, ?> each)) {
                found.add(new Unreadable("parts", Map.of()));
            } else if (each.get("data") instanceof Map<?, ?> data) {
                found.add(read(data));
            } else if (each.get("data") != null) {
                found.add(new Unreadable("data", Map.of()));
            }
        }
        return found;
    }

    private static FilterAnswer read(final Map<?, ?> data) {
        if (data.get("tool") instanceof Map<?, ?> tool
                && HostBounce.TOOL.equals(tool.get("name"))) {
            return new Own(data);
        }
        // One that says what it would have done is a verdict, whatever else it carries.
        if (data.containsKey("rejectionKind") && !data.containsKey("wouldReject")) {
            final Reading<Refusal> reading = Refusal.read(data);
            final Refusal refusal = reading.value();
            return refusal == null
                    ? new Unreadable(AnswerMembers.unread(reading), data)
                    : new Unprocessable(refusal);
        }
        final Reading<Verdict> reading = Verdict.read(data);
        final Verdict verdict = reading.value();
        return verdict == null
                ? new Unreadable(AnswerMembers.unread(reading), data)
                : new Judged(verdict);
    }
}
