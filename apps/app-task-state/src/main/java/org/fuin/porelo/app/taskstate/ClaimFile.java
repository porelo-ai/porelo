package org.fuin.porelo.app.taskstate;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Reads and writes the claim file of an actual task name: one owner-only file per container, JSON
 * version 1, written to a private temporary file and then linked or moved into place.
 *
 * <p>It takes no lock and never locks itself: every write and every read that acts on its answer
 * runs inside {@link TaskReservations#locked}, which its callers hold.
 */
final class ClaimFile {

    /** The largest claim file read; a larger one is no claim. */
    static final int MOST_BYTES = 16384;

    /** How far a start has come under its name. */
    enum Stage {
        /** Claimed, with no container made yet. */
        RESERVED,
        /** Its container was made and its id recorded. */
        CREATED,
        /** Removed; the claim keeps the historical owner. */
        RETIRED
    }

    /**
     * One name's claim as its file holds it.
     *
     * @param project The owning project, or "" for an unknown historical owner.
     * @param task The owning task, or "" for an unknown historical owner.
     * @param container The actual name.
     * @param attempt The start attempt that holds the name.
     * @param stage How far that start has come.
     * @param id The container's id, or "" before one was made.
     * @param pid The holding process, or 0 when none holds it.
     * @param started The holding process's start, or "" when none holds it.
     * @param branch The branch its work goes to, or {@code null} while none is claimed.
     * @param begun Which start of the task was the last one, or "" before any. Every start gives a
     *     value of its own, also one that brings the same task back; what only keeps a running
     *     task's helpers leaves it.
     * @param by What holds the name: the id of the start's record, {@link #KEEPING} for what only
     *     keeps a running task's helpers, or "" for a start without a record.
     */
    record Claim(
            String project,
            String task,
            String container,
            String attempt,
            Stage stage,
            String id,
            long pid,
            String started,
            @Nullable Branch branch,
            String begun,
            String by) {

        /** What only keeps a running task's helpers holds its name as this; no start's id. */
        static final String KEEPING = "keeping";

        /**
         * A claim of a name alone.
         *
         * @param project The owning project, or "" for an unknown historical owner.
         * @param task The owning task, or "" for an unknown historical owner.
         * @param container The actual name.
         * @param attempt The start attempt that holds the name.
         * @param stage How far that start has come.
         * @param id The container's id, or "" before one was made.
         * @param pid The holding process, or 0 when none holds it.
         * @param started The holding process's start, or "" when none holds it.
         */
        Claim(
                String project,
                String task,
                String container,
                String attempt,
                Stage stage,
                String id,
                long pid,
                String started) {
            this(project, task, container, attempt, stage, id, pid, started, null, "", "");
        }

        /**
         * Returns this claim with the branch its work goes to.
         *
         * @param claimed The branch.
         * @return A copy.
         */
        Claim on(Branch claimed) {
            return new Claim(
                    project, task, container, attempt, stage, id, pid, started, claimed, begun, by);
        }

        /**
         * Says whether this claim belongs to a project's task.
         *
         * @param p The project.
         * @param t The task.
         * @return Whether it does.
         */
        boolean owner(String p, String t) {
            return project.equals(p) && task.equals(t);
        }

        /**
         * Returns this claim held by another process.
         *
         * @param holder The holding process, or 0.
         * @param start Its start, or "".
         * @return A copy.
         */
        Claim held(long holder, String start) {
            return new Claim(
                    project, task, container, attempt, stage, id, holder, start, branch, begun, by);
        }

        /**
         * Returns this claim taken by another start.
         *
         * @param start The start's own value.
         * @return A copy.
         */
        Claim begun(String start) {
            return new Claim(
                    project, task, container, attempt, stage, id, pid, started, branch, start, by);
        }

        /**
         * Returns this claim with what holds the name.
         *
         * @param holder A start's id, {@link #KEEPING} or "".
         * @return A copy.
         */
        Claim by(String holder) {
            return new Claim(
                    project, task, container, attempt, stage, id, pid, started, branch, begun,
                    holder);
        }

        /**
         * Says whether the holding process may still run, the same process that took the claim.
         *
         * @return Whether it may; {@code false} only when it is known to be gone.
         */
        boolean live() {
            return new org.fuin.porelo.core.process.ProcessStarts().holds(pid, started);
        }
    }

    /**
     * A branch at a forge.
     *
     * @param repository The repository's name in its project.
     * @param name The branch's name, without {@code refs/heads/}.
     * @param address Where it is pushed, or "" when nowhere is known.
     */
    record Branch(String repository, String name, String address) {

        /** Whether both would push onto one branch: of one repository, or at one address. */
        boolean meets(final Branch other) {
            return name.equals(other.name)
                    && (repository.equals(other.repository)
                            || !address.isEmpty()
                                    && RepositoryAddress.same(address, other.address));
        }
    }

    private final PoreloPaths paths;

    /**
     * Constructor with the paths the claims live under.
     *
     * @param paths The account's paths.
     */
    ClaimFile(final PoreloPaths paths) {
        this.paths = paths;
    }

    /**
     * Returns the claim file of an actual name.
     *
     * @param container The actual name.
     * @return Its claim file, which need not exist.
     * @throws IllegalArgumentException When the name is no actual task name.
     */
    Path claim(String container) {
        validate(container);
        return paths.tasks().identity(container);
    }

    /**
     * Returns the key a thread's leases are kept under for an actual name.
     *
     * @param container The actual name.
     * @return The claim file's absolute, normal path.
     */
    Path claimKey(String container) {
        return claim(container).toAbsolutePath().normalize();
    }

    /**
     * Refuses a name that is no actual task name.
     *
     * @param container The name.
     * @throws IllegalArgumentException When it is none.
     */
    static void validate(String container) {
        if (!container.matches(org.fuin.porelo.core.project.ContainerName.NAME_PATTERN))
            throw new IllegalArgumentException("Invalid actual task name");
    }

    /**
     * Reads a claim, refusing one that cannot be trusted as the name's.
     *
     * @param container The actual name.
     * @param project The project asking, named in a refusal.
     * @param task The task asking, named in a refusal.
     * @return The claim, or {@code null} when the name has none.
     * @throws TaskReservations.ContainerNameTaken When the claim does not read.
     */
    @Nullable Claim read(String container, String project, String task) {
        try {
            return required(container);
        } catch (NoSuchFileException ex) {
            return null;
        } catch (IOException | RuntimeException ex) {
            throw taken(project, task, container, null);
        }
    }

    /**
     * Reads a claim; an unreadable claim still occupies its actual name, without inventing a
     * logical owner.
     *
     * @param container The actual name.
     * @return The claim, or {@code null} when it is absent or does not read.
     */
    @Nullable Claim known(String container) {
        try {
            return required(container);
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    /**
     * Walks the claims once: every actual name with a claim file that {@code keep} accepts, in the
     * order the directory lists them. Takes no lock.
     *
     * @param keep Whether a name is wanted.
     * @return The names.
     * @throws IOException When the identity directory cannot be read.
     */
    List<String> claimed(java.util.function.Predicate<String> keep) throws IOException {
        final List<String> names = new java.util.ArrayList<>();
        final Path directory =
                java.util.Objects.requireNonNull(
                        claim("porelo-x").getParent(), "a claim has its identity directory");
        if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) return names;
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Unreadable task identities: " + directory);
        try (var files = Files.list(directory)) {
            for (Path file : files.toList()) {
                final String filename = file.getFileName().toString();
                if (!filename.endsWith(".json")) continue;
                final String name = filename.substring(0, filename.length() - 5);
                if (keep.test(name)) names.add(name);
            }
        }
        return names;
    }

    /**
     * Reads and validates a claim: a regular file of at most {@link #MOST_BYTES}, never a link,
     * whose fields agree with each other and with the name.
     *
     * @param container The actual name.
     * @return The claim.
     * @throws NoSuchFileException When the name has no claim.
     * @throws IOException When the claim is no file, too large, unknown or contradictory.
     */
    Claim required(String container) throws IOException {
        validate(container);
        final Path file = paths.tasks().identity(container);
        final var attributes =
                Files.readAttributes(
                        file,
                        java.nio.file.attribute.BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() > MOST_BYTES)
            throw new IOException("Invalid task claim: " + container);
        if (!(Json.parseExact(Files.readString(file)) instanceof Map<?, ?> map)
                || !Long.valueOf(1).equals(map.get("version")))
            throw new IOException("Unknown task claim: " + container);
        final Claim result =
                new Claim(
                        text(map, "project"),
                        text(map, "task"),
                        text(map, "container"),
                        text(map, "attempt"),
                        Stage.valueOf(text(map, "stage")),
                        text(map, "id"),
                        Long.parseLong(text(map, "pid")),
                        text(map, "started"),
                        map.containsKey("branch")
                                ? new Branch(
                                        text(map, "repository"),
                                        text(map, "branch"),
                                        map.containsKey("address") ? text(map, "address") : "")
                                : null,
                        map.containsKey("begun") ? text(map, "begun") : "",
                        map.containsKey("by") ? text(map, "by") : "");
        final boolean unknown =
                result.stage() == Stage.RETIRED
                        && result.project().isEmpty()
                        && result.task().isEmpty()
                        && result.pid() == 0
                        && result.id().isEmpty();
        if (!result.container().equals(container)
                || !unknown
                        && (!result.project()
                                        .matches(org.fuin.porelo.core.project.Project.NAME_PATTERN)
                                || !result.task()
                                        .matches(
                                                org.fuin.porelo.core.project.Project
                                                        .TASK_NAME_PATTERN))
                || result.attempt().isBlank()
                || result.pid() < 0
                || result.pid() > 0 && result.started().isBlank()
                || result.stage() == Stage.CREATED && result.id().isEmpty()
                || !result.id().isEmpty() && !result.id().matches("[0-9a-f]{12,64}"))
            throw new IOException("Contradictory task claim: " + container);
        return result;
    }

    private static String text(Map<?, ?> map, String key) throws IOException {
        if (map.get(key) instanceof String value) return value;
        throw new IOException("Missing task claim field: " + key);
    }

    /**
     * Writes a claim: to a private temporary file in the owner-only identity directory, forced,
     * then moved over the claim it replaces or linked where none is, and the directory forced.
     *
     * @param value The claim.
     * @param replace Whether a readable claim must be there to replace; otherwise a claim already
     *     there makes the link fail.
     * @throws IOException When the claim cannot be written.
     */
    void write(Claim value, boolean replace) throws IOException {
        final Path file = claim(value.container());
        final Path directory =
                java.util.Objects.requireNonNull(
                        file.getParent(), "a claim has its identity directory");
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)
                && !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Invalid identity directory: " + directory);
        Directories.create(directory);
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        final Path temp =
                Files.createTempFile(
                        directory,
                        ".claim-",
                        ".tmp",
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
        try {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("version", 1);
            map.put("project", value.project());
            map.put("task", value.task());
            map.put("container", value.container());
            map.put("attempt", value.attempt());
            map.put("stage", value.stage().name());
            map.put("id", value.id());
            map.put("pid", Long.toString(value.pid()));
            map.put("started", value.started());
            if (!value.begun().isEmpty()) {
                map.put("begun", value.begun());
            }
            if (!value.by().isEmpty()) {
                map.put("by", value.by());
            }
            final Branch branch = value.branch();
            if (branch != null) {
                map.put("repository", branch.repository());
                map.put("branch", branch.name());
                map.put("address", branch.address());
            }
            Files.writeString(temp, Json.write(map) + "\n");
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            if (replace) {
                required(value.container());
                Files.move(
                        temp,
                        file,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.createLink(file, temp);
            }
            try (var channel = FileChannel.open(directory, StandardOpenOption.READ)) {
                channel.force(true);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Returns the refusal of a name held by another owner, or by one that cannot be proved.
     *
     * @param project The project asking.
     * @param task The task asking.
     * @param container The actual name.
     * @param owner The claim that holds it, or {@code null} when no owner is known.
     * @return The refusal.
     */
    static TaskReservations.ContainerNameTaken taken(
            String project, String task, String container, @Nullable Claim owner) {
        return new TaskReservations.ContainerNameTaken(
                container,
                project,
                task,
                owner == null || owner.project().isEmpty() ? null : owner.project(),
                owner == null || owner.task().isEmpty() ? null : owner.task());
    }
}
