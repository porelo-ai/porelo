package org.fuin.porelo.app.model;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.app.taskstate.ReviewText;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.runtime.Containerfile;
import org.fuin.porelo.wire.BuildFields;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Files handed to a running task: taken in parts, placed whole in {@code /porelo/files}, and
 * written down.
 *
 * <p><strong>Inbound only.</strong> Nothing here takes a file out of a task: content leaving a task
 * is what the gate is for, and a copy out would put bytes the agent controls on the host.
 *
 * <p><strong>Complete or not at all.</strong> A file arrives on the host in parts, under a name of
 * its own in the runtime directory, and goes into the container only once its size and its sha256
 * are what the caller said. There it is written into {@code /porelo/.incoming}, which the agent
 * cannot look into, and renamed into {@code /porelo/files} on the same filesystem - so an agent
 * that looks at any moment sees the whole file or none of it.
 *
 * <p><strong>Root's, read-only to the agent.</strong> Placed as root, mode 0644, in a directory the
 * agent cannot write: the agent reads what it was given and cannot change or remove it; taking it
 * back is a person's act.
 *
 * <p><strong>Written down, never kept.</strong> Every hand-in, replacement and removal is a line in
 * the state directory - who, when, which run, the name, the size and the sha256 - and the record
 * outlives the task, as the clearance journal does. The content is not in it: a handed-in file is
 * often the very thing that is deliberately not in git. And it records what this did, not what
 * reached the container: a {@code podman cp} by hand is not in it.
 *
 * <p><strong>A fetched file is the lesser one.</strong> What a task's own porelo-mcp fetched comes
 * in by {@link #fetchedPart} with the address it was fetched from, which is kept and shown and
 * never followed. It never takes the place of a file a person or Porelo handed in, and its parts
 * wait apart from a person's.
 */
public final class HandIns {

    /** Who handed a file in, when it was Porelo itself rather than a person. */
    public static final String PORELO = "porelo";

    /** The file in a task's state that holds its hand-in limit, set when the task starts. */
    public static final String LIMIT_FILE = TaskRunner.HAND_IN_LIMIT_FILE;

    /** How long a hand-in nobody continues is kept before its parts are dropped. */
    static final Duration ABANDONED = Duration.ofMinutes(10);

    /** An event of the record. */
    public static final String GIVEN = "given";

    /** An event of the record: a file of that name was there and is replaced. */
    public static final String REPLACED = "replaced";

    /** An event of the record. */
    public static final String TAKEN_BACK = "taken back";

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    /** What a waiting part's bytes are called, after its file. */
    private static final String PART_SUFFIX = ".part";

    /** What is kept of what a waiting file said it is. */
    private static final String META_SUFFIX = ".json";

    /** The folder a task's fetched file waits in, apart from a person's. */
    private static final String FETCHED = "fetched";

    /**
     * One lock per task for a person's parts and one for its fetched ones, so two calls never
     * interleave theirs.
     */
    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();

    private final java.util.function.Supplier<TaskPaths> paths;

    private final java.util.function.Supplier<Runner> runner;

    private final Clock clock;

    /**
     * Runs a command as the task container's root, feeding it a file on standard input when one is
     * given.
     */
    @FunctionalInterface
    public interface Runner {

        /**
         * Runs it.
         *
         * @param container The task.
         * @param command The command in its container.
         * @param stdin A file to feed it, or {@code null}.
         * @return Its exit code.
         * @throws IOException When it cannot be started.
         */
        int run(String container, List<String> command, @Nullable Path stdin) throws IOException;
    }

    /**
     * One handed-in file, as the record holds it.
     *
     * @param name As it appears in {@code /porelo/files}.
     * @param bytes Its size.
     * @param sha256 Its content's hash, hex.
     * @param at When it was complete in the task, UTC.
     * @param by Who handed it in: an account, or {@link #PORELO}.
     * @param run The container id of the task it went to.
     * @param from The address a fetched file came from, as the task's porelo-mcp said it; {@code
     *     null} for a file a person or Porelo handed in.
     */
    public record HandedFile(
            String name,
            long bytes,
            String sha256,
            String at,
            String by,
            String run,
            @Nullable String from) {

        /**
         * Returns it as the daemon sends it.
         *
         * @return Its fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("bytes", bytes);
            map.put("sha256", sha256);
            map.put("at", at);
            map.put("by", by);
            map.put("run", run);
            if (from != null) {
                map.put("from", from);
            }
            return map;
        }
    }

    /**
     * One line of the record.
     *
     * @param event {@link #GIVEN}, {@link #REPLACED} or {@link #TAKEN_BACK}.
     * @param file The file.
     */
    public record Entry(String event, HandedFile file) {

        /**
         * Returns it as the daemon sends it.
         *
         * @return Its fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("event", event);
            map.put("file", file.asMap());
            return map;
        }
    }

    /**
     * A file Porelo delivered into a task, as a review matches it: its record and the ids git gives
     * its content.
     *
     * @param file The hand-in.
     * @param blobs The blob id by object format, {@code sha1} and {@code sha256}; empty for a line
     *     written before they were recorded.
     */
    public record Delivered(HandedFile file, Map<String, String> blobs) {}

    /**
     * What a task says about its hand-ins.
     *
     * @param run The container id, or "" when none is recorded.
     * @param limit The bytes one file may have.
     * @param files What is in {@code /porelo/files} now, by this run.
     */
    public record Summary(String run, long limit, List<HandedFile> files) {

        /**
         * Returns the summary of a task nothing is known about.
         *
         * @return No run, the default limit, no files.
         */
        public static Summary none() {
            return new Summary("", org.fuin.porelo.core.project.Limits.DEFAULT_HAND_IN, List.of());
        }
    }

    /**
     * How far a hand-in has come.
     *
     * @param received Bytes the daemon holds for it.
     * @param file The file, once the last part made it complete and it is in the task; {@code null}
     *     before.
     */
    public record Progress(long received, @Nullable HandedFile file) {}

    /** A hand-in refused, as a named answer: the daemon sends it as the error of that name. */
    public static final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /** The error's name in the interface. */
        private final String error;

        /** Its parameters. */
        private final transient Map<String, Object> parameters;

        Refused(final String error, final Map<String, Object> parameters, final String message) {
            super(message);
            this.error = error;
            this.parameters = Map.copyOf(parameters);
        }

        /**
         * Returns the error's name.
         *
         * @return Such as {@code FileTooLarge}.
         */
        public String error() {
            return error;
        }

        /**
         * Returns its parameters.
         *
         * @return Name to value.
         */
        public Map<String, Object> parameters() {
            return parameters;
        }
    }

    /**
     * Constructor.
     *
     * @param paths Where a task's state and the record are.
     * @param runner Runs the commands that place a file, as the container's root.
     * @param clock The time a record line carries.
     */
    public HandIns(final TaskPaths paths, final Runner runner, final Clock clock) {
        this(new Parts(() -> paths, () -> runner, clock, (container, detail) -> {}));
    }

    /** The state paths, file commands and event writer used by hand-ins. */
    public record Parts(
            java.util.function.Supplier<TaskPaths> paths,
            java.util.function.Supplier<Runner> runner,
            Clock clock,
            java.util.function.BiConsumer<String, String> events) {

        /** Requires each dependency at the composition boundary without reading it. */
        public Parts {
            java.util.Objects.requireNonNull(paths, "paths");
            java.util.Objects.requireNonNull(runner, "runner");
            java.util.Objects.requireNonNull(clock, "clock");
            java.util.Objects.requireNonNull(events, "events");
        }

        /** Composes hand-ins with the account's event log. */
        public static Parts of(final PoreloContext context) {
            return new Parts(
                    () -> context.paths().tasks(),
                    () -> rooted(context.commands()),
                    Clock.systemUTC(),
                    (container, detail) ->
                            EventLog.record(context, EventLog.HAND_IN, "", container, detail));
        }
    }

    /** Creates hand-ins from explicit dependencies. */
    public HandIns(final Parts parts) {
        this.paths = parts.paths();
        this.runner = parts.runner();
        this.clock = parts.clock();
        this.events = parts.events();
    }

    /**
     * Returns the ordinary one: commands run as processes, the time the system's.
     *
     * @param context The machine.
     * @return Hand-ins for it.
     */
    public static HandIns of(final PoreloContext context) {
        return new HandIns(Parts.of(context));
    }

    /** Records the file's hash in the account's event log when composed with one. */
    private final java.util.function.BiConsumer<String, String> events;

    /**
     * Takes one part of a file a person hands to a running task.
     *
     * @param container The task.
     * @param name The file's name in {@code /porelo/files}.
     * @param bytes The whole file's size.
     * @param sha256 The whole file's hash, hex.
     * @param offset Where this part starts.
     * @param part The part.
     * @param by Who hands it in.
     * @return How far it has come, and the file once it is in the task.
     * @throws Refused When the name, the size, the order or the content is not what it has to be.
     * @throws IOException When the part cannot be kept or the file cannot be placed.
     */
    public Progress part(
            final String container,
            final String name,
            final long bytes,
            final String sha256,
            final long offset,
            final byte[] part,
            final String by)
            throws IOException {
        checkName(name);
        checkWhole(container, name, bytes, sha256);
        synchronized (LOCKS.computeIfAbsent(container, any -> new Object())) {
            final Path staging = staging(container);
            sweep(staging);
            return take(
                    container,
                    new Arriving(name, bytes, sha256, by, null),
                    new Slot(
                            staging.resolve(name + PART_SUFFIX),
                            staging.resolve(name + META_SUFFIX)),
                    offset,
                    part);
        }
    }

    /**
     * Takes one part of a file a task's own porelo-mcp fetched, for that task. One such file is on
     * its way per task at a time, so that parts nobody finishes cannot fill the runtime directory.
     *
     * @param container The task.
     * @param name The file's name in {@code /porelo/files}.
     * @param bytes The whole file's size.
     * @param sha256 The whole file's hash, hex.
     * @param offset Where this part starts.
     * @param part The part.
     * @param by The account the call came from.
     * @param from The address it was fetched from, as porelo-mcp says it.
     * @return How far it has come, and the file once it is in the task.
     * @throws Refused When the name, the address, the size, the order or the content is not what it
     *     has to be, another fetched file is on its way, or a person's or Porelo's file has the
     *     name.
     * @throws IOException When the part cannot be kept or the file cannot be placed.
     */
    public Progress fetchedPart(
            final String container,
            final String name,
            final long bytes,
            final String sha256,
            final long offset,
            final byte[] part,
            final String by,
            final String from)
            throws IOException {
        checkName(name);
        if (name.codePoints().anyMatch(HandIns::misleads)) {
            throw invalid("name");
        }
        if (!fetchedFrom(from)) {
            throw invalid("from");
        }
        checkWhole(container, name, bytes, sha256);
        // A folder of its own: no name reaches a person's parts, whose files all have a suffix.
        final Path staging = staging(container).resolve(FETCHED);
        synchronized (LOCKS.computeIfAbsent(container + "/" + FETCHED, any -> new Object())) {
            sweep(staging);
            return take(
                    container,
                    new Arriving(name, bytes, sha256, by, from),
                    new Slot(
                            staging.resolve(FETCHED + PART_SUFFIX),
                            staging.resolve(FETCHED + META_SUFFIX)),
                    offset,
                    part);
        }
    }

    /**
     * Tells whether an address may be kept as the one a file was fetched from: {@code https}, with
     * a host, printable, without a user, a query or a fragment, where a credential would stand.
     *
     * @param from The address.
     * @return Whether it may.
     */
    public static boolean fetchedFrom(final String from) {
        if (BuildFields.page(from) == null) {
            return false;
        }
        final URI address = URI.create(from);
        return address.getRawQuery() == null && address.getRawFragment() == null;
    }

    /**
     * Whether a character shows a name as another one: a format character, a line or paragraph
     * separator, or half a surrogate pair, which a command's argument turns into a question mark.
     */
    private static boolean misleads(final int point) {
        return switch (Character.getType(point)) {
            case Character.FORMAT,
                    Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR,
                    Character.SURROGATE ->
                    true;
            default -> false;
        };
    }

    private static Refused invalid(final String parameter) {
        return new Refused(
                "InvalidParameter", Map.of("parameter", parameter), parameter + " is refused");
    }

    /** Refuses a hash that is none and a size the task does not take. */
    private void checkWhole(
            final String container, final String name, final long bytes, final String sha256) {
        if (!SHA256.matcher(sha256).matches()) {
            throw nameRefused(name, "sha256 must be 64 lower-case hex digits");
        }
        final long limit = limit(container);
        if (bytes < 0 || bytes > limit) {
            throw new Refused(
                    "FileTooLarge",
                    Map.of("bytes", bytes, "limit", limit),
                    name + " has " + bytes + " bytes; this task takes at most " + limit);
        }
    }

    /**
     * A file on its way in, as every part of it says again.
     *
     * @param name Its name in {@code /porelo/files}.
     * @param bytes Its size.
     * @param sha256 Its hash.
     * @param by Who hands it in.
     * @param from The address it was fetched from, or {@code null}.
     */
    private record Arriving(
            String name, long bytes, String sha256, String by, @Nullable String from) {

        /** What its later parts are compared with. */
        Map<String, Object> meta() {
            final Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("name", name);
            meta.put("bytes", bytes);
            meta.put("sha256", sha256);
            if (from != null) {
                meta.put("from", from);
            }
            return meta;
        }

        /** Whether the unfinished file is this one. */
        boolean continues(final Map<?, ?> was) {
            return name.equals(was.get("name"))
                    && sha256.equals(was.get("sha256"))
                    && was.get("bytes") instanceof Number size
                    && size.longValue() == bytes
                    && java.util.Objects.equals(from, was.get("from"));
        }
    }

    /**
     * Where an unfinished file waits.
     *
     * @param data Its bytes so far.
     * @param meta What it said it is, there only once its data is.
     */
    private record Slot(Path data, Path meta) {}

    /** Takes a part into its slot, under the slot's lock, and places the file once it is whole. */
    private Progress take(
            final String container,
            final Arriving file,
            final Slot slot,
            final long offset,
            final byte[] part)
            throws IOException {
        final String name = file.name();
        final long bytes = file.bytes();
        final String sha256 = file.sha256();
        final Path data = slot.data();
        final Path meta = slot.meta();
        // One without the other is what a crash left of an unfinished file: nothing is here.
        if (Files.isRegularFile(meta) && Files.isRegularFile(data)) {
            final Map<?, ?> was =
                    (Map<?, ?>) Json.parse(Files.readString(meta, StandardCharsets.UTF_8));
            final long received = Files.size(data);
            if (was == null || !file.continues(was)) {
                final String other =
                        was != null && was.get("name") instanceof String unfinished
                                ? unfinished
                                : name;
                throw new Refused(
                        "HandInInProgress",
                        Map.of(
                                "name",
                                other,
                                "received",
                                received,
                                "bytes",
                                was == null ? 0L : number(was.get("bytes"))),
                        "a different file named " + other + " is being handed in");
            }
            if (offset != received) {
                throw new Refused(
                        "PartOutOfOrder",
                        Map.of("name", name, "received", received),
                        "the part starts at "
                                + offset
                                + "; "
                                + received
                                + " bytes of "
                                + name
                                + " are here");
            }
        } else {
            if (offset != 0) {
                throw new Refused(
                        "PartOutOfOrder",
                        Map.of("name", name, "received", 0L),
                        "the part starts at " + offset + "; nothing of " + name + " is here");
            }
            if (file.from() != null) {
                // Asked again before it is placed: here it only spares the caller the other parts.
                underItsLock(
                        container,
                        () -> {
                            checkReplaceable(container, name);
                            return name;
                        });
            }
            Directories.create(
                    data.getParent(),
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
            // What an older file said goes first: it must never speak for these bytes.
            Files.deleteIfExists(meta);
            Files.write(data, new byte[0]);
            Files.writeString(meta, Json.write(file.meta()), StandardCharsets.UTF_8);
        }
        final long received = Files.size(data) + part.length;
        if (received > bytes) {
            drop(data, meta);
            throw new Refused(
                    "FileDiffers",
                    Map.of("expected", sha256, "actual", "more than " + bytes + " bytes"),
                    name + " is longer than the " + bytes + " bytes it said");
        }
        Files.write(data, part, StandardOpenOption.APPEND);
        if (received < bytes) {
            return new Progress(received, null);
        }
        final Digests digests = digestsOf(data, bytes);
        final String actual = digests.sha256();
        if (!actual.equals(sha256)) {
            drop(data, meta);
            throw new Refused(
                    "FileDiffers",
                    Map.of("expected", sha256, "actual", actual),
                    name + " does not hash to what was said");
        }
        try {
            return new Progress(received, place(container, file, data, digests.blobs()));
        } finally {
            drop(data, meta);
        }
    }

    /**
     * Hands a whole file to a running task at once: what the command line on this machine does.
     *
     * @param container The task.
     * @param name Its name in {@code /porelo/files}.
     * @param source The file.
     * @param by Who hands it in.
     * @return The file, in the task.
     * @throws Refused When the name or the size is refused.
     * @throws IOException When the file cannot be read or placed.
     */
    public HandedFile give(
            final String container, final String name, final Path source, final String by)
            throws IOException {
        checkName(name);
        final long bytes = Files.size(source);
        final long limit = limit(container);
        if (bytes > limit) {
            throw new Refused(
                    "FileTooLarge",
                    Map.of("bytes", bytes, "limit", limit),
                    name + " has " + bytes + " bytes; this task takes at most " + limit);
        }
        // Hashed in one read: the ids a review matches by are of the bytes that were hashed.
        final Digests digests = digestsOf(source, bytes);
        return place(
                container,
                new Arriving(name, bytes, digests.sha256(), by, null),
                source,
                digests.blobs());
    }

    /**
     * Takes a handed-in file out of the task again.
     *
     * @param container The task.
     * @param name Its name in {@code /porelo/files}.
     * @param by Who takes it back.
     * @return The file as it was.
     * @throws Refused When the task holds no such file.
     * @throws IOException When it cannot be removed.
     */
    public HandedFile takeBack(final String container, final String name, final String by)
            throws IOException {
        return underItsLock(
                container,
                () -> {
                    final HandedFile file =
                            summary(container).files().stream()
                                    .filter(each -> each.name().equals(name))
                                    .findFirst()
                                    .orElseThrow(
                                            () ->
                                                    new Refused(
                                                            "NoSuchFile",
                                                            Map.of("task", container, "name", name),
                                                            container
                                                                    + " holds no file "
                                                                    + name
                                                                    + " that was handed in"));
                    run(
                            container,
                            List.of("rm", "-f", Containerfile.HAND_IN_FILES + "/" + name),
                            null,
                            "Could not remove " + name + " from " + container);
                    final HandedFile taken =
                            new HandedFile(
                                    name,
                                    file.bytes(),
                                    file.sha256(),
                                    now(),
                                    by,
                                    file.run(),
                                    file.from());
                    append(container, TAKEN_BACK, taken);
                    return taken;
                });
    }

    /**
     * Returns every hand-in, replacement and removal for a task name, oldest first: of every run
     * that had it.
     *
     * @param container The task's name.
     * @return The record, empty when nothing was handed in.
     * @throws IOException When it cannot be read.
     */
    public List<Entry> record(final String container) throws IOException {
        final Path file = recordOf(container);
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        final List<Entry> entries = new ArrayList<>();
        for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank() && Json.parse(line) instanceof Map<?, ?> map) {
                entries.add(new Entry(String.valueOf(map.get("event")), fileOf(map)));
            }
        }
        return entries;
    }

    /**
     * Forgets a task name's record, as clearing its project does, so a later task of the name lists
     * nothing of it; the event log keeps each hand-in.
     *
     * @param container The task's name.
     * @return Whether there was a record.
     * @throws IOException When it cannot be deleted.
     */
    public boolean forget(final String container) throws IOException {
        return Files.deleteIfExists(recordOf(container));
    }

    /**
     * Deletes the folder in which a removed task's parts waited, with what is still in it: left
     * there, it alone keeps the task's name taken. A link in its place goes itself, never what it
     * points to.
     *
     * @param container The task's name.
     * @throws IOException When it cannot be deleted.
     */
    public void dropParts(final String container) throws IOException {
        final Path staging = staging(container);
        if (!Files.isDirectory(stagings(container), LinkOption.NOFOLLOW_LINKS)
                || !Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (var tree = Files.walk(staging)) {
            for (final Path path : tree.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    /**
     * Tells whether a task name has a record.
     *
     * @param container The task's name.
     * @return Whether one is kept.
     */
    public boolean recorded(final String container) {
        return Files.exists(recordOf(container), java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Returns every file handed into a task, of every run, oldest first: taken back or not, what
     * the agent saw may be in its work.
     *
     * @param container The task's name.
     * @return The deliveries, empty when nothing was handed in or the record cannot be read.
     */
    public List<Delivered> delivered(final String container) {
        return deliveredInto(container);
    }

    /**
     * Returns what was handed into the task a push in a project's gate came from: a push's name is
     * its task's, and a rescued one's is that with {@link GitGate#RESCUED} after it.
     *
     * @param project The project's name.
     * @param push The push's name, as the gate holds it.
     * @return The deliveries, oldest first.
     */
    public List<Delivered> deliveredForPush(final String project, final String push) {
        final String container = ReviewText.container(paths.get().paths(), project, push);
        return container == null ? List.of() : delivered(container);
    }

    /** The file a line of the record names. */
    private static HandedFile fileOf(final Map<?, ?> line) {
        return new HandedFile(
                String.valueOf(line.get("name")),
                number(line.get("bytes")),
                String.valueOf(line.get("sha256")),
                String.valueOf(line.get("at")),
                String.valueOf(line.get("by")),
                String.valueOf(line.get("run")),
                line.get("from") instanceof String from ? from : null);
    }

    /** One line of a record, or {@code null} where it does not read: the rest still does. */
    private static @Nullable Map<?, ?> entryOf(final String line) {
        if (line.isBlank()) {
            return null;
        }
        try {
            return Json.parse(line) instanceof Map<?, ?> map ? map : null;
        } catch (final RuntimeException ex) {
            return null;
        }
    }

    private List<Delivered> deliveredInto(final String container) {
        final Path file = recordOf(container);
        final List<Delivered> delivered = new ArrayList<>();
        try {
            if (!Files.isRegularFile(file)) {
                return delivered;
            }
            for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                final Map<?, ?> map = entryOf(line);
                if (map == null) {
                    continue;
                }
                final String event = String.valueOf(map.get("event"));
                // An empty file's content is in every push that holds an empty file: it names
                // nothing.
                if ((!GIVEN.equals(event) && !REPLACED.equals(event))
                        || number(map.get("bytes")) == 0) {
                    continue;
                }
                final Map<String, String> blobs = new LinkedHashMap<>();
                if (map.get("blobs") instanceof Map<?, ?> ids) {
                    ids.forEach(
                            (format, id) -> blobs.put(String.valueOf(format), String.valueOf(id)));
                }
                delivered.add(new Delivered(fileOf(map), blobs));
            }
        } catch (IOException | RuntimeException ex) {
            // An unreadable record names no origin; the review it is read for still answers.
            return List.of();
        }
        return delivered;
    }

    /**
     * Returns what a task says about its hand-ins: its run, its limit and what it holds now.
     *
     * @param container The task.
     * @return The summary; {@link Summary#none()}'s values where nothing is recorded.
     */
    public Summary summary(final String container) {
        final String run = run(container);
        final Map<String, HandedFile> held = new LinkedHashMap<>();
        try {
            for (final Entry entry : record(container)) {
                if (!entry.file().run().equals(run)) {
                    continue;
                }
                if (TAKEN_BACK.equals(entry.event())) {
                    held.remove(entry.file().name());
                } else {
                    held.put(entry.file().name(), entry.file());
                }
            }
        } catch (IOException | RuntimeException ex) {
            // An unreadable record says nothing is held rather than failing the listing it is a
            // part of.
            held.clear();
        }
        return new Summary(run, limit(container), List.copyOf(held.values()));
    }

    /**
     * Returns the reason a name cannot be a handed-in file's, or nothing when it can.
     *
     * @param name A name somebody chose.
     * @throws Refused When it cannot be one.
     */
    static void checkName(final String name) {
        final String reason;
        if (name.isEmpty()) {
            reason = "it is empty";
        } else if (name.getBytes(StandardCharsets.UTF_8).length > 255) {
            reason = "it is longer than 255 bytes";
        } else if (name.indexOf('/') >= 0) {
            reason = "it contains '/': a handed-in file is a name in /porelo/files, never a path";
        } else if (name.startsWith(".")) {
            reason = "it starts with '.', which the agent may not see as a file it was given";
        } else if (name.codePoints().anyMatch(Character::isISOControl)) {
            reason = "it contains a control character";
        } else {
            return;
        }
        throw nameRefused(name, reason);
    }

    private static Refused nameRefused(final String name, final String reason) {
        return new Refused(
                "FileNameRefused",
                Map.of("name", name, "reason", reason),
                "'" + name + "' cannot be a handed-in file's name: " + reason);
    }

    /**
     * Refuses a fetched file the name of one a person or Porelo handed in. Read off the record
     * itself: a line that does not read may be theirs, so it refuses too, as a run nobody recorded
     * does.
     */
    private void checkReplaceable(final String container, final String name) throws IOException {
        final String run = run(container);
        if (run.isEmpty()) {
            throw nameRefused(name, "which files this task holds is not known");
        }
        final Path record = recordOf(container);
        if (!Files.exists(record, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        boolean theirs = false;
        for (final String line : Files.readAllLines(record, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            final Map<?, ?> entry = entryOf(line);
            if (entry == null
                    || !(entry.get("event") instanceof String event)
                    || !(entry.get("name") instanceof String held)
                    || !(entry.get("run") instanceof String of)) {
                throw nameRefused(name, "the record of the files this task holds does not read");
            }
            if (of.equals(run) && held.equals(name)) {
                theirs = !TAKEN_BACK.equals(event) && !(entry.get("from") instanceof String);
            }
        }
        if (theirs) {
            throw nameRefused(name, "a file handed in by a person or by Porelo has it");
        }
    }

    /**
     * Runs a change of what a task holds alone: the check, the placement and the record of one are
     * one step for this daemon and for a command at the terminal.
     */
    private <T> T underItsLock(final String container, final FileLocks.Locked<T> change)
            throws IOException {
        final Path record = recordOf(container);
        privateFolder(record);
        return FileLocks.holding(
                record.resolveSibling("." + record.getFileName() + ".lock"), change);
    }

    private static void privateFolder(final Path record) throws IOException {
        Directories.create(
                record.getParent(),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
    }

    private HandedFile place(
            final String container,
            final Arriving arriving,
            final Path source,
            final Map<String, String> blobs)
            throws IOException {
        return underItsLock(container, () -> placed(container, arriving, source, blobs));
    }

    private HandedFile placed(
            final String container,
            final Arriving arriving,
            final Path source,
            final Map<String, String> blobs)
            throws IOException {
        final String name = arriving.name();
        if (arriving.from() != null) {
            checkReplaceable(container, name);
        }
        // Of this placement alone, so that no other one writes into it.
        final String incoming = Containerfile.HAND_IN_INCOMING + "/" + UUID.randomUUID();
        final String target = Containerfile.HAND_IN_FILES + "/" + name;
        final boolean replaced =
                summary(container).files().stream().anyMatch(each -> each.name().equals(name));
        boolean moved = false;
        try {
            run(
                    container,
                    List.of("dd", "of=" + incoming, "bs=1M", "status=none"),
                    source,
                    "Could not write " + name + " into " + container);
            run(
                    container,
                    List.of("chmod", "0644", incoming),
                    null,
                    "Could not set the permissions of " + name + " in " + container);
            // Renamed into place on the same filesystem: whole or not at all, to an agent that
            // looks at any moment.
            run(
                    container,
                    List.of("mv", "-f", incoming, target),
                    null,
                    "Could not move " + name + " into place in " + container);
            moved = true;
        } finally {
            if (!moved) {
                discard(container, incoming);
            }
        }
        final HandedFile file =
                new HandedFile(
                        name,
                        arriving.bytes(),
                        arriving.sha256(),
                        now(),
                        arriving.by(),
                        run(container),
                        arriving.from());
        append(container, replaced ? REPLACED : GIVEN, file, blobs);
        return file;
    }

    /** Takes away what a failed placement left, whose name no later one uses again. */
    private void discard(final String container, final String incoming) {
        try {
            runner.get().run(container, List.of("rm", "-f", incoming), null);
        } catch (IOException | RuntimeException ex) {
            // The placement's own failure is what the caller is told.
        }
    }

    private void run(
            final String container,
            final List<String> command,
            final @Nullable Path stdin,
            final String failure)
            throws IOException {
        if (runner.get().run(container, command, stdin) != 0) {
            throw new IOException(failure);
        }
    }

    private void append(final String container, final String event, final HandedFile file)
            throws IOException {
        append(container, event, file, Map.of());
    }

    private void append(
            final String container,
            final String event,
            final HandedFile file,
            final Map<String, String> blobs)
            throws IOException {
        final Path record = recordOf(container);
        privateFolder(record);
        final Map<String, Object> line = new LinkedHashMap<>();
        line.put("event", event);
        line.putAll(file.asMap());
        if (!blobs.isEmpty()) {
            line.put("blobs", blobs);
        }
        // What a task holds that it did not bring: the hash, never the content.
        events.accept(
                container,
                event
                        + " "
                        + file.name()
                        + " sha256 "
                        + file.sha256()
                        + " by "
                        + file.by()
                        + (file.from() == null ? "" : " fetched from " + file.from()));
        if (!Files.exists(record)) {
            Files.createFile(
                    record,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rw-------")));
        }
        Files.writeString(
                record, Json.write(line) + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
    }

    /** The record, in the state directory like the clearance journal, so it outlives the task. */
    private Path recordOf(final String container) {
        return paths.get().paths().xdg().state().resolve("hand-ins").resolve(container + ".jsonl");
    }

    /**
     * Where parts wait until the file is complete: the runtime directory, gone at logout like any
     * part.
     */
    private Path staging(final String container) {
        return stagings(container).resolve(container);
    }

    /** The folder every task's parts wait below. */
    private Path stagings(final String container) {
        return paths.get().containerState(container).resolveSibling("hand-in");
    }

    private String run(final String container) {
        return runOf(paths.get(), container);
    }

    /**
     * Returns the container id of a task's current run, which tells a task from a later one of the
     * same name.
     *
     * @param paths Where tasks keep their state.
     * @param container The task.
     * @return The id; "" when none is recorded.
     */
    public static String runOf(final TaskPaths paths, final String container) {
        String id = org.fuin.porelo.wire.Sidecar.recordedId(paths.containerState(container));
        if (id == null) {
            id = org.fuin.porelo.wire.Sidecar.recordedId(paths.taskRecord(container));
        }
        return id == null ? "" : id;
    }

    private long limit(final String container) {
        for (final Path state :
                List.of(paths.get().containerState(container), paths.get().taskRecord(container))) {
            final Path file = state.resolve(LIMIT_FILE);
            try {
                if (Files.isRegularFile(file)) {
                    return Long.parseLong(Files.readString(file, StandardCharsets.UTF_8).strip());
                }
            } catch (IOException | NumberFormatException ex) {
                // Unreadable, it is the default: a limit that cannot be read must not let a larger
                // file in.
                return org.fuin.porelo.core.project.Limits.DEFAULT_HAND_IN;
            }
        }
        return org.fuin.porelo.core.project.Limits.DEFAULT_HAND_IN;
    }

    private void sweep(final Path staging) throws IOException {
        if (!Files.isDirectory(staging)) {
            return;
        }
        final Instant cutoff = clock.instant().minus(ABANDONED);
        try (var parts = Files.list(staging)) {
            for (final Path data :
                    parts.filter(path -> path.toString().endsWith(PART_SUFFIX)).toList()) {
                if (Files.getLastModifiedTime(data).toInstant().isBefore(cutoff)) {
                    final String base = data.getFileName().toString();
                    drop(
                            data,
                            staging.resolve(
                                    base.substring(0, base.length() - PART_SUFFIX.length())
                                            + META_SUFFIX));
                }
            }
        }
    }

    private static long number(final @Nullable Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private static void drop(final Path data, final Path meta) throws IOException {
        // What it said first: bytes alone are swept, or overwritten by the next first part.
        Files.deleteIfExists(meta);
        Files.deleteIfExists(data);
    }

    private String now() {
        return clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
    }

    /**
     * A file's content hash and the ids git gives that content.
     *
     * @param sha256 The content's own hash.
     * @param blobs The blob id by object format; empty when the file did not hold the bytes it said
     *     while it was read, since git's id counts them first.
     */
    record Digests(String sha256, Map<String, String> blobs) {}

    /**
     * Hashes a file once, for its own hash and for the ids git gives its content.
     *
     * @param file The file.
     * @param bytes How many bytes it holds, as was said before it was read.
     * @return Its digests.
     * @throws IOException If it cannot be read.
     */
    static Digests digestsOf(final Path file, final long bytes) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            final MessageDigest content = MessageDigest.getInstance("SHA-256");
            final MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            final MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            final byte[] header = ("blob " + bytes + "\0").getBytes(StandardCharsets.US_ASCII);
            sha1.update(header);
            sha256.update(header);
            final byte[] buffer = new byte[64 * 1024];
            long seen = 0;
            int read;
            while ((read = in.read(buffer)) > 0) {
                content.update(buffer, 0, read);
                sha1.update(buffer, 0, read);
                sha256.update(buffer, 0, read);
                seen += read;
            }
            final String hash = HexFormat.of().formatHex(content.digest());
            if (seen != bytes) {
                return new Digests(hash, Map.of());
            }
            return new Digests(
                    hash,
                    Map.of(
                            "sha1",
                            HexFormat.of().formatHex(sha1.digest()),
                            "sha256",
                            HexFormat.of().formatHex(sha256.digest())));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("every Java has SHA-1 and SHA-256", ex);
        }
    }

    /** Public for the tests that use it, which live in another package. */
    public static String sha256Of(final Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            final byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("every Java has SHA-256", ex);
        }
    }

    /**
     * Returns the runner that runs each command as the container's root through the task's
     * commands; a command that cannot be started fails as one that could not be kept.
     *
     * @param commands The task's commands.
     * @return The runner.
     */
    private static Runner rooted(final org.fuin.porelo.runtime.container.TaskCommands commands) {
        return (container, command, stdin) -> {
            try {
                return commands.asRoot(container, command, stdin);
            } catch (org.fuin.porelo.runtime.NotATaskException ex) {
                throw ex;
            } catch (org.fuin.porelo.runtime.ContainerException ex) {
                throw new IOException(command.get(0) + " could not run in " + container, ex);
            }
        };
    }
}
