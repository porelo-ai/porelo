package org.fuin.porelo.clearance;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.contracts.http.Caller;
import org.jspecify.annotations.Nullable;

/**
 * What was decided about one blocked destination, and by whom.
 *
 * <p>This is the audit line. It is written whether or not anybody answered, because a question
 * nobody answered is the case an operator most needs to find afterwards: the task went on running
 * with that destination blocked, and nothing else records why.
 *
 * @param at When it was decided.
 * @param project Project the task belongs to.
 * @param task Task name.
 * @param key Key the destination is decided under.
 * @param destination Host or address the task asked for.
 * @param port Port, or {@code 0} when there is none.
 * @param protocol Protocol name.
 * @param shown What the operator was shown, which may carry a resolved name.
 * @param verdict What was decided.
 * @param source Where the answer came from: {@link #PROMPT}, {@link #CLIENT}, or why nobody was
 *     asked: {@link #GRANTED}, {@link #LIMIT} or {@link #HOST}; {@link #WITHDRAWAL} for an allow a
 *     withdrawal overtook, which is never journaled.
 * @param by Who answered: from a client, as the connection that brought the answer established
 *     them; at the notification, the person its hub was told answers there. {@code null} for an
 *     answer no caller gave: one nobody was asked for, one that ran out, a fixed answer, or one
 *     read back from the journal. Neither the journal nor the event a subscriber receives carries
 *     it; the account's event log does.
 * @param name The name the destination was resolved to, or {@code null} when nothing resolved one.
 *     Journaled, so a restore of an allow that followed a grant can ask whether the grant still
 *     covers the name; never on the event a subscriber receives.
 */
public record Decision(
        Instant at,
        String project,
        String task,
        String key,
        String destination,
        int port,
        String protocol,
        String shown,
        Verdict verdict,
        String source,
        @Nullable Caller by,
        @Nullable String name) {

    /**
     * Constructor for a decision about a destination nothing resolved a name for.
     *
     * @param at When it was decided.
     * @param project Project the task belongs to.
     * @param task Task name.
     * @param key Key the destination is decided under.
     * @param destination Host or address the task asked for.
     * @param port Port, or {@code 0} when there is none.
     * @param protocol Protocol name.
     * @param shown What the operator was shown.
     * @param verdict What was decided.
     * @param source Where the answer came from.
     * @param by Who answered, or {@code null}.
     */
    public Decision(
            Instant at,
            String project,
            String task,
            String key,
            String destination,
            int port,
            String protocol,
            String shown,
            Verdict verdict,
            String source,
            @Nullable Caller by) {
        this(at, project, task, key, destination, port, protocol, shown, verdict, source, by, null);
    }

    /** The answer came from the prompt Porelo raised on this machine. */
    public static final String PROMPT = "prompt";

    /** The answer came from a client over the clearance socket. */
    public static final String CLIENT = "client";

    /**
     * Nobody was asked: the name had been granted to this run.
     *
     * <p>Recorded as its own source so the audit record says why nothing appeared on anybody's
     * screen. "Allowed without being asked" and "allowed by somebody" are different events, and the
     * file is the only place that can tell them apart afterwards.
     */
    public static final String GRANTED = "granted";

    /**
     * Nobody was asked: the run had asked as many questions as one person is asked, and the
     * destination stays blocked. A client can still answer it; the record says why nothing appeared
     * on screen.
     */
    public static final String LIMIT = "limit";

    /**
     * Nobody was asked: the destination is the host as the task reaches it, where an allow would
     * open every port the host listens on, or another IPv4 link-local address such as a cloud's
     * metadata service. It stays blocked, and no client can allow it.
     */
    public static final String HOST = "host";

    /**
     * Nothing was decided: a withdrawal of the destination's name overtook its allow, which then
     * applied nothing. Only told to subscribers, with {@link Verdict#WITHDRAWN}, and never written
     * to the journal; the destination is asked about again when it comes back.
     */
    public static final String WITHDRAWAL = "withdrawal";

    /**
     * Returns this decision as the event a subscriber receives.
     *
     * <p>The same field names the prompt event uses, plus {@code verdict}: an interface that showed
     * the question has to recognize the answer as the same destination, and the daemon rebuilds the
     * key from {@code protocol}, {@code destination} and {@code port}.
     *
     * <p>The task is not among them. One socket is one task, and {@code task} is the field the
     * daemon fills with the container name so an answer can be routed back - a field that meant the
     * operator's name for the task on one socket and the container's name on the other would be
     * worse than a field that is only ever the second.
     *
     * @return Event fields, in a fixed order.
     */
    public Map<String, Object> event() {
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("key", key);
        event.put("destination", destination);
        event.put("address", destination);
        event.put("protocol", protocol);
        event.put("port", port);
        event.put("shown", shown);
        event.put("project", project);
        event.put("at", at.toString());
        // Empty rather than absent: the field is not optional on the wire, and nothing is waiting
        // on an answer that has already arrived. A client that drew a countdown from it would be
        // counting down to a moment that no longer means anything.
        event.put("deadline", "");
        event.put("verdict", verdict.name().toLowerCase(java.util.Locale.ROOT));
        event.put("source", source);
        return event;
    }
}
