package org.fuin.porelo.core;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.fuin.porelo.contracts.base.Json;
import org.jspecify.annotations.Nullable;

/**
 * The account's record of the agents' usage limits: which agent, with which provider and
 * credential, an answer said has reached its limit, and until when.
 *
 * <p>Written by each task's broker at an answer's end and read by porelod for List and Watch. One
 * file per agent, provider and credential, named by a digest of the three so no name escapes the
 * directory or collides; the names are inside the file. A file holds the agent, the provider, the
 * credential's name (never its value), the model asked, since, until and when it was last written,
 * and nothing of the answer. Each file is changed under a lock of its own, beside it, which brokers
 * of different tasks share.
 *
 * <p>An entry ends by itself: at its {@code until}, capped at {@link #MOST_AHEAD} after it was last
 * written, or {@link #WITHOUT_UNTIL} after that where the provider named no time. Only a positive
 * answer of the same agent, provider, credential and model clears it before, and only when the
 * entry was last written before that answer began.
 */
public final class UsageLimits {

    /** How long an entry stands when the provider named no reset time. */
    public static final Duration WITHOUT_UNTIL = Duration.ofHours(1);

    /** The furthest ahead an entry's end lies. */
    public static final Duration MOST_AHEAD = Duration.ofDays(8);

    /** The longest name of an agent, a provider, a credential or a model kept. */
    public static final int MOST_NAME = 256;

    /** One lock per JVM beside the file lock, which the JVM grants once per file. */
    private static final Object IN_PROCESS = new Object();

    private final Path directory;

    /**
     * @param directory The account's directory of limit records, in its lasting state.
     */
    public UsageLimits(final Path directory) {
        this.directory = directory;
    }

    /**
     * What one limit record is kept under.
     *
     * @param agent The agent's name.
     * @param provider The provider's name.
     * @param credential The name of the credential the broker used, never its value.
     */
    public record Key(String agent, String provider, String credential) {

        /**
         * Checks the names.
         *
         * @throws IllegalArgumentException When a name is empty, longer than {@value
         *     UsageLimits#MOST_NAME} characters or holds a control character.
         */
        public Key {
            name("agent", agent);
            name("provider", provider);
            name("credential", credential);
        }

        private String file() {
            try {
                final MessageDigest digest = MessageDigest.getInstance("SHA-256");
                for (final String part : List.of(agent, provider, credential)) {
                    digest.update(part.getBytes(StandardCharsets.UTF_8));
                    digest.update((byte) 0);
                }
                return HexFormat.of().formatHex(digest.digest());
            } catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException("SHA-256 is missing", ex);
            }
        }
    }

    /**
     * One limit that stands.
     *
     * @param agent The agent's name.
     * @param provider The provider's name.
     * @param credential The credential's name.
     * @param model The model the limited answer asked, or {@code null} where it named none.
     * @param since When an answer first said the limit is reached, while it stood since.
     * @param until When the provider said it resets, capped, or {@code null} where it named none.
     * @param written When an answer last said so.
     */
    public record Limit(
            String agent,
            String provider,
            String credential,
            @Nullable String model,
            Instant since,
            @Nullable Instant until,
            Instant written) {

        /**
         * @return When the entry ends by itself.
         */
        public Instant ends() {
            final Instant most = written.plus(MOST_AHEAD);
            if (until == null) {
                return written.plus(WITHOUT_UNTIL);
            }
            return until.isAfter(most) ? most : until;
        }

        /**
         * @return The wire's {@code UsageLimit}: agent, provider, since and, where known, until.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("agent", agent);
            map.put("provider", provider);
            map.put("since", since.toString());
            if (until != null) {
                map.put("until", ends().toString());
            }
            return map;
        }
    }

    /**
     * Records that an answer said the limit is reached; keeps the earlier {@code since} while the
     * entry stands.
     *
     * @param key Agent, provider and credential.
     * @param model The model the answer asked, or {@code null}.
     * @param at When the answer said so.
     * @param resets The reset time the adapter read, ISO-8601 UTC, or {@code null}. One that does
     *     not parse is taken as none.
     * @throws IOException When the record cannot be written.
     */
    public void reached(
            final Key key,
            final @Nullable String model,
            final Instant at,
            final @Nullable String resets)
            throws IOException {
        final String asked = model == null ? null : name("model", model);
        Instant until = null;
        if (resets != null) {
            try {
                final Instant read = Instant.parse(resets);
                until = read.isAfter(at.plus(MOST_AHEAD)) ? at.plus(MOST_AHEAD) : read;
            } catch (DateTimeParseException ex) {
                until = null;
            }
        }
        final Instant reset = until;
        locked(
                key,
                file -> {
                    // A record that does not read is written over: it never keeps a limit out.
                    final Limit standing = readable(file);
                    final Instant since =
                            standing != null && standing.ends().isAfter(at) ? standing.since() : at;
                    write(
                            file,
                            new Limit(
                                    key.agent(),
                                    key.provider(),
                                    key.credential(),
                                    asked,
                                    since,
                                    reset,
                                    at));
                });
    }

    /**
     * Clears an entry on a positive answer: one of the same agent, provider, credential and model
     * that began after the entry was last written. A late success never clears a newer limit.
     *
     * @param key Agent, provider and credential.
     * @param model The model the positive answer asked, or {@code null}.
     * @param began When that answer's request began.
     * @throws IOException When the record cannot be read or removed.
     */
    public void answered(final Key key, final @Nullable String model, final Instant began)
            throws IOException {
        // No record, no lock: a record written after this look is newer than the answer.
        if (!Files.exists(directory.resolve(key.file() + ".json"))) {
            return;
        }
        locked(
                key,
                file -> {
                    final Limit standing = readable(file);
                    if (standing == null) {
                        // One that does not read is cleared by the positive answer too.
                        Files.deleteIfExists(file);
                    } else if (java.util.Objects.equals(standing.model(), model)
                            && standing.written().isBefore(began)) {
                        Files.deleteIfExists(file);
                    }
                });
    }

    /**
     * Reads the limits that stand, one per agent and provider: the earliest {@code since} and the
     * latest end of their credentials' entries.
     *
     * @param now The time entries are judged at.
     * @param skipped Told one line for each file that does not read, which is left out.
     * @return The limits, empty where none stands or the directory does not exist yet; empty {@link
     *     Optional} when the directory exists and cannot be read.
     */
    public Optional<List<Limit>> standing(final Instant now, final Consumer<String> skipped) {
        final Map<String, Limit> by = new LinkedHashMap<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.json")) {
            for (final Path file : files) {
                final Limit limit;
                try {
                    limit = read(file);
                } catch (IOException | RuntimeException ex) {
                    skipped.accept(
                            "a usage limit record does not read and is left out: "
                                    + file.getFileName());
                    continue;
                }
                if (limit == null || !limit.ends().isAfter(now)) {
                    continue;
                }
                by.merge(
                        limit.agent() + "\u0000" + limit.provider(),
                        limit,
                        (one, other) -> {
                            final Limit later = one.ends().isAfter(other.ends()) ? one : other;
                            final Instant since =
                                    one.since().isBefore(other.since())
                                            ? one.since()
                                            : other.since();
                            return new Limit(
                                    later.agent(),
                                    later.provider(),
                                    later.credential(),
                                    later.model(),
                                    since,
                                    later.until(),
                                    later.written());
                        });
            }
        } catch (NoSuchFileException ex) {
            return Optional.of(List.of());
        } catch (IOException | java.nio.file.DirectoryIteratorException ex) {
            return Optional.empty();
        }
        final List<Limit> limits = new ArrayList<>(by.values());
        limits.sort(Comparator.comparing(Limit::agent).thenComparing(Limit::provider));
        return Optional.of(List.copyOf(limits));
    }

    @FunctionalInterface
    private interface Change {
        void apply(Path file) throws IOException;
    }

    private void locked(final Key key, final Change change) throws IOException {
        Files.createDirectories(
                directory,
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        final String name = key.file();
        final Path lock = directory.resolve(name + ".lock");
        synchronized (IN_PROCESS) {
            try (FileChannel channel =
                            FileChannel.open(
                                    lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                    FileLock held = channel.lock()) {
                change.apply(directory.resolve(name + ".json"));
            }
        }
    }

    private static @Nullable Limit readable(final Path file) {
        try {
            return read(file);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    private static @Nullable Limit read(final Path file) throws IOException {
        final String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException ex) {
            return null;
        }
        if (!(Json.parse(text) instanceof Map<?, ?> map)) {
            throw new IOException("not an object");
        }
        return new Limit(
                text(map, "agent"),
                text(map, "provider"),
                text(map, "credential"),
                map.get("model") == null ? null : text(map, "model"),
                Instant.parse(text(map, "since")),
                map.get("until") == null ? null : Instant.parse(text(map, "until")),
                Instant.parse(text(map, "written")));
    }

    private static String text(final Map<?, ?> map, final String key) throws IOException {
        if (map.get(key) instanceof String value) {
            return value;
        }
        throw new IOException("no " + key);
    }

    private static void write(final Path file, final Limit limit) throws IOException {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("agent", limit.agent());
        map.put("provider", limit.provider());
        map.put("credential", limit.credential());
        map.put("model", limit.model());
        map.put("since", limit.since().toString());
        map.put("until", limit.until() == null ? null : limit.until().toString());
        map.put("written", limit.written().toString());
        final Path staged = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(staged, Json.write(map), StandardCharsets.UTF_8);
        try {
            Files.move(
                    staged,
                    file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(staged, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String name(final String what, final String value) {
        if (value.isEmpty()
                || value.length() > MOST_NAME
                || value.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
            throw new IllegalArgumentException(
                    "A usage limit's "
                            + what
                            + " is 1 to "
                            + MOST_NAME
                            + " characters without a control character");
        }
        return value;
    }
}
