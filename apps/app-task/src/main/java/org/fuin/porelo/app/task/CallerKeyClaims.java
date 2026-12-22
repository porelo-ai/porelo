package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.channels.FileChannel;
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
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The claims of callers' keys: a key a program gave a start names one task of the project for ever,
 * as long as the project's records are kept, whether that task runs, ended or was removed.
 *
 * <p>A claim lies in the account's lasting state beside the claims of task names, one file per key
 * of a project, and is made and read under the same account name lock, so two starts with one key
 * make one task. It is made before the start makes anything, and a start that made nothing frees
 * it. A claim whose start died before it made its task is no claim: the next start finds its holder
 * gone and takes the key. The key proves nothing about its caller.
 */
public final class CallerKeyClaims {

    private static final int VERSION = 1;

    private final PoreloContext context;

    /**
     * Claims keys in an account.
     *
     * @param context The account.
     */
    public CallerKeyClaims(final PoreloContext context) {
        this.context = context;
    }

    /**
     * A key a start was refused for, because a task of the project has or had it.
     *
     * <p>Thrown before anything of the start was made, and no key left a stock.
     */
    public static final class Used extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** The container name of the task that holds the key. */
        public final String task;

        /** When that task's start began, ISO-8601 UTC. */
        public final String startedAt;

        /** Whether that task ended or was removed. */
        public final boolean ended;

        /**
         * The refusal.
         *
         * @param task The container name of the task that holds the key.
         * @param startedAt When that task's start began, ISO-8601 UTC.
         * @param ended Whether that task ended or was removed.
         */
        public Used(final String task, final String startedAt, final boolean ended) {
            super(
                    "the caller key is held by "
                            + task
                            + ", started "
                            + startedAt
                            + (ended ? ", which ended or was removed" : ", which still runs"));
            this.task = task;
            this.startedAt = startedAt;
            this.ended = ended;
        }
    }

    /** A claim this start made, which it keeps or frees. */
    public final class Held {
        private final String project;
        private final String key;
        private final String container;

        private Held(final String project, final String key, final String container) {
            this.project = project;
            this.key = key;
            this.container = container;
        }

        /**
         * Says the task was made: the claim stays for as long as the project's records.
         *
         * @throws IOException When the claim cannot be written.
         */
        public void made() throws IOException {
            new TaskReservations(context)
                    .locked(
                            () -> {
                                final Path file = file(project, key);
                                final @Nullable Map<String, Object> found = read(file);
                                if (found != null && container.equals(found.get("task"))) {
                                    found.put("made", Boolean.TRUE);
                                    write(file, found);
                                }
                                return Boolean.TRUE;
                            });
        }

        /**
         * Gives the key back: this start made nothing.
         *
         * @throws IOException When the claim cannot be removed.
         */
        public void free() throws IOException {
            new TaskReservations(context)
                    .locked(
                            () -> {
                                final Path file = file(project, key);
                                final @Nullable Map<String, Object> found = read(file);
                                if (found != null && container.equals(found.get("task"))) {
                                    Files.deleteIfExists(file);
                                }
                                return Boolean.TRUE;
                            });
        }
    }

    /**
     * Claims a key for the task a start is about to make, or says which task holds it.
     *
     * @param project The project's name.
     * @param key The caller's key, as given.
     * @param container The container name of the task the start makes.
     * @return The claim.
     * @throws Used When a task of the project has or had the key.
     * @throws IOException When the claims cannot be read or written.
     */
    public Held claim(final String project, final String key, final String container)
            throws IOException {
        return new TaskReservations(context)
                .locked(
                        () -> {
                            final Path file = file(project, key);
                            final @Nullable Map<String, Object> found = read(file);
                            if (found != null && !free(found)) {
                                final String task = String.valueOf(found.get("task"));
                                throw new Used(
                                        task,
                                        String.valueOf(found.get("startedAt")),
                                        ended(found, task));
                            }
                            final Map<String, Object> fresh = new LinkedHashMap<>();
                            fresh.put("version", VERSION);
                            fresh.put("project", project);
                            fresh.put("key", key);
                            fresh.put("task", container);
                            fresh.put("startedAt", Instant.now().toString());
                            fresh.put("made", Boolean.FALSE);
                            fresh.put("pid", Long.toString(ProcessHandle.current().pid()));
                            fresh.put("processStart", processStart(ProcessHandle.current()));
                            write(file, fresh);
                            return new Held(project, key, container);
                        });
    }

    /** Whether a found claim holds nothing: its start died before it made its task, or aged out. */
    private boolean free(final Map<String, Object> found) {
        final String task = String.valueOf(found.get("task"));
        if (!Boolean.TRUE.equals(found.get("made"))) {
            // A start that died after it created the container and before it said so made a task.
            return !holderLives(found) && present(task) == null;
        }
        if (present(task) != null) {
            return false;
        }
        try {
            final Instant started = Instant.parse(String.valueOf(found.get("startedAt")));
            return started.plus(Duration.ofDays(context.account().keptDays()))
                    .isBefore(Instant.now());
        } catch (DateTimeParseException unreadable) {
            return false;
        }
    }

    private static boolean holderLives(final Map<String, Object> found) {
        final long pid;
        try {
            pid = Long.parseLong(String.valueOf(found.get("pid")));
        } catch (NumberFormatException unreadable) {
            return false;
        }
        if (pid == 0) {
            return false;
        }
        return ProcessHandle.of(pid)
                .filter(ProcessHandle::isAlive)
                .map(
                        process ->
                                String.valueOf(found.get("processStart"))
                                        .equals(processStart(process)))
                .orElse(false);
    }

    private static String processStart(final ProcessHandle process) {
        return process.info().startInstant().map(Instant::toString).orElse("");
    }

    private boolean ended(final Map<String, Object> found, final String task) {
        if (!Boolean.TRUE.equals(found.get("made"))) {
            return false;
        }
        final @Nullable ContainerSummary summary = present(task);
        return summary == null || !summary.running();
    }

    private @Nullable ContainerSummary present(final String task) {
        return context.containers().poreloTasks().stream()
                .filter(summary -> summary.name().equals(task))
                .findFirst()
                .orElse(null);
    }

    private Path file(final String project, final String key) {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
        final String name =
                HexFormat.of().formatHex(digest.digest(key.getBytes(StandardCharsets.UTF_8)));
        return directory(project).resolve(name + ".json");
    }

    /**
     * Where a project's claims lie.
     *
     * @param project The project's name.
     * @return The directory, in the account's state beside the claims of task names.
     */
    Path directory(final String project) {
        return context.paths().xdg().state().resolve("caller-keys").resolve(project);
    }

    private @Nullable Map<String, Object> read(final Path file) throws IOException {
        final String text;
        try {
            text = Files.readString(file);
        } catch (NoSuchFileException absent) {
            return null;
        }
        if (Json.parse(text) instanceof Map<?, ?> parsed) {
            final Map<String, Object> copy = new LinkedHashMap<>();
            parsed.forEach((name, value) -> copy.put(String.valueOf(name), value));
            if (copy.get("task") instanceof String && copy.get("startedAt") instanceof String) {
                return copy;
            }
        }
        throw new IOException("A caller key's claim does not read: " + file);
    }

    private static void write(final Path file, final Map<String, Object> claim) throws IOException {
        final Path directory = java.util.Objects.requireNonNull(file.getParent());
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                && !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid claims directory: " + directory);
        }
        Directories.create(directory);
        final Path temp =
                Files.createTempFile(
                        directory,
                        ".claim-",
                        ".tmp",
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
        try {
            Files.writeString(temp, Json.write(claim) + "\n");
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(
                    temp,
                    file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
