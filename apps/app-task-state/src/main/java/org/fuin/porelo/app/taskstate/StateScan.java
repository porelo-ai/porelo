package org.fuin.porelo.app.taskstate;

import static org.fuin.porelo.app.taskstate.ClaimFile.taken;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.ClaimFile.Claim;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/**
 * Reads what an actual task name has left on this machine: every state path a task of the name
 * makes, the transport records that name it and the ids its folders record. Read-only and without a
 * lock of its own; the reservations call it under theirs.
 */
public final class StateScan {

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
                paths.tasks().takenFiles(container),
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

    /** What the path that keeps a name's state is. */
    enum Hold {

        /** A task state path, or a current transport record naming the name, no task owns. */
        OWNERLESS,

        /** A transport path whose layout Porelo does not recognize. */
        UNRECOGNIZED,

        /** A path that cannot be read. */
        UNREADABLE
    }

    /**
     * What keeps a name's state: the path that holds it, when one can be named, and what it is.
     *
     * @param blocking The path; {@code null} for a current transport record that names the name.
     * @param hold What the path is.
     */
    record Retained(@Nullable Path blocking, Hold hold) {}

    /**
     * Says what keeps the name's state, in one walk: the first state path there, else the first
     * transport record that names it or that the current layout does not recognize.
     *
     * @param container The actual name.
     * @return What keeps it, or {@code null} when nothing does.
     */
    @Nullable Retained retainedBy(String container) {
        for (Path file : statePaths(container)) {
            try {
                Files.readAttributes(
                        file,
                        java.nio.file.attribute.BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS);
                return new Retained(file, Hold.OWNERLESS);
            } catch (NoSuchFileException absent) {
                // Only absence proves this namespace free.
            } catch (IOException unread) {
                // A path that does not read is no proof of a free name.
                return new Retained(file, Hold.UNREADABLE);
            }
        }
        final UnrecognizedState.Finding found = UnrecognizedState.first(paths, container);
        if (found == null) return null;
        return switch (found.kind()) {
            case NAMES -> new Retained(null, Hold.OWNERLESS);
            case UNRECOGNIZED -> new Retained(found.path(), Hold.UNRECOGNIZED);
            case UNREADABLE -> new Retained(found.path(), Hold.UNREADABLE);
        };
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

    /**
     * Walks the transport records under {@code state/transport} and names what their current
     * layout, {@code <scheme>/<kind>/<project>/<conversation>.json} for the kinds {@code
     * addresses}, {@code displays} and {@code enrolled}, does not recognize. Such state keeps every
     * task name taken, so a start's refusal and the doctor both name each path from this one walk.
     * Read-only: nothing found is moved, rewritten or followed, and a symbolic link is named as
     * itself.
     */
    public static final class UnrecognizedState {

        /** The kinds of record whose entries name a task's container. */
        private static final List<String> KINDS = List.of("addresses", "displays", "enrolled");

        /** The largest record read, in bytes: a larger one is no record Porelo writes. */
        static final int MOST_BYTES = 1024 * 1024;

        /** What a path found is. */
        public enum Kind {

            /** Not what the current layout keeps there: an older layout's file, a link, no map. */
            UNRECOGNIZED,

            /** A directory or record that could not be read. */
            UNREADABLE,

            /**
             * A current record that names the container asked about. Only a start's walk for one
             * container finds it; {@link #transport(PoreloPaths)} asks for none and never lists it.
             */
            NAMES
        }

        /**
         * One path the walk found.
         *
         * @param path The path, as it lies under the account's state.
         * @param kind What it is.
         */
        public record Finding(Path path, Kind kind) {}

        /** Receives each finding; answers whether the walk stops there. */
        @FunctionalInterface
        private interface Sink {
            boolean stop(Finding finding);
        }

        /** One path's part of the walk; answers whether the walk stops. */
        @FunctionalInterface
        private interface Step {
            boolean stop(Path path);
        }

        private UnrecognizedState() {
            throw new UnsupportedOperationException("Utility class");
        }

        /**
         * Returns every path under the transport records the current layout does not recognize, and
         * every one that could not be read, in the order the walk meets them.
         *
         * @param paths The account's paths.
         * @return The findings, none of kind {@link Kind#NAMES}.
         */
        public static List<Finding> transport(final PoreloPaths paths) {
            final List<Finding> all = new ArrayList<>();
            walk(
                    paths,
                    null,
                    finding -> {
                        all.add(finding);
                        return false;
                    });
            return List.copyOf(all);
        }

        /**
         * Returns the first path that keeps a container's name: a record naming it, or one the
         * layout does not recognize or that cannot be read. The walk stops there.
         *
         * @param paths The account's paths.
         * @param container The actual name.
         * @return The finding, or {@code null} when nothing under the transport records keeps the
         *     name.
         */
        static @Nullable Finding first(final PoreloPaths paths, final String container) {
            final List<Finding> first = new ArrayList<>(1);
            walk(
                    paths,
                    container,
                    finding -> {
                        first.add(finding);
                        return true;
                    });
            return first.isEmpty() ? null : first.get(0);
        }

        /**
         * Shows a path on one line: a control, format, separator or unassigned character becomes
         * {@code ?}, so a name never steers a terminal or hides what it is.
         *
         * @param path The path.
         * @return Its shown form.
         */
        public static String shown(final Path path) {
            final StringBuilder plain = new StringBuilder();
            path.toString()
                    .codePoints()
                    .forEach(point -> plain.appendCodePoint(plain(point) ? point : '?'));
            return plain.toString();
        }

        /**
         * Says whether a path shows as it is, so a command that names it can be copied.
         *
         * @param path The path.
         * @return Whether {@link #shown(Path)} leaves it unchanged.
         */
        public static boolean showsAsItIs(final Path path) {
            return path.toString().codePoints().allMatch(UnrecognizedState::plain);
        }

        private static boolean plain(final int point) {
            final int type = Character.getType(point);
            return !Character.isISOControl(point)
                    && type != Character.FORMAT
                    && type != Character.LINE_SEPARATOR
                    && type != Character.PARAGRAPH_SEPARATOR
                    && type != Character.UNASSIGNED
                    && type != Character.PRIVATE_USE
                    && type != Character.SURROGATE;
        }

        private static void walk(
                final PoreloPaths paths, final @Nullable String container, final Sink sink) {
            checked(
                    paths.xdg().state().resolve("transport"),
                    sink,
                    root ->
                            each(
                                    root,
                                    sink,
                                    scheme ->
                                            checked(
                                                    scheme,
                                                    sink,
                                                    found -> kinds(found, container, sink))));
        }

        /** Walks a scheme's kinds of record that name a task's container. */
        private static boolean kinds(
                final Path scheme, final @Nullable String container, final Sink sink) {
            for (final String kind : KINDS) {
                if (checked(
                        scheme.resolve(kind),
                        sink,
                        directory -> projects(directory, container, sink))) return true;
            }
            return false;
        }

        /**
         * Walks a kind's entries, one directory per project; a file there, such as the older
         * layout's record of a whole project, is named.
         */
        private static boolean projects(
                final Path kind, final @Nullable String container, final Sink sink) {
            return each(
                    kind,
                    sink,
                    project -> checked(project, sink, found -> records(found, container, sink)));
        }

        /** Walks a project's records, one per conversation. */
        private static boolean records(
                final Path project, final @Nullable String container, final Sink sink) {
            return each(project, sink, file -> record(file, container, sink));
        }

        /**
         * Goes into a path that is a real directory; names one that is anything else, a link
         * included, and one whose own attributes do not read. An absent path is passed by.
         */
        private static boolean checked(final Path path, final Sink sink, final Step inside) {
            final BasicFileAttributes attributes;
            try {
                attributes =
                        Files.readAttributes(
                                path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException gone) {
                return false;
            } catch (IOException unread) {
                return sink.stop(new Finding(path, Kind.UNREADABLE));
            }
            if (!attributes.isDirectory()) return sink.stop(new Finding(path, Kind.UNRECOGNIZED));
            return inside.stop(path);
        }

        /** Hands each entry of a directory on as it is listed; one that does not list is named. */
        private static boolean each(final Path directory, final Sink sink, final Step step) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
                for (final Path entry : entries) {
                    if (step.stop(entry)) return true;
                }
                return false;
            } catch (NoSuchFileException gone) {
                return false;
            } catch (IOException | DirectoryIteratorException unread) {
                return sink.stop(new Finding(directory, Kind.UNREADABLE));
            }
        }

        private static boolean record(
                final Path file, final @Nullable String container, final Sink sink) {
            // Only a record is read: a staged write or a lock beside it keeps no task's name.
            if (!String.valueOf(file.getFileName()).endsWith(".json")) return false;
            final BasicFileAttributes attributes;
            try {
                attributes =
                        Files.readAttributes(
                                file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException gone) {
                return false;
            } catch (IOException unread) {
                return sink.stop(new Finding(file, Kind.UNREADABLE));
            }
            // Too large a record is not read: Porelo writes none so large.
            if (!attributes.isRegularFile() || attributes.size() > MOST_BYTES)
                return sink.stop(new Finding(file, Kind.UNRECOGNIZED));
            final @Nullable Object parsed;
            try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                final byte[] read = in.readNBytes(MOST_BYTES + 1);
                if (read.length > MOST_BYTES)
                    return sink.stop(new Finding(file, Kind.UNRECOGNIZED));
                parsed = Json.parse(new String(read, StandardCharsets.UTF_8));
            } catch (NoSuchFileException gone) {
                return false;
            } catch (JsonException notJson) {
                return sink.stop(new Finding(file, Kind.UNRECOGNIZED));
            } catch (IOException unread) {
                return sink.stop(new Finding(file, Kind.UNREADABLE));
            }
            if (!(parsed instanceof Map<?, ?> map))
                return sink.stop(new Finding(file, Kind.UNRECOGNIZED));
            return container != null
                    && map.containsKey(container)
                    && sink.stop(new Finding(file, Kind.NAMES));
        }
    }
}
