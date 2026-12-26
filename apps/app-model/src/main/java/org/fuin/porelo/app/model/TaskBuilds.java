package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.kernel.TaskPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.BuildFields;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * What the builds of a task's pushes did, as Porelo told the task: the record that outlives the
 * task, and the view a person sees while it runs.
 *
 * <p>The record holds what was delivered - commit, verdict, job, the log's name, size and hash -
 * and never a line of a log: the log is kept only in the task it was handed to, and goes with it.
 *
 * <p>Everything is kept by the source it is of: a directory of the checkout whose work goes to a
 * repository of its own, or {@link #OWN} for the checkout's own repository, whose entries name no
 * source. Each has a helper of its own, so several processes write here.
 */
public final class TaskBuilds {

    /** The checkout's own repository, as the source a build is of. */
    public static final String OWN = "";

    /** The key of the sources in the reader's file, and of one entry's source in the record. */
    private static final String SOURCES = "sources";

    private static final String SOURCE = "source";

    private final TaskPaths paths;

    /**
     * A failing job's log as it was handed into the task.
     *
     * @param name Its name in {@code /porelo/files}.
     * @param bytes Its size.
     * @param sha256 Its content's hash, hex.
     */
    public record Log(String name, long bytes, String sha256) {}

    /**
     * One job of a build, and its log as it was handed into the task.
     *
     * @param name As the forge spells it, workflow and job.
     * @param result What became of it, as the forge says it.
     * @param log Its log, or {@code null} when none was delivered.
     * @param run Its run's id, or null when none of the build's runs is named.
     * @param failedTests The bounded failed-test names, or null when none are named.
     * @param url The bounded HTTPS page, or null when none is given.
     */
    public record Job(
            String name,
            String result,
            @Nullable Log log,
            @Nullable String run,
            @Nullable List<String> failedTests,
            @Nullable String url) {

        /** Keeps precisely the build API's bounds, including when reading a stored answer. */
        public Job {
            name = BuildFields.line(name);
            result = BuildFields.line(result);
            run = BuildFields.cut(run, BuildFields.MOST_ID);
            failedTests = BuildFields.failedTests(failedTests);
            url = BuildFields.page(url);
        }

        /** Creates a job from a reader that names no run, failed tests or page. */
        public Job(final String name, final String result, final @Nullable Log log) {
            this(name, result, log, null, null, null);
        }

        /**
         * Returns it as the daemon sends it: the log as its name.
         *
         * @return Its fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("result", result);
            map.put("log", log == null ? "" : log.name());
            if (run != null) {
                map.put("run", run);
            }
            if (failedTests != null) {
                map.put("failedTests", failedTests);
            }
            if (url != null) {
                map.put("url", url);
            }
            return map;
        }
    }

    /**
     * One run of a workflow for the commit, as the reader named it.
     *
     * @param name As the forge spells it.
     * @param result What became of it, or its state while it is not finished.
     * @param event The trigger, or null when the reader names none.
     * @param id The run's id, or null when the reader names none.
     */
    public record Run(String name, String result, @Nullable String event, @Nullable String id) {

        /** Keeps precisely the build API's one-line run fields. */
        public Run {
            name = BuildFields.line(name);
            result = BuildFields.line(result).toLowerCase(java.util.Locale.ROOT);
            final String trigger = BuildFields.cut(event, BuildFields.MOST_ID);
            event = trigger == null ? null : trigger.toLowerCase(java.util.Locale.ROOT);
            id = BuildFields.cut(id, BuildFields.MOST_ID);
        }

        /** Creates a run from a reader that names neither trigger nor id. */
        public Run(final String name, final String result) {
            this(name, result, null, null);
        }

        /**
         * Returns it as the daemon sends it.
         *
         * @return Its fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("result", result);
            if (event != null) {
                map.put("event", event);
            }
            if (id != null) {
                map.put("id", id);
            }
            return map;
        }
    }

    /**
     * One verdict for one commit, as it was handed into the task.
     *
     * @param commit The full sha the task pushed.
     * @param verdict queued, running, success, failure, cancelled or unknown; in the gate's own
     *     hand-in, none.
     * @param jobs The jobs whose log reached the task, in the forge's order.
     * @param since UTC, when the verdict last changed.
     * @param detail Why it is unknown, or what more the forge said; "" otherwise.
     * @param run The container id of the task it went to.
     * @param runs Each run of the commit's workflows the reader named, in its order.
     */
    public record Seen(
            String commit,
            String verdict,
            List<Job> jobs,
            String since,
            String detail,
            String run,
            List<Run> runs) {

        /** Kept a copy. */
        public Seen {
            runs =
                    List.copyOf(
                            runs.size() > BuildFields.MOST_RUNS
                                    ? runs.subList(0, BuildFields.MOST_RUNS)
                                    : runs);
            final java.util.Set<String> ids = new java.util.HashSet<>();
            for (final Run each : runs) {
                if (each.id() != null) {
                    ids.add(each.id());
                }
            }
            jobs =
                    jobs.stream()
                            .limit(BuildFields.MOST_JOBS)
                            .map(
                                    job ->
                                            BuildFields.knownRun(job.run(), ids) != null
                                                            || job.run() == null
                                                    ? job
                                                    : new Job(
                                                            job.name(),
                                                            job.result(),
                                                            job.log(),
                                                            null,
                                                            job.failedTests(),
                                                            job.url()))
                            .toList();
        }

        /**
         * Constructor for a verdict that names no run, as a record line from before reads.
         *
         * @param commit The full sha the task pushed.
         * @param verdict The verdict.
         * @param jobs The jobs.
         * @param since When the verdict last changed.
         * @param detail More.
         * @param run The container id of the task it went to.
         */
        public Seen(
                final String commit,
                final String verdict,
                final List<Job> jobs,
                final String since,
                final String detail,
                final String run) {
            this(commit, verdict, jobs, since, detail, run, List.of());
        }

        /**
         * Returns it as the daemon sends it, the agreed contract.
         *
         * @return Its fields.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("commit", commit);
            map.put("verdict", verdict);
            map.put("jobs", jobs.stream().map(Job::asMap).toList());
            map.put("since", since);
            map.put("detail", detail);
            // Always: the contract's Build has its runs, none or more.
            map.put("runs", runs.stream().map(Run::asMap).toList());
            return map;
        }

        /**
         * Returns whether the verdict will not change any more.
         *
         * @return {@code true} for success, failure and cancelled.
         */
        public boolean finished() {
            return List.of("success", "failure", "cancelled").contains(verdict);
        }
    }

    /**
     * What a person sees of a task's builds.
     *
     * @param reader The forge whose builds of its pushes are followed; "" when none is named.
     * @param problem Why the named reader does not follow them; "" while it does.
     * @param builds Each push's newest verdict, the newest push first.
     * @param pullRequest Where the pull request from the task's branch is; "" while none is known.
     * @param pullRequestProblem Why none is open; "" while one is, or before the first push.
     * @param credential The missing entry that prevented following builds, or {@code null}.
     */
    public record View(
            String reader,
            String problem,
            List<Seen> builds,
            String pullRequest,
            String pullRequestProblem,
            @Nullable MissingCredential credential) {

        /** Creates a view recorded without a typed missing credential. */
        public View(
                final String reader,
                final String problem,
                final List<Seen> builds,
                final String pullRequest,
                final String pullRequestProblem) {
            this(reader, problem, builds, pullRequest, pullRequestProblem, null);
        }

        /**
         * Constructor for a view without a pull request.
         *
         * @param reader The forge whose builds of its pushes are followed.
         * @param problem Why the named reader does not follow them.
         * @param builds Each push's newest verdict, the newest push first.
         */
        public View(final String reader, final String problem, final List<Seen> builds) {
            this(reader, problem, builds, "", "");
        }

        /**
         * Returns the view of a task whose builds nobody follows.
         *
         * @return It.
         */
        public static View none() {
            return new View("", "", List.of());
        }
    }

    /**
     * What is known of the builds of one source.
     *
     * @param reader The adapter that reads them; "" when none is named.
     * @param problem Why they are not followed, or not now; "" while they are.
     * @param unread Whether nothing can read them until a person acts: no reader, or no credential.
     * @param builds Each push's newest verdict, the newest push first.
     * @param credential The missing entry that prevents following them, or {@code null}.
     */
    public record SourceView(
            String reader,
            String problem,
            boolean unread,
            List<Seen> builds,
            @Nullable MissingCredential credential) {

        /** A source nothing was said of. */
        public static final SourceView NONE = new SourceView("", "", false, List.of(), null);

        /** Keeps a copy. */
        public SourceView {
            builds = List.copyOf(builds);
        }
    }

    /**
     * The helper that follows a task's builds: its pid file, its log and its entry in the resume
     * record.
     */
    public static final String HELPER = "builds";

    /**
     * The file in a task's state that says which reader follows its builds, and what keeps it from
     * doing so.
     */
    static final String READER_FILE = "builds.json";

    /** Held while the reader's file is written, which every helper of the task does. */
    private static final String READER_LOCK = "builds.lock";

    /**
     * Constructor.
     *
     * @param paths Where tasks keep their state.
     */
    public TaskBuilds(final TaskPaths paths) {
        this.paths = paths;
    }

    /**
     * Writes a verdict of the checkout's own repository down.
     *
     * @param container The task.
     * @param seen What was handed in.
     * @throws IOException When it cannot be written.
     */
    public void write(final String container, final Seen seen) throws IOException {
        write(container, OWN, seen);
    }

    /**
     * Writes a verdict down.
     *
     * @param container The task.
     * @param source The source's directory, or {@link #OWN}.
     * @param seen What was handed in.
     * @throws IOException When it cannot be written.
     */
    public void write(final String container, final String source, final Seen seen)
            throws IOException {
        final Path record = recordOf(container);
        Directories.create(
                record.getParent(),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        final Map<String, Object> line = new LinkedHashMap<>(seen.asMap());
        // The record keeps each log's size and hash beside its name: what was delivered, never a
        // line of it.
        line.put(
                "jobs",
                seen.jobs().stream()
                        .map(
                                job -> {
                                    final Map<String, Object> each =
                                            new LinkedHashMap<>(job.asMap());
                                    if (job.log() != null) {
                                        each.put(
                                                "log",
                                                Map.of(
                                                        "name",
                                                        job.log().name(),
                                                        "bytes",
                                                        job.log().bytes(),
                                                        "sha256",
                                                        job.log().sha256()));
                                    }
                                    return each;
                                })
                        .toList());
        line.put("run", seen.run());
        if (!source.isEmpty()) {
            line.put(SOURCE, source);
        }
        // A task's helpers append to the same record: made in the call that opens it, since two can
        // be the first, and one write for the whole line.
        try (java.nio.channels.FileChannel appended =
                java.nio.channels.FileChannel.open(
                        record,
                        java.util.Set.of(StandardOpenOption.CREATE, StandardOpenOption.APPEND),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")))) {
            final java.nio.ByteBuffer bytes =
                    StandardCharsets.UTF_8.encode(Json.write(line) + "\n");
            while (bytes.hasRemaining()) {
                appended.write(bytes);
            }
        }
    }

    /**
     * Returns every verdict of the checkout's own repository written for a task name, oldest first:
     * of every run that had it.
     *
     * @param container The task's name.
     * @return The record, empty when nothing was written.
     * @throws IOException When it cannot be read.
     */
    public List<Seen> record(final String container) throws IOException {
        return record(container, OWN);
    }

    /**
     * Returns every verdict of one source written for a task name, oldest first.
     *
     * @param container The task's name.
     * @param source The source's directory, or {@link #OWN}.
     * @return The record, empty when nothing was written.
     * @throws IOException When it cannot be read.
     */
    public List<Seen> record(final String container, final String source) throws IOException {
        final Path file = recordOf(container);
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        final List<Seen> seen = new ArrayList<>();
        for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank()
                    && Json.parse(line) instanceof Map<?, ?> map
                    && source.equals(text(map.get(SOURCE)))) {
                final List<Job> jobs = new ArrayList<>();
                if (map.get("jobs") instanceof List<?> listed) {
                    for (final Object entry : listed) {
                        if (entry instanceof Map<?, ?> job) {
                            final Log log =
                                    job.get("log") instanceof Map<?, ?> each
                                            ? new Log(
                                                    text(each.get("name")),
                                                    number(each.get("bytes")),
                                                    text(each.get("sha256")))
                                            : null;
                            jobs.add(
                                    new Job(
                                            text(job.get("name")),
                                            text(job.get("result")),
                                            log,
                                            optionalText(job.get("run")),
                                            job.get("failedTests") instanceof List<?> tests
                                                    ? tests.stream()
                                                            .filter(String.class::isInstance)
                                                            .map(String.class::cast)
                                                            .toList()
                                                    : null,
                                            optionalText(job.get("url"))));
                        }
                    }
                }
                final List<Run> runs = new ArrayList<>();
                if (map.get("runs") instanceof List<?> named) {
                    for (final Object entry : named) {
                        if (entry instanceof Map<?, ?> each) {
                            runs.add(
                                    new Run(
                                            text(each.get("name")),
                                            text(each.get("result")),
                                            optionalText(each.get("event")),
                                            optionalText(each.get("id"))));
                        }
                    }
                }
                seen.add(
                        new Seen(
                                text(map.get("commit")),
                                text(map.get("verdict")),
                                jobs,
                                text(map.get("since")),
                                text(map.get("detail")),
                                text(map.get("run")),
                                runs));
            }
        }
        return seen;
    }

    /**
     * Forgets a task name's record, as clearing its project does, so a later task of the name shows
     * no build of it.
     *
     * @param container The task's name.
     * @return Whether there was a record.
     * @throws IOException When it cannot be deleted.
     */
    public boolean forget(final String container) throws IOException {
        return Files.deleteIfExists(recordOf(container));
    }

    /**
     * Tells whether a task name has a record.
     *
     * @param container The task's name.
     * @return Whether one is kept.
     */
    public boolean recorded(final String container) {
        return Files.exists(recordOf(container), java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Returns the builds of a task's current run in the checkout's own repository, each commit's
     * newest verdict, the newest commit first.
     *
     * @param container The task.
     * @return The builds; empty before the first push and where nothing can be read.
     */
    public List<Seen> current(final String container) {
        return current(container, OWN);
    }

    /**
     * Returns one source's builds of a task's current run, each commit's newest verdict, the newest
     * commit first.
     *
     * @param container The task.
     * @param source The source's directory, or {@link #OWN}.
     * @return The builds; empty before the first push and where nothing can be read.
     */
    public List<Seen> current(final String container, final String source) {
        final String run = HandIns.runOf(paths, container);
        final Map<String, Seen> newest = new LinkedHashMap<>();
        try {
            for (final Seen seen : record(container, source)) {
                if (seen.run().equals(run)) {
                    // A commit keeps the place it was first seen at, so the order is the order of
                    // the pushes.
                    newest.put(seen.commit(), seen);
                }
            }
        } catch (IOException | RuntimeException ex) {
            // An unreadable record says no build is known rather than failing the listing it is a
            // part of.
            return List.of();
        }
        final List<Seen> builds = new ArrayList<>(newest.values());
        java.util.Collections.reverse(builds);
        return List.copyOf(builds);
    }

    /**
     * Writes down which reader follows a task's builds, and why it does not when it does not.
     *
     * @param container The task.
     * @param reader The forge, as the project names it.
     * @param problem Why it does not follow them; "" when it does.
     * @throws IOException When it cannot be written.
     */
    public void reader(final String container, final String reader, final String problem)
            throws IOException {
        reader(container, reader, problem, null);
    }

    /** Records why a start follows no builds, keeping its typed remedy beside the sentence. */
    public void reader(
            final String container,
            final String reader,
            final String problem,
            final @Nullable MissingCredential credential)
            throws IOException {
        reader(container, reader, problem, credential, List.of());
    }

    /** Records a deferred reader command without starting it while its credential is missing. */
    public void reader(
            final String container,
            final String reader,
            final String problem,
            final @Nullable MissingCredential credential,
            final List<String> deferred)
            throws IOException {
        changed(
                container,
                said -> {
                    if (deferred.isEmpty()) {
                        said.remove("deferred");
                    } else {
                        said.put("deferred", List.copyOf(deferred));
                    }
                    said.put("reader", reader);
                    said.put("problem", problem);
                    if (credential == null) {
                        said.remove("credential");
                    } else {
                        said.put("credential", credential.asMap());
                    }
                });
    }

    /**
     * Writes down which reader follows the builds of one source, and why it does not when it does
     * not; what is said of the others and of the checkout's own repository stays.
     *
     * @param container The task, whose state must still be there.
     * @param source The source's directory.
     * @param said What is known; its builds are the record's and not written here.
     * @throws IOException When it cannot be written, or the task's state is gone.
     */
    public void source(final String container, final String source, final SourceView said)
            throws IOException {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("reader", said.reader());
        entry.put("problem", said.problem());
        entry.put("unread", said.unread());
        if (said.credential() != null) {
            entry.put("credential", said.credential().asMap());
        }
        FileLocks.holdingInside(
                paths.containerState(container).resolve(READER_LOCK),
                () -> {
                    final Map<String, Object> all = said(container);
                    final Map<String, Object> sources = new LinkedHashMap<>();
                    if (all.get(SOURCES) instanceof Map<?, ?> before) {
                        before.forEach((key, value) -> sources.put(String.valueOf(key), value));
                    }
                    sources.put(source, entry);
                    all.put(SOURCES, sources);
                    write(container, all);
                    return entry;
                });
    }

    /**
     * Returns what is known of the builds of one source.
     *
     * @param container The task.
     * @param source The source's directory.
     * @return It; a task whose state is gone has its record's verdicts alone.
     */
    public SourceView source(final String container, final String source) {
        final List<Seen> builds = current(container, source);
        return said(container).get(SOURCES) instanceof Map<?, ?> sources
                        && sources.get(source) instanceof Map<?, ?> entry
                ? new SourceView(
                        text(entry.get("reader")),
                        text(entry.get("problem")),
                        Boolean.TRUE.equals(entry.get("unread")),
                        builds,
                        MissingCredential.read(entry.get("credential")))
                : new SourceView("", "", false, builds, null);
    }

    /** Returns the reader command a start deferred, empty for an older or unreadable record. */
    public List<String> deferred(final String container) {
        final Object value = said(container).get("deferred");
        if (value instanceof List<?> command
                && command.stream().allMatch(String.class::isInstance)) {
            return command.stream().map(String.class::cast).toList();
        }
        return List.of();
    }

    /**
     * Writes down where the pull request from a task's branch is, or why none is open.
     *
     * @param container The task.
     * @param url Its address; "" when none is open.
     * @param problem Why none is open; "" when one is.
     * @throws IOException When it cannot be written.
     */
    public void pullRequest(final String container, final String url, final String problem)
            throws IOException {
        changed(
                container,
                said -> {
                    said.putIfAbsent("reader", "");
                    said.putIfAbsent("problem", "");
                    said.put("pull_request", url);
                    said.put("pull_request_problem", problem);
                });
    }

    private void changed(
            final String container, final java.util.function.Consumer<Map<String, Object>> change)
            throws IOException {
        FileLocks.holding(
                paths.containerState(container).resolve(READER_LOCK),
                () -> {
                    final Map<String, Object> said = said(container);
                    change.accept(said);
                    write(container, said);
                    return said;
                });
    }

    /** What the task's reader file says now, so one writer keeps what the other wrote. */
    private Map<String, Object> said(final String container) {
        final Map<String, Object> said = new LinkedHashMap<>();
        final Path file = paths.containerState(container).resolve(READER_FILE);
        try {
            if (Files.isRegularFile(file)
                    && Json.parse(Files.readString(file, StandardCharsets.UTF_8))
                            instanceof Map<?, ?> read) {
                read.forEach((key, value) -> said.put(String.valueOf(key), value));
            }
        } catch (IOException | RuntimeException ex) {
            // Unreadable, it is written anew.
        }
        return said;
    }

    private void write(final String container, final Map<String, Object> said) throws IOException {
        final Path state = paths.containerState(container);
        // Moved into place whole: a listing reads it without the lock.
        final Path written = state.resolve(READER_FILE + ".next");
        Files.writeString(written, Json.write(said) + "\n", StandardCharsets.UTF_8);
        Files.move(
                written,
                state.resolve(READER_FILE),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Returns what a person sees of a task's builds.
     *
     * @param container The task.
     * @return The view; {@link View#none()} when nothing follows them.
     */
    public View view(final String container) {
        final Path file = paths.containerState(container).resolve(READER_FILE);
        try {
            if (Files.isRegularFile(file)
                    && Json.parse(Files.readString(file, StandardCharsets.UTF_8))
                            instanceof Map<?, ?> said) {
                return new View(
                        text(said.get("reader")),
                        text(said.get("problem")),
                        current(container),
                        text(said.get("pull_request")),
                        text(said.get("pull_request_problem")),
                        MissingCredential.read(said.get("credential")));
            }
        } catch (IOException | RuntimeException ex) {
            // Unreadable, it says nothing follows them rather than failing the listing it is a part
            // of.
        }
        return View.none();
    }

    /**
     * Returns the name a commit's build is handed in under, without its extension: the gate and the
     * build watch hand in the same file, so a later verdict replaces an earlier one.
     *
     * @param commit The sha.
     * @return {@code build-} and the commit's first 12 characters.
     */
    public static String fileName(final String commit) {
        return "build-" + commit.substring(0, Math.min(12, commit.length()));
    }

    /** How much of a directory a file's name repeats: a name has 255 bytes, a character up to 4. */
    private static final int NAMED = 40;

    /**
     * Returns the name the build of a source's commit is handed in under, without its extension.
     *
     * @param source The source's directory, or {@link #OWN}.
     * @param commit The sha.
     * @return {@code build-}, the directory with {@code -} for what is neither letter, digit, dot
     *     nor underscore, {@code -} and the commit's first 12 characters.
     */
    public static String fileName(final String source, final String commit) {
        if (source.isEmpty()) {
            return fileName(commit);
        }
        final StringBuilder named = new StringBuilder();
        source.codePoints()
                .limit(NAMED)
                .map(
                        each ->
                                Character.isLetterOrDigit(each) || each == '.' || each == '_'
                                        ? each
                                        : '-')
                .forEach(named::appendCodePoint);
        return "build-" + named + "-" + commit.substring(0, Math.min(12, commit.length()));
    }

    /**
     * Returns what the task reads about one build, in {@code build-<commit>.txt}.
     *
     * @param seen The verdict.
     * @return Lines of {@code key: value}.
     */
    public static String file(final Seen seen) {
        return file(OWN, seen);
    }

    /**
     * Returns what the task reads about one build of a source.
     *
     * @param source The source's directory, named in a line of its own, or {@link #OWN}.
     * @param seen The verdict.
     * @return Lines of {@code key: value}.
     */
    public static String file(final String source, final Seen seen) {
        final StringBuilder text = new StringBuilder();
        if (!source.isEmpty()) {
            text.append("directory: ").append(source).append('\n');
        }
        text.append("commit: ").append(seen.commit()).append('\n');
        text.append("verdict: ").append(seen.verdict()).append('\n');
        for (final Run each : seen.runs()) {
            text.append("run: ")
                    .append(each.name())
                    .append(" - ")
                    .append(each.result())
                    .append('\n');
        }
        for (final Job job : seen.jobs()) {
            text.append("job: ").append(job.name()).append(" - ").append(job.result());
            if (job.log() != null) {
                text.append(" - /porelo/files/").append(job.log().name());
            }
            text.append('\n');
        }
        text.append("since: ").append(seen.since()).append('\n');
        if (!seen.detail().isEmpty()) {
            text.append("detail: ").append(seen.detail()).append('\n');
        }
        return text.toString();
    }

    /** The record, in the state directory like the hand-ins', so it outlives the task. */
    private Path recordOf(final String container) {
        return paths.paths().xdg().state().resolve("builds").resolve(container + ".jsonl");
    }

    private static String text(final @Nullable Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static @Nullable String optionalText(final @Nullable Object value) {
        return value instanceof String text ? text : null;
    }

    private static long number(final @Nullable Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }
}
