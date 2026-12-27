package org.fuin.porelo.gate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * The merge of a change another machine holds, shown to a person before it is made and signed with
 * their key.
 *
 * <p><strong>The change is another machine's content.</strong> It lies in a bare repository of its
 * own that nothing is checked out of, made without a template, so there is no hook, no filter runs,
 * and git reads neither the account's nor the system's configuration. That repository's own
 * attributes stand above every other and take back what decides a merge or a diff, so nothing the
 * change says of a file runs a program or hides the file's text.
 *
 * <p><strong>What is shown is what is made.</strong> The merge's tree is made first, the diff is
 * read from the branch's commit to that tree, and the commit signed has exactly that tree and the
 * two commits shown as its parents.
 */
public final class IncomingMerge {

    /** How long git may take for one step on this machine. */
    static final Duration STEP = Duration.ofMinutes(2);

    /** How long a key that asks for a touch or a confirmation is waited for. */
    static final Duration SIGNING = Duration.ofMinutes(2);

    private static final String BRANCH = "refs/porelo/branch";

    private static final String BRANCHES = "refs/porelo/branches/";

    /** What git may not take from any attributes: each is back to git's own judgement. */
    private static final String NO_ATTRIBUTES =
            "* !diff !merge !text !eol !filter !ident !working-tree-encoding !whitespace"
                    + " !conflict-marker-size\n";

    /** What git says, in lower case, where a repository refused the credential. */
    private static final List<String> DENIED =
            List.of("403", "401", "authentication failed", "could not read username", "permission");

    /** The repository the merge goes to, as its caller reaches it. */
    public interface Target {

        /**
         * @return Its address, judged by {@link SourceInputs#address}.
         */
        String address();

        /**
         * @return What lends the person's credential for it.
         */
        GitCredentials lending();

        /**
         * Adds what keeps a connection from waiting without end.
         *
         * @param lent The variables a credential lent.
         * @return Them, and those.
         */
        Map<String, String> bounded(Map<String, String> lent);

        /**
         * Asks for its branches.
         *
         * @return Them.
         * @throws MergeRefused.Unreadable When it cannot be read.
         */
        RemoteBranches.Answer branches();

        /**
         * Says why a fetch from it failed, never in its words.
         *
         * @param said What git and it said.
         * @return Why.
         */
        MergeRefused.Unreadable unread(String said);
    }

    /**
     * What is to be merged.
     *
     * @param name The change's name.
     * @param commit The full commit the person reviewed.
     * @param bundle The bundle that holds it.
     * @param branch The branch to merge onto, or {@code null} for the repository's default.
     */
    public record Asked(String name, String commit, byte[] bundle, @Nullable String branch) {

        /** Never the bundle. */
        @Override
        public String toString() {
            return "Asked[" + name + " at " + commit + ", " + bundle.length + " bytes]";
        }
    }

    /**
     * What the person signs.
     *
     * @param branch The branch it goes onto.
     * @param branchCommit Where the branch stands: the first parent.
     * @param commit The change's commit: the second parent.
     * @param commits Every commit the branch does not hold yet, newest first.
     * @param review The files and the whole diff, from the branch's commit to the merge.
     * @param message The merge's message.
     */
    public record Shown(
            String branch,
            String branchCommit,
            String commit,
            List<GitGate.Made> commits,
            ReviewRanking.Review review,
            String message) {

        /** Kept a copy. */
        public Shown {
            commits = List.copyOf(commits);
        }
    }

    /**
     * Who signs, and with what.
     *
     * @param name The person's name.
     * @param email Their address.
     * @param key The public key, type and base64.
     * @param socket The agent that serves it.
     */
    public record Signer(String name, String email, String key, String socket) {}

    /** Judges the merge's signature before it is pushed. */
    @FunctionalInterface
    public interface Judge {

        /**
         * Judges a commit against one key alone.
         *
         * @param commit The commit object, byte for byte.
         * @param key The public key, type and base64.
         * @return Why it is not signed by that key, or {@code null} when it is.
         */
        @Nullable String refusal(byte[] commit, String key);
    }

    private final CommandRunner runner;

    private final LimitFactors limits;

    private final Path folder;

    private final Path repository;

    private final Target target;

    private final String name;

    private final long mostShown;

    private final BoundedGit git;

    private @Nullable String tree;

    private @Nullable Shown shown;

    private IncomingMerge(
            final CommandRunner runner,
            final LimitFactors limits,
            final Path folder,
            final Target target,
            final String name,
            final long mostShown,
            final BoundedGit.Limit limit) {
        this.runner = runner;
        this.limits = limits;
        this.folder = folder;
        this.repository = folder.resolve("merge.git");
        this.target = target;
        this.name = name;
        this.mostShown = mostShown;
        this.git = new BoundedGit(runner, limit);
    }

    /**
     * Fetches the branch, takes the change out of its bundle and makes the merge's tree. Nothing is
     * signed or pushed.
     *
     * @param runner Runs git.
     * @param limits The account's factors.
     * @param folder A folder of its own, empty, which the caller removes whatever this answers.
     * @param target The repository.
     * @param asked What is to be merged.
     * @param mostShown The most bytes of diff, of file rows and of commits, each, a person is
     *     shown.
     * @return The merge, to be shown and made.
     * @throws MergeRefused Why it is not prepared.
     */
    public static IncomingMerge prepare(
            final CommandRunner runner,
            final LimitFactors limits,
            final Path folder,
            final Target target,
            final Asked asked,
            final long mostShown) {
        return prepare(
                runner,
                limits,
                folder,
                target,
                asked,
                mostShown,
                new BoundedGit.Limit(
                        BoundedGit.Limit.MEMORY, limits.machines(STEP), BoundedGit.Limit.PRLIMIT));
    }

    static IncomingMerge prepare(
            final CommandRunner runner,
            final LimitFactors limits,
            final Path folder,
            final Target target,
            final Asked asked,
            final long mostShown,
            final BoundedGit.Limit limit) {
        if (asked.bundle().length > GitGate.BUNDLE_LIMIT) {
            throw new MergeRefused.TooLarge(
                    asked.name(), asked.bundle().length, GitGate.BUNDLE_LIMIT);
        }
        final ArrivedBundle bundle = ArrivedBundle.read(asked.name(), asked.bundle());
        if (!bundle.head().equals(asked.commit())) {
            throw new MergeRefused.Moved(asked.name(), asked.commit(), bundle.head());
        }
        final IncomingMerge merge =
                new IncomingMerge(runner, limits, folder, target, asked.name(), mostShown, limit);
        try {
            merge.prepare(asked, bundle);
        } catch (final BoundedGit.Exceeded ex) {
            throw merge.tooLarge(ex);
        } catch (final CommandException ex) {
            // Its message holds the command, and with it paths; its output, the change's text.
            throw new GateException("git could not prepare the merge of '" + asked.name() + "'");
        }
        return merge;
    }

    /**
     * Returns what the person signs.
     *
     * @return It.
     */
    public Shown shown() {
        return java.util.Objects.requireNonNull(shown, "a merge is handed out prepared");
    }

    private void prepare(final Asked asked, final ArrivedBundle bundle) {
        final String branch = branch(asked.branch());
        initialize(bundle.format());
        fetch("+" + SourceInputs.branch(branch) + ":" + BRANCH);
        // What was fetched, not what was listed before: the branch may have moved between.
        final String base = ask("rev-parse", "--verify", BRANCH + "^{commit}");
        bringPrerequisites(bundle.prerequisites());
        unpack(asked);
        final CommandResult met = git("merge-base", base, asked.commit());
        if (!met.successful()) {
            throw new MergeRefused.NotTaken("bundle", "it shares no history with the branch");
        }
        // First of all that reads the change's files: past the limit it is refused and goes by git.
        try {
            new ListedFiles(git, repository).judge(met.trimmedOutput(), asked.commit(), mostShown);
        } catch (final IOException ex) {
            throw unreadableBundle();
        }
        // Whole: every object the change names is there or on the repository's own branches.
        if (!git("rev-list", "--objects", "--quiet", asked.commit(), "--not", "--all")
                .successful()) {
            throw unreadableBundle();
        }
        if (ancestor(asked.commit(), base)) {
            throw new MergeRefused.AlreadyThere(asked.name());
        }
        final String merged = merged(base, asked.commit());
        within("diff", "--no-renames", "--raw", base, merged);
        within("diff", "--no-renames", "--no-ext-diff", "--no-textconv", "--patch", base, merged);
        within(
                "log",
                "--no-show-signature",
                "--format=%H %an %ae %cn %ce%n%B",
                base + ".." + asked.commit(),
                "--");
        tree = merged;
        shown = read(branch, base, asked, merged);
    }

    /** Reads the merge with the gate's own reader, which now holds at most what was measured. */
    private Shown read(
            final String branch, final String base, final Asked asked, final String merged) {
        final PendingReviewReader reader =
                new PendingReviewReader(
                        new MirrorAccess(git::run, repository),
                        GateMode.GATEKEEPING,
                        // Four lists of files and a patch, and the commits at half of it.
                        () -> 8 * mostShown,
                        // Judged above, and its git is held already.
                        () -> null);
        return new Shown(
                branch,
                base,
                asked.commit(),
                reader.made(new GitGate.Waiting(asked.commit(), ""), base),
                // A diff's two sides may be trees: this one ends at the merge's, not at a commit.
                reader.rankedReview(new GitGate.Waiting(merged, ""), base, false),
                SignedMerge.message(asked.name()));
    }

    private String branch(final @Nullable String named) {
        final RemoteBranches.Answer there = target.branches();
        final String branch = named == null ? there.head() : named;
        if (branch == null) {
            throw new MergeRefused.Unreadable(
                    "NOT_FOUND", target.address() + " names no default branch: name one", "");
        }
        if (commitOf(there, branch) == null) {
            throw noBranch(branch);
        }
        return branch;
    }

    private MergeRefused.Unreadable noBranch(final String branch) {
        return new MergeRefused.Unreadable(
                "NOT_FOUND",
                target.address() + " has no branch '" + SourceInputs.shown(branch) + "'",
                "");
    }

    private static @Nullable String commitOf(
            final RemoteBranches.Answer there, final String branch) {
        return there.branches().stream()
                .filter(each -> each.name().equals(branch))
                .map(RemoteBranches.Branch::commit)
                .findFirst()
                .orElse(null);
    }

    private void initialize(final String format) {
        run(
                Command.of(
                        "git",
                        "init",
                        "--quiet",
                        "--bare",
                        "--template=",
                        "--object-format=" + format,
                        repository.toString()));
        try {
            Files.createDirectories(repository.resolve("info"));
            Files.writeString(repository.resolve("info/attributes"), NO_ATTRIBUTES);
        } catch (final IOException ex) {
            throw new GateException("the repository to merge in cannot be written", ex);
        }
    }

    private void fetch(final String refspec) {
        try (GitCredentials.Lease lease = target.lending().forUrl(target.address())) {
            final Command fetch =
                    reaching(
                            lease,
                            "fetch",
                            "--quiet",
                            "--no-tags",
                            "--no-write-fetch-head",
                            "--recurse-submodules=no",
                            "--end-of-options",
                            target.address(),
                            refspec);
            final CommandResult fetched;
            try {
                fetched = runner.run(fetch);
            } catch (final CommandException ex) {
                throw target.unread(ex.timedOut() ? "timed out" : "");
            }
            if (!fetched.successful()) {
                git.judge(fetched);
                throw target.unread(fetched.standardError());
            }
        }
    }

    /** Brings what the bundle rests on from the approved repository, and from nowhere else. */
    private void bringPrerequisites(final List<String> prerequisites) {
        if (missing(prerequisites) == null) {
            return;
        }
        fetch("+refs/heads/*:" + BRANCHES + "*");
        final String missing = missing(prerequisites);
        if (missing != null) {
            throw new MergeRefused.NotTaken(
                    "bundle",
                    "it rests on "
                            + missing
                            + ", which no branch of "
                            + target.address()
                            + " holds: push that commit there first");
        }
    }

    private @Nullable String missing(final List<String> commits) {
        if (commits.isEmpty()) {
            return null;
        }
        final CommandResult found =
                run(
                        local("cat-file", "--batch-check=%(objecttype) %(objectname)")
                                .withInput(String.join("\n", commits) + "\n"));
        final java.util.Set<String> held = new java.util.HashSet<>();
        found.standardOutput()
                .lines()
                .filter(line -> line.startsWith("commit "))
                .forEach(line -> held.add(line.substring("commit ".length())));
        return commits.stream().filter(each -> !held.contains(each)).findFirst().orElse(null);
    }

    private void unpack(final Asked asked) {
        final Path file = folder.resolve("change.bundle");
        try {
            Files.write(file, asked.bundle());
        } catch (final IOException ex) {
            throw new GateException("the bundle cannot be written to be read", ex);
        }
        // Kept as the pack it is, so what lies on the disk is no larger than the bundle.
        if (!git("bundle", "unbundle", file.toString()).successful()
                || !git("cat-file", "-e", asked.commit() + "^{commit}").successful()
                || !"commit".equals(ask("cat-file", "-t", asked.commit()))) {
            throw unreadableBundle();
        }
    }

    private static MergeRefused.NotTaken unreadableBundle() {
        return new MergeRefused.NotTaken("bundle", "git cannot read the change from it");
    }

    private boolean ancestor(final String commit, final String of) {
        final CommandResult asked = git("merge-base", "--is-ancestor", commit, of);
        if (asked.successful()) {
            return true;
        }
        if (asked.exitCode() != 1) {
            throw new GateException("git could not say what the branch holds");
        }
        return false;
    }

    /** Makes the merge's tree, without a checkout. */
    private String merged(final String base, final String commit) {
        final CommandResult merged =
                git(
                        "merge-tree",
                        "--write-tree",
                        "-z",
                        "--name-only",
                        "--no-messages",
                        base,
                        commit);
        if (merged.exitCode() != 0 && merged.exitCode() != 1) {
            throw new GateException("git could not try the merge of '" + name + "'");
        }
        if (merged.standardOutputCut()) {
            throw new BoundedGit.Exceeded(mostShown + 1, mostShown);
        }
        final String[] said = merged.standardOutput().split("\0");
        if (merged.exitCode() == 1) {
            throw new MergeRefused.Conflict(
                    List.copyOf(new TreeSet<>(List.of(said).subList(1, said.length))));
        }
        return SourceInputs.commit(said[0]);
    }

    /**
     * Makes the merge shown, signed with the key given, has its signature judged and pushes it. The
     * branch is set only from the commit shown, which is the merge's first parent.
     *
     * @param signer Who signs.
     * @param judge Judges the signature.
     * @return The merge's full commit, which the branch now holds.
     * @throws MergeRefused Why it is not on the branch, or why that cannot be told.
     */
    public String make(final Signer signer, final Judge judge) {
        final Shown agreed = shown();
        final String now = now(agreed.branch());
        if (now == null) {
            throw noBranch(agreed.branch());
        }
        if (!now.equals(agreed.branchCommit())) {
            throw new MergeRefused.BranchMoved(agreed.branch(), now);
        }
        final String merge;
        try {
            final String again = merged(agreed.branchCommit(), agreed.commit());
            if (!again.equals(tree)) {
                throw new GateException(
                        "the merge came out otherwise than shown; nothing was made");
            }
            merge = signed(agreed, again, signer);
            judged(agreed, again, merge, signer, judge);
        } catch (final BoundedGit.Exceeded ex) {
            throw tooLarge(ex);
        } catch (final CommandException ex) {
            throw new GateException("git could not make the merge of '" + name + "'");
        }
        push(agreed, merge);
        return merge;
    }

    private MergeRefused.TooLarge tooLarge(final BoundedGit.Exceeded ex) {
        return new MergeRefused.TooLarge(name, ex.bytes(), ex.limit());
    }

    private @Nullable String now(final String branch) {
        return commitOf(target.branches(), branch);
    }

    private String signed(final Shown agreed, final String made, final Signer signer) {
        final Duration limit = limits.services(SIGNING);
        final Map<String, String> person =
                Map.of(
                        "GIT_AUTHOR_NAME",
                        signer.name(),
                        "GIT_AUTHOR_EMAIL",
                        signer.email(),
                        "GIT_COMMITTER_NAME",
                        signer.name(),
                        "GIT_COMMITTER_EMAIL",
                        signer.email(),
                        "SSH_AUTH_SOCK",
                        signer.socket(),
                        // What git hands its signer goes with this folder, whatever ends it.
                        "TMPDIR",
                        folder.toString());
        try {
            return new SignedMerge(
                            arguments ->
                                    runner.runOrFail(
                                            limited(signing(signer.key(), arguments))
                                                    .withEnvironment(RemoteBranches.UNATTENDED)
                                                    .withEnvironment(person)
                                                    .withLimitInstead(limit)))
                    .ofTree(name, made, agreed.branchCommit(), agreed.commit());
        } catch (final CommandException ex) {
            if (ex.timedOut()) {
                throw new MergeRefused.NotSigned(
                        "the key was neither touched nor confirmed within "
                                + limit.toSeconds()
                                + " s, so nothing was signed");
            }
            throw new MergeRefused.NotSigned("ssh did not sign: " + words(ex.standardError()));
        } catch (final GateException ex) {
            throw new MergeRefused.NotSigned("the merge came out unsigned");
        }
    }

    private static String[] signing(final String key, final String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "-c",
                                "gpg.format=ssh",
                                "-c",
                                "gpg.ssh.program=ssh-keygen",
                                "-c",
                                "user.signingkey=key::" + key));
        all.addAll(List.of(arguments));
        return all.toArray(String[]::new);
    }

    /** What the signer said, on one line, without this folder's place. */
    private String words(final String said) {
        final String line =
                said.replace(folder.toString() + "/", "")
                        .strip()
                        .replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+", " ");
        if (line.isEmpty()) {
            return "it gave no reason";
        }
        return line.length() > 500 ? line.substring(0, 500) + "..." : line;
    }

    private void judged(
            final Shown agreed,
            final String made,
            final String merge,
            final Signer signer,
            final Judge judge) {
        final byte[] commit;
        try {
            commit = git.bytes(inRepository("cat-file", "commit", merge));
        } catch (final IOException ex) {
            throw new GateException("git could not read the merge it made", ex);
        }
        final String opening =
                "tree "
                        + made
                        + "\nparent "
                        + agreed.branchCommit()
                        + "\nparent "
                        + agreed.commit()
                        + "\nauthor ";
        if (!new String(commit, java.nio.charset.StandardCharsets.ISO_8859_1).startsWith(opening)) {
            throw new GateException(
                    "git made another merge than the one shown; nothing was pushed");
        }
        final String refusal = judge.refusal(commit, signer.key());
        if (refusal != null) {
            throw new MergeRefused.NotSigned(refusal);
        }
    }

    private void push(final Shown agreed, final String merge) {
        final String ref = SourceInputs.branch(agreed.branch());
        CommandException failed = null;
        try (GitCredentials.Lease lease = target.lending().forPush(target.address())) {
            runner.runOrFail(
                    reaching(
                                    lease,
                                    "push",
                                    "--porcelain",
                                    "--recurse-submodules=no",
                                    "--force-with-lease=" + ref + ":" + agreed.branchCommit(),
                                    "--end-of-options",
                                    target.address(),
                                    merge + ":" + ref)
                            .withTimeout(limits.services(Limits.DEFAULT_PASS_ON)));
        } catch (final CommandException ex) {
            failed = ex;
        }
        if (failed != null) {
            settle(agreed, merge, failed);
        }
    }

    /** Asks the branch what became of a push that did not end well: only it can say. */
    private void settle(final Shown agreed, final String merge, final CommandException failed) {
        final String now;
        final boolean arrived;
        try {
            now = now(agreed.branch());
            arrived = now != null && (now.equals(merge) || holds(agreed, now, merge));
        } catch (final GateException | CommandException ex) {
            throw unsettled(merge);
        }
        if (arrived) {
            return;
        }
        if (now == null) {
            throw noBranch(agreed.branch());
        }
        if (!now.equals(agreed.branchCommit())) {
            throw new MergeRefused.BranchMoved(agreed.branch(), now);
        }
        final CommandResult result = failed.getResult();
        final String status = result == null ? "" : result.standardOutput();
        if (status.contains("[rejected]") || status.contains("[remote rejected]")) {
            throw new MergeRefused.NotPushed(
                    "the repository did not take the merge onto "
                            + agreed.branch()
                            + ": the branch is protected, or the credential may not set it");
        }
        final String said = failed.standardError().toLowerCase(Locale.ROOT);
        if (!failed.timedOut() && DENIED.stream().anyMatch(said::contains)) {
            throw new MergeRefused.NotPushed(
                    "the repository refused the credential for a push: it may have expired, or"
                            + " only read");
        }
        throw unsettled(merge);
    }

    /** Whether the branch went on from the merge, so that it holds it. */
    private boolean holds(final Shown agreed, final String now, final String merge) {
        if (now.equals(agreed.branchCommit())) {
            return false;
        }
        fetch("+" + SourceInputs.branch(agreed.branch()) + ":" + BRANCH);
        return ancestor(merge, BRANCH);
    }

    private static MergeRefused.NotPushed unsettled(final String merge) {
        return new MergeRefused.NotPushed(
                "whether the repository took the merge "
                        + merge
                        + " could not be read: Landed tells whether it arrived");
    }

    /** Runs a command that only prints, and refuses once it printed more than a person is shown. */
    private void within(final String... arguments) {
        try {
            git.count(mostShown, inRepository(arguments));
        } catch (final IOException ex) {
            // Everything it reads was found whole before: it met the limit of memory or of time.
            throw git.exceeded();
        }
    }

    private List<String> inRepository(final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("--git-dir", repository.toString()));
        all.addAll(List.of(arguments));
        return all;
    }

    private Command reaching(final GitCredentials.Lease lease, final String... arguments) {
        final List<String> all = git.program();
        all.addAll(SourceInputs.OPTIONS);
        all.addAll(List.of("-c", "http.followRedirects=false", "-c", "credential.helper="));
        all.addAll(lease.arguments());
        all.addAll(List.of("--git-dir", repository.toString()));
        all.addAll(List.of(arguments));
        final Map<String, String> environment =
                new LinkedHashMap<>(target.bounded(lease.environment()));
        environment.putAll(RemoteBranches.UNATTENDED);
        environment.putAll(SourceInputs.environment(target.address()));
        return Command.of(all).withEnvironment(environment);
    }

    private Command local(final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(inRepository(arguments));
        return Command.of(all);
    }

    /** As {@link #local}, for a command that is not run by {@link BoundedGit#run}. */
    private Command limited(final String... arguments) {
        final List<String> all = git.program();
        all.addAll(inRepository(arguments));
        return Command.of(all);
    }

    private CommandResult git(final String... arguments) {
        return git.run(local(arguments));
    }

    private String ask(final String... arguments) {
        return run(local(arguments)).trimmedOutput();
    }

    private CommandResult run(final Command command) {
        return git.run(command).orFail();
    }
}
