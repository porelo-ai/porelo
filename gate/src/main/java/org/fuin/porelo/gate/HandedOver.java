package org.fuin.porelo.gate;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.jspecify.annotations.Nullable;

/**
 * Takes a task's work over from the repository of its own that its gate serves into the shared
 * mirror, where it waits as any other work does.
 *
 * <p>The task reads code nobody checked, so its pushes never touch the shared mirror themselves.
 * The served repository holds what the push reaches, complete and judged; the host fetches that one
 * commit from it, and nothing goes the other way. The work and the commit it started from are
 * written in one step: a review never compares the one with the other's.
 */
public final class HandedOver implements GitHttpServer.Upstream {

    private final CommandRunner git;

    private final Path served;

    private final Path mirror;

    private final String task;

    private final GitHttpServer.@Nullable Upstream then;

    /**
     * Constructor.
     *
     * @param git Runs git on the host.
     * @param served The repository the task's gate serves, {@link PinnedRepository}.
     * @param mirror The shared mirror.
     * @param task The task's name.
     * @param then Where an online task's work goes on to from the mirror, or {@code null} for work
     *     that waits there for a person.
     */
    public HandedOver(
            final CommandRunner git,
            final Path served,
            final Path mirror,
            final String task,
            final GitHttpServer.@Nullable Upstream then) {
        this.git = Objects.requireNonNull(git, "git");
        this.served = Objects.requireNonNull(served, "served");
        this.mirror = Objects.requireNonNull(mirror, "mirror");
        this.task = Objects.requireNonNull(task, "task");
        this.then = then;
    }

    /** Fetches nothing: the task reads its pin, whatever moved since. */
    @Override
    public void refresh() {
        // The served repository changes only when the task is pinned anew.
    }

    /** A rescue left in the served repository would go with the next pin, and reach nobody. */
    @Override
    public boolean keepsRescues() {
        return true;
    }

    @Override
    public @Nullable String passOn(final String ref, final String commit) {
        // Rescued work is the person's to look at as it was found: it goes nowhere from here.
        final boolean rescued = ref.equals(GitGate.RESCUES + task);
        try {
            final String head = commitAt(served, GitGate.PINNED + task);
            if (head == null) {
                return "the state this task works on cannot be read; nothing was taken";
            }
            if (!rescued && !asks(served, "merge-base", "--is-ancestor", head, commit)) {
                return "this work leaves out commits of the pull request it started from ("
                        + head
                        + "); put it on top of them and push again";
            }
            final CommandResult fetched =
                    run(
                            mirror,
                            "-c",
                            "protocol.version=2",
                            "-c",
                            "gc.auto=0",
                            "-c",
                            "maintenance.auto=false",
                            "fetch",
                            "--quiet",
                            "--no-tags",
                            "--no-write-fetch-head",
                            "--no-auto-maintenance",
                            "--",
                            served.toString(),
                            commit);
            if (!fetched.successful()) {
                return "the work could not be taken over; nothing was taken - push again";
            }
            if (then != null && !rescued) {
                final String refused = then.passOn(ref, commit);
                showMoved();
                if (refused != null) {
                    return refused;
                }
            }
            return (rescued ? kept(ref, commit) : waits(ref, commit, head))
                    ? null
                    : "the work could not be kept at the gate; push again";
        } catch (final CommandException ex) {
            return "the work could not be taken over; nothing was taken - push again";
        }
    }

    /**
     * Shows the task what the pull request's branch holds when its work was refused, and takes that
     * back once its work went: the task reads this repository alone, not the mirror.
     */
    private void showMoved() {
        final String moved = GitGate.MOVED + task;
        if (commitAt(mirror, moved) == null) {
            if (commitAt(served, moved) != null) {
                run(served, "update-ref", "-d", moved);
            }
            return;
        }
        run(
                served,
                "-c",
                "gc.auto=0",
                "-c",
                "maintenance.auto=false",
                "fetch",
                "--quiet",
                "--no-tags",
                "--no-write-fetch-head",
                "--no-auto-maintenance",
                "--",
                mirror.toString(),
                "+" + moved + ":" + moved);
    }

    private boolean kept(final String ref, final String commit) {
        return run(mirror, "update-ref", ref, commit).successful();
    }

    /** Writes the work and what it started from together, or neither. */
    private boolean waits(final String ref, final String commit, final String head) {
        return git.run(
                        Command.of("git", "--git-dir", mirror.toString(), "update-ref", "--stdin")
                                .withInput(
                                        "start\nupdate "
                                                + ref
                                                + " "
                                                + commit
                                                + "\nupdate "
                                                + GitGate.BASE
                                                + task
                                                + " "
                                                + head
                                                + "\nprepare\ncommit\n"))
                .successful();
    }

    private @Nullable String commitAt(final Path repository, final String ref) {
        final CommandResult found =
                run(repository, "rev-parse", "--verify", "--quiet", ref + "^{commit}");
        return found.successful() ? found.standardOutput().strip() : null;
    }

    private boolean asks(final Path repository, final String... question) {
        return run(repository, question).successful();
    }

    private CommandResult run(final Path repository, final String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "git",
                                "-c",
                                "core.hooksPath=/dev/null",
                                "--git-dir",
                                repository.toString()));
        all.addAll(List.of(arguments));
        return git.run(Command.of(all));
    }
}
