package org.fuin.porelo.gate;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.gate.GitGate.Landing;
import org.fuin.porelo.gate.GitGate.Waiting;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/** Passes reviewed work on to the upstream, and discards what is not passed on. */
final class Forwarder {

    private final MirrorAccess access;

    private final CommandRunner runner;

    private final Path mirror;

    private final GateMode mode;

    private final @Nullable String upstreamUrl;

    private final Supplier<GitCredentials> lending;

    private final Supplier<java.time.Duration> passOnLimit;

    private final Supplier<java.time.Duration> askingAfter;

    private final PendingReviewReader reader;

    private final LandedRefs landedRefs;

    private final GitRefusals refusals;

    private final Supplier<@Nullable String> forwardRefused;

    private final ReviewOpener opener;

    private final BooleanSupplier reviewConfigured;

    /** Opens or reuses the review of a branch that was pushed, as the gate's caller says. */
    @FunctionalInterface
    interface ReviewOpener {

        /**
         * Opens the review.
         *
         * @param task The task's name.
         * @param branch The upstream branch.
         * @param subject The pushed commit's subject.
         * @return The review's address, or {@code null} when none is configured.
         */
        @Nullable String open(String task, String branch, String subject);
    }

    Forwarder(
            MirrorAccess access,
            GateMode mode,
            @Nullable String upstreamUrl,
            Supplier<GitCredentials> lending,
            Supplier<java.time.Duration> passOnLimit,
            Supplier<java.time.Duration> askingAfter,
            PendingReviewReader reader,
            LandedRefs landedRefs,
            GitRefusals refusals,
            Supplier<@Nullable String> forwardRefused,
            ReviewOpener opener,
            BooleanSupplier reviewConfigured) {
        this.access = access;
        this.runner = access.runner();
        this.mirror = access.mirror();
        this.mode = mode;
        this.upstreamUrl = upstreamUrl;
        this.lending = lending;
        this.passOnLimit = passOnLimit;
        this.askingAfter = askingAfter;
        this.reader = reader;
        this.landedRefs = landedRefs;
        this.refusals = refusals;
        this.forwardRefused = forwardRefused;
        this.opener = opener;
        this.reviewConfigured = reviewConfigured;
    }

    // Every address the project file names goes to git after '--end-of-options': written as
    // '--upload-pack=<command>', an upstream reached 'git fetch' as an option and ran that command
    // on the host. The project file refuses such a value; this is so that no other way in can.
    /** Forwards the commit a person reviewed to the upstream. */
    @Nullable String approve(String name, String branch, String reviewed) {
        final String commit = forwardable(name, reviewed);
        final String upstream = forwardingTo();
        // The one command here that reaches the forge. It ran with nothing: an approved change
        // could not be forwarded to a private upstream unless the account happened to have a key of
        // its own lying about, which is exactly the arrangement the vault exists to replace.
        try (GitCredentials.Lease lease = lending.get().forPush(upstream)) {
            final String owned = refuseEarlierWork(lease, upstream, branch, commit, name);
            final List<String> push = new ArrayList<>(List.of("push"));
            if (owned != null) {
                // A changed head after the check belongs to another writer, even on this task's
                // branch.
                push.add("--force-with-lease=refs/heads/" + branch + ":" + owned);
            }
            push.addAll(List.of("--end-of-options", upstream, commit + ":refs/heads/" + branch));
            final List<String> arguments = new ArrayList<>(List.of("--git-dir", mirror.toString()));
            arguments.addAll(push);
            try {
                forwardWithin(lease, arguments, branch, commit);
            } catch (GateException.ForgeSilent ex) {
                if (landedRefs.goingOnAt(name, branch) != null) {
                    // The forge may still take it: the next approval then finds its own work.
                    landedRefs.recordMaybeSent(name, branch, commit);
                }
                throw ex;
            }
        }
        return completeApproval(name, branch, commit, commit);
    }

    /**
     * Refuses what {@link #approve} would refuse before it sends anything: work that moved since
     * its review, and a branch that holds other work.
     */
    void refuseUnforwardable(final String name, final String branch, final String reviewed) {
        final String commit = checked(name, reviewed);
        final String upstream = forwardingTo();
        try (GitCredentials.Lease lease = lending.get().forPush(upstream)) {
            refuseEarlierWork(lease, upstream, branch, commit, name);
        }
        bind(name, commit);
    }

    /** Binds the next approval to reviewed work that goes to other repositories alone. */
    void bindReviewed(final String name, final String reviewed) {
        bind(name, checked(name, reviewed));
    }

    private void bind(final String name, final String commit) {
        // Other repositories get this work next, so a push that comes meanwhile no longer stops
        // it: it stays waiting for a review of its own.
        access.gitIn("update-ref", BOUND + name, commit);
        bound = new Bound(name, commit);
    }

    /** Clears work that other repositories got, and that has no upstream of its own to go to. */
    void releasedElsewhere(final String name, final String branch, final String reviewed) {
        final String commit = forwardable(name, reviewed);
        landedRefs.recordApproved(name, commit);
        landedRefs.recordLanded(name, branch, commit);
        cleared(name, commit);
    }

    private void cleared(final String name, final String commit) {
        removeIfStill(name, commit);
        if (isBound(name, commit)) {
            bound = null;
            access.gitIn("update-ref", "-d", BOUND + name);
        }
    }

    /** Where the work an approval is bound to stands while other repositories get it. */
    private static final String BOUND = "refs/porelo/approving/";

    /** The work the last check bound the next approval to. */
    private record Bound(String name, String commit) {}

    private volatile @Nullable Bound bound;

    private boolean isBound(final String name, final String reviewed) {
        return new Bound(name, reviewed.strip()).equals(bound);
    }

    private @Nullable String completeApproval(
            String name, String branch, String reviewed, String pushed) {
        // A refused API call still leaves a push to recognize on the next approval.
        access.gitIn("update-ref", landedRefs.forwardedRef(name, branch), pushed);
        final GitGate.GoingOn goingOn = landedRefs.goingOn(name);
        if (landedRefs.goingOnAt(name, branch) != null) {
            landedRefs.recordSent(name, branch, pushed);
        }
        landedRefs.recordApproved(name, pushed);
        landedRefs.recordLanded(name, branch, pushed);
        // Work that goes on in a pull request has one already.
        final String url =
                goingOn != null || !reviewConfigured.getAsBoolean()
                        ? null
                        : opener.open(
                                name,
                                branch,
                                access.gitIn("show", "-s", "--format=%s", pushed)
                                        .standardOutput()
                                        .strip());
        cleared(name, reviewed);
        return url;
    }

    /** Returns the head an approval may replace on the branch its task goes on in, or refuses. */
    private String ownHead(
            final String name,
            final GitGate.GoingOn goingOn,
            final String listed,
            final String commit) {
        final String at = listed.isEmpty() ? null : listed.split("\\s+")[0];
        final String refused = landedRefs.notItsOwn(name, goingOn, at, commit);
        if (at == null || refused != null) {
            throw new GateException(String.valueOf(refused));
        }
        return at;
    }

    /**
     * Refuses by name a branch that holds work the reviewed commit did not grow from, before git
     * refuses it as a non-fast-forward in its own words. A branch that is not there, or that the
     * work grew from, passes. The task may replace this gate's own last forward with a lease.
     *
     * @param lease The upstream's credential.
     * @param upstream The upstream.
     * @param branch The branch to push to.
     * @param commit The reviewed commit.
     * @param task The task whose last forward may be replaced.
     * @return The head to lease for this task's last forward, or {@code null} for a plain push.
     * @throws GateException.BranchExists When it holds earlier work.
     */
    private @Nullable String refuseEarlierWork(
            GitCredentials.Lease lease,
            String upstream,
            String branch,
            String commit,
            String task) {
        final String listed =
                access.gitWith(
                                lease,
                                "ls-remote",
                                "--end-of-options",
                                upstream,
                                "refs/heads/" + branch)
                        .standardOutput()
                        .strip();
        final GitGate.GoingOn goingOn = landedRefs.goingOnAt(task, branch);
        if (goingOn != null) {
            return ownHead(task, goingOn, listed, commit);
        }
        if (listed.isEmpty()) {
            return null;
        }
        final String at = listed.split("\\s+")[0];
        final String forwarded = landedRefs.forwardedRef(task, branch);
        // Only where the branch is the task's own and a pull request carries it to the shared one:
        // elsewhere the branch may be main, and an amended approval forced over it would rewrite
        // history others already took.
        if (reviewConfigured.getAsBoolean()
                && reader.resolves(forwarded)
                && at.equals(
                        access.gitIn("rev-parse", "--verify", forwarded)
                                .standardOutput()
                                .strip())) {
            return at;
        }
        if (at.equals(commit)) {
            return null;
        }
        access.gitWith(
                lease, "fetch", "--quiet", "--end-of-options", upstream, "refs/heads/" + branch);
        final CommandResult grewFrom =
                runner.run(
                        Command.of(
                                "git",
                                "--git-dir",
                                mirror.toString(),
                                "merge-base",
                                "--is-ancestor",
                                at,
                                commit));
        if (!grewFrom.successful()) {
            throw new GateException.BranchExists(branch, at);
        }
        return null;
    }

    /**
     * Gives the upstream a task's work at once, as an {@code online} task's gate does while the
     * agent's push runs.
     */
    @org.jspecify.annotations.Nullable
    String passOn(String branch, String commit) {
        return passOn(null, branch, commit);
    }

    /**
     * Gives the upstream a task's work at once, as {@code passOn} does, and keeps what went there
     * as an approval keeps it: a pull request open from that branch is the task's own work, at that
     * head.
     */
    @org.jspecify.annotations.Nullable
    String passOn(@org.jspecify.annotations.Nullable String task, String branch, String commit) {
        final String refused = passedOn(task, branch, commit);
        if (refused == null && task != null) {
            access.gitIn("update-ref", landedRefs.forwardedRef(task, branch), commit);
        }
        return refused;
    }

    private @org.jspecify.annotations.Nullable String passedOn(
            @org.jspecify.annotations.Nullable String task, String branch, String commit) {
        if (mode != GateMode.ONLINE) {
            return "this project's security class does not pass a push on; it waits for approval";
        }
        final String refused = forwardRefused.get();
        if (refused != null) {
            return refused;
        }
        if (upstreamUrl == null) {
            return "no upstream is configured for this project";
        }
        try (GitCredentials.Lease lease = lending.get().forPush(upstreamUrl)) {
            final java.time.Duration limit = passOnLimit.get();
            final long until = System.nanoTime() + limit.toNanos();
            String at = null;
            boolean leased = false;
            // What the push has left of the limit; null until it starts.
            java.time.Duration left = null;
            try {
                final GitGate.GoingOn goingOn = task == null ? null : landedRefs.goingOn(task);
                if (goingOn != null && task != null && landedRefs.goingOnAt(task, branch) == null) {
                    return "this task goes on in "
                            + goingOn.branch()
                            + ", and its work goes to no other branch; nothing was pushed";
                }
                at = upstreamHead(lease, upstreamUrl, branch);
                if (goingOn != null && task != null) {
                    final String notOwn = landedRefs.notItsOwn(task, goingOn, at, commit);
                    if (notOwn != null) {
                        return notOwn;
                    }
                }
                final List<String> all = new ArrayList<>(List.of("git"));
                all.addAll(lease.arguments());
                all.addAll(List.of("--git-dir", mirror.toString(), "push"));
                if (at != null
                        && task != null
                        && (goingOn != null || landedRefs.sentByThisGate(task, branch, at))) {
                    // Only what this gate put there may go; anything else takes a fast-forward.
                    leased = true;
                    all.add("--force-with-lease=refs/heads/" + branch + ":" + at);
                }
                all.addAll(
                        List.of("--end-of-options", upstreamUrl, commit + ":refs/heads/" + branch));
                left = java.time.Duration.ofNanos(Math.max(1_000_000L, until - System.nanoTime()));
                runner.runOrFail(
                        Command.of(all).withEnvironment(lease.environment()).withTimeout(left));
                return null;
            } catch (CommandException ex) {
                final java.time.Duration waited = ex.limit();
                if (waited != null && left == null) {
                    return "the forge did not say within "
                            + waited.toSeconds()
                            + " s what "
                            + branch
                            + " holds, so nothing was pushed - push again";
                }
                if (waited != null) {
                    // It may have landed before the forge stalled: what it holds now decides.
                    final Boolean held = holds(lease, branch, commit);
                    if (Boolean.TRUE.equals(held)) {
                        return null;
                    }
                    if (task != null) {
                        // The forge may still take it: the next push then finds its own work.
                        landedRefs.recordStalled(task, branch, commit);
                    }
                    // The whole limit when the push had what was left of it, else the runner's.
                    return new GateException.ForgeSilent(
                                    waited.compareTo(left) < 0 ? waited : limit,
                                    held != null,
                                    GateException.ForgeSilent.Again.PUSH)
                            .getMessage();
                }
                if (leased && ex.standardError().contains("[rejected]")) {
                    return branch
                            + " moved at the upstream while this push ran; nothing was replaced -"
                            + " push again";
                }
                if (at != null && ex.standardError().contains("[rejected]")) {
                    return branch
                            + " holds "
                            + at
                            + " at the upstream, which the pushed commit does not contain and this"
                            + " gate did not put there; nothing was replaced - fetch, put the work"
                            + " on top of it and push again, or ask the person";
                }
                final String help = lease.failure(ex).getMessage();
                return help == null || help.equals(ex.getMessage())
                        ? refusals.refusal(ex)
                        : refusals.helped(help, ex.getCommand());
            }
        } catch (GateException ex) {
            return ex.getMessage();
        }
    }

    /** Asks the upstream what a branch holds now; {@code null} when it has no such branch. */
    private @org.jspecify.annotations.Nullable String upstreamHead(
            final GitCredentials.Lease lease, final String upstream, final String branch) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(lease.arguments());
        all.addAll(
                List.of(
                        "--git-dir",
                        mirror.toString(),
                        "ls-remote",
                        "--end-of-options",
                        upstream,
                        "refs/heads/" + branch));
        return runner.runOrFail(
                        Command.of(all)
                                .withEnvironment(lease.environment())
                                .withTimeout(passOnLimit.get()))
                .standardOutput()
                .lines()
                .filter(line -> line.endsWith("\trefs/heads/" + branch))
                .map(line -> line.substring(0, line.indexOf('\t')))
                .findFirst()
                .orElse(null);
    }

    /**
     * Asks the upstream, after a push that ended at its limit, whether its branch holds the commit.
     *
     * @return Whether it does, or {@code null} when it did not answer that either.
     */
    private @org.jspecify.annotations.Nullable Boolean holds(
            final GitCredentials.Lease lease, final String branch, final String commit) {
        final String upstream = upstreamUrl;
        if (upstream == null) {
            return null;
        }
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(lease.arguments());
        all.addAll(
                List.of(
                        "--git-dir",
                        mirror.toString(),
                        "ls-remote",
                        "--end-of-options",
                        upstream,
                        "refs/heads/" + branch));
        try {
            final String said =
                    runner.runOrFail(
                                    Command.of(all)
                                            .withEnvironment(lease.environment())
                                            .withTimeout(
                                                    passOnLimit.get().compareTo(askingAfter.get())
                                                                    < 0
                                                            ? passOnLimit.get()
                                                            : askingAfter.get()))
                            .standardOutput();
            return said.lines().anyMatch(line -> line.equals(commit + "\trefs/heads/" + branch));
        } catch (CommandException ex) {
            return null;
        }
    }

    /** Returns why nothing can be forwarded from this gate at all, before any push is looked at. */
    @Nullable String forwardRefusal() {
        if (!mode.canForward()) {
            return "This project's security class is offline, so nothing is forwarded upstream";
        }
        final String refused = forwardRefused.get();
        if (refused != null) {
            return refused;
        }
        if (upstreamUrl == null) {
            return "No upstream is configured for this project";
        }
        return null;
    }

    /**
     * Captures the work a person may approve under a name: what waits there now, refused as an
     * approval would refuse it, before anybody is asked or shown a command to run.
     */
    Waiting approvable(String name) {
        final String refused = forwardRefusal();
        if (refused != null) {
            throw new GateException(refused);
        }
        return reader.pendingWork(name);
    }

    /** The upstream an approval goes to; refused when there is none. */
    private String forwardingTo() {
        final String url = upstreamUrl;
        if (url == null) {
            throw new GateException("No upstream is configured for this project");
        }
        return url;
    }

    /** Refuses as {@code approvable} does, then binds the approval to the named commit. */
    private String forwardable(final String name, final String reviewed) {
        return isBound(name, reviewed) ? reviewed.strip() : checked(name, reviewed);
    }

    private String checked(final String name, final String reviewed) {
        final String refused = forwardRefusal();
        if (refused != null) {
            throw new GateException(refused);
        }
        reader.requirePending(name);
        return reviewedCommit(name, reviewed);
    }

    /**
     * Returns the commit an incoming ref holds, refusing when it is not the one a person reviewed.
     *
     * @param name Incoming ref name.
     * @param reviewed The reviewed commit, in full.
     * @return The full commit id.
     * @throws GateException If no commit is named, it is not named in full, or the ref holds
     *     another.
     */
    private String reviewedCommit(String name, String reviewed) {
        if (reviewed.isBlank()) {
            // Never the ref as it stands now: that is whatever was pushed last, seen or not.
            throw new GateException(
                    "name the commit you reviewed with --commit, as 'gate review' and 'gate pending'"
                            + " show it; nothing is forwarded without it");
        }
        final String now =
                access.gitIn("rev-parse", "--verify", GitGate.refOf(name) + "^{commit}")
                        .standardOutput()
                        .strip();
        if (!reviewed.strip().matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            // In full: the seven characters a listing shows can be met by another commit the agent
            // grinds out.
            throw new GateException(
                    "name the reviewed commit in full, as 'gate review' and 'gate pending' show it:"
                            + " '"
                            + reviewed.strip()
                            + "' is not a full commit id");
        }
        if (!now.equals(reviewed.strip())) {
            throw new GateException.MovedSinceReview(name, reviewed.strip(), now);
        }
        return now;
    }

    /**
     * Removes an incoming ref only while it still holds what went, so a push that came after stays
     * waiting.
     */
    private void removeIfStill(String name, String commit) {
        try {
            access.gitIn("update-ref", "-d", GitGate.refOf(name), commit);
        } catch (GateException ex) {
            // It moved after the forward: what came after waits for its own review.
        }
    }

    /**
     * Forwards the commit a person reviewed to the upstream as a merge commit signed by the person
     * approving.
     */
    @Nullable String approveSigned(String name, String branch, Path scratch, String reviewed) {
        final String commit = forwardable(name, reviewed);
        final String upstream = forwardingTo();
        final String target = scratch.toString();
        access.git("init", "--quiet", target);
        final Path noHooks = scratch.resolve(".git").resolve("porelo-no-hooks");
        try {
            Directories.create(noHooks);
        } catch (java.io.IOException ex) {
            throw new GateException("Cannot make " + noHooks, ex);
        }
        access.gitAt(target, "config", "core.hooksPath", noHooks.toString());
        final String pushed;
        final GitGate.GoingOn goingOn = landedRefs.goingOnAt(name, branch);
        try (GitCredentials.Lease lease = lending.get().forPush(upstream)) {
            final String listed =
                    access.gitWith(
                                    lease,
                                    "ls-remote",
                                    "--end-of-options",
                                    upstream,
                                    "refs/heads/" + branch)
                            .standardOutput()
                            .strip();
            final String owned = goingOn == null ? null : ownHead(name, goingOn, listed, commit);
            access.gitAtWith(
                    lease,
                    target,
                    "fetch",
                    "--quiet",
                    "--end-of-options",
                    upstream,
                    listed.isEmpty() ? "HEAD" : "refs/heads/" + branch);
            access.gitAt(target, "checkout", "--quiet", "-B", branch, "FETCH_HEAD");
            if (owned != null
                    && !owned.equals(
                            access.gitAt(target, "rev-parse", "HEAD").standardOutput().strip())) {
                throw new GateException(
                        branch + " moved at the upstream meanwhile; nothing was replaced");
            }
            access.gitAt(
                    target,
                    "fetch",
                    "--quiet",
                    mirror.toString(),
                    isBound(name, commit) ? BOUND + name : GitGate.refOf(name));
            final String fetched =
                    access.gitAt(target, "rev-parse", "FETCH_HEAD").standardOutput().strip();
            if (!commit.equals(fetched)) {
                // Typed, as before the fetch: a client says it in its own words and offers the
                // review again, naming both commits.
                throw new GateException.MovedSinceReview(name, commit, fetched);
            }
            final CommandResult merged;
            try {
                merged =
                        access.gitAt(
                                target,
                                "merge",
                                "--no-ff",
                                "-S",
                                "-m",
                                "Merge " + name + ", reviewed and signed",
                                "FETCH_HEAD");
            } catch (CommandException ex) {
                throw new GateException(
                        "The merge of '"
                                + name
                                + "' could not be made or signed: "
                                + ex.getMessage()
                                + ". Signing uses your own git: set user.signingkey (and gpg.format ssh"
                                + " for an ssh key) where you approve",
                        ex);
            }
            // Whether it carries a signature at all - not whether this machine can verify it: '%G?'
            // answers "N" for an ssh signature whenever no allowed-signers file is configured,
            // which is the ordinary case here.
            final boolean signed =
                    access.gitAt(target, "cat-file", "commit", "HEAD")
                            .standardOutput()
                            .lines()
                            .anyMatch(line -> line.startsWith("gpgsig "));
            if (!signed) {
                throw new GateException(
                        "The merge of '"
                                + name
                                + "' came out unsigned, so it is not pushed; set"
                                + " user.signingkey where you approve ("
                                + merged.standardOutput().strip()
                                + ")");
            }
            pushed = access.gitAt(target, "rev-parse", "HEAD").standardOutput().strip();
            final List<String> push = new ArrayList<>(List.of("-C", target, "push"));
            if (owned != null) {
                push.add("--force-with-lease=refs/heads/" + branch + ":" + owned);
            }
            push.addAll(List.of("--end-of-options", upstream, "HEAD:refs/heads/" + branch));
            try {
                forwardWithin(lease, push, branch, pushed);
            } catch (GateException.ForgeSilent ex) {
                if (owned != null) {
                    access.gitIn("fetch", "--quiet", "--end-of-options", target, "HEAD");
                    landedRefs.recordMaybeSent(name, branch, pushed);
                }
                throw ex;
            }
            access.gitIn("fetch", "--quiet", "--end-of-options", target, "HEAD");
        }
        return completeApproval(name, branch, commit, pushed);
    }

    /**
     * Runs the push an approval forwards, ended at the gate's pass-on limit as a push an online
     * task passes on is: a forge that takes the connection and never answers would otherwise hold
     * the person's approval as long as the runner allows any command.
     *
     * @param lease The upstream's credential.
     * @param arguments What follows {@code git} and the lease's own arguments.
     * @param branch The upstream branch pushed to.
     * @param commit The commit the push sets it to.
     * @throws GateException.ForgeSilent When the forge did not answer within the limit and, asked
     *     after, does not hold the commit or does not say.
     */
    private void forwardWithin(
            final GitCredentials.Lease lease,
            final List<String> arguments,
            final String branch,
            final String commit) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(lease.arguments());
        all.addAll(arguments);
        try {
            runner.runOrFail(
                    Command.of(all)
                            .withEnvironment(lease.environment())
                            .withTimeout(passOnLimit.get()));
        } catch (CommandException ex) {
            final java.time.Duration waited = ex.limit();
            if (waited == null) {
                throw lease.failure(ex);
            }
            // It may have landed before the forge stalled: what it holds now decides.
            final Boolean held = holds(lease, branch, commit);
            if (!Boolean.TRUE.equals(held)) {
                throw new GateException.ForgeSilent(
                        waited, held != null, GateException.ForgeSilent.Again.APPROVE);
            }
        }
    }

    /**
     * Clears pending work that somebody merged elsewhere - a person's signed merge pushed from
     * their own computer - once, and only once, the upstream's branch holds it.
     */
    Landing landed(String name, String branch) {
        reader.requirePending(name);
        final String ref = GitGate.refOf(name);
        // In full, so the delete below can compare against it.
        final String commit =
                access.gitIn("rev-parse", "--verify", ref + "^{commit}").standardOutput().strip();
        if (upstreamUrl == null) {
            return new Landing(
                    false,
                    commit,
                    "no upstream is configured for this project, so nothing can have landed");
        }
        try (GitCredentials.Lease lease = lending.get().forUrl(upstreamUrl)) {
            access.gitWith(
                    lease,
                    "fetch",
                    "--quiet",
                    "--end-of-options",
                    upstreamUrl,
                    "refs/heads/" + branch);
        } catch (GateException ex) {
            return new Landing(
                    false,
                    commit,
                    "the upstream's " + branch + " could not be fetched: " + ex.getMessage());
        }
        final CommandResult ancestor =
                runner.run(
                        Command.of(
                                "git",
                                "--git-dir",
                                mirror.toString(),
                                "merge-base",
                                "--is-ancestor",
                                commit,
                                "FETCH_HEAD"));
        if (!ancestor.successful()) {
            return new Landing(
                    false,
                    commit,
                    "it is not on the upstream's "
                            + branch
                            + " yet: push the merge first,"
                            + " or it went to another branch");
        }
        if (deleteIfStill(ref, commit) != null) {
            return new Landing(
                    false,
                    commit,
                    "a newer push or rescue arrived under '"
                            + name
                            + "' while it was checked, so nothing was cleared: the newer work"
                            + " waits for its own review");
        }
        // Deleted, or gone meanwhile: what was checked is on the branch and waits no more.
        return new Landing(true, commit, "");
    }

    /**
     * Deletes a waiting ref only while it holds the commit that was read: git compares and deletes
     * under the ref's lock.
     *
     * @param ref The ref.
     * @param commit The full commit read before.
     * @return {@code null} when the ref was deleted or was gone meanwhile, else the newer commit it
     *     holds, which stays.
     * @throws GateException If the delete failed while the ref still holds that commit, or the ref
     *     cannot be read again; the failed delete is kept beside a failed read.
     */
    private @Nullable String deleteIfStill(final String ref, final String commit) {
        try {
            access.gitIn("update-ref", "-d", ref, commit);
            return null;
        } catch (GateException ex) {
            final String now;
            try {
                now = reader.commitAt(ref);
            } catch (RuntimeException read) {
                read.addSuppressed(ex);
                throw read;
            }
            if (now != null && now.equals(commit)) {
                // Nothing newer waits under the name: the delete itself failed.
                throw ex;
            }
            return now;
        }
    }

    /**
     * Discards an incoming ref without forwarding it, only while it holds the commit the person
     * reviewed: one pushed after it waits for its own review.
     */
    void reject(
            final String name,
            final String reviewed,
            final boolean alreadyUpstream,
            final boolean force) {
        if (alreadyUpstream && !force) {
            throw new GateException(
                    "'"
                            + name
                            + "' is already on the upstream, so discarding it"
                            + " would record the opposite of what happened. Somebody pushed it by hand"
                            + " rather than approving it here. Use force to clear the ref anyway.");
        }
        if (!GitGate.COMMIT_ID.matcher(reviewed).matches()) {
            // A short id git would resolve to whatever it matches.
            throw new GateException("a reject names the reviewed commit in full");
        }
        final String ref = GitGate.refOf(name);
        try {
            // git compares and deletes under the ref's lock.
            access.gitIn("update-ref", "-d", ref, reviewed);
        } catch (GateException ex) {
            final String now;
            try {
                now = reader.commitAt(ref);
            } catch (RuntimeException read) {
                read.addSuppressed(ex);
                throw read;
            }
            if (reviewed.equals(now)) {
                throw ex;
            }
            if (now == null && holdsSomething(ref)) {
                // Discarded in words while the ref stays, the record and the task would be told
                // the opposite of what happened.
                final GateException none =
                        new GateException(
                                "'"
                                        + name
                                        + "' holds no commit a reject can discard - an object of"
                                        + " another kind, or a name that leads nowhere - so nothing"
                                        + " was discarded");
                none.addSuppressed(ex);
                throw none;
            }
            throw new GateException.NewerPushWaits(name, reviewed, now);
        }
    }

    /** Whether a ref is there at all: holding an object of any kind, or naming another ref. */
    private boolean holdsSomething(final String ref) {
        return !access.gitIn("for-each-ref", "--format=%(refname)", ref).standardOutput().isBlank()
                || runner.run(
                                Command.of(
                                        "git",
                                        "--git-dir",
                                        mirror.toString(),
                                        "symbolic-ref",
                                        "--quiet",
                                        ref))
                        .successful();
    }

    /**
     * Discards an incoming ref only while it still points at the commit given, as a task's reject
     * does: a push that moved since is a commit nobody judged, and stays.
     */
    void rejectAt(String name, String commit) {
        // A name that could reach past the incoming refs, or a short id git would resolve to
        // whatever it matches, is never handed to update-ref.
        if (!name.matches("[A-Za-z0-9][A-Za-z0-9._-]*") || name.contains("..")) {
            throw new GateException("'" + name + "' is no waiting push's name");
        }
        if (!GitGate.COMMIT_ID.matcher(commit).matches()) {
            throw new GateException("a reject names the commit it discards in full");
        }
        if (name.endsWith(GitGate.RESCUED)) {
            throw new GateException("'" + name + "' is rescued work: only a person decides it");
        }
        // git compares and deletes under the ref's lock, so no push lands between the two.
        access.gitIn("update-ref", "-d", GitGate.refOf(name), commit);
    }
}
