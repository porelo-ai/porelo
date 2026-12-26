package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.ProjectPaths;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.SourceInputs;
import org.fuin.porelo.gate.SubtreeHistory;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Where the subtrees of this machine's checkouts come from, as the person confirmed it or as Porelo
 * made them.
 *
 * <p><strong>The one place that says an address is confirmed.</strong> The lines that mark a
 * subtree are text any commit can carry, and a remote is a checkout's own setting, so an address
 * found by either is a suggestion: nothing is fetched from it for a task and nothing is pushed to
 * it until it is kept here.
 *
 * <p>The record is this account's alone and lies outside every repository. A writer holds a lock
 * across processes and moves the new record into place whole, so a reader takes no lock. A record
 * that does not read is refused, never taken for one that keeps nothing. No address is in a
 * message, since an address can be a private name.
 */
public final class SubtreeSources {

    private static final int VERSION = 1;

    /** Where the record is kept. */
    public record Parts(Supplier<ProjectPaths> paths) {

        /** Requires the dependency at the composition boundary without reading it. */
        public Parts {
            Objects.requireNonNull(paths, "paths");
        }

        /** Composes it for a machine. */
        public static Parts of(final PoreloContext context) {
            return new Parts(() -> context.paths().projects());
        }
    }

    /**
     * Where a source's builds are read.
     *
     * @param adapter The adapter that reads them.
     * @param address The instance's address.
     * @param api Its API's address, or {@code null}.
     * @param credential The vault entry's name, never its value, or {@code null}.
     * @param logs Which jobs' logs are read, as {@code builds.logs} spells it, or {@code null}.
     */
    public record Build(
            String adapter,
            String address,
            @Nullable String api,
            @Nullable String credential,
            @Nullable String logs) {

        /** Never an address. */
        @Override
        public String toString() {
            return "Build[adapter=" + adapter + "]";
        }
    }

    /**
     * One subtree's source.
     *
     * @param directory The subtree's directory in its checkout.
     * @param address Where it comes from.
     * @param branch The branch it is pulled from, without {@code refs/heads/}.
     * @param made Whether Porelo made the checkout with it; otherwise the person kept it.
     * @param build Where its builds are read, or {@code null} for the project's.
     */
    public record Kept(
            String directory, String address, String branch, boolean made, @Nullable Build build) {

        /** Never an address. */
        @Override
        public String toString() {
            return "Kept[directory=" + directory + ", made=" + made + "]";
        }
    }

    /** The record is there and cannot be read or written; its message holds nothing it keeps. */
    public static final class Unusable extends IllegalStateException {

        private static final long serialVersionUID = 1L;

        Unusable(final String message) {
            super(message);
        }
    }

    /** One entry with the checkout it is for. */
    private record Row(String checkout, Kept kept) {

        boolean is(final String path, final String directory) {
            return checkout.equals(path) && folded(kept.directory()).equals(folded(directory));
        }

        /** Never an address. */
        @Override
        public String toString() {
            return "Row[" + kept + "]";
        }
    }

    private final Parts parts;

    /**
     * Creates it for a machine.
     *
     * @param context This machine.
     */
    public SubtreeSources(final PoreloContext context) {
        this(Parts.of(context));
    }

    /** Creates it from where the record is kept. */
    public SubtreeSources(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Returns the path a project's repository keeps its sources under, the one every reader and
     * writer takes: its upstream where that is a path on this machine, else its mirror.
     *
     * @param context This machine.
     * @param project The project.
     * @param repository One of its repositories.
     * @return The path, which need not exist yet.
     */
    public static Path place(
            final PoreloContext context, final Project project, final Repository repository) {
        return place(context, project.name(), repository.name(), repository.upstream());
    }

    /**
     * Returns the path an entry of 'default' keeps its sources under, as {@link
     * #place(PoreloContext, Project, Repository)} does for a project's repository.
     *
     * @param context This machine.
     * @param entry The entry.
     * @return The path, which need not exist yet.
     */
    public static Path place(final PoreloContext context, final DefaultProject.Entry entry) {
        return place(context, DefaultProject.NAME, entry.name(), entry.upstream());
    }

    /** As {@link #place(PoreloContext, Project, Repository)}, for one no project file names yet. */
    static Path place(
            final PoreloContext context,
            final String project,
            final String repository,
            final @Nullable String upstream) {
        if (upstream != null) {
            final String path =
                    upstream.startsWith("file:///")
                            ? upstream.substring("file://".length())
                            : upstream;
            if (SourceInputs.isLocal(path)) {
                return Path.of(path);
            }
        }
        return GateSupport.mirror(context, project, repository);
    }

    /**
     * Returns the source kept for one subtree.
     *
     * @param checkout The checkout, by any path that leads to it.
     * @param directory The subtree's directory; case is ignored, as a file system may.
     * @return It, or {@code null} when none is kept.
     * @throws Unusable When the record does not read.
     */
    public @Nullable Kept kept(final Path checkout, final String directory) {
        final String path = real(checkout);
        return rows().stream()
                .filter(row -> row.is(path, directory))
                .map(Row::kept)
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns every source kept for a checkout.
     *
     * @param checkout The checkout, by any path that leads to it.
     * @return Them, by directory.
     * @throws Unusable When the record does not read.
     */
    public List<Kept> all(final Path checkout) {
        final String path = real(checkout);
        return rows().stream()
                .filter(row -> row.checkout().equals(path))
                .map(Row::kept)
                .sorted(Comparator.comparing(Kept::directory))
                .toList();
    }

    /**
     * Keeps a subtree's source, in place of what was kept for it. That the address holds the
     * subtree's commit is for the caller to have asked.
     *
     * @param checkout The checkout, by any path that leads to it.
     * @param source The source.
     * @throws SourceInputs.NotAllowed When its directory, address or branch is none git is told.
     * @throws Unusable When the record cannot be read or written; it is then as it was.
     */
    public void keep(final Path checkout, final Kept source) {
        SourceInputs.prefix(source.directory());
        SourceInputs.address(source.address(), true);
        SourceInputs.branch(source.branch());
        final String path = real(checkout);
        locked(
                () -> {
                    final List<Row> rows = new ArrayList<>(rows());
                    rows.removeIf(row -> row.is(path, source.directory()));
                    rows.add(new Row(path, source));
                    write(rows);
                    return true;
                });
    }

    /**
     * Keeps for one checkout what is kept for another of the same repository, which is for the
     * caller to have asked. A directory that has a source already keeps its own.
     *
     * @param from The checkout it is kept for.
     * @param to The one it is kept for too; it need not exist yet.
     * @throws Unusable When the record cannot be read or written; it is then as it was.
     */
    public void takeOver(final Path from, final Path to) {
        final String source = real(from);
        final String target = real(to);
        // Nothing kept makes no file and no lock: a repository is added on every machine.
        if (missing(rows(), source, target).isEmpty()) {
            return;
        }
        locked(
                () -> {
                    final List<Row> rows = new ArrayList<>(rows());
                    final List<Row> missing = missing(rows, source, target);
                    rows.addAll(missing);
                    write(rows);
                    return !missing.isEmpty();
                });
    }

    private static List<Row> missing(
            final List<Row> rows, final String source, final String target) {
        return rows.stream()
                .filter(row -> row.checkout().equals(source))
                .map(Row::kept)
                .filter(kept -> rows.stream().noneMatch(row -> row.is(target, kept.directory())))
                .map(kept -> new Row(target, kept))
                .toList();
    }

    /**
     * Forgets the source kept for one subtree.
     *
     * @param checkout The checkout, by any path that leads to it.
     * @param directory The subtree's directory; case is ignored.
     * @return Whether one was kept.
     * @throws Unusable When the record cannot be read or written; it is then as it was.
     */
    public boolean forget(final Path checkout, final String directory) {
        final String path = real(checkout);
        return dropped(row -> row.is(path, directory));
    }

    /**
     * Forgets every source kept for a checkout, as it leaves this machine's repositories.
     *
     * @param checkout The checkout, which may be gone.
     * @return Whether any was kept.
     * @throws Unusable When the record cannot be read or written; it is then as it was.
     */
    public boolean forgetAll(final Path checkout) {
        final String path = real(checkout);
        return dropped(row -> row.checkout().equals(path));
    }

    /**
     * Runs something that pulls into a checkout, while no other process of this account does.
     *
     * @param <T> What it answers.
     * @param pulling What runs.
     * @return Its answer.
     * @throws IOException When it cannot be held off, or as {@code pulling} throws it.
     */
    public <T> T alone(final FileLocks.Locked<T> pulling) throws IOException {
        return AccountRecord.changing(record().resolveSibling("pull.json"), pulling);
    }

    private boolean dropped(final java.util.function.Predicate<Row> which) {
        // Nothing kept makes no file and no lock: a repository is removed on every machine.
        if (rows().stream().noneMatch(which)) {
            return false;
        }
        return locked(
                () -> {
                    final List<Row> rows = new ArrayList<>(rows());
                    final boolean any = rows.removeIf(which);
                    if (any) {
                        write(rows);
                    }
                    return any;
                });
    }

    /** The one path of a checkout, so that no link to it keeps a second record. */
    private static String real(final Path checkout) {
        final Path whole = checkout.toAbsolutePath().normalize();
        // One that is gone or not made yet has the path it has once it is there: the folder it lies
        // in may be reached by a link too.
        for (Path there = whole; there != null; there = there.getParent()) {
            try {
                return there.toRealPath().resolve(there.relativize(whole)).normalize().toString();
            } catch (final IOException ex) {
                // Looked for in the folder above.
            }
        }
        return whole.toString();
    }

    private static String folded(final String directory) {
        return directory.toLowerCase(Locale.ROOT);
    }

    private Path record() {
        return parts.paths().get().subtreeSources();
    }

    private List<Row> rows() {
        final String text;
        try {
            text = Files.readString(record(), StandardCharsets.UTF_8);
        } catch (final NoSuchFileException ex) {
            return List.of();
        } catch (final IOException ex) {
            throw unreadable("it cannot be opened (" + ex.getClass().getSimpleName() + ")");
        }
        final Object parsed;
        try {
            parsed = Json.parseExact(text);
        } catch (final JsonException ex) {
            // Its message can quote the record.
            throw unreadable("it is no JSON");
        }
        if (!(parsed instanceof Map<?, ?> all)
                || !(all.get("version") instanceof Number version)
                || version.longValue() != VERSION
                || !(all.get("sources") instanceof List<?> listed)) {
            throw unreadable("it has another form than this Porelo writes");
        }
        final List<Row> rows = new ArrayList<>();
        for (final Object each : listed) {
            rows.add(row(each));
        }
        return rows;
    }

    private Row row(final @Nullable Object value) {
        if (!(value instanceof Map<?, ?> map) || !(map.get("made") instanceof Boolean made)) {
            throw unreadable("an entry is incomplete");
        }
        final Kept kept =
                new Kept(
                        text(map, "directory"),
                        text(map, "address"),
                        text(map, "branch"),
                        made,
                        map.get("build") == null ? null : build(map.get("build")));
        try {
            SourceInputs.prefix(kept.directory());
            SourceInputs.address(kept.address(), true);
            SourceInputs.branch(kept.branch());
        } catch (final SourceInputs.NotAllowed ex) {
            // Its message can name the address.
            throw unreadable("an entry holds a value that is not allowed");
        }
        return new Row(text(map, "checkout"), kept);
    }

    private Build build(final @Nullable Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            throw unreadable("an entry's build source is incomplete");
        }
        return new Build(
                text(map, "adapter"),
                text(map, "address"),
                optional(map, "api"),
                optional(map, "credential"),
                optional(map, "logs"));
    }

    private String text(final Map<?, ?> map, final String key) {
        final String value = optional(map, key);
        if (value == null || value.isEmpty()) {
            throw unreadable("an entry has no " + key);
        }
        return value;
    }

    private @Nullable String optional(final Map<?, ?> map, final String key) {
        final Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text;
        }
        throw unreadable("an entry's " + key + " is no text");
    }

    private Unusable unreadable(final String why) {
        return new Unusable(
                "where the subtrees' sources are kept cannot be read from "
                        + record()
                        + ": "
                        + why
                        + ". Nothing is taken from it until it is repaired or removed; once it is"
                        + " removed, each source has to be confirmed again");
    }

    private void write(final List<Row> rows) throws IOException {
        final Map<String, Object> all = new LinkedHashMap<>();
        all.put("version", VERSION);
        all.put("sources", rows.stream().map(SubtreeSources::recorded).toList());
        AccountRecord.write(record(), all);
    }

    private static Map<String, Object> recorded(final Row row) {
        final Kept kept = row.kept();
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("checkout", row.checkout());
        map.put("directory", kept.directory());
        map.put("address", kept.address());
        map.put("branch", kept.branch());
        map.put("made", kept.made());
        final Build build = kept.build();
        if (build != null) {
            final Map<String, Object> source = new LinkedHashMap<>();
            source.put("adapter", build.adapter());
            source.put("address", build.address());
            put(source, "api", build.api());
            put(source, "credential", build.credential());
            put(source, "logs", build.logs());
            map.put("build", source);
        }
        return map;
    }

    private static void put(
            final Map<String, Object> map, final String key, final @Nullable String value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private boolean locked(final FileLocks.Locked<Boolean> body) {
        try {
            return AccountRecord.changing(record(), body);
        } catch (final IOException ex) {
            // A file's message names its path alone, but another cause's need not.
            throw new Unusable(
                    "where the subtrees' sources are kept cannot be written at "
                            + record()
                            + " ("
                            + ex.getClass().getSimpleName()
                            + ")");
        }
    }

    /**
     * A file of this account's alone, changed under a lock and replaced whole: a reader sees the
     * file before a change or after it, never a half of one.
     */
    static final class AccountRecord {

        private static final Set<PosixFilePermission> FOLDER =
                PosixFilePermissions.fromString("rwx------");

        private static final Set<PosixFilePermission> FILE =
                PosixFilePermissions.fromString("rw-------");

        private AccountRecord() {
            throw new UnsupportedOperationException("Utility class");
        }

        /**
         * Runs a change while no other process changes the file.
         *
         * @param <T> What it answers.
         * @param file The file, in a folder of its own.
         * @param body The change.
         * @return What it answered.
         * @throws IOException If the file's folder or its lock cannot be made.
         */
        static <T> T changing(final Path file, final FileLocks.Locked<T> body) throws IOException {
            final Path lock = file.resolveSibling("." + stem(file) + ".lock");
            ownFolder(Objects.requireNonNull(file.getParent(), "the record has a folder"));
            own(lock);
            return FileLocks.holding(lock, body);
        }

        /**
         * Replaces the file.
         *
         * @param file The file; {@link #changing} holds its lock.
         * @param content What it holds from now on.
         * @throws IOException If it cannot be written; it is then as it was.
         */
        static void write(final Path file, final Map<String, Object> content) throws IOException {
            final Path staged =
                    Files.createTempFile(
                            file.getParent(),
                            "." + stem(file) + ".",
                            ".new",
                            PosixFilePermissions.asFileAttribute(FILE));
            try {
                Files.writeString(staged, Json.write(content) + "\n", StandardCharsets.UTF_8);
                Files.move(
                        staged,
                        file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(staged);
            }
        }

        private static String stem(final Path file) {
            return file.getFileName().toString().replaceFirst("\\.json$", "");
        }

        /**
         * Makes the record's folder the account's alone, whatever the umask and whoever made it.
         */
        private static void ownFolder(final Path folder) throws IOException {
            Directories.create(folder.getParent());
            final FileAttribute<Set<PosixFilePermission>> alone =
                    PosixFilePermissions.asFileAttribute(FOLDER);
            try {
                Files.createDirectory(folder, alone);
            } catch (final FileAlreadyExistsException ex) {
                // Made before.
            }
            Files.setPosixFilePermissions(folder, FOLDER);
        }

        private static void own(final Path lock) throws IOException {
            try {
                Files.createFile(lock, PosixFilePermissions.asFileAttribute(FILE));
            } catch (final FileAlreadyExistsException ex) {
                // Made before.
            }
            Files.setPosixFilePermissions(lock, FILE);
        }
    }

    /**
     * One subtree, the contract's {@code Subtree}.
     *
     * @param directory Its directory.
     * @param address Where it comes from, or {@code null}.
     * @param addressFrom How the address was found, or {@code null} without one.
     * @param remote The remote that holds its commit, with {@code addressFrom} remote.
     * @param branch The branch it is pulled from, or {@code null}.
     * @param split The source's commit it was last added or pulled at.
     * @param squashed Whether it was added and pulled with {@code --squash}.
     * @param moved Whether the branch is elsewhere by now, or {@code null} when not known.
     * @param movedWhy Why that is not known, or {@code null}.
     * @param build The build source kept for it, or {@code null}.
     */
    public record SubtreeRow(
            String directory,
            @Nullable String address,
            @Nullable String addressFrom,
            @Nullable String remote,
            @Nullable String branch,
            String split,
            boolean squashed,
            @Nullable Boolean moved,
            @Nullable String movedWhy,
            SubtreeSources.@Nullable Build build) {

        /** What one commit of a checkout holds. */
        private record Read(String head, List<SubtreeHistory.Found> found) {}

        private static final Map<Path, Read> READ = new java.util.concurrent.ConcurrentHashMap<>();

        /**
         * Reads the repositories a checkout made here holds, without asking any address.
         *
         * @param runner Runs git.
         * @param sources Where addresses are kept.
         * @param path The checkout.
         * @return Them, by directory, or {@code null} when the checkout cannot be read.
         */
        static @Nullable List<SubtreeRow> made(
                final CommandRunner runner, final SubtreeSources sources, final String path) {
            try {
                final Path checkout = Path.of(path);
                final Map<String, SubtreeSources.Kept> kept = new LinkedHashMap<>();
                sources.all(checkout).forEach(each -> kept.put(each.directory(), each));
                return held(runner, checkout).stream()
                        .map(found -> of(found, kept.get(found.directory())))
                        .toList();
            } catch (final CommandException
                    | GateException
                    | ProjectException
                    | SubtreeSources.Unusable
                    | java.nio.file.InvalidPathException ex) {
                return null;
            }
        }

        /** What its history says, read once for each commit: every listing of projects asks. */
        private static List<SubtreeHistory.Found> held(
                final CommandRunner runner, final Path checkout) {
            final SubtreeHistory history = new SubtreeHistory(runner, checkout);
            final String head = history.head();
            final Read before = READ.get(checkout);
            if (before != null && before.head().equals(head)) {
                return before.found();
            }
            final List<SubtreeHistory.Found> found = history.read(head).subtrees();
            READ.put(checkout, new Read(head, found));
            return found;
        }

        private static SubtreeRow of(
                final SubtreeHistory.Found found, final SubtreeSources.@Nullable Kept kept) {
            return new SubtreeRow(
                    found.directory(),
                    kept == null ? null : kept.address(),
                    kept == null ? null : kept.made() ? "made" : "kept",
                    null,
                    kept == null ? null : kept.branch(),
                    found.split(),
                    found.squashed(),
                    null,
                    null,
                    kept == null ? null : kept.build());
        }

        /**
         * Returns this row with what its address answered.
         *
         * @param isMoved Whether the branch is elsewhere by now, or {@code null} when not known.
         * @param why Why that is not known, or {@code null}.
         * @return It.
         */
        public SubtreeRow asked(final @Nullable Boolean isMoved, final @Nullable String why) {
            return new SubtreeRow(
                    directory,
                    address,
                    addressFrom,
                    remote,
                    branch,
                    split,
                    squashed,
                    isMoved,
                    why,
                    build);
        }

        /** Never an address. */
        @Override
        public String toString() {
            return "SubtreeRow[directory=" + directory + ", addressFrom=" + addressFrom + "]";
        }

        /**
         * Returns the contract's fields.
         *
         * @return Them, without what is not known.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("directory", directory);
            put(map, "address", address);
            put(map, "addressFrom", addressFrom);
            put(map, "remote", remote);
            put(map, "branch", branch);
            map.put("split", split);
            map.put("squashed", squashed);
            put(map, "moved", moved);
            put(map, "movedWhy", movedWhy);
            if (build != null) {
                final Map<String, Object> from = new LinkedHashMap<>();
                from.put("adapter", build.adapter());
                from.put("address", build.address());
                put(from, "api", build.api());
                put(from, "credential", build.credential());
                put(from, "logs", build.logs());
                map.put("build", from);
            }
            return map;
        }

        /**
         * Puts what is known.
         *
         * @param map Where.
         * @param key The field.
         * @param value Its value, or {@code null} to leave it out.
         */
        public static void put(
                final Map<String, Object> map, final String key, final @Nullable Object value) {
            if (value != null) {
                map.put(key, value);
            }
        }
    }
}
