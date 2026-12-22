package org.fuin.porelo.gate.review;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.build.api.review.ScannerBounds;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * Private staged pages published only after rereading and validating the entire sequence. One
 * journal owns its root, held by a lock on {@code journal.lock} there until it is closed.
 */
public final class ScannerImportJournal implements AutoCloseable {
    /**
     * Finished imports retained for each host-selected scanner/repository pair. The newest complete
     * or partial import of a pair is kept beyond both caps, so failed imports never remove it.
     */
    public static final int KEPT_PER_PAIR = 3;

    /** Global finished-import cap, also bounding churn across different identities. */
    public static final int KEPT_TOTAL = 16;

    /** The file in the root whose lock marks the journal that owns it. */
    static final String LOCK = "journal.lock";

    private static final Set<java.nio.file.attribute.PosixFilePermission> DIRECTORY =
            PosixFilePermissions.fromString("rwx------");
    private static final java.nio.file.attribute.FileAttribute<?> FILE =
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
    private static final int MANIFEST_BYTES = 32768;
    private final Path root;
    private final FileChannel ownership;
    private final Durability durability;
    private long order;
    private boolean withheld;
    private boolean closed;

    /** A publication checks reread bytes without retaining translated pages. */
    public interface Publication {
        /** Checks one staged page; nothing is visible yet. */
        void validate(byte[] document) throws IOException;

        /** Checks aggregate counts/completeness after the last page. */
        ScannerImportState.Status finish() throws IOException;
    }

    /** Makes a directory's entries durable; a test fails it to see what a failed sync leaves. */
    @FunctionalInterface
    interface Durability {
        void force(Path directory) throws IOException;
    }

    /**
     * Creates an owner-only root; one service exclusively owns this root and its recovery.
     *
     * @throws IOException When the root is not private or another journal holds it.
     */
    public ScannerImportJournal(Path root) throws IOException {
        this(root, ScannerImportJournal::sync);
    }

    ScannerImportJournal(Path root, Durability durability) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        this.durability = durability;
        unlinked(this.root);
        Files.createDirectories(this.root, PosixFilePermissions.asFileAttribute(DIRECTORY));
        privateDirectory(this.root);
        final FileChannel channel =
                FileChannel.open(
                        this.root.resolve(LOCK), Set.of(CREATE, WRITE, NOFOLLOW_LINKS), FILE);
        try {
            FileLock held;
            try {
                held = channel.tryLock();
            } catch (OverlappingFileLockException ex) {
                held = null;
            }
            if (held == null) {
                throw new IOException("scanner state root is owned by another journal");
            }
            for (final Terminal item : terminals()) {
                order = Math.max(order, item.order());
            }
        } catch (IOException | RuntimeException ex) {
            channel.close();
            throw ex;
        }
        this.ownership = channel;
    }

    /**
     * Withholds every later publication: one that has not moved its manifest yet is refused as
     * cancelled. Failures are still recorded.
     */
    public synchronized void withhold() {
        withheld = true;
    }

    /** Withholds publication, refuses every later change and releases the root's lock. */
    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        withheld = true;
        ownership.close();
    }

    private void writable() throws IOException {
        if (closed) {
            throw new IOException("scanner journal is closed");
        }
    }

    /** Starts a new host-generated import id; existing evidence is never overwritten. */
    public synchronized void begin(ScannerTarget target) throws IOException {
        writable();
        prune(null);
        final Path directory = directory(target.id());
        Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(DIRECTORY));
        manifest(
                directory,
                Map.of(
                        "version",
                        1,
                        "id",
                        target.id(),
                        "scanner",
                        target.scanner().id(),
                        "repository",
                        target.repository(),
                        "head",
                        target.head(),
                        "status",
                        "held",
                        "reason",
                        "in-progress",
                        "hashes",
                        List.of(),
                        "order",
                        0));
        durability.force(root);
    }

    /** Stages a page already checked on receipt. Held pages are never returned by pages(). */
    public synchronized void stage(String id, int index, byte[] document) throws IOException {
        writable();
        if (state(id).status() != ScannerImportState.Status.HELD
                || document.length > ScannerBounds.PAGE_BYTES) {
            throw new IOException("scanner staging refused");
        }
        write(page(directory(id), index), document);
    }

    /** Rereads, validates, and hashes the same bytes, then atomically publishes their manifest. */
    public synchronized void publish(ScannerTarget target, int count, Publication publication)
            throws IOException {
        writable();
        if (count < 1 || count > ScannerBounds.PAGES) {
            throw new IOException("scanner page count");
        }
        final Map<?, ?> previous = held(target.id());
        if (!target.scanner().id().equals(previous.get("scanner"))
                || !target.repository().equals(previous.get("repository"))
                || !target.head().equals(previous.get("head"))) {
            throw new IOException("scanner target mismatch");
        }
        final List<String> hashes = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            final byte[] document = read(page(directory(target.id()), i), ScannerBounds.PAGE_BYTES);
            publication.validate(document);
            hashes.add(hash(document));
        }
        final var status = publication.finish();
        if (status != ScannerImportState.Status.COMPLETE
                && status != ScannerImportState.Status.PARTIAL) {
            throw new IOException("scanner publication status");
        }
        // Checked under this journal's lock, which withhold() takes: a close after finish() still
        // stops the move.
        if (withheld) {
            throw new ScannerRefused("cancelled");
        }
        try {
            terminal(
                    target.id(),
                    previous,
                    status,
                    status == ScannerImportState.Status.COMPLETE ? "complete" : "incomplete",
                    hashes);
        } catch (IOException ex) {
            // The manifest can have moved before its sync failed: what is on disk decides.
            if (published(target.id())) {
                storageFailed(target.id(), previous, ex);
            }
            throw ex;
        }
        try {
            prune(target.id());
        } catch (IOException ex) {
            storageFailed(target.id(), previous, ex);
            throw ex;
        }
    }

    /** Withdraws a publication whose storage failed, so a caller told of failure finds failure. */
    private void storageFailed(String id, Map<?, ?> previous, IOException failure) {
        try {
            terminal(id, previous, ScannerImportState.Status.FAILED, "storage", List.of());
            clearPages(directory(id));
        } catch (IOException ex) {
            failure.addSuppressed(ex);
        }
    }

    private boolean published(String id) {
        try {
            final var status = state(id).status();
            return status == ScannerImportState.Status.COMPLETE
                    || status == ScannerImportState.Status.PARTIAL;
        } catch (IOException ex) {
            return false;
        }
    }

    /** Records failure and discards all staged pages. Successful imports use publish(). */
    public synchronized void finish(
            ScannerTarget target, ScannerImportState.Status status, String reason, int count)
            throws IOException {
        if (status != ScannerImportState.Status.FAILED || count != 0) {
            throw new IOException("scanner publication requires revalidation");
        }
        writable();
        fail(target.id(), reason);
        prune(target.id());
    }

    private void fail(String id, String reason) throws IOException {
        final Map<?, ?> previous = held(id);
        clearPages(directory(id));
        terminal(id, previous, ScannerImportState.Status.FAILED, reason, List.of());
    }

    private Map<?, ?> held(String id) throws IOException {
        if (state(id).status() != ScannerImportState.Status.HELD) {
            throw new IOException("scanner import is already terminal");
        }
        return object(read(directory(id).resolve("manifest.json"), MANIFEST_BYTES));
    }

    private void terminal(
            String id,
            Map<?, ?> previous,
            ScannerImportState.Status status,
            String reason,
            List<String> hashes)
            throws IOException {
        if (!reason.matches("[a-z-]{1,64}") || order == Long.MAX_VALUE) {
            throw new IOException("scanner terminal metadata");
        }
        manifest(
                directory(id),
                Map.of(
                        "version",
                        1,
                        "id",
                        id,
                        "scanner",
                        required(previous, "scanner"),
                        "repository",
                        required(previous, "repository"),
                        "head",
                        required(previous, "head"),
                        "status",
                        status.name().toLowerCase(Locale.ROOT),
                        "reason",
                        reason,
                        "hashes",
                        hashes,
                        "order",
                        ++order));
    }

    /**
     * Corrupt, linked, oversized, or unfamiliar state never reads as an empty successful import.
     */
    public synchronized ScannerImportState state(String id) throws IOException {
        try {
            final Map<?, ?> value =
                    object(read(directory(id).resolve("manifest.json"), MANIFEST_BYTES));
            if (!(value.get("version") instanceof Number version)
                    || version.doubleValue() != 1.0
                    || !id.equals(value.get("id"))) {
                throw new IOException("scanner manifest version or identity");
            }
            final var status =
                    ScannerImportState.Status.valueOf(
                            required(value, "status").toUpperCase(Locale.ROOT));
            if (!(value.get("hashes") instanceof List<?> entries)
                    || entries.size() > ScannerBounds.PAGES) {
                throw new IOException("scanner manifest pages");
            }
            final List<String> hashes = new ArrayList<>();
            for (final Object entry : entries) {
                if (!(entry instanceof String hash) || !hash.matches("[0-9a-f]{64}")) {
                    throw new IOException("scanner manifest hash");
                }
                hashes.add(hash);
            }
            if ((status == ScannerImportState.Status.HELD
                                    || status == ScannerImportState.Status.FAILED)
                            && !hashes.isEmpty()
                    || (status == ScannerImportState.Status.COMPLETE
                                    || status == ScannerImportState.Status.PARTIAL)
                            && hashes.isEmpty()) {
                throw new IOException("scanner manifest status");
            }
            return new ScannerImportState(id, status, required(value, "reason"), hashes);
        } catch (IllegalArgumentException ex) {
            throw new IOException("scanner manifest invalid");
        }
    }

    /**
     * Returns only published, hash-verified pages; no raw or translated report is kept in memory.
     */
    public synchronized List<Path> pages(String id) throws IOException {
        final var state = state(id);
        final List<Path> pages = new ArrayList<>();
        for (int i = 0; i < state.hashes().size(); i++) {
            final Path page = page(directory(id), i);
            if (!state.hashes().get(i).equals(hash(read(page, ScannerBounds.PAGE_BYTES)))) {
                throw new IOException("scanner page hash mismatch");
            }
            pages.add(page);
        }
        return List.copyOf(pages);
    }

    /**
     * Recovers abandoned imports before any worker starts, then applies the same retention caps.
     */
    public synchronized void recover() throws IOException {
        writable();
        try (final var directories = Files.list(root)) {
            final var iterator = directories.iterator();
            while (iterator.hasNext()) {
                final Path path = iterator.next();
                final String id = path.getFileName().toString();
                if (LOCK.equals(id)) {
                    continue;
                }
                directory(id);
                if (!Files.exists(path.resolve("manifest.json"), NOFOLLOW_LINKS)) {
                    clearPages(path);
                    terminal(
                            id,
                            Map.of(
                                    "scanner",
                                    "unknown",
                                    "repository",
                                    "unknown",
                                    "head",
                                    "unknown"),
                            ScannerImportState.Status.FAILED,
                            "interrupted",
                            List.of());
                } else if (state(id).status() == ScannerImportState.Status.HELD) {
                    fail(id, "interrupted");
                }
            }
        }
        prune(null);
    }

    private record Pair(String scanner, String repository) {}

    private record Terminal(String id, Pair pair, long order, boolean published) {}

    private List<Terminal> terminals() throws IOException {
        final List<Terminal> terminal = new ArrayList<>();
        try (final var directories = Files.list(root)) {
            final var iterator = directories.iterator();
            while (iterator.hasNext()) {
                final String id = iterator.next().getFileName().toString();
                if (LOCK.equals(id)) {
                    continue;
                }
                final Path directory = directory(id);
                if (!Files.exists(directory.resolve("manifest.json"), NOFOLLOW_LINKS)) {
                    continue;
                }
                final var state = state(id);
                if (state.status() == ScannerImportState.Status.HELD) {
                    continue;
                }
                final var value = object(read(directory.resolve("manifest.json"), MANIFEST_BYTES));
                if (!(value.get("order") instanceof Number number) || number.longValue() < 1) {
                    throw new IOException("scanner retention order");
                }
                terminal.add(
                        new Terminal(
                                id,
                                new Pair(required(value, "scanner"), required(value, "repository")),
                                number.longValue(),
                                state.status() != ScannerImportState.Status.FAILED));
            }
        }
        terminal.sort(
                Comparator.comparingLong(Terminal::order).reversed().thenComparing(Terminal::id));
        return terminal;
    }

    /**
     * Keeps, beyond both caps, the newest complete or partial import of each pair and the import
     * just finished; the rest fill what the caps leave, newest first. A failed import therefore
     * never removes the evidence a pair last published.
     */
    private void prune(@Nullable String current) throws IOException {
        final List<Terminal> terminals = terminals();
        final Set<String> keep = new HashSet<>();
        final Set<Pair> published = new HashSet<>();
        final Map<Pair, Integer> kept = new HashMap<>();
        for (final Terminal item : terminals) {
            if (item.id().equals(current) || item.published() && published.add(item.pair())) {
                keep.add(item.id());
                kept.merge(item.pair(), 1, Integer::sum);
            }
        }
        int total = keep.size();
        for (final Terminal item : terminals) {
            if (keep.contains(item.id())) {
                continue;
            }
            final int count = kept.getOrDefault(item.pair(), 0);
            if (count >= KEPT_PER_PAIR || total >= KEPT_TOTAL) {
                final Path directory = directory(item.id());
                try (final var files = Files.list(directory)) {
                    final var iterator = files.iterator();
                    while (iterator.hasNext()) {
                        final Path file = iterator.next();
                        if (Files.isDirectory(file, NOFOLLOW_LINKS)) {
                            throw new IOException("scanner state contains a directory");
                        }
                        Files.delete(file);
                    }
                }
                Files.delete(directory);
                durability.force(root);
            } else {
                kept.put(item.pair(), count + 1);
                total++;
            }
        }
    }

    private Path directory(String id) throws IOException {
        if (!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")) {
            throw new IOException("scanner import id");
        }
        privateDirectory(root);
        final Path directory = root.resolve(id);
        if (Files.exists(directory, NOFOLLOW_LINKS)) {
            privateDirectory(directory);
        }
        return directory;
    }

    private static Path page(Path directory, int index) throws IOException {
        if (index < 0 || index >= ScannerBounds.PAGES) {
            throw new IOException("scanner page index");
        }
        return directory.resolve("page-" + index + ".sarif.json");
    }

    private static void clearPages(Path directory) throws IOException {
        try (final var files = Files.list(directory)) {
            final var iterator = files.iterator();
            while (iterator.hasNext()) {
                final Path path = iterator.next();
                if (path.getFileName().toString().startsWith("page-")
                        || path.getFileName().toString().equals("manifest.tmp")) {
                    Files.delete(path);
                }
            }
        }
    }

    private void manifest(Path directory, Object value) throws IOException {
        final Path temporary = directory.resolve("manifest.tmp");
        Files.deleteIfExists(temporary);
        write(temporary, Json.write(value).getBytes(StandardCharsets.UTF_8));
        Files.move(
                temporary,
                directory.resolve("manifest.json"),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        durability.force(directory);
    }

    private static void sync(Path directory) throws IOException {
        try (final var channel = FileChannel.open(directory, READ)) {
            channel.force(true);
        }
    }

    private static void write(Path file, byte[] bytes) throws IOException {
        try (final var channel =
                FileChannel.open(file, Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS), FILE)) {
            final ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
    }

    private static byte[] read(Path file, int maximum) throws IOException {
        try (final var channel = FileChannel.open(file, READ, NOFOLLOW_LINKS)) {
            if (channel.size() > maximum) {
                throw new IOException("scanner state size");
            }
            final ByteBuffer buffer = ByteBuffer.allocate(maximum + 1);
            while (channel.read(buffer) >= 0) {
                if (!buffer.hasRemaining()) {
                    throw new IOException("scanner state size");
                }
            }
            return java.util.Arrays.copyOf(buffer.array(), buffer.position());
        }
    }

    private static Map<?, ?> object(byte[] bytes) throws IOException {
        try {
            if (Json.parseExact(new String(bytes, StandardCharsets.UTF_8))
                    instanceof Map<?, ?> map) {
                return map;
            }
        } catch (RuntimeException ex) {
            throw new IOException("scanner manifest JSON");
        }
        throw new IOException("scanner manifest object");
    }

    private static String required(Map<?, ?> value, String key) throws IOException {
        if (value.get(key) instanceof String text && !text.isBlank()) {
            return text;
        }
        throw new IOException("scanner manifest field");
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static void privateDirectory(Path path) throws IOException {
        unlinked(path);
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(path, NOFOLLOW_LINKS).equals(DIRECTORY)
                || !Files.getOwner(path, NOFOLLOW_LINKS)
                        .getName()
                        .equals(System.getProperty("user.name"))) {
            throw new IOException("scanner state directory is not private");
        }
    }

    private static void unlinked(Path path) throws IOException {
        for (Path current = path; current != null; current = current.getParent()) {
            if (Files.isSymbolicLink(current)) {
                throw new IOException("scanner state path is linked");
            }
        }
    }
}
