package org.fuin.porelo.gate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.gate.GitGate.Blobs;
import org.fuin.porelo.gate.GitGate.Made;
import org.fuin.porelo.gate.GitGate.Waiting;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/** Reads what waits at the gate: the pending pushes, what they changed and who made them. */
final class PendingReviewReader {

    private final MirrorAccess direct;

    private final CommandRunner runner;

    private final Path mirror;

    private final Predicate<String> passedOn;

    private final LongSupplier readBound;

    private final Supplier<BoundedGit.@Nullable Limit> limit;

    /**
     * Constructor.
     *
     * @param access The mirror.
     * @param passedOn Whether the push of a name went on as it came, so that only its rescue waits.
     * @param readBound The most characters one review reads.
     * @param limit What each git that reads waiting work may take, {@code null} for one whose git
     *     is held already.
     */
    PendingReviewReader(
            MirrorAccess access,
            Predicate<String> passedOn,
            LongSupplier readBound,
            Supplier<BoundedGit.@Nullable Limit> limit) {
        this.direct = access;
        this.limit = limit;
        this.runner = access.runner();
        this.mirror = access.mirror();
        this.passedOn = passedOn;
        this.readBound = readBound;
    }

    /** The mirror, read by a git that holds to the limit: an agent wrote what is read. */
    MirrorAccess held() {
        return held(bounded());
    }

    private MirrorAccess held(final @Nullable BoundedGit git) {
        return git == null ? direct : new MirrorAccess(git::run, mirror);
    }

    /** A git held to the limit, or to the usual one where the runner's git is held already. */
    BoundedGit always() {
        final BoundedGit git = bounded();
        return git == null ? new BoundedGit(runner, HeldGit.limit(LimitFactors.DEFAULT)) : git;
    }

    private @Nullable BoundedGit bounded() {
        final BoundedGit.Limit most = limit.get();
        return most == null ? null : new BoundedGit(runner, most);
    }

    /** The mirror for a git that acts for the person on waiting work, held to its memory. */
    MirrorAccess acting() {
        final BoundedGit git = bounded();
        return git == null ? direct : new MirrorAccess(git.holding(), mirror);
    }

    /** The same, for a git that writes what is read to a file. */
    private MirrorAccess writing() {
        final BoundedGit git = bounded();
        // A character is at most three bytes of it.
        return held(git == null ? null : git.writingAtMost(3 * readBound.getAsLong()));
    }

    /**
     * Refuses waiting work that lists more than one review reads, before anything is made of it.
     *
     * @throws GateException.TooLargeToReview When it does.
     */
    void judge(final Waiting waiting) {
        try {
            judge(waiting, null);
        } catch (final BoundedGit.Exceeded ex) {
            throw new GateException.TooLargeToReview(waiting.commit(), ex.limit());
        }
    }

    /** Counts what the work lists beyond its base: git's comparison would hold all of it. */
    private void judge(final Waiting waiting, final @Nullable String base) {
        final BoundedGit git = bounded();
        if (git == null) {
            return;
        }
        String began = base;
        if (base != null) {
            final CommandResult met =
                    git.run(
                            Command.of(
                                    "git",
                                    "--git-dir",
                                    mirror.toString(),
                                    "merge-base",
                                    base,
                                    waiting.commit()));
            began = met.successful() ? met.trimmedOutput() : base;
        }
        try {
            new ListedFiles(git, mirror).judge(began, waiting.commit(), readBound.getAsLong());
        } catch (final IOException ex) {
            throw new GateException("what waits could not be listed: " + ex.getMessage(), ex);
        }
    }

    /** Reads waiting work, and says so where it takes more than the limit. */
    static <T> T reading(final Waiting waiting, final Supplier<T> read) {
        try {
            return read.get();
        } catch (final BoundedGit.Exceeded ex) {
            throw new GateException.TooLargeToReview(waiting.commit(), ex.limit());
        }
    }

    /** Returns the refs an agent has pushed and nobody has reviewed. */
    List<String> pending() {
        final CommandResult result =
                held().gitIn(
                                "for-each-ref",
                                "--format=%(refname)",
                                GitGate.INCOMING,
                                GitGate.RESCUES);
        final List<String> refs = new ArrayList<>();
        // As git names them: a name ending in a Unicode space is not the name without it.
        result.standardOutput()
                .lines()
                // An online task's ref was passed on as it was pushed and waits for nobody; its
                // rescue never went on.
                .filter(this::waits)
                .map(GitGate::nameOf)
                .filter(java.util.Objects::nonNull)
                .forEach(refs::add);
        return List.copyOf(refs);
    }

    private boolean waits(final String ref) {
        if (ref.startsWith(GitGate.RESCUES)) {
            return true;
        }
        final String name = GitGate.nameOf(ref);
        return name == null || !passedOn.test(name);
    }

    /** Returns what waits with its number of commits, failing where git could not say it whole. */
    List<GitGate.Unreleased> unreleased() {
        final List<GitGate.Unreleased> found = new ArrayList<>();
        whole(
                        "for-each-ref",
                        "--format=%(refname)\t%(objecttype)\t%(*objecttype)",
                        GitGate.INCOMING,
                        GitGate.RESCUES)
                .lines()
                .map(line -> line.split("\t", -1))
                .filter(fields -> waits(fields[0]))
                .forEach(
                        fields -> {
                            final boolean commits =
                                    "commit".equals(fields[1]) || "commit".equals(fields[2]);
                            final Long count = commits ? unreleasedIn(fields[0]) : null;
                            if (count == null || count > 0) {
                                found.add(new GitGate.Unreleased(taskOf(fields[0]), count));
                            }
                        });
        return List.copyOf(found);
    }

    /**
     * How many commits a ref holds that no branch has and that no upstream is known to have. A push
     * that ended at its limit leaves its commit under two names of its own, though the upstream may
     * never have taken it.
     */
    private Long unreleasedIn(final String ref) {
        return Long.valueOf(
                whole(
                                "rev-list",
                                "--count",
                                ref,
                                "--not",
                                "--branches",
                                "--exclude=" + GitGate.FORWARDED + "*/*-stalled/*",
                                "--exclude=" + GitGate.FORWARDED + "*/*-made",
                                "--glob=" + GitGate.FORWARDED,
                                "--glob=" + GitGate.LANDED)
                        .strip());
    }

    private static String taskOf(final String ref) {
        return ref.substring(
                (ref.startsWith(GitGate.RESCUES) ? GitGate.RESCUES : GitGate.INCOMING).length());
    }

    /** What git prints; a warning, as of a ref it leaves out for being broken, is a failure. */
    private String whole(final String... arguments) {
        final CommandResult result = held().gitIn(arguments);
        if (!result.standardError().isBlank()) {
            throw new GateException(
                    "what waits in "
                            + mirror
                            + " cannot be read: "
                            + result.standardError().strip());
        }
        return result.standardOutput();
    }

    /** Returns the pending pushes with the information needed to judge them, oldest first. */
    List<PendingPush> pendingDetail() {
        try {
            return detail(GitGate.INCOMING, GitGate.RESCUES);
        } catch (final BoundedGit.Exceeded ex) {
            // One is too large to read: each is read alone, so that it takes nothing from another.
            final List<PendingPush> pushes = new ArrayList<>();
            held().gitIn(
                            "for-each-ref",
                            "--format=%(refname)\t%(objectname)",
                            GitGate.INCOMING,
                            GitGate.RESCUES)
                    .standardOutput()
                    .lines()
                    .map(line -> line.split("\t", 2))
                    .forEach(each -> pushes.addAll(alone(each[0], each[1])));
            pushes.sort(java.util.Comparator.comparing(PendingPush::at));
            return List.copyOf(pushes);
        }
    }

    private List<PendingPush> alone(final String ref, final String commit) {
        try {
            return detail(ref);
        } catch (final BoundedGit.Exceeded ex) {
            return pushes(ref + "\t" + commit + "\t\tcommit\t" + UNREAD);
        }
    }

    private List<PendingPush> detail(final String... refs) {
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "for-each-ref",
                                "--format=%(refname)\t%(objectname)\t%(committerdate:unix)\t%(objecttype)\t%(contents:subject)",
                                "--sort=committerdate"));
        arguments.addAll(List.of(refs));
        return pushes(held().gitIn(arguments.toArray(String[]::new)).standardOutput());
    }

    private List<PendingPush> pushes(final String listed) {
        final List<PendingPush> pushes = new ArrayList<>();
        listed.lines()
                .forEach(
                        line -> {
                            final String[] fields = line.split("\t", 5);
                            final String name =
                                    fields.length == 5 ? GitGate.nameOf(fields[0]) : null;
                            if (name != null && waits(fields[0])) {
                                // Listed whatever the agent pushed: receive-pack refuses a tag or a
                                // blob only under refs/heads, and one that made this throw took the
                                // review queue away from every task of the project.
                                final String subject =
                                        "commit".equals(fields[3])
                                                ? fields[4]
                                                : "(a "
                                                        + fields[3]
                                                        + ", not a commit: nothing to review or approve)";
                                pushes.add(
                                        new PendingPush(
                                                name, fields[1], subject, committed(fields[2])));
                            }
                        });
        return List.copyOf(pushes);
    }

    /** A commit's time as git gave it; the epoch when there is none, or one no instant can hold. */
    private static java.time.Instant committed(String seconds) {
        try {
            return java.time.Instant.ofEpochSecond(Long.parseLong(seconds.strip()));
        } catch (NumberFormatException | java.time.DateTimeException ex) {
            return java.time.Instant.EPOCH;
        }
    }

    /** Tells whether a ref exists in the mirror. */
    boolean resolves(String ref) {
        return runner.run(
                        Command.of(
                                List.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "rev-parse",
                                        "--verify",
                                        "--quiet",
                                        ref)))
                .successful();
    }

    /**
     * Tells whether a commit is in another's history in the mirror: the same commit, or one of its
     * ancestors.
     */
    boolean contains(String commit, String ancestor) {
        if (!GitGate.COMMIT_ID.matcher(commit).matches()
                || !GitGate.COMMIT_ID.matcher(ancestor).matches()) {
            return false;
        }
        return runner.run(
                        Command.of(
                                List.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "merge-base",
                                        "--is-ancestor",
                                        ancestor,
                                        commit)))
                .successful();
    }

    /** Returns the newest commits two commits share; none when they share no history. */
    List<String> shared(final String one, final String other) {
        final CommandResult found =
                runner.run(
                        Command.of(
                                List.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "merge-base",
                                        "--all",
                                        one,
                                        other)));
        // Exit 1 without a word is git's answer that the two share nothing.
        if (!found.successful() && !(found.exitCode() == 1 && found.standardError().isBlank())) {
            throw new GateException("git could not say what " + other + " stands on");
        }
        return found.standardOutput().lines().map(String::strip).toList();
    }

    /** Returns what an incoming ref would change, as a patch. */
    String review(String name, @Nullable String against) {
        final Waiting waiting = pendingWork(name);
        final String base = reviewBase(against);
        return reading(
                waiting,
                () -> {
                    judge(waiting, base);
                    return held().gitIn(
                                    join(List.of("diff"), List.of(), refs(waiting.commit(), base)))
                            .standardOutput();
                });
    }

    /**
     * Returns what a review compares: from where the task's work and the base last met, so what the
     * base gained since - a later task's start brings the mirror up to the upstream - is not shown
     * as the task removing it. Two histories that never met are compared as they stand. Without a
     * base, from the empty tree, so the patch holds every commit of the history the log lists.
     */
    private List<String> refs(final String commit, final @Nullable String base) {
        return base == null ? List.of(emptyTree(), commit) : comparedObjects(base, commit);
    }

    /** The tree with nothing in it, in the mirror's object format. */
    private String emptyTree() {
        return held().gitWithInput(
                        GitCredentials.Lease.EMPTY, "", "hash-object", "-t", "tree", "--stdin")
                .trimmedOutput();
    }

    private List<String> comparedObjects(final String against, final String head) {
        return held().runner()
                        .run(
                                Command.of(
                                        List.of(
                                                "git",
                                                "--git-dir",
                                                mirror.toString(),
                                                "merge-base",
                                                against,
                                                head)))
                        .successful()
                ? List.of(against + "..." + head)
                : List.of(against, head);
    }

    /** Returns the blob id of each named file as the pending push holds it. */
    Blobs blobs(String name, java.util.Collection<String> paths) {
        return blobs(pendingWork(name), paths);
    }

    /** Returns file blobs from the captured revision, even if another push has arrived. */
    Blobs blobs(Waiting waiting, java.util.Collection<String> paths) {
        return reading(waiting, () -> blobsOf(waiting, paths));
    }

    private Blobs blobsOf(final Waiting waiting, final java.util.Collection<String> paths) {
        final String format =
                held().gitIn("rev-parse", "--show-object-format").standardOutput().strip();
        final java.util.Map<String, String> byPath = new java.util.LinkedHashMap<>();
        if (paths.isEmpty()) {
            return new Blobs(format, byPath);
        }
        // The whole tree, matched here: a path given to git is a pathspec, where a leading ':' is
        // magic, and a push of many files would not fit on one command line.
        final java.util.Set<String> wanted = new java.util.HashSet<>(paths);
        // Read with -z, as the review's counts are: a quoted path would match no delivery.
        for (final String entry :
                held().gitIn("ls-tree", "-r", "-z", "--full-tree", waiting.commit())
                        .standardOutput()
                        .split("\0")) {
            final int tab = entry.indexOf('\t');
            final String[] head = tab < 0 ? new String[0] : entry.substring(0, tab).split(" ");
            final String path = tab < 0 ? "" : entry.substring(tab + 1);
            // A regular file alone: a link's blob is its target's name, which no delivery is.
            if (head.length == 3
                    && ("100644".equals(head[0]) || "100755".equals(head[0]))
                    && "blob".equals(head[1])
                    && wanted.contains(path)) {
                byPath.put(path, head[2]);
            }
        }
        return new Blobs(format, byPath);
    }

    /**
     * Returns what an incoming ref would change, ranked by what reading it is worth, and the patch
     * in that order.
     */
    ReviewRanking.Review rankedReview(String name, @Nullable String against) {
        return rankedReview(name, against, false);
    }

    /** Returns a ranked review with raw and end-of-line-whitespace-ignoring counts. */
    ReviewRanking.Review rankedReview(
            String name, @Nullable String against, boolean ignoreLineEndings) {
        return rankedReview(pendingWork(name), reviewBase(against), ignoreLineEndings);
    }

    /** Returns the ranked patch for one captured revision. */
    ReviewRanking.Review rankedReview(
            Waiting waiting, @Nullable String against, boolean ignoreLineEndings) {
        return rankedReview(waiting, against, ignoreLineEndings, List.of());
    }

    /** Returns the ranked patch for one captured revision, the given paths being CI definitions. */
    ReviewRanking.Review rankedReview(
            Waiting waiting,
            @Nullable String against,
            boolean ignoreLineEndings,
            java.util.Collection<String> ciPaths) {
        return reading(waiting, () -> ranked(waiting, against, ignoreLineEndings, ciPaths));
    }

    private ReviewRanking.Review ranked(
            final Waiting waiting,
            final @Nullable String against,
            final boolean ignoreLineEndings,
            final java.util.Collection<String> ciPaths) {
        final String base = against == null || against.isBlank() ? null : namedBase(against);
        judge(waiting, base);
        final List<String> verb = List.of("diff", "--no-renames");
        // Pinned once: the ranking, the counts and the patch are read from the same objects, so a
        // push that moves meanwhile cannot rank one change and show another, and whatever part of
        // the patch a reply later shows, the ranking was made from the whole change.
        final String pinned = waiting.commit();
        final List<String> refs = refs(pinned, base);
        // Each answer is read whole from the file git writes it to, never from its standard output,
        // which the runner keeps only the end of beyond a bound; together they hold at most what
        // this gate reads of one review.
        final DiffReading reading = new DiffReading(pinned, verb, refs);
        // Read with -z: without it git quotes a path holding a byte beyond ASCII, a '"' or a tab,
        // and the quoted name matched no dangerous place - a workflow ranked ordinary.
        final Map<String, int[]> counts =
                numstat(reading.read(List.of("--numstat", "-z"), "list of changed files"));
        final Map<String, int[]> countsIgnoringLineEndings =
                numstat(
                        reading.read(
                                List.of("--numstat", "-z", "--ignore-space-at-eol"),
                                "list of changed files"));
        final Set<String> beyondWhitespace =
                numstat(
                                reading.read(
                                        List.of("--numstat", "-z", "-w", "--ignore-blank-lines"),
                                        "list of changed files"))
                        .keySet();
        final String[] raw =
                reading.read(List.of("--raw", "-z", "--no-abbrev"), "list of changed files")
                        .split("\0");
        // ":<old mode> <new mode> <old blob> <new blob> <status>" NUL "<path>" NUL - no renames,
        // so one path each.
        final List<String[]> entries = new ArrayList<>();
        final List<String> paths = new ArrayList<>();
        for (int at = 0; at + 1 < raw.length; at += 2) {
            if (raw[at].startsWith(":")) {
                entries.add(raw[at].substring(1).split(" "));
                paths.add(raw[at + 1]);
            }
        }
        // The heads of the first files, one program for all of them.
        final List<String> blobs = new ArrayList<>();
        for (int i = 0; i < entries.size() && i < HEADS_READ; i++) {
            if (!"D".equals(entries.get(i)[4])) {
                blobs.add(entries.get(i)[3]);
            }
        }
        final Map<String, String> heads = heads(blobs);
        final List<ReviewRanking.Change> changes = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            final String[] fields = entries.get(i);
            final String path = paths.get(i);
            final String status = fields[4];
            final int[] count = counts.getOrDefault(path, new int[] {0, 0});
            final int[] ignoringLineEndings =
                    countsIgnoringLineEndings.getOrDefault(path, new int[] {0, 0});
            // Whitespace alone: something changed, and nothing is left of it once whitespace is
            // ignored.
            final boolean whitespaceOnly =
                    "M".equals(status)
                            && fields[0].equals(fields[1])
                            && (count[0] > 0 || count[1] > 0)
                            && !beyondWhitespace.contains(path);
            final String head = "D".equals(status) || i >= HEADS_READ ? null : heads.get(fields[3]);
            changes.add(
                    new ReviewRanking.Change(
                            path,
                            status,
                            fields[0],
                            fields[1],
                            count[0],
                            count[1],
                            ignoringLineEndings[0],
                            ignoringLineEndings[1],
                            whitespaceOnly,
                            head));
        }
        final List<ReviewRanking.File> files = ReviewRanking.rank(changes, ciPaths);
        // Read in git's own order and put in the ranking's here: git's -O matches every path
        // against every line of an order file, which took seconds for a push of many files.
        final List<String> options =
                ignoreLineEndings
                        ? List.of("--patch", "--ignore-space-at-eol")
                        : List.of("--patch");
        final String patch =
                PatchFiles.inOrder(
                        reading.read(options, "patch"),
                        files.stream().map(ReviewRanking.File::path).toList());
        return new ReviewRanking.Review(files, patch);
    }

    /**
     * Reads the diffs of one review whole, each through the file {@code git diff --output} writes,
     * and all of them together up to what this gate reads of one review.
     *
     * <p>Not through standard output: the runner keeps a long output's end alone, and a patch past
     * that - a vendored tree, a generated lock file - was refused for it. The file is read as
     * written, every byte, so a {@code -z} answer keeps a path's line feed exactly.
     */
    private final class DiffReading {

        private final String commit;

        private final List<String> verb;

        private final List<String> refs;

        private long held;

        private DiffReading(final String commit, final List<String> verb, final List<String> refs) {
            this.commit = commit;
            this.verb = verb;
            this.refs = refs;
        }

        /**
         * Returns one diff whole.
         *
         * @param options The diff's options, without {@code --output}.
         * @param what What it is, for a refusal.
         * @return Git's answer, every character.
         * @throws GateException If it, with what was read before, holds more than the gate reads.
         */
        private String read(final List<String> options, final String what) {
            final Path out;
            try {
                out = Files.createTempFile("porelo-review", ".diff");
            } catch (IOException ex) {
                throw new GateException("could not read the review: " + ex.getMessage(), ex);
            }
            try {
                final List<String> written = new ArrayList<>(options);
                written.add("--output=" + out);
                writing().gitIn(join(verb, written, refs));
                final String answer = readAtMost(out, readBound.getAsLong() - held);
                if (answer == null) {
                    throw changeTooLarge(out, what);
                }
                held += answer.length();
                return answer;
            } finally {
                try {
                    Files.deleteIfExists(out);
                } catch (IOException ex) {
                    // A leftover file holds what the person is about to read anyway, owner-only.
                }
            }
        }

        /** Refuses a change past the bound, naming the answer's size and how many files changed. */
        private GateException changeTooLarge(final Path out, final String what) {
            long size;
            try {
                size = Files.size(out);
            } catch (IOException ex) {
                size = -1;
            }
            final String stat =
                    held().gitIn(join(verb, List.of("--shortstat"), refs)).trimmedOutput();
            final java.util.regex.Matcher files =
                    java.util.regex.Pattern.compile("(\\d+) files? changed").matcher(stat);
            return new GateException.TooLargeToReview(
                    "the review is too large to read: its "
                            + what
                            + (size < 0 ? "" : " alone is " + size + " bytes")
                            + ", over "
                            + (files.find() ? files.group(1) : "an unknown number of")
                            + " changed files, more than the "
                            + readBound.getAsLong()
                            + " characters the gate reads of one review; review it against a"
                            + " nearer base",
                    commit,
                    readBound.getAsLong());
        }
    }

    /**
     * Reads a file as UTF-8, malformed bytes replaced as an output's are, or {@code null} once it
     * holds more than so many characters, without holding more than that.
     */
    private static @Nullable String readAtMost(final Path file, final long most) {
        final StringBuilder text = new StringBuilder();
        try (java.io.Reader reader =
                new java.io.InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8)) {
            final char[] buffer = new char[8192];
            int read;
            while ((read = reader.read(buffer)) != -1) {
                if (text.length() + (long) read > most) {
                    return null;
                }
                text.append(buffer, 0, read);
            }
        } catch (IOException ex) {
            throw new GateException("could not read the review: " + ex.getMessage(), ex);
        }
        return text.toString();
    }

    /** How many files' heads are read to see whether they say they were generated. */
    private static final int HEADS_READ = 500;

    /** The most of a file's start that is read as its head, in characters. */
    private static final int HEAD_LENGTH = 2048;

    /**
     * The most bytes of blobs one {@code cat-file --batch} answers, well under what the runner
     * keeps of a program's output; a larger blob is read alone.
     */
    private static final long HEADS_WINDOW = 4L * 1024 * 1024;

    private static final java.security.SecureRandom NONCES = new java.security.SecureRandom();

    /**
     * Reads the start of each blob, through one {@code cat-file --batch-check} for their sizes and
     * as few {@code cat-file --batch} as their sizes allow, instead of one program per blob.
     *
     * <p>Each blob's answer starts with a header holding a number this call drew at random, so a
     * blob's content, which an agent wrote, cannot end another's early or forge its head.
     *
     * @param blobs The blobs, by full object name.
     * @return The first {@value #HEAD_LENGTH} characters of each blob read; one missing, not a
     *     blob, or whose answer came back cut has none.
     */
    private Map<String, String> heads(final List<String> blobs) {
        final Map<String, String> heads = new java.util.HashMap<>();
        if (blobs.isEmpty()) {
            return heads;
        }
        final List<String> unique = List.copyOf(new java.util.LinkedHashSet<>(blobs));
        final Map<String, Long> sizes = new java.util.HashMap<>();
        final String checked =
                held().gitWithInput(
                                GitCredentials.Lease.EMPTY,
                                String.join("\n", unique) + "\n",
                                "cat-file",
                                "--batch-check=%(objectname) %(objecttype) %(objectsize)")
                        .standardOutput();
        for (final String line : checked.split("\n")) {
            final String[] fields = line.split(" ");
            if (fields.length == 3 && "blob".equals(fields[1]) && fields[2].matches("\\d{1,18}")) {
                sizes.put(fields[0], Long.parseLong(fields[2]));
            }
        }
        final byte[] random = new byte[16];
        NONCES.nextBytes(random);
        final String nonce = java.util.HexFormat.of().formatHex(random);
        final List<String> group = new ArrayList<>();
        long held = 0;
        for (final String blob : unique) {
            final Long size = sizes.get(blob);
            if (size == null) {
                continue;
            }
            if (!group.isEmpty() && held + size > HEADS_WINDOW) {
                readHeads(group, nonce, heads);
                group.clear();
                held = 0;
            }
            group.add(blob);
            held += size;
        }
        if (!group.isEmpty()) {
            readHeads(group, nonce, heads);
        }
        return heads;
    }

    /** Reads the heads of one group of blobs with one {@code cat-file --batch}. */
    private void readHeads(
            final List<String> group, final String nonce, final Map<String, String> heads) {
        final List<String> headers = new ArrayList<>(group.size());
        final StringBuilder input = new StringBuilder();
        for (int i = 0; i < group.size(); i++) {
            final String header = group.get(i) + " " + nonce + "/" + i;
            headers.add(header);
            input.append(header).append('\n');
        }
        final CommandResult result =
                held().gitWithInput(
                                GitCredentials.Lease.EMPTY,
                                input.toString(),
                                "cat-file",
                                "--batch=%(objectname) %(rest)");
        if (result.standardOutputCut()) {
            // Its start is lost, and with it the heads: none is guessed from what is left.
            return;
        }
        final String out = result.standardOutput();
        int at = 0;
        for (int i = 0; i < group.size(); i++) {
            final String header = headers.get(i) + "\n";
            if (!out.startsWith(header, at)) {
                return;
            }
            final int start = at + header.length();
            final int end;
            if (i + 1 < group.size()) {
                end = out.indexOf("\n" + headers.get(i + 1) + "\n", start);
                if (end < 0) {
                    return;
                }
                at = end + 1;
            } else {
                end = out.endsWith("\n") ? Math.max(start, out.length() - 1) : out.length();
            }
            heads.put(group.get(i), out.substring(start, Math.min(end, start + HEAD_LENGTH)));
        }
    }

    private static Map<String, int[]> numstat(String output) {
        final Map<String, int[]> counts = new java.util.LinkedHashMap<>();
        // With -z each entry is "<added>\t<deleted>\t<path>" ended by a NUL, the path as it is.
        for (final String line : output.split("\0")) {
            final String[] fields = line.split("\t", 3);
            if (fields.length == 3) {
                counts.put(
                        fields[2],
                        new int[] {
                            "-".equals(fields[0]) ? -1 : Integer.parseInt(fields[0]),
                            "-".equals(fields[1]) ? -1 : Integer.parseInt(fields[1])
                        });
            }
        }
        return counts;
    }

    private static String[] join(List<String> verb, List<String> options, List<String> refs) {
        final List<String> all = new ArrayList<>(verb);
        all.addAll(options);
        all.addAll(refs);
        return all.toArray(String[]::new);
    }

    /**
     * Returns each commit of a pending push with its makers, newest first, over the range {@link
     * #log} shows.
     */
    List<Made> made(String name, @Nullable String against) {
        return made(pendingWork(name), reviewBase(against));
    }

    /** Returns the makers and messages belonging to the captured review. */
    List<Made> made(Waiting waiting, @Nullable String against) {
        return reading(waiting, () -> madeOf(waiting, against));
    }

    private List<Made> madeOf(final Waiting waiting, final @Nullable String against) {
        final String range = range(waiting, against);
        final List<Made> made = new ArrayList<>();
        long held = 0;
        int window = GitGate.LOG_WINDOW;
        while (true) {
            final List<Made> part = made(range, made.size(), window);
            if (part == null) {
                window = smaller(window, range);
                continue;
            }
            made.addAll(part);
            for (final Made one : part) {
                held += one.size();
            }
            if (held > readBound.getAsLong() / 2) {
                throw tooLarge(waiting, range);
            }
            if (part.size() < window) {
                return List.copyOf(made);
            }
        }
    }

    /** Refuses a review that holds more than this gate reads of one, naming how many commits. */
    private GateException tooLarge(final Waiting waiting, final String range) {
        final String count = held().gitIn("rev-list", "--count", range, "--").trimmedOutput();
        return new GateException.TooLargeToReview(
                "the review is too large to read: its "
                        + count
                        + " commits hold more than the "
                        + readBound.getAsLong()
                        + " characters the gate reads of one review; review it against a nearer"
                        + " base",
                waiting.commit(),
                readBound.getAsLong());
    }

    /** Returns half a window that came back cut, refusing when one commit alone did. */
    private static int smaller(final int window, final String range) {
        if (window == 1) {
            throw new GateException(
                    "git log gave one commit of '" + range + "' larger than the gate reads whole");
        }
        return window / 2;
    }

    /**
     * Whether git's answer is whole: the runner keeps a long output's end alone and opens what it
     * kept with a line saying how much it cut, which nothing git prints for a review starts with.
     */
    private static boolean cutShort(final String output) {
        return CUT_BEFORE.matcher(output).lookingAt();
    }

    private static final java.util.regex.Pattern CUT_BEFORE =
            java.util.regex.Pattern.compile("\\[\\d+ bytes cut before this]\n");

    /**
     * The commits a review lists: those the base lacks, or the whole history to the captured commit
     * without one - the same the patch of {@code rankedReview} covers.
     */
    private String range(final Waiting waiting, final @Nullable String against) {
        return against == null || against.isBlank()
                ? waiting.commit()
                : namedBase(against) + ".." + waiting.commit();
    }

    /** Returns the head commit of a pending push with its makers. */
    @Nullable Made madeHead(String name) {
        try {
            // 'git log' peels an annotated tag, and would name the makers of a commit the ref
            // does not hold.
            if (!"commit"
                    .equals(held().gitIn("cat-file", "-t", GitGate.refOf(name)).trimmedOutput())) {
                return null;
            }
            final List<Made> head = made(GitGate.refOf(name), 1);
            return head.isEmpty() ? null : head.getFirst();
        } catch (GateException ex) {
            // A blob an agent pushed, or an answer of the wrong shape: listed all the same, with
            // nobody named.
            return null;
        }
    }

    private List<Made> made(String range, int most) {
        final List<Made> made = made(range, 0, most);
        if (made == null) {
            throw new GateException("git log gave the makers of '" + range + "' cut short");
        }
        return made;
    }

    /**
     * Returns the makers of a window of commits, or {@code null} when git's answer came back cut.
     */
    private @Nullable List<Made> made(String range, int skip, int most) {
        // No separator byte cuts the agent's bytes apart: an agent can write any of them into its
        // commit. What git guarantees is that an ident and a subject hold no newline, so each
        // commit is exactly four lines, its id first.
        final String output =
                logged(range, skip, most, false, "%H%n%an <%ae>%n%cn <%ce>%n%s").standardOutput();
        if (cutShort(output)) {
            return null;
        }
        if (!output.isEmpty() && !output.endsWith("\n")) {
            throw new GateException("git log gave the makers of '" + range + "' cut short");
        }
        // On '\n' alone: a '\r' is the agent's, and splitting on it too would shift the lines.
        final String[] lines =
                output.isEmpty()
                        ? new String[0]
                        : output.substring(0, output.length() - 1).split("\n", -1);
        if (lines.length % 4 != 0) {
            throw new GateException("git log gave the makers of '" + range + "' out of shape");
        }
        final List<String> commits = new ArrayList<>();
        for (int index = 0; index < lines.length; index += 4) {
            if (!GitGate.COMMIT_ID.matcher(lines[index]).matches()) {
                throw new GateException("git log gave the makers of '" + range + "' out of shape");
            }
            commits.add(lines[index]);
        }
        // Trailers from git's own reading of the whole message, in one more call for all commits
        // rather than an interpret-trailers per commit: a long push stays three processes, and the
        // trailers are those of the message, not of the cut copy below.
        final Fields read = byCommit(range, skip, most, "%B", commits);
        final Fields unfolded = byCommit(range, skip, most, "%(trailers:only,unfold)", commits);
        if (read.cut() || unfolded.cut()) {
            // Never messages left empty for an answer that came back cut: a smaller window.
            return null;
        }
        final List<String> messages = read.each();
        final List<String> trailers = unfolded.each();
        final List<Made> made = new ArrayList<>();
        for (int index = 0; index < commits.size(); index++) {
            made.add(
                    new Made(
                            commits.get(index),
                            cut(lines[4 * index + 3], GitGate.LONGEST_FIELD),
                            cut(lines[4 * index + 1], GitGate.LONGEST_FIELD),
                            cut(lines[4 * index + 2], GitGate.LONGEST_FIELD),
                            trailers == null
                                    ? List.of()
                                    : java.util.Arrays.stream(trailers.get(index).split("\n"))
                                            .filter(line -> !line.isBlank())
                                            .limit(GitGate.MOST_TRAILERS)
                                            .map(line -> cut(line, GitGate.LONGEST_FIELD))
                                            .toList(),
                            messages == null
                                    ? null
                                    : cut(messages.get(index), GitGate.LONGEST_MESSAGE)));
        }
        return List.copyOf(made);
    }

    /**
     * Reads one field of each commit with NUL between commits, and keeps it only when the records
     * are exactly the given commits in order, each led by its own id: a message holds any line, so
     * nothing else shows where one commit's ends.
     */
    private Fields byCommit(String range, int skip, int most, String format, List<String> commits) {
        final String output = logged(range, skip, most, true, "%H%n" + format).standardOutput();
        if (cutShort(output)) {
            return new Fields(null, true);
        }
        return new Fields(byCommit(output, commits), false);
    }

    /**
     * One field of each commit.
     *
     * @param each The fields, or {@code null} when git's answer could not be matched to the
     *     commits.
     * @param cut Whether git's answer came back cut, so a smaller window is read instead.
     */
    private record Fields(@Nullable List<String> each, boolean cut) {}

    private static @Nullable List<String> byCommit(String output, List<String> commits) {
        if (!output.isEmpty() && !output.endsWith("\0")) {
            return null;
        }
        final String[] records =
                output.isEmpty()
                        ? new String[0]
                        : output.substring(0, output.length() - 1).split("\0", -1);
        if (records.length != commits.size()) {
            return null;
        }
        final List<String> fields = new ArrayList<>();
        for (int index = 0; index < records.length; index++) {
            final String lead = commits.get(index) + "\n";
            if (!records[index].startsWith(lead)) {
                return null;
            }
            fields.add(records[index].substring(lead.length()));
        }
        return fields;
    }

    private CommandResult logged(String range, int skip, int most, boolean nulls, String format) {
        final List<String> arguments = new ArrayList<>(List.of("log"));
        if (skip > 0) {
            arguments.add("--skip=" + skip);
        }
        if (most > 0) {
            arguments.add("-" + most);
        }
        if (nulls) {
            arguments.add("-z");
        }
        // A person's log.showSignature would add lines of its own and fail every review.
        arguments.add("--no-show-signature");
        arguments.add("--format=" + format);
        arguments.add(range);
        arguments.add("--");
        return held().gitIn(arguments.toArray(String[]::new));
    }

    /** At most so many code points, so the cut never parts a surrogate pair. */
    private static String cut(String text, int most) {
        if (text.length() <= most || text.codePointCount(0, text.length()) <= most) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, most));
    }

    /** Returns the commits an incoming ref adds. */
    String log(String name, @Nullable String against) {
        return log(pendingWork(name), reviewBase(against));
    }

    /** Captures a default comparison base so every part of a review uses the same objects. */
    @Nullable String reviewBase(@Nullable String against) {
        return against == null || against.isBlank() ? null : commitOf(against);
    }

    /**
     * Captures a comparison base a person or a client named, refusing one the mirror does not hold.
     */
    String namedBase(String against) {
        final String commit = commitOf(against);
        if (commit == null) {
            throw new GateException(
                    "'"
                            + against
                            + "' names no commit in the gate's mirror, so there is nothing to compare"
                            + " the work with; name a branch or commit the mirror holds, or leave"
                            + " --against out");
        }
        return commit;
    }

    /** Returns the log belonging to the captured review. */
    String log(Waiting waiting, @Nullable String against) {
        return reading(waiting, () -> logOf(waiting, against));
    }

    private String logOf(final Waiting waiting, final @Nullable String against) {
        final String range = range(waiting, against);
        // Each commit in full: it is what 'gate approve --commit' takes, and seven characters are
        // not, since another commit an agent makes can be made to share them. One line each, as a
        // subject holds no newline: read in windows, so no answer comes back cut.
        final StringBuilder log = new StringBuilder();
        int read = 0;
        int window = GitGate.LOG_WINDOW;
        while (true) {
            final String part = logged(range, read, window, false, "%H %s").standardOutput();
            if (cutShort(part)) {
                window = smaller(window, range);
                continue;
            }
            if ((long) log.length() + part.length() > readBound.getAsLong() / 2) {
                throw tooLarge(waiting, range);
            }
            final int lines = (int) part.chars().filter(c -> c == '\n').count();
            log.append(part);
            read += lines;
            if (lines < window) {
                return log.toString();
            }
        }
    }

    /** Returns the commit a branch holds, or {@code null} when it holds none. */
    @Nullable String commitOf(final String branch) {
        try {
            return commitAt(branch);
        } catch (GateException ex) {
            return null;
        }
    }

    /**
     * Returns the commit a ref holds.
     *
     * @return The commit, or {@code null} when git says the ref holds none.
     * @throws GateException When git could not be asked at all.
     */
    @Nullable String commitAt(final String ref) {
        final CommandResult commit =
                runner.run(
                        Command.of(
                                "git",
                                "--git-dir",
                                mirror.toString(),
                                "rev-parse",
                                "--verify",
                                "--quiet",
                                "--end-of-options",
                                ref + "^{commit}"));
        if (!commit.successful()) {
            if (commit.exitCode() == 1) {
                return null;
            }
            throw new GateException(
                    "git could not be asked for " + ref + ": " + commit.standardError().strip());
        }
        final String hash = commit.standardOutput().strip();
        return hash.matches("[0-9a-f]{40,64}") ? hash : null;
    }

    /** The subject of work whose commit takes more to read than the limit. */
    private static final String UNREAD = "(too large to read)";

    /** Captures the full commit and subject waiting under a task's name, in every gate mode. */
    @Nullable Waiting waiting(String name) {
        if (!resolves(GitGate.refOf(name))) {
            return null;
        }
        try {
            final String[] parts =
                    held().gitIn("log", "-1", "--format=%H%n%s", GitGate.refOf(name))
                            .standardOutput()
                            .strip()
                            .split("\n", 2);
            return new Waiting(parts[0], parts.length > 1 ? parts[1] : "");
        } catch (final BoundedGit.Exceeded ex) {
            // It still waits, and can be rejected.
            return new Waiting(
                    direct.gitIn("rev-parse", "--verify", GitGate.refOf(name)).trimmedOutput(),
                    UNREAD);
        }
    }

    /** Returns the work of a task's name that waits at the gate, for a start refused by name. */
    @org.jspecify.annotations.Nullable
    Waiting waitingWork(String name) {
        return passedOn.test(name) ? null : waiting(name);
    }

    /**
     * Captures the work pending under a name, in this gate's sense of pending: in an {@code online}
     * gate only a rescued push waits.
     */
    Waiting pendingWork(String name) {
        requirePending(name);
        final Waiting waiting = waiting(name);
        if (waiting == null) {
            // Approved or rejected meanwhile: said as any other name that does not wait.
            throw notPending(name);
        }
        return waiting;
    }

    void requirePending(String name) {
        // Otherwise every mistyped name produces a git error about an ambiguous argument, which
        // says nothing about what the operator actually got wrong.
        if (!pending().contains(name)) {
            throw notPending(name);
        }
    }

    private GateException notPending(String name) {
        final List<String> pending = pending();
        return new GateException(
                "There is no pending push named '"
                        + name
                        + "'"
                        + (pending.isEmpty()
                                ? ", nothing is pending"
                                : ", try: " + String.join(", ", pending)));
    }
}
