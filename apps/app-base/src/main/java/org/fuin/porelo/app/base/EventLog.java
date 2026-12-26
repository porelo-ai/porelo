package org.fuin.porelo.app.base;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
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
import java.util.Set;
import java.util.TreeMap;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.HashChain;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The account's event log: every security-relevant event of this node - an approval, a clearance at
 * run time, a hand-in, a credential given at a start, a project file applied - one line each,
 * hash-chained, and each line's hash anchored in the user's systemd journal.
 *
 * <p><strong>Why the journal.</strong> An account's own file cannot be made tamper-proof against
 * the account: it can rewrite the file and recompute every hash. The journal it can append to but
 * not rewrite. So a line changed or removed afterwards leaves a hash in the journal that the file
 * no longer holds, whatever the file's chain says.
 *
 * <p>Each line has a number, one more than the line before it, so a reader goes on behind the last
 * it read. A line written before lines had numbers counts as one more than the line before it.
 */
public final class EventLog {

    /** An approval of a task's work: onto which branch, at which commit. */
    public static final String APPROVED = "approved";

    /** A task's work rejected at its gate. */
    public static final String REJECTED = "rejected";

    /** A connection a person allowed or denied while the task ran. */
    public static final String CLEARANCE = "clearance";

    /** A file handed into a task, or taken back. */
    public static final String HAND_IN = "hand-in";

    /** A credential a start gave a task beyond its agent's own. */
    public static final String CREDENTIAL = "credential";

    /** A project file applied to this machine. */
    public static final String PROJECT_APPLIED = "project-applied";

    /** A task started by another task, through that task's MCP endpoint; the detail names it. */
    public static final String STARTED = "started";

    /** Every task of the account stopped at once. */
    public static final String STOPPED_ALL = "stopped-all";

    /** What {@link #entries} shows for a line that cannot be read, rather than failing on it. */
    public static final String UNREADABLE = "unreadable";

    /** A push arrived at a task's gate and was judged by its certificate. */
    public static final String ARRIVED = "arrived";

    /**
     * A task's comment or reply that went to its place at once, held for nobody; the detail names
     * the place and the item's kind, never its text.
     */
    public static final String UNHELD = "unheld";

    /**
     * The account's unattended starts are held, as after a restart of the host; the detail names
     * the hold.
     */
    public static final String STARTS_HELD = "starts-held";

    /** The person lifted a hold of the account's unattended starts; the detail names it and who. */
    public static final String STARTS_LIFTED = "starts-lifted";

    /** A task a restart of the host interrupted came back at the person's Go on. */
    public static final String TASK_BACK = "task-back";

    /** A task a restart of the host interrupted could not come back; the detail says why. */
    public static final String TASK_NOT_BACK = "task-not-back";

    /** What a source repository of a task got of its work. */
    public static final String SOURCE_RELEASED = "source-released";

    /** A task was made; its first run begins with it. */
    public static final String TASK_CREATED = "task-created";

    /** A run of a task began. */
    public static final String RUN_STARTED = "run-started";

    /** A run of a task ended; its values say when it began and how it ended. */
    public static final String RUN_ENDED = "run-ended";

    /** What an ended run used, in its values: its own numbers, never its task's totals. */
    public static final String RUN_NUMBERS = "run-numbers";

    /** A task was stopped; it carries values when the stop ended a run. */
    public static final String TASK_STOPPED = "task-stopped";

    /** A task was removed; it carries values when the removal ended a run. */
    public static final String TASK_REMOVED = "task-removed";

    /**
     * A hash the anchor holds, and when it was anchored.
     *
     * @param hash The hash.
     * @param at When the anchor took it.
     */
    public record Anchored(String hash, Instant at) {}

    /** What anchors a line's hash where the account cannot rewrite it. */
    public interface Anchor {

        /**
         * Anchors a hash. Never fails the event: an anchor that cannot be written leaves a line the
         * verification names as not anchored.
         *
         * @param hash The line's hash.
         * @param kind The line's kind, for a person reading the journal.
         * @return Whether it was anchored.
         */
        boolean send(String hash, String kind);

        /**
         * Returns every hash anchored so far, oldest first, with when each was anchored.
         *
         * @return The hashes, or {@code null} when the anchor cannot be read.
         */
        @Nullable List<Anchored> anchored();
    }

    /**
     * What a verification found.
     *
     * @param lines How many lines the log holds.
     * @param firstBroken The number of the first line whose chain does not hold, or zero.
     * @param notAnchored The numbers of lines whose hash the anchor does not hold, other than those
     *     counted in {@code beforeAnchor}.
     * @param missing Hashes the anchor holds that the log does not: lines changed or removed.
     * @param anchorRead Whether the anchor could be read at all.
     * @param beforeAnchor How many lines lie ahead of the first anchored one and are older than the
     *     oldest hash the anchor still holds of this log, and not held: rotated out of the journal;
     *     the chain alone vouches for them. A log the anchor holds nothing of has none: every line
     *     of it counts as not anchored.
     */
    public record Verification(
            int lines,
            int firstBroken,
            List<Integer> notAnchored,
            List<String> missing,
            boolean anchorRead,
            int beforeAnchor) {

        /**
         * Says whether nothing was changed: the chain holds and the anchor agrees line for line.
         *
         * @return {@code true} when the log verifies.
         */
        public boolean holds() {
            return firstBroken == 0 && missing.isEmpty() && notAnchored.isEmpty() && anchorRead;
        }
    }

    private static final String NUMBER = "number";

    private static final String RUN = "run";

    private static final String VALUES = "values";

    /** How many bytes from the log's end are read first for its last line. */
    private static final long TAIL = 8192;

    /**
     * A line of the log.
     *
     * @param fields What it holds; empty for one that cannot be read.
     * @param number Its number, or for a line without one the number of the line before plus one.
     */
    private record Line(Map<String, Object> fields, long number) {}

    private final Path file;

    private final Anchor anchor;

    /**
     * Constructor.
     *
     * @param file The log.
     * @param anchor Where each hash is anchored.
     */
    public EventLog(final Path file, final Anchor anchor) {
        this.file = file;
        this.anchor = anchor;
    }

    /**
     * Returns the account's log, anchored in the user's journal.
     *
     * @param context The machine.
     * @return The log.
     */
    public static EventLog of(final PoreloContext context) {
        return new EventLog(
                context.paths().eventLog(),
                new Journal(context.runner(), context.paths().eventLog()));
    }

    /**
     * Appends an event, and never fails the act it records: an event that cannot be written is said
     * on standard error and the act goes on.
     *
     * @param context The machine.
     * @param kind One of the constants here.
     * @param project The project, or "".
     * @param task The task's container, or "".
     * @param detail What happened, in words and values; never a secret.
     */
    public static void record(
            final PoreloContext context,
            final String kind,
            final String project,
            final String task,
            final String detail) {
        try {
            of(context).append(kind, project, task, detail);
        } catch (IOException | RuntimeException ex) {
            ProgramLog.failed(
                    "porelo: the event log could not record '" + kind + "': " + ex.getMessage(),
                    "the event log could not record an event",
                    ex);
        }
    }

    /**
     * Appends an event a caller decided, naming the caller, and never fails the act it records: an
     * event that cannot be written is said on standard error and the act goes on.
     *
     * @param context The machine.
     * @param kind One of the constants here.
     * @param project The project, or "".
     * @param task The task's container, or "".
     * @param detail What happened, in words and values; never a secret.
     * @param by Who decided it.
     */
    public static void record(
            final PoreloContext context,
            final String kind,
            final String project,
            final String task,
            final String detail,
            final Caller by) {
        try {
            of(context).append(kind, project, task, detail, by);
        } catch (IOException | RuntimeException ex) {
            ProgramLog.failed(
                    "porelo: the event log could not record '" + kind + "': " + ex.getMessage(),
                    "the event log could not record an event",
                    ex);
        }
    }

    /**
     * Appends an event of one run of a task, with its values, and never fails the act it records:
     * an event that cannot be written is said on standard error and the act goes on.
     *
     * @param context The machine.
     * @param kind One of the constants here.
     * @param project The project, or "".
     * @param task The task's container, or "".
     * @param detail What happened, in fixed words; never a secret.
     * @param run The run's id, or "" for none.
     * @param values Whole numbers or words by name; empty for none.
     */
    public static void record(
            final PoreloContext context,
            final String kind,
            final String project,
            final String task,
            final String detail,
            final String run,
            final Map<String, Object> values) {
        try {
            of(context).append(kind, project, task, detail, run, values);
        } catch (IOException | RuntimeException ex) {
            ProgramLog.failed(
                    "porelo: the event log could not record '" + kind + "': " + ex.getMessage(),
                    "the event log could not record an event",
                    ex);
        }
    }

    /**
     * Appends an event whose act must not happen untraced: the act waits for it, and does not
     * happen when it cannot be written.
     *
     * @param context The machine.
     * @param kind One of the constants here.
     * @param project The project, or "".
     * @param task The task's container, or "".
     * @param detail What happened, in words and values; never a secret.
     * @throws IOException If the log cannot be written; the caller then refuses the act.
     */
    public static void recordOrRefuse(
            final PoreloContext context,
            final String kind,
            final String project,
            final String task,
            final String detail)
            throws IOException {
        of(context).append(kind, project, task, detail);
    }

    /**
     * Appends an event a caller decided, naming the caller, whose act must not happen untraced: the
     * act waits for it, and does not happen when it cannot be written.
     *
     * @param context The machine.
     * @param kind One of the constants here.
     * @param project The project, or "".
     * @param task The task's container, or "".
     * @param detail What happened, in words and values; never a secret.
     * @param by Who decided it.
     * @throws IOException If the log cannot be written; the caller then refuses the act.
     */
    public static void recordOrRefuse(
            final PoreloContext context,
            final String kind,
            final String project,
            final String task,
            final String detail,
            final Caller by)
            throws IOException {
        of(context).append(kind, project, task, detail, by);
    }

    /**
     * Returns how a line's {@code by} field names a caller: an owner by its login, a task as {@code
     * task <project>/<container>}, a caller nobody established, and an owner whose login is blank,
     * as {@code unknown}: a decision never loses its field because a name could not be read.
     *
     * @param caller The caller.
     * @return The name.
     */
    public static String by(final Caller caller) {
        return switch (caller) {
            case Caller.Owner owner -> owner.login().isBlank() ? "unknown" : owner.login();
            case Caller.Task task -> "task " + task.project() + "/" + task.task();
            case Caller.Unknown unknown -> "unknown";
        };
    }

    /**
     * Appends an event.
     *
     * @param kind One of the constants here.
     * @param project The project, or "".
     * @param task The task's container, or "".
     * @param detail What happened; never a secret.
     * @throws IOException If the log cannot be written.
     */
    public void append(
            final String kind, final String project, final String task, final String detail)
            throws IOException {
        append(kind, project, task, detail, "", "", Map.of());
    }

    /**
     * Appends an event a caller decided; its line names the caller in a {@code by} field, which its
     * hash covers.
     *
     * @param kind One of the constants here.
     * @param project The project, or "".
     * @param task The task's container, or "".
     * @param detail What happened; never a secret.
     * @param by Who decided it.
     * @throws IOException If the log cannot be written.
     */
    public void append(
            final String kind,
            final String project,
            final String task,
            final String detail,
            final Caller by)
            throws IOException {
        append(kind, project, task, detail, by(by), "", Map.of());
    }

    /**
     * Appends an event of one run of a task, with its values; the hash covers both.
     *
     * @param kind One of the constants here.
     * @param project The project, or "".
     * @param task The task's container, or "".
     * @param detail What happened, in fixed words; never a secret.
     * @param run The run's id, or "" for none.
     * @param values Whole numbers or words by name, a name being letters and digits; empty for
     *     none.
     * @throws IOException If the log cannot be written.
     */
    public void append(
            final String kind,
            final String project,
            final String task,
            final String detail,
            final String run,
            final Map<String, Object> values)
            throws IOException {
        values.forEach(
                (name, value) -> {
                    if (!name.matches("[A-Za-z][A-Za-z0-9]*")
                            || !(value instanceof String || value instanceof Long)) {
                        throw new IllegalArgumentException(
                                "an event's value is a whole number or a word: " + name);
                    }
                });
        append(kind, project, task, detail, "", run, values);
    }

    private void append(
            final String kind,
            final String project,
            final String task,
            final String detail,
            final String by,
            final String run,
            final Map<String, Object> values)
            throws IOException {
        // Read and written under one lock: two commands at once read the same last hash, and the
        // log then said it had been changed when nobody had.
        // Anchored under the lock too, so a verification never sees a line whose hash is still on
        // its way to the journal.
        FileLocks.holding(
                lock(),
                () -> {
                    anchor.send(appendHeld(kind, project, task, detail, by, run, values), kind);
                    return Boolean.TRUE;
                });
    }

    private Path lock() {
        return file.resolveSibling(".events.lock");
    }

    private String appendHeld(
            final String kind,
            final String project,
            final String task,
            final String detail,
            final String by,
            final String run,
            final Map<String, Object> values)
            throws IOException {
        final Line last = last();
        final String previous = last == null ? "" : text(last.fields(), "hash");
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("at", Instant.now().toString());
        line.put("kind", kind);
        line.put("project", project);
        line.put("task", task);
        line.put("detail", detail);
        if (!by.isEmpty()) {
            line.put("by", by);
        }
        line.put(NUMBER, Long.valueOf(last == null ? 1 : last.number() + 1));
        if (!run.isEmpty()) {
            line.put(RUN, run);
        }
        if (!values.isEmpty()) {
            line.put(VALUES, values);
        }
        final String hash = hash(previous, line);
        line.put("previous", previous);
        line.put("hash", hash);
        Directories.create(file.getParent());
        Files.writeString(
                file,
                Json.write(line) + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        return hash;
    }

    /**
     * Returns the events, oldest first.
     *
     * @param since Only those at or after it, or {@code null} for all.
     * @return Each line as written, with its number, and its run and values where it has them.
     * @throws IOException If the log cannot be read.
     */
    public List<Map<String, Object>> entries(final @Nullable Instant since) throws IOException {
        final List<Map<String, Object>> found = new ArrayList<>();
        for (final Line read : lines()) {
            final Map<String, Object> line = shown(read);
            final Instant at = instant(text(line, "at"));
            if (since == null || at == null || !at.isBefore(since)) {
                found.add(line);
            }
        }
        return found;
    }

    /**
     * Returns the events behind a number, oldest first, for a reader that goes on where it ended. A
     * last line without its line end is still being written and is not returned.
     *
     * @param number The number of the last line read, or 0 for none.
     * @return Each line behind it, as {@link #entries} returns it.
     * @throws IOException If the log cannot be read.
     */
    public List<Map<String, Object>> after(final long number) throws IOException {
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        final byte[] read = Files.readAllBytes(file);
        int end = read.length;
        while (end > 0 && read[end - 1] != '\n') {
            end--;
        }
        return lines(decoded(ByteBuffer.wrap(read, 0, end))).stream()
                .filter(line -> line.number() > number)
                .map(EventLog::shown)
                .toList();
    }

    /**
     * Checks the chain, and every line against the anchor.
     *
     * @return What was found.
     * @throws IOException If the log cannot be read.
     */
    public Verification verify() throws IOException {
        // Under the lock an append takes, so a line and its anchor are seen together or not at all.
        return FileLocks.holding(lock(), this::verifyHeld);
    }

    private Verification verifyHeld() throws IOException {
        final List<Map<String, Object>> lines = lines().stream().map(Line::fields).toList();
        String previous = "";
        int broken = 0;
        final Set<String> held = new LinkedHashSet<>();
        for (int number = 1; number <= lines.size(); number++) {
            final Map<String, Object> line = lines.get(number - 1);
            final String expected = hash(previous, line);
            if (broken == 0
                    && (!expected.equals(text(line, "hash"))
                            || !previous.equals(text(line, "previous")))) {
                broken = number;
            }
            held.add(text(line, "hash"));
            previous = text(line, "hash");
        }
        final List<Anchored> anchored = anchor.anchored();
        if (anchored == null) {
            return new Verification(lines.size(), broken, List.of(), List.of(), false, 0);
        }
        final Set<String> inAnchor = new LinkedHashSet<>();
        Instant oldest = null;
        for (final Anchored each : anchored) {
            inAnchor.add(each.hash());
            if (oldest == null || each.at().isBefore(oldest)) {
                oldest = each.at();
            }
        }
        // Only a line ahead of the first the journal holds, and older than the oldest hash it still
        // holds of this log, may lack its own: the journal drops its oldest entries first, and the
        // chain ties such a line to the anchored ones after it. A line after the first anchored
        // one must be there whatever its date says, so a line appended later with an old date is
        // named; a log rewritten with fresh hashes is named line by line; and a log the journal
        // holds nothing of holds nothing.
        int firstAnchored = 0;
        for (int number = 1; number <= lines.size() && firstAnchored == 0; number++) {
            if (inAnchor.contains(text(lines.get(number - 1), "hash"))) {
                firstAnchored = number;
            }
        }
        final List<Integer> notAnchored = new ArrayList<>();
        int beforeAnchor = 0;
        for (int number = 1; number <= lines.size(); number++) {
            final Map<String, Object> line = lines.get(number - 1);
            if (inAnchor.contains(text(line, "hash"))) {
                continue;
            }
            final Instant at = instant(text(line, "at"));
            if (number < firstAnchored && oldest != null && at != null && at.isBefore(oldest)) {
                beforeAnchor++;
            } else {
                notAnchored.add(number);
            }
        }
        final List<String> missing = new ArrayList<>();
        for (final String hash : inAnchor) {
            if (!held.contains(hash)) {
                missing.add(hash);
            }
        }
        return new Verification(lines.size(), broken, notAnchored, missing, true, beforeAnchor);
    }

    private static String hash(final String previous, final Map<String, Object> line) {
        final List<String> fields = new ArrayList<>();
        for (final String key : List.of("at", "kind", "project", "task", "detail")) {
            fields.add(text(line, key));
        }
        // Only when there is one: a line written before callers were named keeps the hash it was
        // written with, so the chain of an existing log still verifies. A caller is covered as the
        // rest is, so a line cannot lose it, or gain one, unseen.
        final String by = text(line, "by");
        final boolean numbered =
                line.containsKey(NUMBER) || line.containsKey(RUN) || line.containsKey(VALUES);
        // A numbered line covers its caller even where it has none, so what stands there is never
        // taken for a number, nor a number for a caller.
        if (numbered || !by.isEmpty()) {
            fields.add(by);
        }
        // Each by its name, and written as JSON, so a word is never taken for a number.
        for (final String key : List.of(NUMBER, RUN)) {
            if (line.containsKey(key)) {
                fields.add(key + "=" + Json.write(line.get(key)));
            }
        }
        if (line.get(VALUES) instanceof Map<?, ?> values && !values.isEmpty()) {
            final Map<String, @Nullable Object> byName = new TreeMap<>();
            values.forEach((name, value) -> byName.put(String.valueOf(name), value));
            byName.forEach(
                    (name, value) ->
                            fields.add(VALUES + "." + Json.write(name) + "=" + Json.write(value)));
        } else if (line.containsKey(VALUES)) {
            fields.add(VALUES + "=" + Json.write(line.get(VALUES)));
        }
        return HashChain.link(previous, fields);
    }

    private static @Nullable Instant instant(final String text) {
        try {
            return Instant.parse(text);
        } catch (java.time.format.DateTimeParseException ex) {
            return null;
        }
    }

    /**
     * A line as it is shown: every field there, and one without a hash and a kind said to be
     * unreadable, its other fields "" so that no date it claims keeps it from a listing.
     */
    private static Map<String, Object> shown(final Line read) {
        final Map<String, Object> line = read.fields();
        final Map<String, Object> shown = new LinkedHashMap<>();
        final boolean readable = word(line.get("hash")) && word(line.get("kind"));
        for (final String key :
                List.of("at", "kind", "project", "task", "detail", "hash", "previous")) {
            shown.put(key, readable ? text(line, key) : "kind".equals(key) ? UNREADABLE : "");
        }
        shown.put(NUMBER, Long.valueOf(read.number()));
        if (readable && word(line.get(RUN))) {
            shown.put(RUN, text(line, RUN));
        }
        if (readable && line.get(VALUES) instanceof Map<?, ?> values) {
            shown.put(VALUES, values);
        }
        return shown;
    }

    private List<Line> lines() throws IOException {
        return Files.isRegularFile(file)
                ? lines(Files.readString(file, StandardCharsets.UTF_8))
                : List.of();
    }

    private static List<Line> lines(final String text) {
        final List<Line> found = new ArrayList<>();
        long number = 0;
        for (final String line : text.lines().filter(each -> !each.isBlank()).toList()) {
            final Map<String, Object> fields = parsed(line);
            final Long written = number(fields);
            number = written == null ? number + 1 : written;
            found.add(new Line(fields, number));
        }
        return found;
    }

    private static Map<String, Object> parsed(final String line) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        try {
            if (Json.parseExact(line) instanceof Map<?, ?> map) {
                map.forEach((key, value) -> entry.put(String.valueOf(key), value));
            }
        } catch (RuntimeException ex) {
            // An unreadable line breaks the chain by being unreadable; saying so is the point.
        }
        return entry;
    }

    private static @Nullable Long number(final Map<String, Object> fields) {
        return fields.get(NUMBER) instanceof Long number && number > 0 ? number : null;
    }

    /**
     * Returns the log's last line, reading from its end no more than that line needs; the whole log
     * only where the line has no number of its own, whose place then counts.
     */
    private @Nullable Line last() throws IOException {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        final String line = lastText();
        if (line == null) {
            return null;
        }
        final Map<String, Object> fields = parsed(line);
        final Long number = number(fields);
        return number == null ? lines().getLast() : new Line(fields, number);
    }

    private @Nullable String lastText() throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            final long size = channel.size();
            for (long length = TAIL; ; length *= 2) {
                final long start = Math.max(0, size - length);
                final ByteBuffer tail = ByteBuffer.allocate(Math.toIntExact(size - start));
                while (tail.hasRemaining() && channel.read(tail, start + tail.position()) >= 0) {
                    // Reads on until the end.
                }
                tail.flip();
                // What stands before the first line end is the rest of a line that began earlier.
                while (start > 0 && tail.hasRemaining() && tail.get() != '\n') {
                    // Skipped.
                }
                final String last =
                        decoded(tail)
                                .lines()
                                .filter(each -> !each.isBlank())
                                .reduce((first, second) -> second)
                                .orElse(null);
                if (last != null || start == 0) {
                    return last;
                }
            }
        }
    }

    /** Refuses what is no UTF-8, as reading the whole log does. */
    private static String decoded(final ByteBuffer bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(bytes).toString();
    }

    private static boolean word(final @Nullable Object value) {
        return value instanceof String text && !text.isBlank();
    }

    private static String text(final Map<String, Object> line, final String key) {
        final Object value = line.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * The user's systemd journal: written through {@code logger --journald}, a line of fields on
     * standard input, read back with {@code journalctl --user}. The account can append to it and
     * read it, never rewrite it.
     */
    static final class Journal implements Anchor {

        /** The journal field that holds a line's hash. */
        static final String FIELD = "PORELO_EVENT_HASH";

        /**
         * The journal field that names the log a hash belongs to: a log elsewhere - a test's, a
         * second state directory - is another log, and its hashes are not this one's lost lines.
         */
        static final String LOG_FIELD = "PORELO_EVENT_LOG";

        /** How Porelo's event lines are named in the journal. */
        static final String IDENTIFIER = "porelo-events";

        private final CommandRunner runner;

        private final String log;

        Journal(final CommandRunner runner, final Path log) {
            this.runner = runner;
            this.log = log.toAbsolutePath().normalize().toString();
        }

        @Override
        public boolean send(final String hash, final String kind) {
            try {
                return runner.run(
                                Command.of("logger", "--journald")
                                        .withInput(
                                                "MESSAGE=porelo event "
                                                        + kind
                                                        + " "
                                                        + hash
                                                        + "\nSYSLOG_IDENTIFIER="
                                                        + IDENTIFIER
                                                        + "\n"
                                                        + FIELD
                                                        + "="
                                                        + hash
                                                        + "\n"
                                                        + LOG_FIELD
                                                        + "="
                                                        + log
                                                        + "\n"))
                        .successful();
            } catch (RuntimeException ex) {
                return false;
            }
        }

        @Override
        public @Nullable List<Anchored> anchored() {
            final CommandResult result;
            try {
                result =
                        runner.run(
                                Command.of(
                                        "journalctl",
                                        "--user",
                                        "--no-pager",
                                        "--output",
                                        "json",
                                        "--output-fields",
                                        FIELD,
                                        "SYSLOG_IDENTIFIER=" + IDENTIFIER,
                                        LOG_FIELD + "=" + log));
            } catch (RuntimeException ex) {
                return null;
            }
            if (!result.successful()) {
                return null;
            }
            final List<Anchored> hashes = new ArrayList<>();
            for (final String line : result.standardOutput().lines().toList()) {
                try {
                    if (Json.parse(line) instanceof Map<?, ?> entry
                            && entry.get(FIELD) instanceof String hash
                            && entry.get("__REALTIME_TIMESTAMP") instanceof String micros) {
                        final long value = Long.parseLong(micros);
                        hashes.add(
                                new Anchored(
                                        hash,
                                        Instant.ofEpochSecond(
                                                value / 1_000_000L,
                                                (value % 1_000_000L) * 1_000L)));
                    }
                } catch (RuntimeException ex) {
                    // A line journalctl printed that is not one entry carries no hash.
                }
            }
            return hashes;
        }
    }
}
