package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.ForgeToken;
import org.fuin.porelo.app.account.HostForgeSettings;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.HostGitTransport;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.gate.GitGate;
import org.jspecify.annotations.Nullable;

/**
 * Passes a task's branch on to its host's forge, with the forge token the host made for the task.
 *
 * <p>On a host, a task's gate sets {@code refs/heads/porelo/<task>} in its mirror and pushes that
 * one branch to the forge on the host's loopback, {@code http://127.0.0.1:<git_port>}. The name is
 * {@code porelo/<task>} on a host whatever the project's branch scheme says, since that is what the
 * host checks against the task. The forge checks the token and its scopes itself; nothing here runs
 * as another account.
 *
 * <p><strong>An amend replaces only what the gate pushed.</strong> A task that rewrites its commit
 * after a reading pushes with {@code --force-with-lease} on the commit this gate last pushed there,
 * kept beside the mirror once the forge took it: never another branch, never work it did not push.
 * Before its first push nothing is leased, so nothing is replaced.
 *
 * <p><strong>A push again after a stall is leased on what the gate itself sent.</strong> A forge
 * may take a push after the gate ended it and asked, so when a pass-on of the task ended with the
 * forge not holding it or not saying, the gate keeps its commit beside the record, and the next
 * push asks the forge with the same bounded {@code ls-remote} first. It leases on the answer only
 * when that is the recorded or a stalled commit; over anything else it goes without force.
 *
 * <p><strong>The token reaches git through its credential protocol.</strong> It is in the push's
 * environment, which only this account and root can read, and {@code porelo vault credential}
 * answers git from there; the URL and the arguments hold only the variable's name.
 */
final class HostPush {

    /** The variable that holds the task's token for the push's credential helper. */
    static final String TOKEN_VARIABLE = "PORELO_HOST_TASK_TOKEN";

    private final PoreloContext context;

    private final Path mirror;

    private final String task;

    private final String repository;

    private final Supplier<Optional<String>> token;

    private final Path forgeConf;

    /** The pull request's branch the task goes on in, or {@code null} for one of its own. */
    private org.fuin.porelo.gate.GitGate.@Nullable GoingOn goingOn;

    /** What an approval last sent to that branch, or {@code null}. */
    private @Nullable String approved;

    /** How long the push may wait for the forge. */
    private java.time.Duration limit = org.fuin.porelo.core.project.Limits.DEFAULT_PASS_ON;

    /**
     * Constructor for the host's own forge.
     *
     * @param context The machine.
     * @param mirror The gate's bare mirror.
     * @param task The task's name.
     * @param repository The repository on the host's forge, {@code <project>/<repo>}.
     * @param token Reads the task's forge token, at each push.
     */
    HostPush(
            PoreloContext context,
            Path mirror,
            String task,
            String repository,
            Supplier<Optional<String>> token) {
        this(
                context,
                mirror,
                task,
                repository,
                token,
                context.paths().hostDirectory().resolve("forge.conf"));
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param mirror The gate's bare mirror.
     * @param task The task's name.
     * @param repository The repository on the host's forge, {@code <project>/<repo>}.
     * @param token Reads the task's forge token, at each push.
     * @param forgeConf Where the host names its forge's {@code git_port}.
     */
    HostPush(
            PoreloContext context,
            Path mirror,
            String task,
            String repository,
            Supplier<Optional<String>> token,
            Path forgeConf) {
        this.context = context;
        this.mirror = mirror;
        this.task = task;
        this.repository = repository;
        this.token = token;
        this.forgeConf = forgeConf;
    }

    /**
     * Returns this push ended when the forge has not taken it within the limit, which the agent is
     * then told.
     *
     * @param passOn The project's {@code limits.pass_on}.
     * @return This push.
     */
    HostPush within(final java.time.Duration passOn) {
        this.limit = passOn;
        return this;
    }

    /**
     * Returns this push onto a pull request's branch, where it replaces only what the task started
     * from and what this gate put there.
     *
     * @param onto The branch and the starting commit.
     * @param sent What an approval last sent there, or {@code null}.
     * @return This push.
     */
    HostPush goingOnIn(final GitGate.GoingOn onto, final @Nullable String sent) {
        this.goingOn = onto;
        this.approved = sent;
        return this;
    }

    private String branchName() {
        return goingOn == null ? "porelo/" + task : goingOn.branch();
    }

    /**
     * Passes a commit on as the task's branch.
     *
     * @param commit What the branch is to point at.
     * @return {@code null} when the forge took it, else why not.
     */
    @Nullable String passOn(String commit) {
        // What reaches git's arguments and the URL is checked here, not trusted from the caller.
        if (!task.matches("[A-Za-z0-9][A-Za-z0-9_-]*(\\.[A-Za-z0-9_-]+)*")
                || !repository.matches(SEGMENT + "/" + SEGMENT)
                || !branchName().matches("[A-Za-z0-9][A-Za-z0-9._/-]*")
                || !org.fuin.porelo.core.project.BranchScheme.refFormat(branchName())
                || !commit.matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            return "the gate refuses to pass on "
                    + printable(branchName())
                    + " to "
                    + printable(repository);
        }
        final Optional<String> forge = token.get();
        if (forge.isEmpty() || forge.get().isBlank()) {
            return "no forge token is kept for this task; the vault may be locked";
        }
        final String secret = forge.get().strip();
        if (!secret.matches("[\\x21-\\x7e]+")) {
            // A line break would let the token reach git's own warnings.
            return "the forge token kept for this task is not one word";
        }
        final String port = gitPort();
        if (port == null) {
            return forgeConf + " names no valid git_port";
        }
        final ForgeToken lent;
        try {
            lent = new ForgeToken(HostForgeSettings.tokenUser(context, forgeConf), secret);
        } catch (CredentialRefusal ex) {
            return String.valueOf(ex.getMessage());
        }
        final String base = "http://127.0.0.1:" + port;
        final String branch = "refs/heads/" + branchName();
        final Path record = mirror.resolve(GitGate.HOST_PUSHED).resolve(task);
        final long until = System.nanoTime() + limit.toNanos();
        try {
            // Two pushes of one task at once read the same lease, and one's record named a commit
            // the other had put on the forge: the lease, the push and the record go together. The
            // wait for the other is part of this push's limit, not before it.
            final Optional<Optional<String>> done =
                    FileLocks.holdingWithin(
                            // One lock a branch, whichever task's name pushes there; the gate's
                            // forget takes it too. Nothing else is locked while it is held.
                            GitGate.hostPushLock(mirror, branchName()),
                            limit,
                            context.limits(),
                            () ->
                                    Optional.ofNullable(
                                            pushHeld(commit, lent, base, branch, record, until)));
            if (done.isEmpty()) {
                return "another push of "
                        + branchName()
                        + " held it longer than "
                        + limit.toSeconds()
                        + " s; nothing was passed on - push again";
            }
            return done.get().orElse(null);
        } catch (IOException ex) {
            return "the gate could not lock "
                    + branchName()
                    + ": "
                    + printable(String.valueOf(ex.getMessage()));
        } catch (CommandException ex) {
            return "the push to the host's forge could not be run: "
                    + printable(masked(String.valueOf(ex.getMessage()), lent));
        }
    }

    /**
     * Sets, pushes and records the task's own branch, while its lock is held; puts the mirror's
     * branch back when the forge did not take it. A pull request's branch is only pushed.
     */
    private @Nullable String pushHeld(
            final String commit,
            final ForgeToken token,
            final String base,
            final String branch,
            final Path record,
            final long until) {
        final java.time.Duration left = java.time.Duration.ofNanos(until - System.nanoTime());
        if (left.compareTo(java.time.Duration.ofSeconds(1)) < 0) {
            return "another push of "
                    + branchName()
                    + " held it longer than "
                    + limit.toSeconds()
                    + " s; nothing was passed on - push again";
        }
        final Path unsettled = unsettled(record);
        @Nullable String leased = lastPushed(record);
        final GitGate.GoingOn onto = goingOn;
        if (onto != null) {
            final Optional<Optional<String>> now =
                    forgeBranch(token, base, branch, min(ASKING_AFTER, left.dividedBy(2)));
            if (now.isEmpty()) {
                return "the forge did not say what "
                        + branchName()
                        + " holds, so nothing was pushed - push again";
            }
            leased = now.get().orElse(null);
            if (leased == null) {
                return branchName()
                        + " is no longer at the forge; nothing was pushed, and the branch is not"
                        + " made anew";
            }
            if (!leased.equals(onto.head())
                    && !leased.equals(commit)
                    && !leased.equals(approved)
                    && !sent(record, unsettled, leased)) {
                return branchName()
                        + " holds "
                        + leased
                        + " at the forge, which is neither the commit this task started from nor"
                        + " one this gate put there; nothing was replaced";
            }
        } else if (Files.exists(unsettled)) {
            // The forge may have taken the stalled push after the gate asked: the record lags.
            // At most half of what is left, so the push keeps the other half.
            final Optional<Optional<String>> now =
                    forgeBranch(token, base, branch, min(ASKING_AFTER, left.dividedBy(2)));
            if (now.isPresent()) {
                final String held = now.get().orElse(null);
                leased = held != null && sent(record, unsettled, held) ? held : null;
            }
        }
        // The mirror's branches count as judged for every task's push: a pull request's head may
        // hold what nobody judged, so its branch is not set there.
        final @Nullable String was = onto == null ? mirrored(branch) : null;
        if (onto == null) {
            final String unset = mirror(branch, commit);
            if (unset != null) return unset;
        }
        final @Nullable String failed;
        try {
            failed =
                    push(
                            commit,
                            token,
                            base,
                            branch,
                            leased,
                            java.time.Duration.ofNanos(until - System.nanoTime()),
                            unsettled);
        } catch (RuntimeException ex) {
            if (onto == null) putBack(branch, was, commit);
            throw ex;
        }
        if (failed != null) {
            if (onto == null) putBack(branch, was, commit);
            return failed;
        }
        try {
            Files.createDirectories(record.getParent());
            Files.writeString(record, commit + "\n");
            Files.deleteIfExists(unsettled);
        } catch (IOException ex) {
            // Pushed all the same; the next amend is then refused as stale and says so.
        }
        return null;
    }

    /** The commit the mirror's branch holds, or {@code null}. */
    private @Nullable String mirrored(final String branch) {
        final CommandResult before =
                context.runner()
                        .run(
                                Command.of(
                                                "git",
                                                "-c",
                                                "core.hooksPath=/dev/null",
                                                "--git-dir",
                                                mirror.toString(),
                                                "rev-parse",
                                                "--verify",
                                                "--quiet",
                                                branch)
                                        .withChosenEnvironment(gitEnvironment()));
        final String found = before.successful() ? before.standardOutput().strip() : "";
        return found.matches("[0-9a-f]{40}|[0-9a-f]{64}") ? found : null;
    }

    /** Sets the mirror's branch; returns why it could not, or {@code null}. */
    private @Nullable String mirror(final String branch, final String commit) {
        final CommandResult set =
                context.runner()
                        .run(
                                Command.of(
                                                "git",
                                                "-c",
                                                "core.hooksPath=/dev/null",
                                                "--git-dir",
                                                mirror.toString(),
                                                "update-ref",
                                                branch,
                                                commit)
                                        .withChosenEnvironment(gitEnvironment()));
        if (!set.successful()) {
            return "the gate could not set "
                    + branchName()
                    + ": "
                    + printable(set.standardError().strip());
        }
        return null;
    }

    /**
     * Pushes the commit; after a push ended at its limit, asks the forge whether it holds it.
     *
     * @return {@code null} when the forge holds it, else why not.
     */
    private @Nullable String push(
            final String commit,
            final ForgeToken token,
            final String base,
            final String branch,
            final @Nullable String leased,
            final java.time.Duration left,
            final Path unsettled) {
        final java.util.List<String> push = new java.util.ArrayList<>(remote(base, token));
        push.addAll(
                java.util.List.of(
                        "push",
                        "--no-verify",
                        leased == null
                                ? "--no-force-with-lease"
                                : "--force-with-lease=" + branch + ":" + leased,
                        base + "/" + repository + ".git",
                        // The commit the record will name; the mirror's branch may hold another
                        // push's by now.
                        commit + ":" + branch));
        final CommandResult pushed;
        try {
            pushed =
                    context.runner()
                            .run(
                                    Command.of(push)
                                            .withEnvironment(
                                                    Map.of(
                                                            TOKEN_VARIABLE,
                                                            new String(token.secret())))
                                            .withChosenEnvironment(gitEnvironment())
                                            .withTimeout(left));
        } catch (CommandException ex) {
            final java.time.Duration waited = ex.limit();
            if (waited == null) {
                throw ex;
            }
            // It may have landed before the forge stalled: what the forge holds now decides.
            final Boolean held = holds(commit, token, base, branch, waited);
            if (Boolean.TRUE.equals(held)) {
                return null;
            }
            try {
                Files.createDirectories(unsettled.getParent());
                Files.writeString(
                        unsettled,
                        commit + "\n",
                        java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.APPEND);
            } catch (IOException written) {
                // Not kept: the next push leases on the record, as before.
            }
            // The pass-on limit when the push had what was left of it, the runner's when shorter.
            return new org.fuin.porelo.gate.GateException.ForgeSilent(
                            waited.compareTo(left) < 0 ? waited : limit,
                            held != null,
                            org.fuin.porelo.gate.GateException.ForgeSilent.Again.PUSH)
                    .getMessage();
        }
        if (!pushed.successful()) {
            return "the host's forge did not take "
                    + branchName()
                    + " (exit "
                    + pushed.exitCode()
                    + "): "
                    + printable(masked(pushed.standardError().strip(), token));
        }
        return null;
    }

    /**
     * Asks the forge whether its branch holds the commit.
     *
     * @return Whether it does, or {@code null} when it did not answer that either.
     */
    private @Nullable Boolean holds(
            final String commit,
            final ForgeToken token,
            final String base,
            final String branch,
            final java.time.Duration waited) {
        final Optional<Optional<String>> held =
                forgeBranch(token, base, branch, min(waited, ASKING_AFTER));
        return held.isEmpty() ? null : held.get().filter(commit::equals).isPresent();
    }

    /**
     * Asks the forge what its branch holds, within the bound.
     *
     * @return The commit, or empty inside when the forge holds no such branch; empty when it did
     *     not answer.
     */
    private Optional<Optional<String>> forgeBranch(
            final ForgeToken token,
            final String base,
            final String branch,
            final java.time.Duration bound) {
        final java.util.List<String> ask = new java.util.ArrayList<>(remote(base, token));
        ask.addAll(java.util.List.of("ls-remote", base + "/" + repository + ".git", branch));
        try {
            final CommandResult said =
                    context.runner()
                            .run(
                                    Command.of(ask)
                                            .withEnvironment(
                                                    Map.of(
                                                            TOKEN_VARIABLE,
                                                            new String(token.secret())))
                                            .withChosenEnvironment(gitEnvironment())
                                            .withTimeout(bound));
            if (!said.successful()) {
                return Optional.empty();
            }
            return Optional.of(
                    said.standardOutput()
                            .lines()
                            .filter(line -> line.endsWith("\t" + branch))
                            .map(line -> line.substring(0, line.length() - branch.length() - 1))
                            .filter(held -> held.matches("[0-9a-f]{40}|[0-9a-f]{64}"))
                            .findFirst());
        } catch (CommandException ex) {
            return Optional.empty();
        }
    }

    private static java.time.Duration min(
            final java.time.Duration one, final java.time.Duration other) {
        return one.compareTo(other) < 0 ? one : other;
    }

    /**
     * Where the gate keeps that the task's last pass-on ended with the forge not holding it or not
     * saying: beside the record, named with a leading dot, which no task's name has.
     */
    static Path unsettled(final Path record) {
        return record.resolveSibling("." + record.getFileName() + GitGate.HOST_PUSH_UNSETTLED);
    }

    /** Whether this gate sent the commit: the one the forge took last, or one that stalled. */
    private static boolean sent(final Path record, final Path unsettled, final String held) {
        if (held.equals(lastPushed(record))) {
            return true;
        }
        try {
            return Files.readAllLines(unsettled).contains(held);
        } catch (IOException ex) {
            // Not known to be this gate's: nothing is replaced.
            return false;
        }
    }

    /** How long the gate asks after a push the forge did not answer, at most. */
    private static final java.time.Duration ASKING_AFTER = java.time.Duration.ofSeconds(30);

    /**
     * Git's arguments for the forge, before the command: no config but this - no hooks, no proxy,
     * no transport but http, no helper but ours.
     */
    private java.util.List<String> remote(final String base, final ForgeToken token) {
        return HostGitTransport.arguments("http", base, TOKEN_VARIABLE, token.user(), mirror);
    }

    /**
     * Puts the mirror's branch back to what it held before this push, only while it still holds
     * this push's commit.
     */
    private void putBack(final String branch, final @Nullable String was, final String commit) {
        final java.util.List<String> back =
                was == null
                        ? java.util.List.of(
                                "git",
                                "-c",
                                "core.hooksPath=/dev/null",
                                "--git-dir",
                                mirror.toString(),
                                "update-ref",
                                "-d",
                                branch,
                                commit)
                        : java.util.List.of(
                                "git",
                                "-c",
                                "core.hooksPath=/dev/null",
                                "--git-dir",
                                mirror.toString(),
                                "update-ref",
                                branch,
                                was,
                                commit);
        try {
            context.runner().run(Command.of(back).withChosenEnvironment(gitEnvironment()));
        } catch (CommandException ex) {
            // Left as it is; the next push sets it again.
        }
    }

    /** The commit last pushed, or {@code null} before the first push or for a record not one. */
    private static @Nullable String lastPushed(final Path record) {
        try {
            final String kept = Files.readString(record).strip();
            return kept.matches("[0-9a-f]{40}|[0-9a-f]{64}") ? kept : null;
        } catch (IOException ex) {
            return null;
        }
    }

    /**
     * The forge's port from the host's file, read at each push; {@code null} when it names none.
     */
    private @Nullable String gitPort() {
        final java.util.List<String> lines;
        try {
            lines = Files.readAllLines(forgeConf);
        } catch (IOException ex) {
            return null;
        }
        for (final String line : lines) {
            if (line.startsWith("git_port=")) {
                final String value = line.substring("git_port=".length()).strip();
                return value.matches("[1-9][0-9]{0,4}") && Integer.parseInt(value) <= 65535
                        ? value
                        : null;
            }
        }
        return null;
    }

    /** A name on the host's forge: no leading dot or dash, so never {@code ..} or an option. */
    private static final String SEGMENT = "[A-Za-z0-9_][A-Za-z0-9._-]*";

    /**
     * The push's environment, chosen rather than inherited: none of the account's or the system's
     * git config, no proxy, no trace, no prompt. HOME and PATH alone, for the credential helper.
     */
    private Map<String, String> gitEnvironment() {
        return HostGitTransport.environment();
    }

    /** The token, and the Basic credential git makes of it, never travel in a message. */
    private static String masked(final String text, final ForgeToken token) {
        return token.takenOutOf(text, "<token>");
    }

    private static String printable(final String value) {
        return value.replaceAll(
                "[\\p{Cntrl}\\u0080-\\u009f\\u2028\\u2029\\u202a-\\u202e\\u2066-\\u2069]", "?");
    }
}
