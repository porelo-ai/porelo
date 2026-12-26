package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The pictures a task showed its person, as Porelo kept them: Porelo's own copies, numbered in the
 * task's own sequence, beside the task's work records and outside every directory mounted into the
 * task, past its removal.
 *
 * <p>One directory per task name: {@code <number>.<kind>} per kept picture and one index, appended
 * to one line per change: a kept picture, or a picture pushed out past the bound. The sequence
 * belongs to the name, as a report's does. The bound counts the pictures the name keeps now: past
 * it the oldest is pushed out, a line saying so appended and its file removed, so a watcher reads
 * every change from the index alone. Once the pushed-out lines outnumber {@code COMPACT_AFTER}
 * times the bound, a keep writes the index anew with the kept lines alone, so it stays small; the
 * line with the highest number given stays in it, so no number is given twice.
 *
 * @param paths Where the records are.
 */
public record TaskShown(PoreloPaths paths) {

    /** The most bytes one answer of a picture's content carries, decoded. */
    public static final int MOST_PART = 256 * 1024;

    /**
     * How many times the bound the pushed-out lines of the index may count before it is compacted.
     */
    static final int COMPACT_AFTER = 4;

    /** The ending of a task's directory in the work records' directory. */
    static final String SUFFIX = ".shown";

    private static final String INDEX = "index";

    /** Where a compaction writes the index before it takes the index's place. */
    private static final String COMPACTED = "index.new";

    /** The ending of a picture being written, before it takes its own name. */
    private static final String PART = ".part";

    /** The files a keep writes in a task's directory besides the index. */
    private static final java.util.regex.Pattern WRITTEN =
            java.util.regex.Pattern.compile(
                    "[0-9]+\\.(png|jpeg|webp|gif|svg)(\\.part)?|index\\.new");

    /** One writer at a time, across processes: porelod and a command line both read. */
    private static final String LOCK = ".shown.lock";

    private static final Set<String> KINDS = Set.of("png", "jpeg", "webp", "gif", "svg");

    /** A container id as a task's start records it. */
    private static final java.util.regex.Pattern CONTAINER =
            java.util.regex.Pattern.compile("[0-9a-f]{12,64}");

    /**
     * One picture as kept, or as pushed out.
     *
     * @param number The task's own sequence.
     * @param at When it was kept, ISO-8601 UTC.
     * @param kind png, jpeg, webp, gif or svg.
     * @param size Its bytes.
     * @param sha256 Lower-case hex SHA-256 of its bytes.
     * @param width Width in pixels, or {@code null} for an svg that states none.
     * @param height Height in pixels, or {@code null} for an svg that states none.
     * @param name The agent's file name as display text.
     * @param dropped Whether this says it was pushed out.
     */
    public record Draft(
            long number,
            String at,
            String kind,
            long size,
            String sha256,
            @Nullable Integer width,
            @Nullable Integer height,
            String name,
            boolean dropped) {

        /** Refuses a draft Porelo would not have kept. */
        public Draft {
            if (number < 1
                    || !KINDS.contains(kind)
                    || size < 0
                    || !sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("not a picture Porelo keeps: " + number);
            }
            Instant.parse(at);
        }

        /**
         * Returns it as a caller is sent it.
         *
         * @return Its fields; width, height and dropped only where set.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("number", number);
            map.put("at", at);
            map.put("kind", kind);
            map.put("size", size);
            map.put("sha256", sha256);
            if (width != null) {
                map.put("width", width);
            }
            if (height != null) {
                map.put("height", height);
            }
            map.put("name", name);
            if (dropped) {
                map.put("dropped", true);
            }
            return map;
        }

        Draft droppedOne() {
            return new Draft(number, at, kind, size, sha256, width, height, name, true);
        }
    }

    /**
     * One part of a picture's bytes.
     *
     * @param data The bytes from the offset asked for.
     * @param more Whether bytes follow.
     */
    public record Part(byte[] data, boolean more) {}

    /**
     * The lines of an index that were read, and how many could not be.
     *
     * @param lines The changes, in the order they were written.
     * @param unreadable The whole lines that hold no picture's line.
     */
    private record Index(List<Draft> lines, int unreadable) {}

    /**
     * A picture checked to be one Porelo keeps; made by {@link #check} alone, before any lock is
     * taken.
     */
    public static final class Checked {

        private final ShownPicture.Read read;
        private final byte[] bytes;

        private Checked(final ShownPicture.Read read, final byte[] bytes) {
            this.read = read;
            this.bytes = bytes;
        }

        /**
         * Returns what the bytes are.
         *
         * @return Their kind and size.
         */
        public ShownPicture.Read read() {
            return read;
        }
    }

    /**
     * Checks that the bytes are a picture Porelo keeps and are what {@code read} says: a raster
     * kind read again from the bytes alone, an svg only as {@link ShownSvg#clean} wrote it.
     *
     * @param read What the bytes were read as.
     * @param bytes The picture; for an svg, the cleaned bytes. Handed over, not copied: the caller
     *     changes them no more.
     * @return The checked picture.
     * @throws IllegalArgumentException If they are not.
     */
    public static Checked check(final ShownPicture.Read read, final byte[] bytes) {
        final boolean raster = read.kept() && ShownPicture.read(bytes).equals(read);
        // An SVG only as the cleaner wrote it: cleaning it again gives the same bytes and size.
        if (!(raster || ShownSvg.isClean(bytes, read))) {
            throw new IllegalArgumentException("not a picture Porelo keeps: " + read.kind());
        }
        return new Checked(read, bytes);
    }

    /**
     * Keeps one more picture of the task's, numbered next in the name's sequence, pushing out the
     * oldest past the bound.
     *
     * @param container The task.
     * @param id The recorded id of its container.
     * @param picture The picture as {@link #check} checked it; its SHA-256 is recorded.
     * @param name The agent's file name as display text.
     * @param most The most pictures the name keeps, at least 1.
     * @return The picture as kept.
     * @throws IOException If the records cannot be read or written; one that cannot be read is
     *     never taken for an empty one, and an index with a line that cannot be read keeps nothing
     *     more, since that line may hold a number already given.
     */
    public Draft keep(
            final String container,
            final String id,
            final Checked picture,
            final String name,
            final int most)
            throws IOException {
        if (!CONTAINER.matcher(id).matches()) {
            throw new IllegalArgumentException("not a container id: " + id);
        }
        if (most < 1) {
            throw new IllegalArgumentException("keeps no picture: " + most);
        }
        final ShownPicture.Read read = picture.read;
        final byte[] bytes = picture.bytes;
        final Path directory = directory(container);
        return locked(
                () -> {
                    Directories.create(directory);
                    Files.setPosixFilePermissions(
                            directory, PosixFilePermissions.fromString("rwx------"));
                    final Path index = directory.resolve(INDEX);
                    mend(index);
                    final Index whole = read(index);
                    if (whole.unreadable() > 0) {
                        throw new IOException(
                                index
                                        + " holds "
                                        + whole.unreadable()
                                        + " line(s) that cannot be read; no picture is kept until"
                                        + " they are mended, since one may hold a number given");
                    }
                    List<Draft> lines = whole.lines();
                    final List<Draft> kept = new ArrayList<>(kept(lines));
                    if (lines.size() - kept.size() > (long) COMPACT_AFTER * most) {
                        lines = compact(directory, lines, kept);
                    }
                    sweep(directory, kept);
                    final long number = lastNumber(lines) + 1;
                    final Draft draft =
                            new Draft(
                                    number,
                                    Instant.now()
                                            .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                                            .toString(),
                                    read.kind(),
                                    bytes.length,
                                    sha256(bytes),
                                    read.width(),
                                    read.height(),
                                    name,
                                    false);
                    // Under its own name only once whole, and in the index only once there: a
                    // picture whose line was never written is an orphan the next keep removes.
                    final Path part = directory.resolve(file(draft) + PART);
                    try {
                        write(part, bytes);
                        Files.move(
                                part,
                                directory.resolve(file(draft)),
                                StandardCopyOption.ATOMIC_MOVE);
                    } catch (IOException ex) {
                        Files.deleteIfExists(part);
                        throw ex;
                    }
                    append(index, draft);
                    kept.add(draft);
                    // Oldest first: the bound keeps the newest. Its line before its file, so the
                    // index never keeps a picture whose file is gone.
                    for (int at = 0; at < kept.size() - most; at++) {
                        final Draft old = kept.get(at);
                        append(index, old.droppedOne());
                        Files.deleteIfExists(directory.resolve(file(old)));
                    }
                    return draft;
                });
    }

    /**
     * Answers the task's kept pictures, oldest first.
     *
     * @param container The task, a removed one's too.
     * @return Them; empty for a name that never showed one.
     * @throws IOException If the index cannot be read.
     */
    public List<Draft> drafts(final String container) throws IOException {
        return kept(changes(container));
    }

    /**
     * Answers every change of the task's pictures the index holds, in the order it happened: a kept
     * picture, or one pushed out with {@code dropped} set. A line that cannot be read is left out.
     * A compaction takes pushed-out lines away, so a watcher follows with {@link #watch}.
     *
     * @param container The task.
     * @return The changes.
     * @throws IOException If the index cannot be read.
     */
    public List<Draft> changes(final String container) throws IOException {
        // Unlocked: a change being written is a last line without its line break, never read, and
        // a compaction replaces the whole index at once.
        return read(directory(container).resolve(INDEX)).lines();
    }

    /**
     * Starts following the task's pictures for one watcher.
     *
     * @param container The task.
     * @return The watch; {@link Watch#first} answers first.
     */
    public Watch watch(final String container) {
        directory(container);
        return new Watch(this, container);
    }

    /**
     * Follows the pictures of one task for one watcher: first what is kept, then each change after
     * once, also across a compaction of the index. A kept picture is new when its number is above
     * every number read before; one the watcher was sent is pushed out when the index says so, or
     * when it is no longer kept because a compaction took its line away. A picture kept and pushed
     * out between two reads that a compaction also took away is never sent.
     */
    public static final class Watch {
        private final TaskShown store;
        private final String container;

        /** The kept pictures this watcher was sent and not yet sent as pushed out. */
        private final Map<Long, Draft> told = new LinkedHashMap<>();

        /** The highest number read so far. */
        private long highest;

        private Watch(final TaskShown store, final String container) {
            this.store = store;
            this.container = container;
        }

        /**
         * Answers the kept pictures, oldest first, from one read of the index.
         *
         * @return Them.
         * @throws IOException If the index cannot be read.
         */
        public List<Draft> first() throws IOException {
            final List<Draft> lines = store.changes(container);
            final List<Draft> kept = kept(lines);
            told.clear();
            kept.forEach(draft -> told.put(draft.number(), draft));
            highest = lastNumber(lines);
            return kept;
        }

        /**
         * Answers the changes since the previous read, each once, in the order they happened.
         *
         * @return The changes; empty when there are none.
         * @throws IOException If the index cannot be read.
         */
        public List<Draft> next() throws IOException {
            final List<Draft> lines = store.changes(container);
            final List<Draft> changes = new ArrayList<>();
            for (final Draft line : lines) {
                if (!line.dropped() && line.number() > highest) {
                    told.put(line.number(), line);
                    changes.add(line);
                } else if (line.dropped() && told.remove(line.number()) != null) {
                    changes.add(line);
                }
            }
            highest = Math.max(highest, lastNumber(lines));
            // Pushed out with the line that said so compacted away since.
            final Set<Long> kept = new HashSet<>();
            kept(lines).forEach(draft -> kept.add(draft.number()));
            final var each = told.values().iterator();
            while (each.hasNext()) {
                final Draft draft = each.next();
                if (!kept.contains(draft.number())) {
                    changes.add(draft.droppedOne());
                    each.remove();
                }
            }
            return List.copyOf(changes);
        }
    }

    /**
     * Answers a part of a kept picture's bytes.
     *
     * @param container The task.
     * @param number The picture's number.
     * @param offset Where to start.
     * @return The part, or {@code null} when no picture of that number is kept, also one pushed out
     *     while it was asked for.
     * @throws IOException If it cannot be read.
     */
    public @Nullable Part content(final String container, final long number, final long offset)
            throws IOException {
        final Draft draft =
                drafts(container).stream()
                        .filter(each -> each.number() == number)
                        .findFirst()
                        .orElse(null);
        if (draft == null || offset < 0) {
            return null;
        }
        final Path file = directory(container).resolve(file(draft));
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try (FileChannel channel =
                FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            final long size = channel.size();
            final int length = (int) Math.max(0, Math.min(MOST_PART, size - offset));
            final ByteBuffer buffer = ByteBuffer.allocate(length);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, offset + buffer.position()) < 0) {
                    throw new IOException(file + " ended while it was read");
                }
            }
            return new Part(buffer.array(), offset + length < size);
        } catch (NoSuchFileException pushedOut) {
            // Pushed out between the check and the open: no longer kept.
            return null;
        }
    }

    private static List<Draft> kept(final List<Draft> changes) {
        final Map<Long, Draft> kept = new LinkedHashMap<>();
        for (final Draft change : changes) {
            if (change.dropped()) {
                kept.remove(change.number());
            } else {
                kept.put(change.number(), change);
            }
        }
        return List.copyOf(kept.values());
    }

    private static long lastNumber(final List<Draft> lines) {
        // A pushed-out picture's number is given too: a number told is never given again.
        return lines.stream().mapToLong(Draft::number).max().orElse(0);
    }

    /**
     * Writes the index anew with the kept lines alone, and the line of the highest number given
     * when that picture is no longer kept, so the sequence goes on past it.
     */
    private static List<Draft> compact(
            final Path directory, final List<Draft> lines, final List<Draft> kept)
            throws IOException {
        final long highest = lastNumber(lines);
        final List<Draft> compacted = new ArrayList<>();
        if (kept.stream().noneMatch(draft -> draft.number() == highest)) {
            lines.stream()
                    .filter(line -> line.number() == highest)
                    .reduce((first, last) -> last)
                    .ifPresent(compacted::add);
        }
        compacted.addAll(kept);
        final StringBuilder text = new StringBuilder();
        for (final Draft line : compacted) {
            text.append(Json.write(line.asMap())).append('\n');
        }
        final Path staged = directory.resolve(COMPACTED);
        try (FileChannel channel =
                FileChannel.open(
                        staged,
                        Set.of(
                                StandardOpenOption.CREATE,
                                StandardOpenOption.TRUNCATE_EXISTING,
                                StandardOpenOption.WRITE,
                                LinkOption.NOFOLLOW_LINKS),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")))) {
            final ByteBuffer buffer =
                    ByteBuffer.wrap(text.toString().getBytes(StandardCharsets.UTF_8));
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
        // At once: a reader sees the old index or the new one, never a part of either.
        Files.move(staged, directory.resolve(INDEX), StandardCopyOption.ATOMIC_MOVE);
        return List.copyOf(compacted);
    }

    /**
     * Removes what a keep that broke off left: a picture file the index does not keep, a picture
     * being written, a compaction's index not yet in place. Nothing else in the directory.
     */
    private static void sweep(final Path directory, final List<Draft> kept) throws IOException {
        final Set<String> keep = new HashSet<>();
        kept.forEach(draft -> keep.add(file(draft)));
        final List<Path> entries;
        try (var listed = Files.list(directory)) {
            entries = listed.toList();
        }
        for (final Path entry : entries) {
            final String name = entry.getFileName().toString();
            if (WRITTEN.matcher(name).matches() && !keep.contains(name)) {
                Files.deleteIfExists(entry);
            }
        }
    }

    private static String file(final Draft draft) {
        return draft.number() + "." + draft.kind();
    }

    private Path directory(final String container) {
        if (!TaskResult.named(container)) {
            throw new IllegalArgumentException("not a task's name: " + container);
        }
        return paths.tasks().workRecords().resolve(container + SUFFIX);
    }

    private <T> T locked(final FileLocks.Locked<T> locked) throws IOException {
        final Path directory = paths.tasks().workRecords();
        Directories.create(directory);
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        return FileLocks.holding(directory.resolve(LOCK), locked);
    }

    private static String sha256(final byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("this JDK has no SHA-256", ex);
        }
    }

    /**
     * Reads every whole line; a last line without its line break is a write that broke off. A whole
     * line that holds no picture's line is counted, not read.
     */
    private static Index read(final Path file) throws IOException {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return new Index(List.of(), 0);
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(file + " is not a file the host wrote");
        }
        final List<Draft> lines = new ArrayList<>();
        int unreadable = 0;
        try (InputStream input =
                new java.io.BufferedInputStream(
                        Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
            final java.io.ByteArrayOutputStream line = new java.io.ByteArrayOutputStream();
            for (int next = input.read(); next >= 0; next = input.read()) {
                if (next != '\n') {
                    line.write(next);
                    continue;
                }
                final Draft draft = parse(line.toByteArray());
                if (draft == null) {
                    unreadable++;
                } else {
                    lines.add(draft);
                }
                line.reset();
            }
        } catch (NoSuchFileException gone) {
            // Removed by hand between the check and the open: it holds nothing now.
            return new Index(List.of(), 0);
        }
        return new Index(List.copyOf(lines), unreadable);
    }

    private static @Nullable Draft parse(final byte[] bytes) {
        try {
            final String text =
                    StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (!(Json.parseExact(text) instanceof Map<?, ?> fields
                    && fields.get("number") instanceof Long number
                    && fields.get("at") instanceof String at
                    && fields.get("kind") instanceof String kind
                    && fields.get("size") instanceof Long size
                    && fields.get("sha256") instanceof String sha256
                    && fields.get("name") instanceof String name
                    && (fields.get("width") == null || fields.get("width") instanceof Long)
                    && (fields.get("height") == null || fields.get("height") instanceof Long))) {
                return null;
            }
            final Long width = (Long) fields.get("width");
            final Long height = (Long) fields.get("height");
            return new Draft(
                    number,
                    at,
                    kind,
                    size,
                    sha256,
                    width == null ? null : Math.toIntExact(width),
                    height == null ? null : Math.toIntExact(height),
                    name,
                    Boolean.TRUE.equals(fields.get("dropped")));
        } catch (CharacterCodingException
                | JsonException
                | IllegalArgumentException
                | ArithmeticException
                | DateTimeException ex) {
            return null;
        }
    }

    /** Cuts away a last line without its line break, so the next change gets a line of its own. */
    private static void mend(final Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (FileChannel channel =
                FileChannel.open(
                        file,
                        StandardOpenOption.READ,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS)) {
            long whole = channel.size();
            final ByteBuffer one = ByteBuffer.allocate(1);
            while (whole > 0) {
                one.clear();
                channel.read(one, whole - 1);
                if (one.get(0) == '\n') {
                    break;
                }
                whole--;
            }
            if (whole < channel.size()) {
                channel.truncate(whole);
                channel.force(true);
            }
        }
    }

    private static void write(final Path file, final byte[] bytes) throws IOException {
        try (FileChannel channel =
                FileChannel.open(
                        file,
                        Set.of(
                                StandardOpenOption.CREATE_NEW,
                                StandardOpenOption.WRITE,
                                LinkOption.NOFOLLOW_LINKS),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")))) {
            final ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
    }

    private static void append(final Path file, final Draft draft) throws IOException {
        final byte[] bytes = (Json.write(draft.asMap()) + "\n").getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel =
                FileChannel.open(
                        file,
                        Set.of(
                                StandardOpenOption.CREATE,
                                StandardOpenOption.APPEND,
                                StandardOpenOption.WRITE,
                                LinkOption.NOFOLLOW_LINKS),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")))) {
            final ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            // Answered only once it is on disk: a number told is never given again.
            channel.force(true);
        }
    }
}
