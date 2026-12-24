package org.fuin.porelo.gate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.gate.GitGate.Waiting;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.Directories;

/** Hands out what waits at the gate as files: a checkout, the main branch and a bundle. */
final class PendingReadings {

    private final MirrorAccess access;

    private final CommandRunner runner;

    private final Path mirror;

    private final MirrorRepository repository;

    private final PendingReviewReader reader;

    PendingReadings(MirrorAccess access, MirrorRepository repository, PendingReviewReader reader) {
        this.access = access;
        this.runner = access.runner();
        this.mirror = access.mirror();
        this.repository = repository;
        this.reader = reader;
    }

    /** Materialises an incoming ref into a working copy somebody can open. */
    String checkout(String name, Path into) {

        final Waiting waiting = reader.pendingWork(name);
        if (Files.exists(into)) {
            throw new GateException(
                    into
                            + " already exists; a checkout writes a new directory so"
                            + " it cannot quietly mix with something already there");
        }
        final String target = into.toString();
        reader.judge(waiting);
        return PendingReviewReader.reading(waiting, () -> opened(name, into, target));
    }

    private String opened(final String name, final Path into, final String target) {
        final MirrorAccess held = reader.acting();
        access.git("init", "--quiet", target);

        // The mirror, under the name the container's own working copy uses, so the two read the
        // same to anybody who has seen both.
        access.gitAt(target, "remote", "add", "porelo", mirror.toString());
        held.gitAt(target, "fetch", "--quiet", "porelo", GitGate.refOf(name));

        // Set before anything is checked out: a hook cannot run in a tree that does not exist yet,
        // and after the checkout would be one command too late.
        final Path noHooks = into.resolve(".git").resolve("porelo-no-hooks");
        try {
            Directories.create(noHooks);
        } catch (java.io.IOException ex) {
            throw new GateException("Cannot make " + noHooks, ex);
        }
        access.gitAt(target, "config", "core.hooksPath", noHooks.toString());

        held.gitAt(target, "checkout", "--quiet", "--detach", "FETCH_HEAD");
        return access.gitAt(target, "rev-parse", "--verify", "HEAD").trimmedOutput();
    }

    /** Writes the tree of the mirror's main into a new directory, as files and nothing else. */
    String readMain(final Path into) {
        if (Files.exists(into, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new GateException(into + " already exists; a reading copy is written new");
        }
        final String commit = mainCommit();
        try {
            Directories.create(into);
            // The paths and the commit are the script's arguments, never part of its text, so no
            // name can be read as shell. A pipeline answers for its last command alone, and dash
            // has no pipefail: git's own status comes back on descriptor 3. A tree git holds never
            // names '.git'; refused here too, so a crafted one cannot put a repository where the
            // host might run git.
            reader.always()
                    .runWhole(
                            Command.of(
                                            "sh",
                                            "-c",
                                            READ_MAIN,
                                            "porelo-read-main",
                                            mirror.toString(),
                                            commit,
                                            into.toString())
                                    .withEnvironment(OWN_CONFIGURATION_ONLY))
                    .orFail();
            return commit;
        } catch (final BoundedGit.Exceeded ex) {
            throw new GateException(
                    "git "
                            + BoundedCommand.reached(ex.limit())
                            + " reading "
                            + commit
                            + " of "
                            + mirror,
                    ex);
        } catch (java.io.IOException ex) {
            throw new GateException("Cannot make " + into, ex);
        } catch (CommandException ex) {
            throw new GateException(ex.getMessage() == null ? "git failed" : ex.getMessage(), ex);
        }
    }

    /**
     * Streams a commit's tree from a mirror ($1, $2) into a directory ($3): no file between, and
     * readable by every uid.
     */
    static final String READ_MAIN =
            "archived=$( { { git --git-dir \"$1\" archive --format=tar \"$2\";"
                    + " printf '%s' \"$?\" >&3; }"
                    + " | tar --extract --no-same-owner --exclude=.git --directory \"$3\" >&2; }"
                    + " 3>&1 ) || exit $?;"
                    + " [ \"$archived\" = 0 ] || exit \"$archived\";"
                    // Written as the person, root in a task's container, whose agent is another
                    // uid: it reads every file and enters every directory, whatever the umask.
                    + " chmod -R a+rX -- \"$3\"";

    /** What git reads besides the mirror's own configuration: nothing. */
    private static final Map<String, String> OWN_CONFIGURATION_ONLY =
            Map.of("GIT_CONFIG_NOSYSTEM", "1", "GIT_CONFIG_GLOBAL", "/dev/null");

    /**
     * Returns the commit of the mirror's main: the branch its HEAD names, when that is a branch, no
     * task's, and holds a commit; else {@code refs/heads/main}.
     *
     * <p>HEAD first: it follows the upstream's default on every refresh, while a {@code main} the
     * upstream left behind on moving to another default stays in the mirror and is stale.
     */
    private String mainCommit() {
        final CommandResult head =
                runner.run(
                        Command.of(
                                "git",
                                "--git-dir",
                                mirror.toString(),
                                "symbolic-ref",
                                "--quiet",
                                "HEAD"));
        final String named = head.successful() ? head.standardOutput().strip() : "";
        if (named.startsWith("refs/heads/") && !repository.taskBranch(named)) {
            final String hash = reader.commitOf(named);
            if (hash != null) {
                return hash;
            }
        }
        final String hash = reader.commitOf("refs/heads/main");
        if (hash == null) {
            throw new GateException(
                    named.startsWith("refs/heads/") && !repository.taskBranch(named)
                            ? "the mirror's "
                                    + named.substring("refs/heads/".length())
                                    + " holds no commit yet, and it has no main"
                            : "the mirror has no main branch");
        }
        return hash;
    }

    /**
     * Writes pending work as a git bundle, for somebody who merges it elsewhere - a person who
     * signs the merge on their own computer. Only what no branch in the mirror holds yet, so work
     * on a new branch never carries history the mirror already has; the whole history only when the
     * mirror has no branch at all. A commit a branch already holds goes as itself alone.
     */
    long bundle(String name, Path into) {
        final Waiting waiting = reader.pendingWork(name);
        return PendingReviewReader.reading(waiting, () -> bundled(name, into));
    }

    private long bundled(final String name, final Path into) {
        final MirrorAccess held = reader.held();
        final List<String> arguments =
                new ArrayList<>(List.of("bundle", "create", into.toString(), GitGate.refOf(name)));
        arguments.addAll(List.of("--not", "--branches"));
        if (held.gitIn("rev-list", "-1", GitGate.refOf(name), "--not", "--branches")
                .standardOutput()
                .isBlank()) {
            // Some branch already holds the pending commit: git refuses an empty bundle, and the
            // person fetches the pending ref from it, so it carries that one commit alone.
            arguments.clear();
            arguments.addAll(
                    List.of(
                            "bundle",
                            "create",
                            into.toString(),
                            GitGate.refOf(name),
                            "--not",
                            GitGate.refOf(name) + "^@"));
        }
        held.gitIn(arguments.toArray(String[]::new));
        try {
            return Files.size(into);
        } catch (java.io.IOException ex) {
            throw new GateException("The bundle of '" + name + "' was not written", ex);
        }
    }
}
