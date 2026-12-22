package org.fuin.porelo.app.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.GatePaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.SourceInputs;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The source repositories a task works on, as its start settled them.
 *
 * <p><strong>The only word on where a task's work goes.</strong> It is written once, at the start,
 * outside everything the task can reach, and a release reads nothing else: no line of a commit, no
 * remote and no address kept since.
 *
 * @param start The commit the task started from, or "" without sources.
 * @param all The sources, by directory.
 */
public record TaskSources(String start, List<Source> all) {

    /** Durable, host-owned start information. */
    public static final String FILE = "sources.json";

    /** A task on one repository without subtrees. */
    public static final TaskSources NONE = new TaskSources("", List.of());

    /**
     * One source.
     *
     * @param directory Its directory in the checkout.
     * @param address Where its changes go.
     * @param branch The branch there they go to.
     * @param pushChecked Whether its forge said at the start that the person may push.
     * @param split The source's commit the directory was last taken at.
     * @param commit The checkout's commit that took it.
     * @param build Where a person keeps that its builds are read, or {@code null} for none.
     */
    public record Source(
            String directory,
            String address,
            String branch,
            boolean pushChecked,
            String split,
            String commit,
            SubtreeSources.@Nullable Build build) {

        /** A source with no build source of its own. */
        public Source(
                final String directory,
                final String address,
                final String branch,
                final boolean pushChecked,
                final String split,
                final String commit) {
            this(directory, address, branch, pushChecked, split, commit, null);
        }

        /**
         * Returns this source with where its builds are read.
         *
         * @param kept What a person keeps, or {@code null} for nothing.
         * @return The source.
         */
        public Source readBy(final SubtreeSources.@Nullable Build kept) {
            return new Source(directory, address, branch, pushChecked, split, commit, kept);
        }

        /** Judges each value again: a record is a file. */
        public Source {
            SourceInputs.prefix(directory);
            SourceInputs.address(address, true);
            SourceInputs.branch(branch);
            SourceInputs.commit(split);
            SourceInputs.commit(commit);
        }

        /** Never the address, which can name a private repository. */
        @Override
        public String toString() {
            return "Source[" + directory + "]";
        }

        private Map<String, Object> asMap() {
            final Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("directory", directory);
            fields.put("address", address);
            fields.put("branch", branch);
            fields.put("pushChecked", pushChecked);
            fields.put("split", split);
            fields.put("commit", commit);
            if (build != null) {
                final Map<String, Object> read = new LinkedHashMap<>();
                read.put("adapter", build.adapter());
                read.put("address", build.address());
                read.put("api", build.api());
                read.put("credential", build.credential());
                read.put("logs", build.logs());
                fields.put("build", read);
            }
            return fields;
        }
    }

    /** Constructor. */
    public TaskSources {
        if (!all.isEmpty()) {
            SourceInputs.commit(start);
        }
        all = List.copyOf(all);
    }

    /**
     * Returns the contract's {@code TaskSource} of each.
     *
     * @param pushes What each got so far, by directory.
     * @param builds What is known of each one's builds, by directory.
     * @return One entry for each source.
     */
    public List<Map<String, Object>> listed(
            final Map<String, SourceReleases.Push> pushes,
            final Map<String, TaskBuilds.SourceView> builds) {
        return all.stream()
                .map(
                        source -> {
                            final Map<String, Object> fields = new LinkedHashMap<>();
                            fields.put("directory", source.directory());
                            fields.put("address", source.address());
                            fields.put("branch", source.branch());
                            fields.put("pushChecked", source.pushChecked());
                            final SourceReleases.Push push = pushes.get(source.directory());
                            if (push != null) {
                                fields.put("push", push.asMap());
                            }
                            final TaskBuilds.SourceView seen =
                                    builds.getOrDefault(
                                            source.directory(), TaskBuilds.SourceView.NONE);
                            fields.put(
                                    "builds",
                                    seen.builds().stream().map(TaskBuilds.Seen::asMap).toList());
                            fields.put("buildReader", seen.reader());
                            fields.put("buildProblem", seen.problem());
                            if (seen.credential() != null) {
                                fields.put("buildsCredential", seen.credential().asMap());
                            }
                            return fields;
                        })
                .toList();
    }

    /**
     * Reads a record for a listing, which one task's broken record must not end.
     *
     * @param state The folder it is in.
     * @return The sources; none where the record does not read, which its release then refuses.
     */
    static TaskSources listed(final Path state) {
        try {
            return readFrom(state);
        } catch (final ProjectException | UncheckedIOException ex) {
            return NONE;
        }
    }

    /** Writes the sources where task state is saved; nothing for a task without any. */
    public void writeTo(final Path state) {
        if (all.isEmpty()) {
            return;
        }
        try {
            Files.writeString(
                    state.resolve(FILE),
                    Json.write(
                            Map.of(
                                    "start",
                                    start,
                                    "sources",
                                    all.stream().map(Source::asMap).toList())));
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not record the task's sources", ex);
        }
    }

    /** Keeps them with pending work, which outlives a removed task's state. */
    public void writeForGate(final Path mirror, final String task) {
        final Path record = gateRecord(mirror, task);
        try {
            Directories.create(record);
            // An earlier task of the name left its own.
            Files.deleteIfExists(record.resolve(FILE));
            Files.deleteIfExists(record.resolve(SourceReleases.FILE));
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not record the pending work's sources", ex);
        }
        writeTo(record);
    }

    /** Reads what was kept with a mirror's pending work. */
    public static TaskSources waiting(final Path mirror, final String task) {
        return readFrom(gateRecord(mirror, task));
    }

    private static Path gateRecord(final Path mirror, final String task) {
        if (!task.matches(Project.TASK_NAME_PATTERN)) {
            throw new ProjectException("the pending work must have a task name");
        }
        return GatePaths.taskStart(mirror, task);
    }

    /**
     * Reads a record.
     *
     * @param state The folder it is in.
     * @return The sources; none without a record.
     * @throws ProjectException When the record does not read, since a release would otherwise leave
     *     a source's changes out in silence.
     */
    public static TaskSources readFrom(final Path state) {
        final Path file = state.resolve(FILE);
        if (!Files.exists(file)) {
            return NONE;
        }
        try {
            if (Json.parse(Files.readString(file)) instanceof Map<?, ?> doc
                    && doc.get("start") instanceof String start
                    && doc.get("sources") instanceof List<?> written) {
                final List<Source> read = new ArrayList<>();
                for (final Object each : written) {
                    final Source source = source(each);
                    if (source == null) {
                        throw unreadable();
                    }
                    read.add(source);
                }
                return new TaskSources(start, read);
            }
            throw unreadable();
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not read the task's sources", ex);
        } catch (final GateException ex) {
            throw unreadable();
        }
    }

    private static ProjectException unreadable() {
        return new ProjectException("the task's record of its sources cannot be read");
    }

    private static @Nullable Source source(final Object written) {
        return written instanceof Map<?, ?> map
                        && map.get("directory") instanceof String directory
                        && map.get("address") instanceof String address
                        && map.get("branch") instanceof String branch
                        && map.get("pushChecked") instanceof Boolean pushChecked
                        && map.get("split") instanceof String split
                        && map.get("commit") instanceof String commit
                ? new Source(
                        directory,
                        address,
                        branch,
                        pushChecked,
                        split,
                        commit,
                        build(map.get("build")))
                : null;
    }

    private static SubtreeSources.@Nullable Build build(final @Nullable Object written) {
        if (written == null) {
            return null;
        }
        if (written instanceof Map<?, ?> map
                && map.get("adapter") instanceof String adapter
                && map.get("address") instanceof String address) {
            return new SubtreeSources.Build(
                    adapter,
                    address,
                    text(map.get("api")),
                    text(map.get("credential")),
                    text(map.get("logs")));
        }
        throw unreadable();
    }

    private static @Nullable String text(final @Nullable Object value) {
        return value instanceof String text ? text : null;
    }

    /** Reads live state first, then its durable copy after a restart. */
    public static TaskSources recorded(final PoreloContext context, final String container) {
        final TaskSources live = readFrom(context.paths().tasks().containerState(container));
        return live.all().isEmpty()
                ? readFrom(context.paths().tasks().taskRecord(container))
                : live;
    }
}
