package org.fuin.porelo.gate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.BranchScheme;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/** Creates, refreshes and removes the mirror, and says which branches it holds. */
final class MirrorRepository {

    private final MirrorAccess access;

    private final CommandRunner runner;

    private final Path mirror;

    private final GateMode mode;

    private final @Nullable String upstreamUrl;

    private final @Nullable String seedUrl;

    private final Supplier<GitCredentials> lending;

    private final Supplier<BranchScheme> taskBranches;

    private static final String NO_MAIN = "the upstream did not say which branch is its main one";

    /**
     * Why the mirror's main branch may not be the upstream's, in Porelo's own words, or {@code
     * null} once it is.
     */
    private volatile @Nullable String notNewest = "its upstream was not asked";

    MirrorRepository(
            MirrorAccess access,
            GateMode mode,
            @Nullable String upstreamUrl,
            @Nullable String seedUrl,
            Supplier<GitCredentials> lending,
            Supplier<BranchScheme> taskBranches) {
        this.access = access;
        this.runner = access.runner();
        this.mirror = access.mirror();
        this.mode = mode;
        this.upstreamUrl = upstreamUrl;
        this.seedUrl = seedUrl;
        this.lending = lending;
        this.taskBranches = taskBranches;
    }

    /** Creates the bare mirror if it is not there, cloning the seed when one is configured. */
    void initialize() {
        if (Files.isDirectory(mirror.resolve("objects"))) {
            return;
        }
        // Made beside it, then moved in whole: a failure never removes another start's mirror.
        final Path sibling = sibling();
        try {
            try {
                Directories.create(sibling);
            } catch (java.io.IOException ex) {
                throw new GateException("Cannot create " + sibling, ex);
            }
            new MirrorRepository(
                            access.withMirror(sibling),
                            mode,
                            upstreamUrl,
                            seedUrl,
                            lending,
                            taskBranches)
                    .make();
            try {
                Files.move(sibling, mirror, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.io.IOException ex) {
                if (!Files.isDirectory(mirror.resolve("objects"))) {
                    throw new GateException("Cannot put the mirror in place at " + mirror, ex);
                }
                // Another start's mirror came first and serves the same repository.
            }
        } finally {
            if (Files.exists(sibling)) {
                new MirrorRepository(
                                access.withMirror(sibling),
                                mode,
                                upstreamUrl,
                                seedUrl,
                                lending,
                                taskBranches)
                        .deleteMirror();
            }
        }
    }

    /**
     * Returns this repository's settings at a sibling, as a restore makes one: the project's branch
     * scheme, and never a credential, since a restore reaches no remote.
     */
    MirrorRepository restoringAt(final Path sibling) {
        return new MirrorRepository(
                access.withMirror(sibling),
                mode,
                upstreamUrl,
                seedUrl,
                () -> GitCredentials.NONE,
                taskBranches);
    }

    /** Returns a fresh place beside the mirror, where a whole one is made before it is moved in. */
    Path sibling() {
        return mirror.toAbsolutePath()
                .resolveSibling(
                        "."
                                + mirror.getFileName()
                                + ".new-"
                                + java.util.UUID.randomUUID().toString().substring(0, 8));
    }

    /** Makes a mirror where this gate points, which nothing serves from yet. */
    private void make() {
        if (seedUrl == null) {
            access.git("init", "--bare", "--initial-branch=main", mirror.toString());
        } else {
            // Through the lending, as every later call to the upstream is: an ssh seed needs the
            // machine's host-key policy and its own known hosts. A bare 'git clone' had neither, so
            // a host this machine had vouched for failed as "Host key verification failed" and the
            // task started with no gate.
            try (GitCredentials.Lease lease = lending.get().forUrl(seedUrl)) {
                final List<String> all = new ArrayList<>(List.of("git"));
                all.addAll(lease.arguments());
                // Copies, not hard links of a local seed: its objects would be the person's own
                // files under a second name, at their mode, whatever the umask says here.
                all.addAll(
                        List.of(
                                "clone",
                                "--bare",
                                "--no-hardlinks",
                                "--end-of-options",
                                seedUrl,
                                mirror.toString()));
                runner.runOrFail(Command.of(all).withEnvironment(lease.environment()));
            } catch (CommandException ex) {
                throw new GateException(
                        ex.getMessage() == null ? "git failed" : ex.getMessage(), ex);
            }
            // A clone of a shallow checkout is shallow for good, and git lets no task fetch from
            // it, wherever approved work goes.
            if (Files.isDirectory(Path.of(seedUrl))
                    && !"false"
                            .equals(
                                    access.gitIn("rev-parse", "--is-shallow-repository")
                                            .standardOutput()
                                            .strip())) {
                throw new GateException.ShallowSeed(seedUrl);
            }
        }
        dropApprovedBranches();
        headOnABranch();
        // The agent pushes over HTTP, and git refuses that on a bare repository unless told the
        // repository is meant to be served.
        access.gitIn("config", "http.receivepack", "true");
        access.gitIn("config", "receive.denyCurrentBranch", "ignore");
    }

    /** Brings the mirror's branches up to the upstream's, before a task starts from them. */
    String refresh() {
        if (mode == GateMode.OFFLINE) {
            notNewest = "the project is offline, so its upstream is never asked";
            return "";
        }
        if (upstreamUrl == null) {
            notNewest = "the repository has no upstream to ask";
            return "";
        }
        if (!upstreamUrl.equals(seedUrl) || !Files.isDirectory(mirror.resolve("objects"))) {
            notNewest = "the mirror does not follow its upstream";
            return "";
        }
        try (GitCredentials.Lease lease = lending.get().forUrl(upstreamUrl)) {
            // Not fetched at all under today's names; under a project's own scheme, whose pattern a
            // refspec cannot say, fetched and dropped before a task fetches: the gate refreshes
            // before it serves.
            if (taskBranches.get().equals(BranchScheme.DEFAULT)) {
                access.gitWith(
                        lease,
                        "fetch",
                        "--quiet",
                        "--prune",
                        "--end-of-options",
                        upstreamUrl,
                        "+refs/heads/*:refs/heads/*",
                        "^" + GitGate.APPROVED + "*");
            } else {
                fetchOnlyOthers(lease, upstreamUrl);
            }
            dropApprovedBranches();
            notNewest = refreshHead(lease, upstreamUrl);
            return "";
        } catch (GateException ex) {
            notNewest = "the upstream could not be asked";
            return "the mirror could not be brought up to the upstream's branches, so this task starts from what it"
                    + " holds, which may be behind: "
                    + ex.getMessage();
        }
    }

    /**
     * Brings one branch of a mirror the person's checkout seeded up to the checkout's, when a task
     * starts from that checkout.
     */
    String followCheckout(final Path checkout, final String branch) {
        if (upstreamUrl != null || !Files.isDirectory(mirror.resolve("objects"))) {
            return "";
        }
        final String ref = "refs/heads/" + branch;
        if (taskBranch(ref)) {
            return "your checkout is on '"
                    + branch
                    + "', a task's branch, which the mirror never holds; this task starts from"
                    + " the mirror's, if it has one - name another with --from";
        }
        // No '+': git refuses to move a branch other than forward.
        final CommandResult fetched =
                runner.run(
                        Command.of(
                                List.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "fetch",
                                        "--quiet",
                                        "--no-tags",
                                        "--end-of-options",
                                        checkout.toString(),
                                        ref + ":" + ref)));
        if (fetched.successful()) {
            return "";
        }
        final String here = commit(List.of("git", "--git-dir", mirror.toString()), ref);
        final String there = commit(List.of("git", "-C", checkout.toString()), ref);
        final String reason = fetched.standardError().strip();
        if (here.isEmpty()
                || there.isEmpty()
                // Quiet, git says nothing of a refused update and exits 1; anything else is fatal.
                || fetched.exitCode() != 1) {
            final String last =
                    reason.isEmpty() ? "" : reason.lines().reduce((a, b) -> b).orElse("");
            return "the mirror could not be brought to your checkout's "
                    + branch
                    + (last.isEmpty() ? "" : " (" + last + ")")
                    + ", so this task starts from the mirror's, which may be behind";
        }
        return "the mirror's "
                + branch
                + " is not your checkout's: "
                + here
                + " in the mirror, "
                + there
                + " in your checkout, and it is not moved back or over; this task starts from the"
                + " mirror's";
    }

    /** The first twelve characters of a ref's commit, or "" when it does not resolve. */
    private String commit(final List<String> git, final String ref) {
        final List<String> all = new ArrayList<>(git);
        all.addAll(List.of("rev-parse", "--verify", "--quiet", ref + "^{commit}"));
        final CommandResult result = runner.run(Command.of(all));
        final String commit = result.standardOutput().strip();
        return result.successful() && commit.length() >= 12 ? commit.substring(0, 12) : "";
    }

    /**
     * Says why an online task may not pass its work on as a branch: the upstream holds it already,
     * so a push with force would replace someone else's work, or the project's pattern matches the
     * upstream's default branch, so the mirror would hide it from every task.
     */
    @Nullable String taken(final String branch, final boolean goesOnFromIt) {
        if (upstreamUrl == null) {
            return null;
        }
        final String answer;
        try (GitCredentials.Lease lease = lending.get().forUrl(upstreamUrl)) {
            answer =
                    access.gitWith(
                                    lease,
                                    "ls-remote",
                                    "--symref",
                                    "--end-of-options",
                                    upstreamUrl,
                                    "HEAD",
                                    "refs/heads/" + branch)
                            .standardOutput();
        } catch (GateException ex) {
            return "the upstream could not be asked whether the branch '"
                    + branch
                    + "' is free, so no work is passed on to it: "
                    + ex.getMessage();
        }
        for (final String line : answer.lines().toList()) {
            if (line.startsWith("ref: refs/heads/") && line.endsWith("\tHEAD")) {
                final String main =
                        line.substring(
                                "ref: refs/heads/".length(), line.length() - "\tHEAD".length());
                if (taskBranches.get().accepts(main)) {
                    return "the project's branch.pattern "
                            + taskBranches.get().pattern()
                            + " matches the upstream's default branch '"
                            + main
                            + "', which the gate would then keep from every task; narrow the pattern";
                }
            }
        }
        for (final String line : answer.lines().toList()) {
            if (!goesOnFromIt && line.endsWith("\trefs/heads/" + branch)) {
                return "the branch '"
                        + branch
                        + "' exists at the upstream already, with work this task did not start from;"
                        + " name another with --branch or other values";
            }
        }
        return null;
    }

    /**
     * Fetches the upstream's branches but the task branches the project's scheme names: asked for
     * by name, so none of them is ever in the mirror, not even between a fetch and its removal,
     * while another task's gate serves a fetch from it. Branches gone from the upstream go here
     * too.
     */
    private void fetchOnlyOthers(final GitCredentials.Lease lease, final String upstream) {
        final List<String> wanted = new ArrayList<>();
        for (final String line :
                access.gitWith(lease, "ls-remote", "--heads", "--end-of-options", upstream)
                        .standardOutput()
                        .lines()
                        .toList()) {
            final int tab = line.indexOf('\t');
            if (tab > 0) {
                // As git prints it: a ref name may end in a character strip() would take.
                final String ref = line.substring(tab + 1);
                if (ref.startsWith("refs/heads/") && !taskBranch(ref)) {
                    wanted.add(ref);
                }
            }
        }
        if (!wanted.isEmpty()) {
            // On standard input: an upstream with thousands of branches would exceed a command
            // line.
            final StringBuilder refspecs = new StringBuilder();
            wanted.forEach(
                    ref -> refspecs.append('+').append(ref).append(':').append(ref).append('\n'));
            access.gitWithInput(
                    lease,
                    refspecs.toString(),
                    "fetch",
                    "--quiet",
                    "--stdin",
                    "--end-of-options",
                    upstream);
        }
        // Only once the fetch has brought what replaces them: a refresh that fails keeps what the
        // mirror held.
        for (final String ref :
                access.gitIn("for-each-ref", "--format=%(refname)", "refs/heads/")
                        .standardOutput()
                        .lines()
                        .filter(line -> !line.isEmpty())
                        .toList()) {
            if (!wanted.contains(ref)) {
                access.gitIn("update-ref", "-d", ref);
            }
        }
    }

    /**
     * Points the mirror's HEAD at a branch it holds when the one it names was a task's or is not
     * there: {@code main} when there is one, else its only branch, else {@code main} unborn, which
     * a start then refuses naming the branches there are rather than guessing one.
     */
    void headOnABranch() {
        final CommandResult symbolic =
                runner.run(
                        Command.of(
                                "git",
                                "--git-dir",
                                mirror.toString(),
                                "symbolic-ref",
                                "--quiet",
                                "HEAD"));
        if (!symbolic.successful()) {
            // A detached HEAD: the default branch is the start's to refuse, not this to repair.
            return;
        }
        final String current = symbolic.standardOutput().strip();
        final List<String> heads =
                access.gitIn("for-each-ref", "--format=%(refname)", "refs/heads/")
                        .standardOutput()
                        .lines()
                        .filter(line -> !line.isEmpty())
                        .toList();
        if (!taskBranch(current) && (heads.contains(current) || heads.isEmpty())) {
            return;
        }
        access.gitIn(
                "symbolic-ref",
                "HEAD",
                heads.contains("refs/heads/main") || heads.size() != 1
                        ? "refs/heads/main"
                        : heads.getFirst());
    }

    /** Says how many commits the main branch holds that a commit lacks, once it is the newest. */
    GitGate.Behind behind(final String commit) {
        final String unknown = notNewest;
        if (unknown != null) {
            return new GitGate.Behind(null, unknown);
        }
        try {
            return new GitGate.Behind(
                    Integer.valueOf(
                            access.gitIn("rev-list", "--count", "HEAD", "^" + commit, "--")
                                    .standardOutput()
                                    .strip()),
                    null);
        } catch (GateException | NumberFormatException ex) {
            return new GitGate.Behind(null, "the main branch could not be compared");
        }
    }

    /**
     * Points the mirror's HEAD where the upstream's points.
     *
     * @return Why the main branch may not be the upstream's newest, or {@code null} when it is.
     */
    private @Nullable String refreshHead(GitCredentials.Lease lease, String upstream) {
        try {
            final String answer =
                    access.gitWith(
                                    lease,
                                    "ls-remote",
                                    "--symref",
                                    "--end-of-options",
                                    upstream,
                                    "HEAD")
                            .standardOutput();
            for (final String line : answer.lines().toList()) {
                if (!line.startsWith("ref: refs/heads/") || !line.endsWith("\tHEAD")) {
                    continue;
                }
                final String ref =
                        line.substring("ref: ".length(), line.length() - "\tHEAD".length());
                if (taskBranch(ref) || ref.substring("refs/heads/".length()).startsWith("-")) {
                    return NO_MAIN;
                }
                access.gitIn("check-ref-format", ref);
                final String held =
                        access.gitIn("rev-parse", "--verify", "--quiet", ref + "^{commit}")
                                .standardOutput()
                                .strip();
                access.gitIn("symbolic-ref", "HEAD", ref);
                // It may have moved since the fetch: a count against the older commit is no answer.
                return answer.lines().anyMatch((held + "\tHEAD")::equals)
                        ? null
                        : "the upstream's main branch moved while it was asked";
            }
        } catch (GateException ex) {
            // An unavailable or unusable upstream HEAD must not undo a successful fetch.
        }
        return NO_MAIN;
    }

    /** Returns where the mirror was cloned from. */
    java.util.Map<String, String> branches() {
        final java.util.Map<String, String> branches = new java.util.LinkedHashMap<>();
        if (!Files.isDirectory(mirror.resolve("objects"))) {
            return branches;
        }
        for (final String line :
                access.gitIn(
                                "for-each-ref",
                                "--format=%(refname:short) %(objectname)",
                                "refs/heads")
                        .standardOutput()
                        .lines()
                        .toList()) {
            final int space = line.indexOf(' ');
            if (space > 0) {
                branches.put(line.substring(0, space), line.substring(space + 1).strip());
            }
        }
        return branches;
    }

    /**
     * Removes the task branches the mirror holds: work approved into a source, and work another
     * task passed on to the forge under the project's scheme. Brought back, a task saw its own
     * approved work again as {@code porelo/porelo/<task>}, and every other task's.
     */
    void dropApprovedBranches() {
        for (final String ref :
                access.gitIn("for-each-ref", "--format=%(refname)", "refs/heads/")
                        .standardOutput()
                        .lines()
                        .map(String::strip)
                        .filter(line -> !line.isEmpty())
                        .filter(this::taskBranch)
                        .toList()) {
            access.gitIn("update-ref", "-d", ref);
        }
    }

    /**
     * Says whether a branch is a task's: under {@code porelo/}, or named by the project's scheme.
     *
     * @param ref A full ref.
     * @return {@code true} for a task's branch, never read by or handed to a task.
     */
    boolean taskBranch(final String ref) {
        return ref.startsWith(GitGate.APPROVED)
                || ref.startsWith("refs/heads/")
                        && taskBranches.get().accepts(ref.substring("refs/heads/".length()));
    }

    /** Where the mirror was cloned from, without a credential, or {@code null}. */
    @Nullable String seededFrom() {
        final CommandResult result =
                runner.run(
                        Command.of(
                                List.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "config",
                                        "--get",
                                        "remote.origin.url")));
        if (!result.successful()) {
            return null;
        }
        final String url = result.standardOutput().strip();
        if (url.isEmpty()) {
            return null;
        }
        // A mirror made earlier may keep a credential in it, and this is printed.
        return Objects.requireNonNullElse(
                AddressCredential.without(url), "an address that may hold a password");
    }

    /** Removes the mirror, so a restore has somewhere to write. */
    void deleteMirror() {
        // The half-made repository would otherwise sit there and make the next restore refuse,
        // telling the operator a mirror exists when what exists is the wreckage of this attempt.
        try (var paths = Files.walk(mirror)) {
            paths.sorted(java.util.Comparator.reverseOrder())
                    .forEach(
                            path -> {
                                try {
                                    Files.deleteIfExists(path);
                                } catch (java.io.IOException ex) {
                                    // Best effort on a cleanup path.
                                }
                            });
        } catch (java.io.IOException ex) {
            // Best effort on a cleanup path.
        }
    }
}
