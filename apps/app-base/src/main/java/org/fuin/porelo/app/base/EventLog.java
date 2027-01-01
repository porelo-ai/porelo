package org.fuin.porelo.app.base;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.HashChain;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.LimitFactors;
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
 * <p><strong>A hash goes there twice</strong>, before its line is written and after it. A writer
 * can end between any two of these steps, so a line whose hash was only begun is one Porelo wrote,
 * and a line whose hash is not there at all is one it did not.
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

    /** A file a person took out of a task. */
    public static final String TAKE_OUT = "take-out";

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

    /** A view of a task's virtual screen was opened. */
    public static final String VIEW_OPENED = "view-opened";

    /**
     * A view of a task's virtual screen ended. Where its command was killed, or could not write
     * here, the line is written at the next opening.
     */
    public static final String VIEW_ENDED = "view-ended";

    /**
     * A hash the anchor holds, and when it was anchored.
     *
     * @param hash The hash.
     * @param at When the anchor took it.
     * @param previous The hash of the line before it for one taken before its line was written,
     *     {@code null} for one taken after.
     */
    public record Anchored(String hash, Instant at, @Nullable String previous) {

        /**
         * One taken after its line was written.
         *
         * @param hash The hash.
         * @param at When the anchor took it.
         */
        public Anchored(final String hash, final Instant at) {
            this(hash, at, null);
        }

        private boolean begun() {
            return previous != null;
        }
    }

    /** What anchors a line's hash where the account cannot rewrite it. */
    public interface Anchor {

        /**
         * Anchors a hash before its line is written. Never fails the event.
         *
         * @param hash The line's hash.
         * @param previous The hash of the line before it, or "" for the first.
         * @param kind The line's kind, for a person reading the journal.
         * @return Why it was not anchored, or {@code null} when it was.
         */
        @Nullable String begin(String hash, String previous, String kind);

        /**
         * Anchors a hash whose line is written. Never fails the event: a line neither this nor
         * {@link #begin} anchored is one the verification names.
         *
         * @param hash The line's hash.
         * @param kind The line's kind, for a person reading the journal.
         * @return Why it was not anchored, or {@code null} when it was.
         */
        @Nullable String send(String hash, String kind);

        /**
         * Returns every hash anchored so far, oldest first, with when each was anchored.
         *
         * @return The hashes, or {@code null} when the anchor cannot be read.
         */
        @Nullable List<Anchored> anchored();

        /**
         * Returns the same for an append, which waits no longer for it than for a hand-over.
         *
         * @return The hashes, or {@code null} when the anchor cannot be read that soon.
         */
        default @Nullable List<Anchored> anchoredSoon() {
            return anchored();
        }
    }

    /**
     * A hash that was anchored before its line and not after it.
     *
     * @param hash The hash.
     * @param at When it was anchored.
     * @param line The number of its line, or zero when no line has it.
     */
    public record Unfinished(String hash, Instant at, int line) {}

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
     * @param unfinished The hashes whose hand-over to the anchor was begun and not finished; none
     *     of them keeps the log from holding.
     */
    public record Verification(
            int lines,
            int firstBroken,
            List<Integer> notAnchored,
            List<String> missing,
            boolean anchorRead,
            int beforeAnchor,
            List<Unfinished> unfinished) {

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

    /** How often a check begins again on a log that was changed while the journal was read. */
    private static final int AGAIN = 3;

    /** How many bytes from the log's end are read first for its last line. */
    private static final long TAIL = 8192;

    /**
     * A line of the log.
     *
     * @param fields What it holds; empty for one that cannot be read.
     * @param number Its number, or for a line without one the number of the line before plus one.
     */
    private record Line(Map<String, Object> fields, long number) {}

    /**
     * The log as it is read.
     *
     * @param lines Its lines.
     * @param open Whether the last of them has no line end.
     */
    private record Read(List<Line> lines, boolean open) {

        /** Whether the last line broke off, so that it cannot be read. */
        private boolean torn() {
            return open && lines.getLast().fields().isEmpty();
        }
    }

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
                new Journal(context.runner(), context.paths().eventLog(), () -> limits(context)));
    }

    /** The account's limit factors; an event is recorded as by default where they do not read. */
    private static LimitFactors limits(final PoreloContext context) {
        try {
            return context.limits();
        } catch (RuntimeException ex) {
            return LimitFactors.DEFAULT;
        }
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
     * Appends an event a caller decided, with its values, and never fails the act it records: an
     * event that cannot be written is said on standard error and the act goes on.
     *
     * @param context The machine.
     * @param kind One of the constants here.
     * @param project The project, or "".
     * @param task The task's container, or "".
     * @param detail What happened, in words and values; never a secret.
     * @param by Who decided it.
     * @param values Whole numbers or words by name; empty for none.
     */
    public static void record(
            final PoreloContext context,
            final String kind,
            final String project,
            final String task,
            final String detail,
            final Caller by,
            final Map<String, Object> values) {
        try {
            final EventLog log = of(context);
            checked(values);
            log.append(kind, project, task, detail, by(by), "", values);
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
        checked(values);
        append(kind, project, task, detail, "", run, values);
    }

    private static void checked(final Map<String, Object> values) {
        values.forEach(
                (name, value) -> {
                    if (!name.matches("[A-Za-z][A-Za-z0-9]*")
                            || !(value instanceof String || value instanceof Long)) {
                        throw new IllegalArgumentException(
                                "an event's value is a whole number or a word: " + name);
                    }
                });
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
        // Anchored under the lock too, so a verification, which reads the log under it, never sees
        // a line whose hash is still on its way to the journal.
        FileLocks.holding(
                lock(),
                () -> {
                    appendHeld(kind, project, task, detail, by, run, values);
                    return Boolean.TRUE;
                });
    }

    private Path lock() {
        return file.resolveSibling(".events.lock");
    }

    private void appendHeld(
            final String kind,
            final String project,
            final String task,
            final String detail,
            final String by,
            final String run,
            final Map<String, Object> values)
            throws IOException {
        endLastLine();
        final Line last = Files.isRegularFile(file) ? last() : null;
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
        final String before = anchor.begin(hash, previous, kind);
        if (before != null) {
            notTaken(kind, "before", before);
        }
        Files.writeString(
                file,
                Json.write(line) + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        final String after = anchor.send(hash, kind);
        if (before == null && after != null) {
            notTaken(kind, "after", after);
        }
    }

    private static void notTaken(final String kind, final String when, final String why) {
        ProgramLog.line(
                "porelo: the user's journal did not take the hash of the event '"
                        + kind
                        + "' "
                        + when
                        + " its line was written: "
                        + why,
                "the user's journal did not take the hash of an event");
    }

    /**
     * Ends a last line whose writer did not, so the next line never goes on in the same one. Only a
     * line that broke off where the anchor knows of a write begun there is cut off; anything else
     * gets a line end and stays for the verification to judge.
     */
    private void endLastLine() throws IOException {
        if (!Files.isRegularFile(file)) {
            return;
        }
        // Another file a link leads to is read and appended to, never cut.
        final boolean link = Files.isSymbolicLink(file);
        try (FileChannel channel =
                link
                        ? FileChannel.open(file, StandardOpenOption.READ)
                        : FileChannel.open(
                                file,
                                StandardOpenOption.READ,
                                StandardOpenOption.WRITE,
                                LinkOption.NOFOLLOW_LINKS)) {
            final long size = channel.size();
            final long from = lineStart(channel, size);
            if (from == size) {
                return;
            }
            if (link) {
                Files.writeString(file, "\n", StandardOpenOption.APPEND);
                return;
            }
            // It can break off within a character, so it is not decoded strictly.
            final String rest =
                    StandardCharsets.UTF_8.decode(bytes(channel, from, size)).toString();
            final boolean broken = !rest.isBlank() && parsed(rest).isEmpty();
            final boolean begun = broken && begunBehind(last(channel, from));
            if (begun) {
                channel.truncate(from);
            } else {
                channel.write(ByteBuffer.wrap(new byte[] {'\n'}), size);
            }
            if (broken) {
                ProgramLog.line(
                        "porelo: the event log ended in "
                                + (size - from)
                                + " bytes that are no whole line; "
                                + (begun
                                        ? "the user's journal knows of a write begun there, so"
                                                + " they are cut off"
                                        : "the user's journal shows no write begun there, so they"
                                                + " stay"),
                        "the event log ended in a line that was not whole");
            }
        }
    }

    /** Whether the anchor knows of an unfinished write behind a line, or at the log's beginning. */
    private boolean begunBehind(final @Nullable Line last) {
        final String previous = last == null ? "" : hashOf(last.fields());
        if (last != null && previous.isEmpty()) {
            return false;
        }
        final List<Anchored> anchored = anchor.anchoredSoon();
        return anchored != null
                && unfinished(anchored).values().stream()
                        .anyMatch(each -> previous.equals(each.previous()));
    }

    /** Where the line that ends at a place begins, read backward no further than that. */
    private static long lineStart(final FileChannel channel, final long end) throws IOException {
        for (long to = end; to > 0; to = Math.max(0, to - TAIL)) {
            final long from = Math.max(0, to - TAIL);
            final ByteBuffer read = bytes(channel, from, to);
            for (int index = read.limit() - 1; index >= 0; index--) {
                if (read.get(index) == '\n') {
                    return from + index + 1;
                }
            }
        }
        return 0;
    }

    private static ByteBuffer bytes(final FileChannel channel, final long from, final long to)
            throws IOException {
        final ByteBuffer read = ByteBuffer.allocate(Math.toIntExact(to - from));
        while (read.hasRemaining() && channel.read(read, from + read.position()) >= 0) {
            // Reads on until the end.
        }
        return read.flip();
    }

    /** How many bytes from the beginning are lines with their line end. */
    private static int wholeLines(final byte[] bytes) {
        int end = bytes.length;
        while (end > 0 && bytes[end - 1] != '\n') {
            end--;
        }
        return end;
    }

    /** What stands behind the last line end, which can break off within a character. */
    private static String rest(final byte[] bytes, final int from) {
        return new String(bytes, from, bytes.length - from, StandardCharsets.UTF_8);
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
        for (final Line read : read(content()).lines()) {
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
        return lines(decoded(ByteBuffer.wrap(read, 0, wholeLines(read)))).stream()
                .filter(line -> line.number() > number)
                .map(EventLog::shown)
                .toList();
    }

    /**
     * Checks the chain, and every line against the anchor. A line written while the anchor is read
     * is checked by the chain alone: the anchor may have been read before its hash was there.
     *
     * @return What was found.
     * @throws IOException If the log cannot be read, or was changed other than by new lines each
     *     time it was checked.
     */
    public Verification verify() throws IOException {
        for (int again = 0; again <= AGAIN; again++) {
            final byte[] before = FileLocks.holding(lock(), this::content);
            // Without the lock, or every event waits for as long as the journal takes.
            final List<Anchored> anchored = anchor.anchored();
            final Read known = read(before);
            if (anchored == null) {
                return verified(known, known.lines().size(), null);
            }
            final byte[] after = FileLocks.holding(lock(), this::content);
            if (Arrays.equals(before, after)) {
                return verified(known, known.lines().size(), anchored);
            }
            // A line that broke off is cut by the next write, or broke off after the journal was
            // read: only a log read anew tells that from a line somebody changed.
            final Read now = read(after);
            if (startsWith(after, before) && !known.torn() && !now.torn()) {
                return verified(now, known.lines().size(), anchored);
            }
        }
        throw new IOException(
                "the event log was changed while it was checked, "
                        + (AGAIN + 1)
                        + " times in a row and not by new lines alone");
    }

    private static boolean startsWith(final byte[] bytes, final byte[] start) {
        return bytes.length >= start.length
                && Arrays.equals(bytes, 0, start.length, start, 0, start.length);
    }

    /**
     * Checks a log that was read against an anchor that was read.
     *
     * @param read The log.
     * @param known How many of its lines were there before the anchor was read; the anchor may lack
     *     the hash of a later one.
     * @param anchored What the anchor holds, or {@code null} when it could not be read.
     */
    private static Verification verified(
            final Read read, final int known, final @Nullable List<Anchored> anchored) {
        final List<Map<String, Object>> lines =
                writtenLines(read, anchored == null ? List.of() : anchored);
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
        if (anchored == null) {
            return new Verification(
                    lines.size(), broken, List.of(), List.of(), false, 0, List.of());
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
        for (int number = 1; number <= Math.min(known, lines.size()); number++) {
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
        final List<String> hashes = lines.stream().map(EventLog::hashOf).toList();
        final Set<String> followed = followed(lines, anchored);
        final Map<String, Anchored> open = unfinished(anchored);
        final List<String> missing = new ArrayList<>();
        final List<Unfinished> unfinished = new ArrayList<>();
        for (final Anchored each : anchored) {
            final String before = each.previous();
            // It stood in the log when the write behind it began, though its own entry may be gone.
            if (before != null
                    && !before.isEmpty()
                    && !inAnchor.contains(before)
                    && !held.contains(before)
                    && !missing.contains(before)) {
                missing.add(before);
            }
        }
        for (final String hash : inAnchor) {
            final Anchored begun = open.get(hash);
            if (!held.contains(hash) && (begun == null || followed.contains(hash))) {
                missing.add(hash);
            } else if (begun != null) {
                final int line = hashes.indexOf(hash) + 1;
                // A later line's hand-over may have been finished once the anchor was read.
                if (line <= known) {
                    unfinished.add(new Unfinished(hash, begun.at(), line));
                }
            }
        }
        return new Verification(
                lines.size(), broken, notAnchored, missing, true, beforeAnchor, unfinished);
    }

    /**
     * The log's lines, without a last one that broke off where the anchor knows of a write that was
     * begun right behind the line before it.
     */
    private static List<Map<String, Object>> writtenLines(
            final Read read, final List<Anchored> anchored) {
        final List<Map<String, Object>> lines = read.lines().stream().map(Line::fields).toList();
        if (!read.torn()) {
            return lines;
        }
        final List<Map<String, Object>> whole = lines.subList(0, lines.size() - 1);
        final String last = whole.isEmpty() ? "" : hashOf(whole.getLast());
        final Set<String> held = new LinkedHashSet<>(whole.stream().map(EventLog::hashOf).toList());
        final boolean begun =
                unfinished(anchored).values().stream()
                        .anyMatch(
                                each ->
                                        !held.contains(each.hash())
                                                && last.equals(each.previous()));
        return begun ? whole : lines;
    }

    /** The hashes anchored before their line alone, each as it was first. */
    private static Map<String, Anchored> unfinished(final List<Anchored> anchored) {
        final Map<String, Anchored> open = new LinkedHashMap<>();
        anchored.stream()
                .filter(Anchored::begun)
                .forEach(each -> open.putIfAbsent(each.hash(), each));
        anchored.stream().filter(each -> !each.begun()).forEach(each -> open.remove(each.hash()));
        return open;
    }

    /** The hashes something went on from: each of them stood in the log. */
    private static Set<String> followed(
            final List<Map<String, Object>> lines, final List<Anchored> anchored) {
        final Set<String> followed = new LinkedHashSet<>();
        lines.forEach(line -> followed.add(text(line, "previous")));
        for (final Anchored each : anchored) {
            if (each.previous() != null) {
                followed.add(each.previous());
            }
        }
        return followed;
    }

    private static String hashOf(final Map<String, Object> line) {
        return text(line, "hash");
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

    /** The log's bytes, none where there is no log. */
    private byte[] content() throws IOException {
        return Files.isRegularFile(file) ? Files.readAllBytes(file) : new byte[0];
    }

    private static Read read(final byte[] bytes) {
        final int whole = wholeLines(bytes);
        final String rest = rest(bytes, whole);
        return new Read(lines(decoded(ByteBuffer.wrap(bytes, 0, whole)) + rest), !rest.isBlank());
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

    /** Returns the log's last line. */
    private @Nullable Line last() throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            return last(channel, channel.size());
        }
    }

    /**
     * Returns the last line ahead of a place, reading backward from there no further than to a line
     * that has a number, from which the ones behind it count.
     */
    private static @Nullable Line last(final FileChannel channel, final long end)
            throws IOException {
        for (long length = TAIL; ; length *= 2) {
            final long start = Math.max(0, end - length);
            final ByteBuffer tail = bytes(channel, start, end);
            // What stands before the first line end is the rest of a line that began earlier.
            while (start > 0 && tail.hasRemaining() && tail.get() != '\n') {
                // Skipped.
            }
            final List<Line> lines = lines(decoded(tail));
            if (start == 0 || lines.stream().anyMatch(line -> number(line.fields()) != null)) {
                return lines.isEmpty() ? null : lines.getLast();
            }
        }
    }

    /** Decodes lines; one that is no UTF-8 becomes one that cannot be read. */
    private static String decoded(final ByteBuffer bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(bytes.duplicate()).toString();
        } catch (CharacterCodingException ex) {
            final StringBuilder lines = new StringBuilder();
            final ByteBuffer line = bytes.duplicate();
            for (int index = bytes.position(); index < bytes.limit(); index++) {
                if (bytes.get(index) == '\n' || index == bytes.limit() - 1) {
                    line.limit(index + 1);
                    try {
                        lines.append(StandardCharsets.UTF_8.newDecoder().decode(line.slice()));
                    } catch (CharacterCodingException unreadable) {
                        lines.append("\uFFFD\n");
                    }
                    line.position(index + 1);
                }
            }
            return lines.toString();
        }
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

        /** The journal field that holds the hash of a line that is written. */
        static final String FIELD = "PORELO_EVENT_HASH";

        /** The journal field that holds the hash of a line that is written next. */
        static final String BEGUN_FIELD = "PORELO_EVENT_BEGUN";

        /** The journal field that holds the hash before such a one, empty for the first. */
        static final String PREVIOUS_FIELD = "PORELO_EVENT_PREVIOUS";

        /**
         * The journal field that names the log a hash belongs to: a log elsewhere - a test's, a
         * second state directory - is another log, and its hashes are not this one's lost lines.
         */
        static final String LOG_FIELD = "PORELO_EVENT_LOG";

        /** How Porelo's event lines are named in the journal. */
        static final String IDENTIFIER = "porelo-events";

        /** How long an event waits for the journal at once; a stop of everything waits too. */
        private static final Duration HAND_OVER = Duration.ofSeconds(5);

        private final CommandRunner runner;

        private final Supplier<LimitFactors> limits;

        private final String log;

        Journal(final CommandRunner runner, final Path log, final Supplier<LimitFactors> limits) {
            this.runner = runner;
            this.limits = limits;
            this.log = log.toAbsolutePath().normalize().toString();
        }

        @Override
        public @Nullable String begin(final String hash, final String previous, final String kind) {
            return handedOver(
                    kind + " begun " + hash,
                    BEGUN_FIELD + "=" + hash + "\n" + PREVIOUS_FIELD + "=" + previous);
        }

        @Override
        public @Nullable String send(final String hash, final String kind) {
            return handedOver(kind + " " + hash, FIELD + "=" + hash);
        }

        private @Nullable String handedOver(final String message, final String fields) {
            final CommandResult result;
            try {
                result =
                        runner.run(
                                Command.of("logger", "--journald")
                                        .withInput(
                                                "MESSAGE=porelo event "
                                                        + message
                                                        + "\nSYSLOG_IDENTIFIER="
                                                        + IDENTIFIER
                                                        + "\n"
                                                        + fields
                                                        + "\n"
                                                        + LOG_FIELD
                                                        + "="
                                                        + log
                                                        + "\n")
                                        .withTimeout(limits.get().machines(HAND_OVER)));
            } catch (RuntimeException ex) {
                return String.valueOf(ex.getMessage());
            }
            return result.successful()
                    ? null
                    : "logger ended with "
                            + result.exitCode()
                            + ": "
                            + result.standardError().strip().replace('\n', ' ');
        }

        @Override
        public @Nullable List<Anchored> anchored() {
            return read(null);
        }

        @Override
        public @Nullable List<Anchored> anchoredSoon() {
            return read(limits.get().machines(HAND_OVER));
        }

        private @Nullable List<Anchored> read(final @Nullable Duration limit) {
            final Command journalctl =
                    Command.of(
                            "journalctl",
                            "--user",
                            "--no-pager",
                            "--output",
                            "json",
                            "--output-fields",
                            String.join(",", FIELD, BEGUN_FIELD, PREVIOUS_FIELD),
                            "SYSLOG_IDENTIFIER=" + IDENTIFIER,
                            LOG_FIELD + "=" + log);
            final CommandResult result;
            try {
                result = runner.run(limit == null ? journalctl : journalctl.withTimeout(limit));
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
                            && entry.get("__REALTIME_TIMESTAMP") instanceof String micros) {
                        final long value = Long.parseLong(micros);
                        final Instant at =
                                Instant.ofEpochSecond(
                                        value / 1_000_000L, (value % 1_000_000L) * 1_000L);
                        if (entry.get(FIELD) instanceof String hash) {
                            hashes.add(new Anchored(hash, at));
                        } else if (entry.get(BEGUN_FIELD) instanceof String hash
                                && entry.get(PREVIOUS_FIELD) instanceof String previous) {
                            hashes.add(new Anchored(hash, at, previous));
                        }
                    }
                } catch (RuntimeException ex) {
                    // A line journalctl printed that is not one entry carries no hash.
                }
            }
            return hashes;
        }
    }
}
