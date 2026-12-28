package org.fuin.porelo.gate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.gate.GitGate.Landed;
import org.jspecify.annotations.Nullable;

/** Records where a task landed its work, and forgets it. */
final class LandedRefs {

    private final MirrorAccess access;

    private final Path mirror;

    private final @Nullable String upstreamUrl;

    private final Supplier<GitCredentials> lending;

    private final PendingReviewReader reader;

    private final Supplier<GitGate.@Nullable HostPushLock> hostPushLock;

    LandedRefs(
            MirrorAccess access,
            @Nullable String upstreamUrl,
            Supplier<GitCredentials> lending,
            PendingReviewReader reader,
            Supplier<GitGate.@Nullable HostPushLock> hostPushLock) {
        this.access = access;
        this.mirror = access.mirror();
        this.upstreamUrl = upstreamUrl;
        this.lending = lending;
        this.reader = reader;
        this.hostPushLock = hostPushLock;
    }

    /**
     * Returns the last commit this gate forwarded for a task to one branch of its upstream, as its
     * private record keeps it; reads only.
     */
    java.util.Optional<String> forwarded(String task, String branch) {
        final String ref = forwardedRef(task, branch);
        if (!reader.resolves(ref + "^{commit}")) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(
                access.gitIn("rev-parse", "--verify", ref + "^{commit}").standardOutput().strip());
    }

    String forwardedRef(String task, String branch) {
        return GitGate.FORWARDED + task + "/" + destination(branch);
    }

    private String destination(final String branch) {
        // The same commit on another branch or upstream grants no permission to replace it there.
        return access.gitWithInput(
                        GitCredentials.Lease.EMPTY,
                        upstreamUrl + "\n" + branch,
                        "hash-object",
                        "--stdin")
                .standardOutput()
                .strip();
    }

    private String goingOnRef(final String task, final String branch) {
        return GitGate.GOING_ON + task + "/" + destination(branch) + "/" + branch;
    }

    /**
     * Whether this gate sent a commit to a task's branch: the last one the upstream took, or one it
     * had not taken when its push ended at the limit and may have taken since.
     */
    boolean sentByThisGate(final String task, final String branch, final String commit) {
        return forwarded(task, branch).filter(commit::equals).isPresent()
                || reader.resolves(stalledRef(task, branch, commit));
    }

    /** Keeps a commit whose push ended at its limit, which the upstream may take later. */
    void recordStalled(final String task, final String branch, final String commit) {
        access.gitIn("update-ref", stalledRef(task, branch, commit), commit);
    }

    private String stalledRef(final String task, final String branch, final String commit) {
        return forwardedRef(task, branch) + "-stalled/" + commit;
    }

    /**
     * Whether this gate made a branch at its upstream for a task: only what it sent to such a
     * branch may be replaced there.
     */
    boolean made(final String name, final String branch) {
        return reader.resolves(madeRef(name, branch));
    }

    /** Keeps that the upstream had no such branch until this gate made it for a task. */
    void recordMade(final String name, final String branch, final String commit) {
        access.gitIn("update-ref", madeRef(name, branch), commit);
        final String theirs = theirsRef(name, branch);
        if (reader.resolves(theirs)) {
            // What somebody added to the branch before went with it.
            access.gitIn("update-ref", "-d", theirs);
        }
    }

    /** Keeps the last commit this gate did not send that a task's work was put on top of. */
    void recordTheirs(final String name, final String branch, final String commit) {
        access.gitIn("update-ref", theirsRef(name, branch), commit);
    }

    /**
     * Whether a commit leaves out what somebody else added to a branch since the task works there:
     * it came in with a push of the task, so the branch's head alone no longer tells of it.
     */
    boolean leavesOutTheirs(final String name, final String branch, final String commit) {
        final String theirs = reader.commitAt(theirsRef(name, branch));
        return theirs != null
                && !access.gitIn("rev-list", "--max-count=1", theirs, "^" + commit)
                        .standardOutput()
                        .isBlank();
    }

    private String madeRef(final String name, final String branch) {
        return forwardedRef(taskOf(name), branch) + "-made";
    }

    private String theirsRef(final String name, final String branch) {
        return forwardedRef(taskOf(name), branch) + "-theirs";
    }

    /**
     * Shows a task what its branch holds at the upstream, for its work to be brought up to date.
     *
     * @param name The work's name.
     * @param commit The commit, already in the mirror.
     * @return The ref the task fetches it by.
     */
    String showMoved(final String name, final String commit) {
        final String ref = GitGate.MOVED + taskOf(name);
        access.gitIn("update-ref", ref, commit);
        return ref;
    }

    /** Forgets what a task's branch held when its work was refused. */
    void forgetMoved(final String name) {
        final String ref = GitGate.MOVED + taskOf(name);
        if (reader.resolves(ref)) {
            access.gitIn("update-ref", "-d", ref);
        }
    }

    /**
     * Returns the first of {@code <branch>-2}, {@code -3}, ... the upstream does not hold, for a
     * person whose approve met earlier work: a suggestion, never a force over the branch that is
     * taken.
     */
    String nextFreeBranch(String taken) {
        final String upstream = upstreamUrl;
        if (upstream == null) {
            return taken + "-2";
        }
        try (GitCredentials.Lease lease = lending.get().forUrl(upstream)) {
            final String listed =
                    access.gitWith(lease, "ls-remote", "--heads", "--end-of-options", upstream)
                            .standardOutput();
            for (int next = 2; next < 100; next++) {
                final String candidate = taken + "-" + next;
                if (!listed.contains("refs/heads/" + candidate + "\n")
                        && !listed.endsWith("refs/heads/" + candidate)) {
                    return candidate;
                }
            }
        } catch (GateException ex) {
            return taken + "-2";
        }
        return taken + "-2";
    }

    /** Records that a task's work landed on a branch. */
    void recordLanded(String task, String branch, String commit) {
        // git checks the name: a task or branch that makes no ref name records nothing.
        access.gitIn("update-ref", GitGate.LANDED + task + "/" + branch, commit);
    }

    /** Says where a task's work landed. */
    List<Landed> landed(String task) {
        final String under = GitGate.LANDED + task + "/";
        return access.gitIn("for-each-ref", "--format=%(objectname) %(refname)", under)
                .standardOutput()
                .lines()
                .map(String::strip)
                .filter(line -> line.indexOf(' ') > 0)
                .map(
                        line ->
                                new Landed(
                                        line.substring(line.indexOf(' ') + 1 + under.length()),
                                        line.substring(0, line.indexOf(' '))))
                .toList();
    }

    /**
     * Says where a task's work landed by reading the mirror's files, with no git process: a fleet
     * view asks for every task twice a second.
     */
    static List<Landed> landedIn(Path mirror, String task) {
        if (!task.matches("[A-Za-z0-9][A-Za-z0-9._-]*") || task.contains("..")) {
            return List.of();
        }
        final String under = GitGate.LANDED + task + "/";
        final Map<String, String> found = new TreeMap<>();
        try {
            final Path packed = mirror.resolve("packed-refs");
            if (Files.isRegularFile(packed)) {
                for (final String line : Files.readAllLines(packed, StandardCharsets.UTF_8)) {
                    final int space = line.indexOf(' ');
                    if (space == 40 && line.startsWith(under, space + 1)) {
                        found.put(
                                line.substring(space + 1 + under.length()), line.substring(0, 40));
                    }
                }
            }
            // A loose ref is newer than its packed line, so it wins.
            final Path loose = mirror.resolve(under);
            if (Files.isDirectory(loose)) {
                try (var files = Files.walk(loose)) {
                    for (final Path file : files.filter(Files::isRegularFile).toList()) {
                        final String commit =
                                Files.readString(file, StandardCharsets.UTF_8).strip();
                        if (commit.matches("[0-9a-f]{40}")) {
                            found.put(loose.relativize(file).toString().replace('\\', '/'), commit);
                        }
                    }
                }
            }
        } catch (IOException ex) {
            // A ref written while it was read: the next look sees it whole.
            return List.of();
        }
        return found.entrySet().stream()
                .map(entry -> new Landed(entry.getKey(), entry.getValue()))
                .toList();
    }

    /**
     * Finds the landed work a new task starts on, from the mirror's landed records alone: never a
     * push that waits, a free commit or work of another repository, whose mirror is another.
     *
     * @throws LandedBaseRefused When there is none, the start does not say which, or it moved.
     */
    static Landed baseIn(
            final Path mirror,
            final String task,
            final String from,
            final @Nullable String branch,
            final @Nullable String commit) {
        if (from.equals(task)) {
            throw new LandedBaseRefused(
                    "the task '" + task + "' cannot start on its own work", false);
        }
        final List<Landed> all = landedIn(mirror, from);
        final List<Landed> found =
                branch == null
                        ? all
                        : all.stream().filter(each -> each.branch().equals(branch)).toList();
        if (found.isEmpty()) {
            throw new LandedBaseRefused(
                    "the task '"
                            + from
                            + "' landed nothing in this repository"
                            + (branch == null ? "" : " on the branch '" + branch + "'")
                            + "; work that waits at the gate is no base until it is approved",
                    false);
        }
        if (found.size() > 1) {
            throw new LandedBaseRefused(
                    "the task '"
                            + from
                            + "' landed on several branches, name one: "
                            + String.join(", ", found.stream().map(Landed::branch).toList()),
                    false);
        }
        final Landed landed = found.getFirst();
        if (commit != null && !commit.equals(landed.commit())) {
            throw new LandedBaseRefused(
                    "the work the task '"
                            + from
                            + "' landed on '"
                            + landed.branch()
                            + "' is "
                            + landed.commit()
                            + " by now, not "
                            + commit,
                    true);
        }
        return landed;
    }

    /** Keeps a commit as the base of a new task, under a ref of that task's own. */
    void keepBase(final String task, final String commit) {
        access.gitIn("update-ref", GitGate.BASE + task, commit);
    }

    /** Keeps what a checkout's branch holds as the base of a new task, never over another base. */
    String keepCheckoutsBase(final String task, final Path checkout, final String branch) {
        final String base = GitGate.BASE + task;
        if (reader.commitAt(base) != null) {
            throw new GateException("the task '" + task + "' has a base already");
        }
        // One fetch reads the branch and writes the base, so the ref is the only reading of it.
        access.gitIn(
                "fetch",
                "--quiet",
                "--no-tags",
                "--no-write-fetch-head",
                "--end-of-options",
                checkout.toString(),
                "refs/heads/" + branch + ":" + base);
        final String kept = reader.commitAt(base);
        if (kept == null) {
            // git leaves out a branch whose history is cut, warns and exits 0.
            throw new GateException("its history is cut; git fetch --unshallow brings the rest");
        }
        return kept;
    }

    /** Takes a base back that a start kept, only while it is still the commit that start wrote. */
    void takeBackBase(final String task, final String commit) {
        final String ref = GitGate.BASE + task;
        if (commit.equals(reader.commitAt(ref))) {
            access.gitIn("update-ref", "-d", ref, commit);
        }
    }

    /**
     * Starts a task on the head of a branch that is there already, and keeps branch and head as
     * what the task's work may go to and replace.
     *
     * @throws GateException.PullRequestMoved When the branch does not hold that very head.
     */
    void goOnIn(final String task, final String branch, final String head) {
        final String upstream = upstreamUrl;
        if (upstream == null) {
            throw new GateException("No upstream is configured for this project");
        }
        final String base = GitGate.BASE + task;
        try (GitCredentials.Lease lease = lending.get().forUrl(upstream)) {
            final String listed =
                    access.gitWith(
                                    lease,
                                    "ls-remote",
                                    "--end-of-options",
                                    upstream,
                                    "refs/heads/" + branch)
                            .standardOutput()
                            .strip();
            final String at = listed.isEmpty() ? null : listed.split("\\s+")[0];
            if (!head.equals(at)) {
                throw new GateException.PullRequestMoved(branch, head, at);
            }
            // That branch alone: nothing else the upstream holds comes in with it.
            access.gitWith(
                    lease,
                    "fetch",
                    "--quiet",
                    "--no-tags",
                    "--end-of-options",
                    upstream,
                    "+refs/heads/" + branch + ":" + base);
        }
        final String fetched = reader.commitAt(base);
        if (!head.equals(fetched)) {
            access.gitIn("update-ref", "-d", base);
            throw new GateException.PullRequestMoved(branch, head, fetched);
        }
        try {
            access.gitIn("update-ref", goingOnRef(task, branch), head);
            access.gitIn("update-ref", forwardedRef(task, branch), head);
        } catch (GateException ex) {
            takeBackGoingOn(task, branch, head);
            throw ex;
        }
    }

    /** Takes back what {@link #goOnIn} kept for a start that was refused after it. */
    void takeBackGoingOn(final String task, final String branch, final String head) {
        for (final String ref :
                List.of(
                        GitGate.BASE + task,
                        goingOnRef(task, branch),
                        theirsRef(task, branch),
                        forwardedRef(task, branch))) {
            if (head.equals(reader.commitAt(ref))) {
                access.gitIn("update-ref", "-d", ref, head);
            }
        }
    }

    /**
     * Returns the branch and the head a task goes on in, for its name or that of its rescued work.
     *
     * @throws GateException When the record is there and cannot be read.
     */
    GitGate.@Nullable GoingOn goingOn(final String name) {
        final String under = GitGate.GOING_ON + taskOf(name) + "/";
        final CommandResult listed =
                access.gitIn("for-each-ref", "--format=%(objectname) %(refname)", under);
        final List<String> lines =
                listed.standardOutput().lines().filter(line -> line.contains(" " + under)).toList();
        // git skips a broken ref with a warning, whose words follow the locale, and no failure.
        if (lines.size() > 1 || listed.standardError().contains(under)) {
            throw new GateException("the branch '" + name + "' goes on in cannot be read");
        }
        if (lines.isEmpty()) {
            return null;
        }
        final String line = lines.getFirst();
        final int space = line.indexOf(' ');
        final String kept = line.substring(space + 1 + under.length());
        return new GitGate.GoingOn(kept.substring(kept.indexOf('/') + 1), line.substring(0, space));
    }

    /** As {@link #goingOn}, when that branch of this gate's upstream is the one it goes on in. */
    GitGate.@Nullable GoingOn goingOnAt(final String name, final String branch) {
        final GitGate.GoingOn goingOn = goingOn(name);
        return goingOn != null
                        && goingOn.branch().equals(branch)
                        && goingOn.head().equals(reader.commitAt(goingOnRef(taskOf(name), branch)))
                ? goingOn
                : null;
    }

    private static String taskOf(final String name) {
        return name.endsWith(GitGate.RESCUED)
                ? name.substring(0, name.length() - GitGate.RESCUED.length())
                : name;
    }

    /**
     * Says why a task that goes on in a branch may not replace what the branch holds, or {@code
     * null} when it holds the head the task started from, what this gate sent, or the work itself.
     */
    @Nullable String notItsOwn(
            final String name,
            final GitGate.GoingOn goingOn,
            final @Nullable String at,
            final String commit) {
        final String task = taskOf(name);
        if (at == null) {
            return goingOn.branch()
                    + " is no longer at the upstream; nothing was pushed, and the branch is not made"
                    + " anew";
        }
        if (newerSent(name, goingOn, at, commit)) {
            return goingOn.branch()
                    + " holds "
                    + at
                    + " at the upstream, which this task's gate put there after it kept this work;"
                    + " nothing was replaced - reject this work if the newer one stands for it";
        }
        if (at.equals(goingOn.head())
                || at.equals(commit)
                || sentByThisGate(task, goingOn.branch(), at)
                || at.equals(hostPushed(task))) {
            return null;
        }
        return goingOn.branch()
                + " holds "
                + at
                + " at the upstream, which is neither the commit this task started from nor one this"
                + " gate put there; nothing was replaced";
    }

    /** Whether kept work is older than what this gate sent to the branch since. */
    boolean newerSent(
            final String name,
            final GitGate.GoingOn goingOn,
            final String at,
            final String commit) {
        return name.endsWith(GitGate.RESCUED) && sentSinceKept(taskOf(name), goingOn, at, commit);
    }

    /**
     * Whether a branch holds what this gate sent there after it kept the refused work that is to go
     * there now: the older work would replace the newer.
     */
    private boolean sentSinceKept(
            final String task, final GitGate.GoingOn goingOn, final String at, final String kept) {
        if (at.equals(kept) || at.equals(goingOn.head())) {
            return false;
        }
        final List<String> then = heldWhenKept(task, goingOn.branch(), kept);
        return !then.isEmpty() && !then.contains(at);
    }

    /** What this gate had sent to a branch when it kept refused work; none for other work. */
    private List<String> heldWhenKept(final String task, final String branch, final String kept) {
        return access.gitIn("for-each-ref", "--format=%(objectname)", keptRef(task, branch, kept))
                .standardOutput()
                .lines()
                .toList();
    }

    private String keptRef(final String task, final String branch, final String kept) {
        return forwardedRef(task, branch) + "-kept/" + kept + "/";
    }

    /** What a host's pass-on last pushed for a task, or {@code null}. */
    private @Nullable String hostPushed(final String task) {
        final Path record = mirror.resolve(GitGate.HOST_PUSHED).resolve(task);
        try {
            return Files.isRegularFile(record)
                    ? Files.readString(record, StandardCharsets.UTF_8).strip()
                    : null;
        } catch (IOException ex) {
            throw new GateException(
                    "Could not read what was last pushed for " + task + ": " + ex.getMessage(), ex);
        }
    }

    /** Keeps what this gate sent for a name on the branch its task goes on in. */
    void recordSent(final String name, final String branch, final String commit) {
        access.gitIn("update-ref", forwardedRef(taskOf(name), branch), commit);
    }

    /** Keeps what the upstream may still take for a name on the branch its task goes on in. */
    void recordMaybeSent(final String name, final String branch, final String commit) {
        final String task = taskOf(name);
        recordStalled(task, branch, commit);
        final String kept =
                name.endsWith(GitGate.RESCUED) ? reader.commitAt(GitGate.refOf(name)) : null;
        if (kept != null && !heldWhenKept(task, branch, kept).isEmpty()) {
            // This very work, signed anew: its next approval may replace it.
            access.gitIn("update-ref", keptRef(task, branch, kept) + commit, commit);
        }
    }

    /**
     * Keeps work the upstream did not take as the task's rescued work, for a person to decide, and
     * with it what this gate had sent to the branch by then: an approval replaces nothing newer.
     */
    void keepRefused(final String task, final String commit) {
        GitGate.GoingOn goingOn;
        try {
            goingOn = goingOn(task);
        } catch (GateException ex) {
            // Kept all the same: no approval sends it while that record cannot be read.
            goingOn = null;
        }
        if (goingOn != null) {
            final String under = keptRef(task, goingOn.branch(), commit);
            forgetUnder(under);
            final String sent = forwarded(task, goingOn.branch()).orElse(goingOn.head());
            access.gitIn("update-ref", under + sent, sent);
            // One the upstream had not taken in time may be what it holds by now.
            for (final String stalled :
                    access.gitIn(
                                    "for-each-ref",
                                    "--format=%(objectname)",
                                    forwardedRef(task, goingOn.branch()) + "-stalled/")
                            .standardOutput()
                            .lines()
                            .toList()) {
                access.gitIn("update-ref", under + stalled, stalled);
            }
            final String pushed = hostPushed(task);
            if (pushed != null && reader.resolves(pushed + "^{commit}")) {
                access.gitIn("update-ref", under + pushed, pushed);
            }
        }
        access.gitIn("update-ref", GitGate.RESCUES + task, commit);
    }

    /** Drops a task's kept work once what went to the upstream contains it. */
    void dropRefusedIn(final String task, final String commit) {
        final String ref = GitGate.RESCUES + task;
        final String kept = reader.commitAt(ref);
        if (kept != null
                && access.gitIn("rev-list", "--max-count=1", kept, "^" + commit)
                        .standardOutput()
                        .isBlank()) {
            access.gitIn("update-ref", "-d", ref, kept);
        }
    }

    /** Returns the ref that keeps a task's base, or {@code null} when it has none. */
    @Nullable String baseRef(final String task) {
        final String ref = GitGate.BASE + task;
        return reader.resolves(ref + "^{commit}") ? ref : null;
    }

    /** Keeps that a commit was accepted: its push by the signature judge, or it by a person. */
    void recordAccepted(final String commit) {
        access.gitIn("update-ref", GitGate.ACCEPTED + commit, commit);
    }

    /**
     * Keeps that a name's work was accepted, unless it stands on a part of the pull request its
     * task goes on in that nobody accepted: another task would leave that part out unchecked.
     */
    void recordAccepted(final String name, final String commit) {
        final GitGate.GoingOn goingOn = goingOn(name);
        if (goingOn == null || sharesOnlyAccepted(goingOn.head(), commit)) {
            recordAccepted(commit);
        }
    }

    /**
     * Keeps that a person approved a name's work, unless it stands on a part of its task's base
     * that nobody accepted: the review does not show that part, and another task would leave it out
     * of its own check with the work.
     */
    void recordApproved(final String name, final String commit) {
        final String ref = GitGate.BASE + taskOf(name);
        final CommandResult listed = access.gitIn("for-each-ref", "--format=%(objectname)", ref);
        // git skips a broken ref with a warning and no failure: that is no task without a base.
        if (listed.standardError().contains(ref)) {
            throw new GateException("the base of '" + name + "' cannot be read");
        }
        final String base = listed.standardOutput().strip();
        if (base.isEmpty() || sharesOnlyAccepted(base, commit)) {
            recordAccepted(name, commit);
        }
    }

    private boolean sharesOnlyAccepted(final String head, final String commit) {
        return reader.shared(head, commit).stream().allMatch(this::accepted);
    }

    /**
     * Whether this very commit was accepted, or is on the main branch of the mirror.
     *
     * @throws GateException When git could not say.
     */
    boolean accepted(final String commit) {
        if (commit.equals(reader.commitAt(GitGate.ACCEPTED + commit))) {
            return true;
        }
        final String main = reader.commitAt("HEAD");
        if (main == null) {
            return false;
        }
        // Nothing left of it once main's history is taken out; a git that fails throws.
        return access.gitIn("rev-list", "--max-count=1", commit, "^" + main)
                .standardOutput()
                .isBlank();
    }

    /** Forgets a task's base, and the branch it went on in. */
    void forgetBase(final String task) {
        if (baseRef(task) != null) {
            access.gitIn("update-ref", "-d", GitGate.BASE + task);
        }
        forgetUnder(GitGate.GOING_ON + task + "/");
    }

    /** Forgets a removed task's base, unless work of it still waits to be reviewed against it. */
    void releaseBase(final String task) {
        if (!reader.resolves(GitGate.INCOMING + task) && !reader.resolves(GitGate.RESCUES + task)) {
            forgetBase(task);
        }
    }

    /**
     * Forgets where an earlier task of this name landed its work and what this gate sent for it,
     * and nothing else of it: a new task of the name has landed nothing, its row and a reader
     * naming it would otherwise take the earlier task's work for its own, and its approval or push
     * would replace the commits of the earlier task's open pull request. The task's own ref stays,
     * which in a guarded project may hold work nobody reviewed yet.
     */
    void forgetLanded(String name) {
        for (final Landed landed : landedIn(mirror, name)) {
            access.gitIn("update-ref", "-d", GitGate.LANDED + name + "/" + landed.branch());
        }
        forgetForwarded(name);
        forgetMoved(name);
    }

    /**
     * Forgets what this gate sent for a task: else a new one of its name may replace on the branch
     * what the earlier one sent there.
     */
    private void forgetForwarded(final String name) {
        forgetUnder(GitGate.FORWARDED + name + "/");
    }

    private void forgetUnder(final String under) {
        for (final String ref :
                access.gitIn("for-each-ref", "--format=%(refname)", under)
                        .standardOutput()
                        .lines()
                        .toList()) {
            access.gitIn("update-ref", "-d", ref);
        }
    }

    /**
     * Forgets the ref a task left at its gate: for an {@code online} task, whose push went on and
     * so waits for nobody, when it is removed or a new task of its name starts. Its rescue stays:
     * that work never went on, and waits. A new task of the same name otherwise met the old ref,
     * its plain push was refused with git's "fetch first", and an agent that followed the hint
     * pulled a removed task's work into its own. Where its work landed stays too, for a task that
     * starts on it later, until a new task takes the name ({@link #forgetLanded}).
     *
     * <p>Only the commit read here is deleted: a push that arrives under the name meanwhile stays
     * at the gate, and what was sent for the task and the host's record of its last pass-on go only
     * as they stood when that commit was read, so a newer push passed on meanwhile keeps both. A
     * push that arrived before the delete is refused, and nothing else of the task is forgotten.
     *
     * @throws GateException.NewerPush If a newer push arrived under the name before the delete.
     */
    void forget(String name) {
        final String ref = GitGate.INCOMING + name;
        final String commit = reader.commitAt(ref);
        // What was sent for the task and its lease as they stood with the commit read: a newer
        // push passed on after this writes its own, which is not this task's to forget.
        final Map<String, String> sent = forwardedOf(name);
        final Path pushed = mirror.resolve(GitGate.HOST_PUSHED);
        final Path record = pushed.resolve(name).normalize();
        final boolean recordable = pushed.normalize().equals(record.getParent());
        final Path unsettled = pushed.resolve("." + name + GitGate.HOST_PUSH_UNSETTLED);
        final @Nullable String leased = recordable ? content(record, name) : null;
        final @Nullable String stalled = recordable ? content(unsettled, name) : null;
        if (commit != null) {
            try {
                // git compares and deletes under the ref's lock: only the commit read goes.
                access.gitIn("update-ref", "-d", ref, commit);
            } catch (GateException ex) {
                final String now = readAgain(ref, ex);
                if (now != null && now.equals(commit)) {
                    throw ex;
                }
                if (now != null) {
                    throw new GateException.NewerPush(name, now);
                }
                // Gone meanwhile: what was checked is forgotten all the same.
            }
        }
        forgetMoved(name);
        if (reader.resolves(GitGate.RESCUES + name) && goingOn(name) != null) {
            // An approval of the waiting work leases on what this gate sent to that branch.
            return;
        }
        for (final Map.Entry<String, String> each : sent.entrySet()) {
            try {
                access.gitIn("update-ref", "-d", each.getKey(), each.getValue());
            } catch (GateException ex) {
                if (each.getValue().equals(readAgain(each.getKey(), ex))) {
                    throw ex;
                }
                // Moved meanwhile: it is a newer push's now.
            }
        }
        if (!recordable) {
            // A name that is not one path segment names no record of a task.
            return;
        }
        if (leased == null && stalled == null) {
            // Nothing of the task was recorded: one recorded since is a newer pass-on's.
            return;
        }
        final GitGate.HostPushLock lock = hostPushLock.get();
        if (lock == null) {
            throw new GateException(
                    "this gate holds no lock for what the host last pushed for "
                            + name
                            + ", so it was not forgotten");
        }
        final GitGate.GoingOn onto = goingOn(name);
        try {
            // Checked and deleted under the lock the host's pass-on holds while it reads, pushes
            // and records the branch, so none records a newer one in between. Lock order: the
            // pass-on takes no lock after this one, so a caller of forget may hold any lock.
            lock.holding(
                    GitGate.hostPushLock(mirror, onto != null ? onto.branch() : "porelo/" + name),
                    () -> {
                        // Else a new task of the name asks the forge first and leases on the
                        // removed task's branch, which it then replaces. One a newer pass-on
                        // wrote stays with it.
                        if (java.util.Objects.equals(leased, content(record, name))
                                && java.util.Objects.equals(stalled, content(unsettled, name))) {
                            Files.deleteIfExists(record);
                            Files.deleteIfExists(unsettled);
                        }
                    });
        } catch (IOException ex) {
            throw new GateException(
                    "Could not forget what was last pushed for " + name + ": " + ex.getMessage(),
                    ex);
        }
    }

    /**
     * Reads a ref again after a compare-delete of it failed, keeping that failure beside one of the
     * read.
     */
    private @Nullable String readAgain(final String ref, final GateException failed) {
        try {
            return reader.commitAt(ref);
        } catch (RuntimeException ex) {
            ex.addSuppressed(failed);
            throw ex;
        }
    }

    /** What this gate sent for a task, by ref, as it stands now. */
    private Map<String, String> forwardedOf(final String name) {
        final Map<String, String> sent = new TreeMap<>();
        for (final String line :
                access.gitIn(
                                "for-each-ref",
                                "--format=%(refname) %(objectname)",
                                GitGate.FORWARDED + name + "/")
                        .standardOutput()
                        .lines()
                        .toList()) {
            final int space = line.lastIndexOf(' ');
            if (space > 0) {
                sent.put(line.substring(0, space), line.substring(space + 1));
            }
        }
        return sent;
    }

    /** A host-push file's content, or {@code null} when there is none. */
    private static @Nullable String content(final Path file, final String name) {
        try {
            return Files.isRegularFile(file)
                    ? Files.readString(file, StandardCharsets.UTF_8)
                    : null;
        } catch (IOException ex) {
            throw new GateException(
                    "Could not read what was last pushed for " + name + ": " + ex.getMessage(), ex);
        }
    }
}
