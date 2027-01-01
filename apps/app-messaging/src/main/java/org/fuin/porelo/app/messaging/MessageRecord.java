package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.HashChain;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.Caller;
import org.jspecify.annotations.Nullable;

/**
 * What happened to every message, as a log whose lines are chained.
 *
 * <p>Each line carries the hash of the one before it, so a line edited or removed after the fact
 * stops the chain verifying. That is what a transport cannot give us on every route: a branch in a
 * shared repository proves order and immutability to everybody who fetches it, and a log on a
 * laptop proves it to whoever owns the laptop. The second is worth having and is not the first,
 * which is why the head of the chain can be published later rather than trusted harder now.
 *
 * <p><strong>It holds what happened, never what was said.</strong> Ids, peers, events and reasons -
 * no message text, because a record of refusals that quoted them would be a second copy of exactly
 * what the filter refused to let out.
 */
public final class MessageRecord {

    /** The file, inside the mailbox's record directory. */
    public static final String FILE = "log.jsonl";

    /** A message was taken from the outbox and signed. */
    public static final String TAKEN = "taken";

    /** A message was queued for a transport. */
    public static final String QUEUED = "queued";

    /** A transport took it. */
    public static final String SENT = "sent";

    /** A transport could not take it yet. */
    public static final String DEFERRED = "deferred";

    /** A message this task was sending: {@code direction} of a line. */
    public static final String OUT = "out";

    /** A message that was reaching this task: {@code direction} of a line. */
    public static final String IN = "in";

    /** It reached no agent, with a reason. */
    public static final String HELD = "held";

    /** It was handed to the agent. */
    public static final String DELIVERED = "delivered";

    /** It arrived again after having been delivered. */
    public static final String DUPLICATE = "duplicate";

    /** A person refused it for good. Recorded so a refusal by a person stays final. */
    public static final String REFUSED = "refused";

    /**
     * A person released it from where it was held, inward or outward; written before it can be
     * delivered, naming who released it.
     */
    public static final String RELEASED = "released";

    /** A person delivered it after reading it, although the filter had refused it. */
    public static final String OVERRIDDEN = "overridden";

    /**
     * What the line before it recorded as released or delivered did not happen: moving the message
     * failed, and it stays where it was.
     */
    public static final String FAILED = "failed";

    /** What a task sent was read where it went, as the transport's {@code receipt} says. */
    public static final String READ = "read";

    /** A file in the inbox that Porelo did not deliver, named once and never read. */
    public static final String PLANTED = "planted";

    /**
     * The encoding every line is written with now: each field is hashed under its name, so no field
     * can stand in for another, and a line carries this as {@code schema}. A line without it was
     * written before, and verifies with the encoding it was written with.
     */
    static final int SCHEMA = 2;

    private final Mailbox mailbox;

    private final Path file;

    private final @Nullable MessageSenders senders;

    /**
     * Constructor.
     *
     * @param mailbox The mailbox whose record this is.
     */
    public MessageRecord(final Mailbox mailbox) {
        this(mailbox, null);
    }

    /**
     * Constructor for a record whose lines keep how the sending task was held.
     *
     * @param mailbox The mailbox whose record this is.
     * @param senders Says it; {@code null} where a line only takes over what an earlier one of its
     *     message kept.
     */
    public MessageRecord(final Mailbox mailbox, final @Nullable MessageSenders senders) {
        this.mailbox = mailbox;
        this.senders = senders;
        this.file = mailbox.record().resolve(FILE);
    }

    /**
     * Appends one line.
     *
     * @param event One of the constants here.
     * @param message The message's file name.
     * @param id Its message id, or "" when nothing could be read.
     * @param detail Why, for the events that have a why. "" otherwise.
     * @throws IOException Writing failed.
     */
    public void append(
            final String event, final String message, final String id, final String detail)
            throws IOException {
        append(event, message, id, "", detail);
    }

    /**
     * Appends one line that names the peer it is about.
     *
     * @param event One of the constants here.
     * @param message The message's file name.
     * @param id Its message id, or "" when nothing could be read.
     * @param peer The peer it was going to or came from, or "" when that is not known yet.
     * @param detail Why, for the events that have a why. "" otherwise.
     * @throws IOException Writing failed.
     */
    public void append(
            final String event,
            final String message,
            final String id,
            final String peer,
            final String detail)
            throws IOException {
        append(event, message, id, peer, detail, "");
    }

    /**
     * Appends one line that also says which way the message was going.
     *
     * @param event One of the constants here.
     * @param message The message's file name.
     * @param id Its message id, or "" when nothing could be read.
     * @param peer The peer it was going to or came from, or "".
     * @param detail Why, for the events that have a why. "" otherwise.
     * @param direction {@link #OUT} or {@link #IN}, or "" when that is not this line's to say.
     * @throws IOException Writing failed.
     */
    public void append(
            final String event,
            final String message,
            final String id,
            final String peer,
            final String detail,
            final String direction)
            throws IOException {
        append(event, message, id, peer, detail, direction, "");
    }

    /**
     * Appends one line that also carries this machine's own verdict on the message's sender.
     *
     * @param event One of the constants here.
     * @param message The message's file name.
     * @param id Its message id, or "" when nothing could be read.
     * @param peer The peer it was going to or came from, or "".
     * @param detail Why, for the events that have a why. "" otherwise.
     * @param direction {@link #OUT} or {@link #IN}, or "" when that is not this line's to say.
     * @param mark {@code unsigned}, {@code unverified} or "": what this machine's own check found,
     *     never what the message says.
     * @throws IOException Writing failed.
     */
    public void append(
            final String event,
            final String message,
            final String id,
            final String peer,
            final String detail,
            final String direction,
            final String mark)
            throws IOException {
        append(event, message, id, peer, detail, direction, mark, (Caller) null);
    }

    /**
     * Appends one line that also names who decided what it records.
     *
     * @param event One of the constants here.
     * @param message The message's file name.
     * @param id Its message id, or "" when nothing could be read.
     * @param peer The peer it was going to or came from, or "".
     * @param detail Why, for the events that have a why. "" otherwise.
     * @param direction {@link #OUT} or {@link #IN}, or "" when that is not this line's to say.
     * @param mark {@code unsigned}, {@code unverified} or "".
     * @param by Who decided it, as the event log names a caller, or {@code null} for a line nobody
     *     decided.
     * @throws IOException Writing failed.
     */
    public void append(
            final String event,
            final String message,
            final String id,
            final String peer,
            final String detail,
            final String direction,
            final String mark,
            final @Nullable Caller by)
            throws IOException {
        append(event, message, id, peer, detail, direction, mark, null, by);
    }

    /** Appends a held line with its structured cause. */
    public void append(
            final String event,
            final String message,
            final String id,
            final String peer,
            final String detail,
            final String direction,
            final String mark,
            final String cause)
            throws IOException {
        append(event, message, id, peer, detail, direction, mark, cause, null);
    }

    private void append(
            final String event,
            final String message,
            final String id,
            final String peer,
            final String detail,
            final String direction,
            final String mark,
            final @Nullable String cause,
            final @Nullable Caller by)
            throws IOException {
        final String named = by == null ? "" : EventLog.by(by);
        // Read and written under one lock: the daemon's pass and a command at the terminal wrote at
        // once, both read the same last hash, and the record then said it had been changed when
        // nobody had.
        // Into a mailbox that exists only: a line written late for a removed task made its mailbox
        // again, and its retired name stayed taken. The lock makes no directory either, so a
        // removal between the two is not undone.
        mailbox.ensure(mailbox.record());
        FileLocks.holdingInside(
                file.resolveSibling(".record.lock"),
                () -> {
                    appendHeld(event, message, id, peer, detail, direction, mark, named, cause);
                    return Boolean.TRUE;
                });
    }

    private void appendHeld(
            final String event,
            final String message,
            final String id,
            final String peer,
            final String detail,
            final String direction,
            final String mark,
            final String by,
            final @Nullable String cause)
            throws IOException {
        final String previous = lastHash();
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("at", Instant.now().toString());
        line.put("event", event);
        line.put("message", message);
        line.put("id", id);
        line.put("peer", peer);
        line.put("detail", detail);
        if (!direction.isEmpty()) {
            line.put("direction", direction);
        }
        if (!mark.isEmpty()) {
            line.put("mark", mark);
        }
        if (!by.isEmpty()) {
            line.put("by", by);
        }
        if (cause != null) {
            line.put("cause", cause);
        }
        final TaskProtection sender = sender(line);
        if (sender != null) {
            line.putAll(sender.members());
        }
        line.put("schema", SCHEMA);
        line.put("previous", previous);
        line.put(
                "hash",
                named(
                        previous,
                        List.of(event, message, id, peer, detail, direction, mark, by),
                        cause,
                        line));
        Files.writeString(
                file,
                Json.write(line) + System.lineSeparator(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    /**
     * How the task that sent the line's message was held when the first line of that message was
     * written, which every later one takes over: the task may be gone and its name another's. Only
     * a message whose lines do not say it is looked up now: the mailbox's own task on its way out,
     * the named peer on its way in.
     */
    private @Nullable TaskProtection sender(final Map<String, Object> line) throws IOException {
        final String way = MessageSenders.way(line);
        Recorded message = null;
        if (!"".equals(line.get("message"))) {
            for (final Map<String, Object> each : lines()) {
                final String before = MessageSenders.way(each);
                if (Objects.equals(line.get("message"), each.get("message"))
                        && (way.isEmpty() || before.isEmpty() || way.equals(before))) {
                    message = Recorded.after(message, each);
                }
            }
        }
        message = Recorded.after(message, line);
        if (message.kept() != null) {
            return message.kept();
        }
        if (OUT.equals(message.way())) {
            return senders == null ? TaskProtection.UNKNOWN : senders.own();
        }
        return senders == null || message.peer().isEmpty() ? null : senders.of(message.peer());
    }

    /**
     * What the lines of one message say of it so far. The sender chooses the file's name, so a name
     * used again is another message, which never takes over the earlier one's facts.
     */
    private record Recorded(
            String event, String way, String peer, String id, @Nullable TaskProtection kept) {

        static Recorded after(final @Nullable Recorded earlier, final Map<String, Object> line) {
            final Recorded said = of(line);
            return earlier == null || earlier.endsBefore(said)
                    ? said
                    : new Recorded(
                            said.event,
                            either(said.way, earlier.way),
                            either(said.peer, earlier.peer),
                            either(said.id, earlier.id),
                            earlier.kept == null ? said.kept : earlier.kept);
        }

        private static Recorded of(final Map<String, Object> line) {
            final String way = MessageSenders.way(line);
            return new Recorded(
                    String.valueOf(line.get("event")),
                    way,
                    // On its way out the peer is the receiver.
                    IN.equals(way) ? String.valueOf(line.get("peer")) : "",
                    String.valueOf(line.get("id")),
                    line.containsKey(TaskProtection.WEAKER) ? TaskProtection.in(line) : null);
        }

        private boolean endsBefore(final Recorded next) {
            return TAKEN.equals(next.event)
                    || SENT.equals(event) && HELD.equals(next.event)
                    || differ(way, next.way)
                    || differ(peer, next.peer)
                    || differ(id, next.id);
        }

        private static boolean differ(final String one, final String other) {
            return !one.isEmpty() && !other.isEmpty() && !one.equals(other);
        }

        private static String either(final String one, final String other) {
            return one.isEmpty() ? other : one;
        }
    }

    /**
     * Returns the ids of messages already handed to this agent.
     *
     * <p>Read from the record rather than kept beside it: a second list is a second thing to keep
     * in step, and this one is written by the act it describes.
     *
     * @return The ids, in the order they were delivered.
     * @throws IOException Reading failed.
     */
    public Set<String> delivered() throws IOException {
        final Set<String> ids = new LinkedHashSet<>();
        for (final Map<String, Object> line : lines()) {
            if (DELIVERED.equals(line.get("event")) && !String.valueOf(line.get("id")).isBlank()) {
                ids.add(String.valueOf(line.get("id")));
            }
        }
        return ids;
    }

    /**
     * Returns the ids of messages that were held for this agent, where their id could be read.
     *
     * <p>A held message is one the agent may still be handed, by a person's release: a second copy
     * of it is the same message, and counted as seen it is not held a second time. One a person
     * released is held no longer, unless the release failed or it was held again.
     *
     * @return The ids, in the order they were held.
     * @throws IOException Reading failed.
     */
    public Set<String> held() throws IOException {
        final Set<String> ids = new LinkedHashSet<>();
        for (final Map<String, Object> line : lines()) {
            final String id = String.valueOf(line.get("id"));
            if (!IN.equals(line.get("direction")) || id.isBlank()) {
                continue;
            }
            if (HELD.equals(line.get("event")) || FAILED.equals(line.get("event"))) {
                ids.add(id);
            } else if (RELEASED.equals(line.get("event"))) {
                ids.remove(id);
            }
        }
        return ids;
    }

    /**
     * Returns every mark the record's lines kept for one message.
     *
     * <p>A message held again on its way out keeps the verdict it was first held with: a released
     * message is the same message, and what was said about it still holds.
     *
     * @param message The message's file name.
     * @return The marks, joined with ", "; "" when no line marked it.
     * @throws IOException Reading failed.
     */
    public String markOf(final String message) throws IOException {
        String marks = "";
        for (final Map<String, Object> line : lines()) {
            if (message.equals(line.get("message")) && line.get("mark") instanceof String mark) {
                marks = MessageRead.joined(marks, mark);
            }
        }
        return marks;
    }

    /**
     * Counts what happened with one peer since a moment.
     *
     * @param event The event to count, one of the constants here.
     * @param peer The peer.
     * @param since Only lines written at or after this.
     * @return How many there were.
     * @throws IOException Reading failed.
     */
    public int count(final String event, final String peer, final Instant since)
            throws IOException {
        int found = 0;
        for (final Map<String, Object> line : lines()) {
            if (event.equals(line.get("event"))
                    && peer.equals(line.get("peer"))
                    && at(line).isAfter(since)) {
                found++;
            }
        }
        return found;
    }

    private Instant at(final Map<String, Object> line) {
        try {
            return Instant.parse(String.valueOf(line.get("at")));
        } catch (final RuntimeException ex) {
            // A line whose time cannot be read counts as old rather than as now: a budget that a
            // damaged line can exhaust would be a way to silence a task by corrupting its record.
            return Instant.EPOCH;
        }
    }

    /**
     * Checks the chain.
     *
     * @return The number of the first line that does not verify, or zero when the whole record
     *     holds together. An absent record holds together: nothing has happened yet.
     * @throws IOException Reading failed.
     */
    public int firstBrokenLine() throws IOException {
        String previous = "";
        int number = 0;
        for (final Map<String, Object> line : lines()) {
            number++;
            if (line.containsKey("cause") && !(line.get("cause") instanceof String)) {
                return number;
            }
            final Object schema = line.get("schema");
            final String direction = line.get("direction") instanceof String text ? text : "";
            final String mark = line.get("mark") instanceof String text ? text : "";
            final String expected;
            if (schema == null) {
                if (line.containsKey("cause")) {
                    return number;
                }
                // Written before fields were hashed by name, and never with a caller.
                expected =
                        line.containsKey("by")
                                ? ""
                                : hash(
                                        previous,
                                        String.valueOf(line.get("event")),
                                        String.valueOf(line.get("message")),
                                        String.valueOf(line.get("id")),
                                        String.valueOf(line.get("peer")),
                                        String.valueOf(line.get("detail")),
                                        direction,
                                        mark);
            } else if (schema instanceof Number version && version.longValue() == SCHEMA) {
                expected =
                        named(
                                previous,
                                List.of(
                                        String.valueOf(line.get("event")),
                                        String.valueOf(line.get("message")),
                                        String.valueOf(line.get("id")),
                                        String.valueOf(line.get("peer")),
                                        String.valueOf(line.get("detail")),
                                        direction,
                                        mark,
                                        line.get("by") instanceof String by ? by : ""),
                                line.get("cause") instanceof String cause ? cause : null,
                                line);
            } else {
                return number;
            }
            if (!expected.equals(String.valueOf(line.get("hash")))
                    || !previous.equals(String.valueOf(line.get("previous")))) {
                return number;
            }
            previous = expected;
        }
        return 0;
    }

    /**
     * Returns every line, in the order they were written.
     *
     * <p>For something that shows a conversation rather than checks it: the record is the only
     * place that says what happened to a message, so following it is following the conversation.
     *
     * @return The lines, each as it was written.
     * @throws IOException Reading failed.
     */
    public List<Map<String, Object>> entries() throws IOException {
        return List.copyOf(lines());
    }

    /**
     * Returns how many lines the record holds.
     *
     * @return The count.
     * @throws IOException Reading failed.
     */
    public int size() throws IOException {
        return lines().size();
    }

    private List<Map<String, Object>> lines() throws IOException {
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        final List<Map<String, Object>> parsed = new ArrayList<>();
        for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            if (Json.parse(line) instanceof Map<?, ?> map) {
                final Map<String, Object> entry = new LinkedHashMap<>();
                map.forEach((key, value) -> entry.put(String.valueOf(key), value));
                parsed.add(entry);
            } else {
                // A line that is not an object breaks the chain by being unreadable, and saying so
                // is the point of the record.
                parsed.add(
                        Map.of(
                                "event",
                                "",
                                "message",
                                "",
                                "id",
                                "",
                                "peer",
                                "",
                                "detail",
                                "",
                                "previous",
                                "?",
                                "hash",
                                "?"));
            }
        }
        return parsed;
    }

    private String lastHash() throws IOException {
        final List<Map<String, Object>> lines = lines();
        return lines.isEmpty() ? "" : String.valueOf(lines.get(lines.size() - 1).get("hash"));
    }

    /** The names {@link #named} hashes the values under, in their order. */
    private static final List<String> NAMES =
            List.of("event", "message", "id", "peer", "detail", "direction", "mark", "by");

    /**
     * The hash of a line of {@link #SCHEMA}: the schema and every field under its name, empty or
     * not, so a value can never be read as another field's.
     */
    private static String named(
            final String previous,
            final List<String> values,
            final @Nullable String cause,
            final Map<String, Object> line) {
        final List<String> fields = new ArrayList<>(List.of("schema", String.valueOf(SCHEMA)));
        for (int i = 0; i < NAMES.size(); i++) {
            fields.add(NAMES.get(i));
            fields.add(values.get(i));
        }
        if (cause != null) {
            fields.add("cause");
            fields.add(cause);
        }
        // How its sender was held, each only when the line has it, so none is lost or added unseen.
        for (final String fact : List.of("runtime", "lacks", TaskProtection.WEAKER)) {
            if (line.containsKey(fact)) {
                fields.add(fact);
                fields.add(Json.write(line.get(fact)));
            }
        }
        return HashChain.link(previous, fields);
    }

    private String hash(
            final String previous,
            final String event,
            final String message,
            final String id,
            final String peer,
            final String detail,
            final String direction,
            final String mark) {
        // Only when there is one: a line written before directions or marks were recorded keeps
        // the hash it was written with, so the chain of an existing record still verifies. A mark
        // is covered as the rest is, so a line cannot lose it unseen.
        final List<String> fields = new ArrayList<>(List.of(event, message, id, peer, detail));
        if (!direction.isEmpty() || !mark.isEmpty()) {
            fields.add(direction);
        }
        if (!mark.isEmpty()) {
            fields.add(mark);
        }
        return HashChain.link(previous, fields);
    }
}
