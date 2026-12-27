package org.fuin.porelo.app.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.GatePaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.gate.HeldGit;
import org.fuin.porelo.gate.SourceInputs;
import org.fuin.porelo.gate.SourceRemote;
import org.fuin.porelo.gate.SubtreeRelease;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Releases a task's work to each source repository it works on, and keeps what each of them got.
 *
 * <p>One release of a task at a time, whoever asks: the terminal, the daemon and the task's gate
 * are three processes. What is about to be sent is kept before it is sent, so a release that was
 * cut off goes on from what it did.
 */
public final class SourceReleases {

    /** What each source got, beside the start's record of the sources. */
    public static final String FILE = "releases.json";

    private static final String LOCK = "releases.lock";

    /** Sends one source's changes; {@link SubtreeRelease#release}. */
    @FunctionalInterface
    public interface Sender {

        /**
         * Sends them.
         *
         * @param source The source.
         * @param reviewed The commit to release.
         * @param sent What this task sent there before.
         * @param journal Keeps a commit before it is sent.
         * @return What came of it.
         */
        SubtreeRelease.Result send(
                SubtreeRelease.Source source,
                String reviewed,
                List<String> sent,
                SubtreeRelease.Journal journal);
    }

    /**
     * What one source got.
     *
     * @param directory Its directory.
     * @param address Its address.
     * @param branch The branch there.
     * @param state How the last release ended.
     * @param commit The commit split out, or "" unless pushed.
     * @param at When it was pushed, ISO-8601 UTC, or "" unless pushed.
     * @param detail Why, for a person, or "".
     * @param held Whether its branch holds a commit of the task, put there by this release or by an
     *     earlier one whatever became of this; not in the contract's fields.
     */
    public record Push(
            String directory,
            String address,
            String branch,
            SubtreeRelease.State state,
            String commit,
            String at,
            String detail,
            boolean held) {

        /** One whose branch holds what this release put there, or nothing. */
        public Push(
                final String directory,
                final String address,
                final String branch,
                final SubtreeRelease.State state,
                final String commit,
                final String at,
                final String detail) {
            this(directory, address, branch, state, commit, at, detail, !commit.isEmpty());
        }

        /** Never the address, which can name a private repository. */
        @Override
        public String toString() {
            return "Push[" + directory + ", " + state + "]";
        }

        /** Whether this source holds what it should. */
        public boolean complete() {
            return state == SubtreeRelease.State.PUSHED || state == SubtreeRelease.State.UNCHANGED;
        }

        /**
         * Returns the contract's {@code SourcePush}.
         *
         * @return The fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("directory", directory);
            fields.put("address", address);
            fields.put("branch", branch);
            fields.put("state", state.name().toLowerCase(java.util.Locale.ROOT));
            fields.put("commit", commit);
            fields.put("at", at);
            fields.put("detail", detail);
            return fields;
        }
    }

    /** What is kept of one source; commit and time are its last push that went, in every state. */
    private record Entry(
            SubtreeRelease.State state,
            String commit,
            String at,
            String detail,
            List<String> sent) {

        private Map<String, Object> asMap() {
            return Map.of(
                    "state", state.name(),
                    "commit", commit,
                    "at", at,
                    "detail", detail,
                    "sent", sent);
        }
    }

    /**
     * The whole record: the commit the gate is passing on, the one a release is wanted of, and each
     * source's entry.
     */
    private record Kept(String prepared, String wanted, Map<String, Entry> entries) {

        static final Kept NOTHING = new Kept("", "", Map.of());

        /** The commit not every source has, the last one first. */
        String open() {
            return prepared.isEmpty() ? wanted : prepared;
        }
    }

    private final Sender sender;

    private final Clock clock;

    /** Told each source that holds what was pushed there, with its task. */
    private final java.util.function.BiConsumer<String, TaskSources.Source> pushed;

    SourceReleases(final Sender sender, final Clock clock) {
        this(sender, clock, (task, source) -> {});
    }

    SourceReleases(
            final Sender sender,
            final Clock clock,
            final java.util.function.BiConsumer<String, TaskSources.Source> pushed) {
        this.sender = sender;
        this.clock = clock;
        this.pushed = pushed;
    }

    /**
     * Returns the real one.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param repository The repository's name.
     * @param mirror Its mirror.
     * @param limit How long one command that reaches a source may take.
     * @param pushed Told each source that holds what was pushed there, with its task; what it
     *     throws never fails the release.
     * @return The service.
     */
    public static SourceReleases of(
            final PoreloContext context,
            final String project,
            final String repository,
            final Path mirror,
            final Duration limit,
            final java.util.function.BiConsumer<String, TaskSources.Source> pushed) {
        final SubtreeRelease release =
                new SubtreeRelease(
                        HeldGit.of(GateSupport.unattended(context), context.limits()),
                        mirror,
                        new SourceRemote(
                                GateSupport.unattended(context),
                                GateSupport.credentials(context, project, repository),
                                lent -> UpstreamProbe.bounded(lent, context.limits()),
                                limit));
        return new SourceReleases(release::release, Clock.systemUTC(), pushed);
    }

    /**
     * Names the files a task changed in no source's directory.
     *
     * @param context The machine.
     * @param mirror The mirror that holds the work.
     * @param sources The task's sources.
     * @param commit The work.
     * @return The files.
     */
    public static List<String> outside(
            final PoreloContext context,
            final Path mirror,
            final TaskSources sources,
            final String commit) {
        return SubtreeRelease.outside(
                HeldGit.of(GateSupport.unattended(context), context.limits()),
                mirror,
                sources.start(),
                commit,
                sources.all().stream().map(TaskSources.Source::directory).toList());
    }

    /**
     * Keeps that the gate is about to pass a commit on, so that its release is not lost when the
     * gate ends, or its disk is full, right after the upstream took it.
     *
     * @param mirror The mirror.
     * @param task The task.
     * @param commit The commit, or "" when the upstream refused it.
     */
    public static void prepare(final Path mirror, final String task, final String commit) {
        if (!commit.isEmpty()) {
            SourceInputs.commit(commit);
        }
        if (TaskSources.waiting(mirror, task).all().isEmpty()) {
            return;
        }
        final Path folder = folder(mirror, task);
        locked(
                folder.resolve("wanted.lock"),
                () -> {
                    final Kept kept = read(folder);
                    write(folder, new Kept(commit, kept.wanted(), kept.entries()));
                    return kept;
                });
    }

    /**
     * Settles a commit the gate was passing on when it ended: wanted when the upstream took it.
     *
     * @param mirror The mirror.
     * @param task The task.
     * @param went Whether the gate's own record says that a commit went to the upstream.
     */
    public static void settle(
            final Path mirror, final String task, final java.util.function.Predicate<String> went) {
        if (TaskSources.waiting(mirror, task).all().isEmpty()) {
            return;
        }
        final String prepared = read(folder(mirror, task)).prepared();
        if (prepared.isEmpty()) {
            return;
        }
        if (went.test(prepared)) {
            want(mirror, task, prepared);
        } else {
            prepare(mirror, task, "");
        }
    }

    /**
     * Keeps that a commit is to be released, before anyone is told that it will be.
     *
     * @param mirror The mirror.
     * @param task The task.
     * @param commit The commit.
     * @return Whether the task has sources at all.
     */
    public static boolean want(final Path mirror, final String task, final String commit) {
        SourceInputs.commit(commit);
        if (TaskSources.waiting(mirror, task).all().isEmpty()) {
            return false;
        }
        final Path folder = folder(mirror, task);
        locked(
                folder.resolve("wanted.lock"),
                () -> {
                    final Kept kept = read(folder);
                    write(
                            folder,
                            new Kept(
                                    commit.equals(kept.prepared()) ? "" : kept.prepared(),
                                    commit,
                                    kept.entries()));
                    return kept;
                });
        return true;
    }

    /**
     * Releases the commit that was wanted last, if it is not released yet.
     *
     * @param mirror The mirror.
     * @param task The task.
     * @return What each source got; empty when nothing was open.
     */
    public List<Push> releaseWanted(final Path mirror, final String task) {
        final Path folder = folder(mirror, task);
        return locked(
                folder.resolve(LOCK),
                () -> {
                    final String wanted = read(folder).wanted();
                    if (wanted.isEmpty()) {
                        return List.of();
                    }
                    final List<Push> pushes = released(mirror, task, wanted);
                    if (!pushes.stream().allMatch(Push::complete)) {
                        // Still wanted: the task's next push, its gate's end or next start tries it
                        // again.
                        return pushes;
                    }
                    noLongerWanted(folder, wanted);
                    return pushes;
                });
    }

    /**
     * Releases a commit to every source of a task.
     *
     * @param mirror The mirror that holds it.
     * @param task The task.
     * @param commit The commit a person reviewed, or the task's gate passed on.
     * @return What each source got, by directory; none for a task without sources.
     * @throws ProjectException When the start's record of the sources does not read.
     */
    public List<Push> release(final Path mirror, final String task, final String commit) {
        if (TaskSources.waiting(mirror, task).all().isEmpty()) {
            return List.of();
        }
        final Path folder = folder(mirror, task);
        return locked(
                folder.resolve(LOCK),
                () -> {
                    final List<Push> pushes = released(mirror, task, commit);
                    if (pushes.stream().allMatch(Push::complete)) {
                        noLongerWanted(folder, commit);
                    }
                    return pushes;
                });
    }

    /**
     * Releases a commit that is open, and nothing once a later one took its place: what a person
     * asked for may have waited behind the release of newer work, which it must never undo.
     *
     * @param mirror The mirror that holds it.
     * @param task The task.
     * @param commit The commit a person names.
     * @return What each source got, or {@code null} when that commit is not open.
     */
    public @Nullable List<Push> releaseOpen(
            final Path mirror, final String task, final String commit) {
        final Path folder = folder(mirror, task);
        final List<Push> released =
                locked(
                        folder.resolve(LOCK),
                        () -> {
                            if (!read(folder).open().equals(commit)) {
                                return List.of();
                            }
                            final List<Push> pushes = released(mirror, task, commit);
                            if (pushes.stream().allMatch(Push::complete)) {
                                noLongerWanted(folder, commit);
                            }
                            return pushes;
                        });
        return released.isEmpty() ? null : released;
    }

    /** A commit every source has; a later one asked for meanwhile stays wanted. */
    private static void noLongerWanted(final Path folder, final String commit) {
        locked(
                folder.resolve("wanted.lock"),
                () -> {
                    final Kept now = read(folder);
                    if (now.prepared().equals(commit)) {
                        write(
                                folder,
                                new Kept(
                                        "",
                                        now.wanted().equals(commit) ? "" : now.wanted(),
                                        now.entries()));
                    } else if (now.wanted().equals(commit)) {
                        write(folder, new Kept(now.prepared(), "", now.entries()));
                    }
                    return now;
                });
    }

    /**
     * Returns the commit a task's gate passed on that not every source has yet.
     *
     * @param mirror The mirror, which need not exist.
     * @param task The task.
     * @param sources The task's sources, as its start recorded them.
     * @return The commit, or "" when none is open or the record does not read.
     */
    public static String open(final Path mirror, final String task, final TaskSources sources) {
        try {
            return !sources.all().isEmpty() && TaskSources.waiting(mirror, task).equals(sources)
                    ? read(folder(mirror, task)).open()
                    : "";
        } catch (final ProjectException | UncheckedIOException ex) {
            return "";
        }
    }

    /**
     * Says whether a commit the task's gate passed on is not at every source yet; unlike {@link
     * #open}, a record that does not read is no answer.
     *
     * @param mirror The mirror, which need not exist.
     * @param task The task.
     * @param sources The task's sources, as its start recorded them.
     * @return Whether one is under way.
     * @throws ProjectException When a record does not read.
     */
    public static boolean underWay(
            final Path mirror, final String task, final TaskSources sources) {
        return !sources.all().isEmpty()
                && TaskSources.waiting(mirror, task).equals(sources)
                && !read(folder(mirror, task)).open().isEmpty();
    }

    private List<Push> released(final Path mirror, final String task, final String commit) {
        final Path folder = folder(mirror, task);
        final TaskSources sources = TaskSources.waiting(mirror, task);
        final List<Push> pushes = new ArrayList<>();
        for (final TaskSources.Source source : sources.all()) {
            final Entry before = read(folder).entries().get(source.directory());
            final Entry after = released(mirror, task, sources, source, commit, before);
            keep(mirror, task, sources, source.directory(), after);
            pushes.add(push(source, after));
            if (after.state() == SubtreeRelease.State.PUSHED) {
                followed(task, source);
            }
        }
        return pushes;
    }

    /** The work is out whether or not its builds can be followed. */
    private void followed(final String task, final TaskSources.Source source) {
        try {
            pushed.accept(task, source);
        } catch (final RuntimeException ex) {
            ProgramLog.failed(
                    "porelo: the builds of a source of "
                            + task
                            + " are not followed: "
                            + ex.getClass().getSimpleName(),
                    "the builds of a released source are not followed",
                    ex);
        }
    }

    private Entry released(
            final Path mirror,
            final String task,
            final TaskSources sources,
            final TaskSources.Source source,
            final String commit,
            final @Nullable Entry before) {
        final List<String> sent = new ArrayList<>(before == null ? List.of() : before.sent());
        final int already = sent.size();
        SubtreeRelease.Result result;
        try {
            result =
                    sender.send(
                            new SubtreeRelease.Source(
                                    source.directory(),
                                    source.address(),
                                    source.branch(),
                                    source.split(),
                                    sources.start()),
                            commit,
                            List.copyOf(sent),
                            sending -> {
                                if (!sent.contains(sending)) {
                                    sent.add(sending);
                                }
                                keep(
                                        mirror,
                                        task,
                                        sources,
                                        source.directory(),
                                        new Entry(
                                                SubtreeRelease.State.UNCERTAIN,
                                                before == null ? "" : before.commit(),
                                                before == null ? "" : before.at(),
                                                "it is being pushed, or was cut off while it was",
                                                List.copyOf(sent)));
                            });
        } catch (final Replaced ex) {
            throw ex;
        } catch (final RuntimeException ex) {
            // Its message can hold what the other side said; the kind of failure cannot.
            ProgramLog.failed(
                    "porelo: releasing a source of "
                            + task
                            + " failed: "
                            + ex.getClass().getSimpleName(),
                    "releasing a source failed",
                    ex);
            result =
                    sent.size() > already
                            ? new SubtreeRelease.Result(
                                    SubtreeRelease.State.UNCERTAIN,
                                    "",
                                    "the push was sent and its end is not known; releasing again is"
                                            + " safe")
                            : new SubtreeRelease.Result(
                                    SubtreeRelease.State.REFUSED,
                                    "",
                                    "it could not be prepared on this machine: its credential could"
                                            + " not be lent, or git failed here");
        }
        if (result.state() != SubtreeRelease.State.PUSHED) {
            return new Entry(
                    result.state(),
                    before == null ? "" : before.commit(),
                    before == null ? "" : before.at(),
                    result.detail(),
                    List.copyOf(sent));
        }
        final boolean same = before != null && before.commit().equals(result.commit());
        return new Entry(
                SubtreeRelease.State.PUSHED,
                result.commit(),
                same
                        ? java.util.Objects.requireNonNull(before).at()
                        : clock.instant().truncatedTo(ChronoUnit.SECONDS).toString(),
                result.detail(),
                List.copyOf(sent));
    }

    /** The start's record changed under a release: a new task took the name. */
    private static final class Replaced extends ProjectException {

        private static final long serialVersionUID = 1L;

        Replaced() {
            super("another task took the name while its sources were released");
        }
    }

    private static void keep(
            final Path mirror,
            final String task,
            final TaskSources sources,
            final String directory,
            final Entry entry) {
        final Path folder = folder(mirror, task);
        locked(
                folder.resolve("wanted.lock"),
                () -> {
                    if (!TaskSources.waiting(mirror, task).equals(sources)) {
                        throw new Replaced();
                    }
                    final Kept kept = read(folder);
                    final Map<String, Entry> entries = new TreeMap<>(kept.entries());
                    entries.put(directory, entry);
                    write(folder, new Kept(kept.prepared(), kept.wanted(), entries));
                    return entry;
                });
    }

    /**
     * Returns what each source got so far, for a listing.
     *
     * @param mirror The mirror, which need not exist.
     * @param task The task.
     * @param sources The task's sources, as its start recorded them.
     * @return One entry for each source something was released to, by directory; none when the
     *     record does not read, or is another task's of the name.
     */
    public static Map<String, Push> kept(
            final Path mirror, final String task, final TaskSources sources) {
        if (sources.all().isEmpty()) {
            return Map.of();
        }
        try {
            if (!TaskSources.waiting(mirror, task).equals(sources)) {
                return Map.of();
            }
            final Map<String, Entry> entries = read(folder(mirror, task)).entries();
            final Map<String, Push> pushes = new TreeMap<>();
            for (final TaskSources.Source source : sources.all()) {
                final Entry entry = entries.get(source.directory());
                if (entry != null) {
                    pushes.put(source.directory(), push(source, entry));
                }
            }
            return pushes;
        } catch (final ProjectException | UncheckedIOException ex) {
            return Map.of();
        }
    }

    private static Push push(final TaskSources.Source source, final Entry entry) {
        final boolean went = entry.state() == SubtreeRelease.State.PUSHED;
        return new Push(
                source.directory(),
                source.address(),
                source.branch(),
                entry.state(),
                went ? entry.commit() : "",
                went ? entry.at() : "",
                entry.detail(),
                !entry.commit().isEmpty());
    }

    private static Path folder(final Path mirror, final String task) {
        if (!task.matches(Project.TASK_NAME_PATTERN)) {
            throw new ProjectException("a release must have a task name");
        }
        return GatePaths.taskStart(mirror, task);
    }

    private static <T> T locked(final Path lock, final FileLocks.Locked<T> locked) {
        try {
            return FileLocks.holding(lock, locked);
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not keep what the task's sources got", ex);
        }
    }

    private static Kept read(final Path folder) {
        final Path file = folder.resolve(FILE);
        if (!Files.exists(file)) {
            return Kept.NOTHING;
        }
        try {
            if (Json.parse(Files.readString(file)) instanceof Map<?, ?> doc
                    && doc.get("prepared") instanceof String prepared
                    && doc.get("wanted") instanceof String wanted
                    && doc.get("sources") instanceof Map<?, ?> written) {
                final Map<String, Entry> entries = new TreeMap<>();
                for (final Map.Entry<?, ?> each : written.entrySet()) {
                    entries.put(String.valueOf(each.getKey()), entry(each.getValue()));
                }
                return new Kept(prepared, wanted, entries);
            }
        } catch (final IOException ex) {
            throw new UncheckedIOException("could not read what the task's sources got", ex);
        } catch (final IllegalArgumentException ex) {
            throw unreadable();
        }
        // Read as nothing, it would take the task's own branches for somebody else's.
        throw unreadable();
    }

    private static Entry entry(final @Nullable Object written) {
        if (written instanceof Map<?, ?> map
                && map.get("state") instanceof String state
                && map.get("commit") instanceof String commit
                && map.get("at") instanceof String at
                && map.get("detail") instanceof String detail
                && map.get("sent") instanceof List<?> sent) {
            final List<String> all = sent.stream().map(String::valueOf).toList();
            all.forEach(SourceInputs::commit);
            return new Entry(SubtreeRelease.State.valueOf(state), commit, at, detail, all);
        }
        throw unreadable();
    }

    private static ProjectException unreadable() {
        return new ProjectException("the record of what the task's sources got cannot be read");
    }

    private static void write(final Path folder, final Kept kept) throws IOException {
        final Map<String, Object> sources = new LinkedHashMap<>();
        kept.entries().forEach((directory, entry) -> sources.put(directory, entry.asMap()));
        final Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("prepared", kept.prepared());
        doc.put("wanted", kept.wanted());
        doc.put("sources", sources);
        Directories.create(folder);
        final Path made = Files.createTempFile(folder, "releases", ".tmp");
        try {
            Files.writeString(made, Json.write(doc));
            Files.move(
                    made,
                    folder.resolve(FILE),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(made);
        }
    }
}
