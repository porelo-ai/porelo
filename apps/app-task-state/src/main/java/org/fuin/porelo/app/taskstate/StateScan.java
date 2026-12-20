package org.fuin.porelo.app.taskstate;

import static org.fuin.porelo.app.taskstate.ClaimFile.taken;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.kernel.VaultNames;
import org.fuin.porelo.app.taskstate.ClaimFile.Claim;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/**
 * Reads what an actual task name has left on this machine: every state path a task of the name
 * makes, the transport records that name it and the ids its folders record. Read-only and without a
 * lock of its own; the reservations call it under theirs.
 */
final class StateScan {

    private final PoreloPaths paths;

    /**
     * Constructor with the paths the state lives under.
     *
     * @param paths The account's paths.
     */
    StateScan(final PoreloPaths paths) {
        this.paths = paths;
    }

    /**
     * Returns every path a task of the name may have left.
     *
     * @param container The actual name.
     * @return The paths, none of which need exist.
     */
    List<Path> statePaths(String container) {
        return List.of(
                paths.tasks().containerState(container),
                paths.tasks().taskRecord(container),
                paths.messaging().mailbox(container),
                paths.tasks().sessionRecord(container),
                paths.tasks().guide(container),
                paths.tasks().repositories(container),
                paths.tasks().readOnly(container),
                paths.tasks().pinnedRepository(container),
                paths.tasks().given(container),
                paths.tasks().usageRecord(container),
                paths.tasks().clearanceJournal(container),
                paths.xdg().state().resolve("hand-ins").resolve(container + ".jsonl"),
                paths.xdg().state().resolve("builds").resolve(container + ".jsonl"),
                paths.xdg().runtime().resolve("hand-in").resolve(container),
                paths.xdg().runtime().resolve("mcp").resolve(container + ".sock"),
                paths.xdg().runtime().resolve("mcp").resolve(container + ".daemon.sock"));
    }

    /**
     * Refuses a claim whose name has a symbolic link in any of its state paths.
     *
     * @param claim The claim.
     * @throws TaskReservations.ContainerNameTaken When one of them is a link.
     * @throws IOException When a path cannot be read.
     */
    void rejectLinks(Claim claim) throws IOException {
        for (Path path : statePaths(claim.container())) {
            try {
                if (Files.readAttributes(
                                path,
                                java.nio.file.attribute.BasicFileAttributes.class,
                                LinkOption.NOFOLLOW_LINKS)
                        .isSymbolicLink()) {
                    throw taken(claim.project(), claim.task(), claim.container(), claim);
                }
            } catch (NoSuchFileException absent) {
                // Only this namespace is absent; every other one still needs checking.
            }
        }
    }

    /**
     * Says whether the name has state left: any state path there, or a transport record that names
     * it or cannot be read.
     *
     * @param container The actual name.
     * @return Whether it has.
     * @throws IOException When a path or record cannot be read.
     */
    boolean retainedState(String container) throws IOException {
        for (Path file : statePaths(container)) {
            try {
                Files.readAttributes(
                        file,
                        java.nio.file.attribute.BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS);
                return true;
            } catch (NoSuchFileException absent) {
                // Only absence proves this namespace free.
            }
        }
        return transportState(container);
    }

    /**
     * Says whether a transport's address or display record names the name, or is not what a record
     * is: either keeps the name occupied.
     *
     * @param container The actual name.
     * @return Whether one does.
     * @throws IOException When a record cannot be read.
     */
    boolean transportState(String container) throws IOException {
        final Path root = paths.xdg().state().resolve("transport");
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return false;
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return true;
        try (var schemes = Files.list(root)) {
            for (Path scheme : schemes.toList()) {
                if (!Files.isDirectory(scheme, LinkOption.NOFOLLOW_LINKS)) return true;
                for (String kind : List.of("addresses", "displays", "enrolled")) {
                    final Path directory = scheme.resolve(kind);
                    if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) continue;
                    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return true;
                    try (var projects = Files.list(directory)) {
                        for (Path project : projects.toList()) {
                            if (conversationNames(project, container)) return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /** Whether a project's records, one for each of its conversations, name the name. */
    private static boolean conversationNames(Path project, String container) throws IOException {
        if (!Files.isDirectory(project, LinkOption.NOFOLLOW_LINKS)) return true;
        try (var files = Files.list(project)) {
            for (Path file : files.toList()) {
                if (!file.getFileName().toString().endsWith(".json")) continue;
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return true;
                final Object parsed = Json.parse(Files.readString(file));
                if (!(parsed instanceof Map<?, ?> map) || map.containsKey(container)) return true;
            }
        }
        return false;
    }

    /**
     * Says whether a vault entry belongs to the name's task or to its transport account.
     *
     * @param entry The vault entry's name.
     * @param container The actual name.
     * @return Whether it does.
     */
    static boolean scope(String entry, String container) {
        if (entry.startsWith(VaultNames.TASK_PREFIX + container + "/")) return true;
        final String[] parts = entry.split("/");
        return parts.length == 4
                && entry.startsWith(VaultNames.TRANSPORT_PREFIX)
                && parts[2].equals("task")
                && parts[3].equals(container);
    }

    /**
     * Verifies every id the name's folders record independently; an unrecorded container is never
     * adopted.
     *
     * @param claim The name's claim.
     * @return The id both folders agree on, or {@code null} when neither records one.
     * @throws TaskReservations.ContainerNameTaken When a record is no file, does not read, or
     *     contradicts the other or the claim.
     * @throws IOException When a record cannot be read.
     */
    @Nullable String recorded(Claim claim) throws IOException {
        final String name = claim.container();
        String recorded = null;
        for (Path directory :
                List.of(paths.tasks().containerState(name), paths.tasks().taskRecord(name))) {
            final Path file = directory.resolve(Sidecar.RECORDED_ID);
            try {
                final var attributes =
                        Files.readAttributes(
                                file,
                                java.nio.file.attribute.BasicFileAttributes.class,
                                LinkOption.NOFOLLOW_LINKS);
                if (!attributes.isRegularFile())
                    throw taken(claim.project(), claim.task(), name, claim);
            } catch (NoSuchFileException absent) {
                continue;
            }
            final String id = Sidecar.recordedId(directory);
            if (id == null
                    || recorded != null && !id.equals(recorded)
                    || !claim.id().isEmpty() && !claim.id().equals(id))
                throw taken(claim.project(), claim.task(), name, claim);
            recorded = id;
        }
        return recorded;
    }
}
