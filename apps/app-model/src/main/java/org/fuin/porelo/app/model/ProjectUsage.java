package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.wire.Sidecar;
import org.fuin.porelo.wire.TaskProfile;

/**
 * Reads what the projects' durable records say of their use: when each was last used, from the task
 * records and their mailboxes, and what waits for review in each project's mirrors. Asks no
 * container.
 */
final class ProjectUsage {

    /** Suffix of a mirror directory, which is a bare repository. */
    private static final String MIRROR_SUFFIX = ".git";

    private final java.util.function.Supplier<PoreloPaths> paths;
    private final CommandRunner runner;

    /** Creates a reader from the paths and command runner used by its inventory. */
    ProjectUsage(final PoreloPaths paths, final CommandRunner runner) {
        this(() -> paths, runner);
    }

    /** Creates a use reader without resolving the account paths during composition. */
    ProjectUsage(final java.util.function.Supplier<PoreloPaths> paths, final CommandRunner runner) {
        this.paths = java.util.Objects.requireNonNull(paths, "paths");
        this.runner = java.util.Objects.requireNonNull(runner, "runner");
    }

    /**
     * Reads durable use without asking containers: each task's recorded start and the events in its
     * mailbox's log.
     *
     * @return Each project's latest use, by project name; one with none readable is left out.
     */
    Map<String, Instant> lastUses() {
        final Map<String, Instant> used = new LinkedHashMap<>();
        final Path tasks = paths.get().tasks().taskRecord("");
        if (!Files.isDirectory(tasks)) {
            return used;
        }
        try (Stream<Path> entries = Files.list(tasks)) {
            for (final Path state : entries.filter(Files::isDirectory).toList()) {
                final String project;
                try {
                    project = Sidecar.readFrom(state.resolve("sidecar.json")).project();
                } catch (IOException | RuntimeException ex) {
                    // An unreadable task must not hide use recorded by the others.
                    continue;
                }
                final TaskProfile profile = TaskProfile.readFrom(state);
                if (profile != null) {
                    recordUse(used, project, profile.startedAt());
                }
                final Path record =
                        new Mailbox(paths.get().messaging().mailbox(state.getFileName().toString()))
                                .record()
                                .resolve("log.jsonl");
                try (Stream<String> lines = Files.lines(record)) {
                    lines.forEach(line -> recordEventUse(used, project, line));
                } catch (IOException | java.io.UncheckedIOException ex) {
                    // A missing or unreadable mailbox does not erase the task's start.
                    continue;
                }
            }
        } catch (IOException | java.io.UncheckedIOException ex) {
            // A listing keeps whatever use could be read before a directory disappeared.
        }
        return used;
    }

    /**
     * Records the time of one mailbox event, when the line is one that says it.
     *
     * @param used Each project's latest use so far, which this may move on.
     * @param project The project whose task logged the event.
     * @param line One line of the log; an incomplete or foreign one records nothing.
     */
    static void recordEventUse(Map<String, Instant> used, String project, String line) {
        try {
            if (Json.parse(line) instanceof Map<?, ?> event
                    && event.get("at") instanceof String at) {
                recordUse(used, project, at);
            }
        } catch (RuntimeException ex) {
            // An incomplete append must not hide earlier complete events.
        }
    }

    /**
     * Records one use, kept only where it is later than the project's latest so far.
     *
     * @param used Each project's latest use so far, which this may move on.
     * @param project The project.
     * @param at When, ISO-8601; one that does not parse records nothing.
     */
    static void recordUse(Map<String, Instant> used, String project, String at) {
        try {
            used.merge(
                    project,
                    Instant.parse(at),
                    (before, after) -> before.isAfter(after) ? before : after);
        } catch (java.time.format.DateTimeParseException ex) {
            // Old or damaged records have no usable timestamp.
        }
    }

    /**
     * Counts what is waiting in one mirror.
     *
     * @param mirror The bare mirror, which need not exist.
     * @return How many pushes are waiting, zero when it cannot be asked.
     */
    int pendingInMirror(Path mirror) {
        if (!MirrorFile.present(mirror)) {
            return 0;
        }
        try {
            return new GitGate(runner, mirror, GateMode.GATEKEEPING, null).pending().size();
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    /**
     * Returns where a project's own mirror is, whether or not it exists.
     *
     * @param name Project name.
     * @return The bare mirror's directory.
     */
    Path mirrorOf(String name) {
        return paths.get().xdg().data().resolve("mirrors").resolve(name + MIRROR_SUFFIX);
    }

    /**
     * Returns the projects that have a mirror of their own, by the mirrors directory.
     *
     * @return Their names, sorted; empty when the directory is not there or cannot be read.
     */
    List<String> mirroredNames() {
        final Path mirrors = paths.get().xdg().data().resolve("mirrors");
        if (!Files.isDirectory(mirrors)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(mirrors)) {
            final List<String> names = new ArrayList<>();
            entries.filter(Files::isDirectory)
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(MIRROR_SUFFIX))
                    .forEach(
                            name ->
                                    names.add(
                                            name.substring(
                                                    0, name.length() - MIRROR_SUFFIX.length())));
            names.sort(String::compareTo);
            return List.copyOf(names);
        } catch (java.io.IOException ex) {
            return List.of();
        }
    }

    /**
     * Counts what is waiting for review in a project's mirror.
     *
     * <p>Asked of git rather than counted as files under {@code refs/}: a mirror that has been
     * packed keeps its refs in one file, and a loose-file count would report a queue as empty the
     * first time git tidied up. The gate is built straight from the mirror path, without a project
     * file, because this is exactly the case where there may not be one - and the mode does not
     * enter into listing what has arrived.
     */
    /**
     * Counts what is waiting for review across every repository of a project.
     *
     * <p><strong>Every mirror, not the project's own.</strong> A project is a unit of work over one
     * or more repositories, and each keeps its own mirror; counting only the first would report a
     * number that silently excludes repositories - worse than reporting none, because a number that
     * is there is read as the answer. Found by the interface, which asked whether this already
     * counted them all.
     *
     * @param name Project name.
     * @return How many pushes are waiting, across all of its mirrors.
     */
    int pendingIn(String name) {
        int waiting = 0;
        for (final Path mirror : mirrorsOf(name)) {
            try {
                waiting += new GitGate(runner, mirror, GateMode.GATEKEEPING, null).pending().size();
            } catch (RuntimeException ex) {
                // A directory that is not a repository, or a git that would not run. Neither is
                // worth failing a listing for, and neither is worth losing the other mirrors over.
                continue;
            }
        }
        return waiting;
    }

    /**
     * Returns every mirror a project has, its own repository's first.
     *
     * <p>Read from disk rather than from the project file, for the reason the deletion path reads
     * it that way: a mirror holds pushes nobody has reviewed, and it outlives the file that named
     * it.
     *
     * @param name Project name.
     * @return Existing bare mirrors, in a fixed order.
     */
    private List<Path> mirrorsOf(String name) {
        final Path mirrors = paths.get().xdg().data().resolve("mirrors");
        final List<Path> found = new java.util.ArrayList<>();
        final Path own = mirrorOf(name);
        if (Files.isDirectory(own)) {
            found.add(own);
        }
        final Path named = mirrors.resolve(name);
        if (Files.isDirectory(named)) {
            try (java.util.stream.Stream<Path> entries = Files.list(named)) {
                found.addAll(
                        entries.filter(Files::isDirectory)
                                .filter(path -> path.getFileName().toString().endsWith(".git"))
                                .sorted(java.util.Comparator.comparing(Path::toString))
                                .toList());
            } catch (java.io.IOException ex) {
                // The project's own mirror is still an answer, and a listing is not the place to
                // fail over a directory that cannot be read.
                return List.copyOf(found);
            }
        }
        return List.copyOf(found);
    }
}
