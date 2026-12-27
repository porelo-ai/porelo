package org.fuin.porelo.app.gate;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.ForgeFactsView;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.UnhandedWork;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.LocalRepository;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.PendingPush;
import org.jspecify.annotations.Nullable;

/**
 * Brings the work of a task started in a checkout back into that checkout, as the branch {@code
 * porelo/<task>}, after showing it and asking.
 *
 * <p>Everything {@code porelo gate approve} needs is known in the checkout: its project and
 * repository are the entry {@code default} has for it, the upstream is the checkout itself, and the
 * branch is named after the task. What comes is what waits at the gate - the agent commits and
 * pushes there - never what is only in the container, and nothing goes to a remote of the checkout:
 * the push goes to the checkout's own directory.
 */
final class CheckoutApproval {

    /**
     * Where a task's work arrives in the checkout: a branch of its own, never the one checked out.
     */
    static final String PREFIX = "porelo/";

    /** How much of the diff is shown before the question; the rest is one command away. */
    static final int SHOWN_LINES = 120;

    /** Exit: nothing to bring back, or nothing to bring it into. */
    static final int NOTHING = 66;

    /** Exit: several tasks and none named where nobody can be asked. */
    static final int AMBIGUOUS = 64;

    /** Exit: the person said no, or the branch would not fast-forward; nothing moved. */
    static final int NOT_MOVED = 1;

    /**
     * Exit: nothing named the commit to bring back where nobody saw it, or the work moved past the
     * one named; nothing moved. The exit {@code porelo gate approve} gives for the same refusal.
     */
    static final int UNBOUND = 70;

    /** Asks the person a question. */
    @FunctionalInterface
    interface Asker {

        /**
         * Asks.
         *
         * @param question What is asked, without a line break.
         * @return The answer, or {@code null} when nobody answers.
         */
        @Nullable String ask(String question);
    }

    private final PoreloContext context;

    private final PrintWriter out;

    private final PrintWriter err;

    private final Caller by;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param out Where what comes is shown.
     * @param err Where a refusal goes.
     * @param by Who brings the work back, as the event log names them.
     */
    CheckoutApproval(
            final PoreloContext context,
            final PrintWriter out,
            final PrintWriter err,
            final Caller by) {
        this.context = context;
        this.out = out;
        this.err = err;
        this.by = by;
    }

    /**
     * Brings a task's work back.
     *
     * @param directory Where the person stands, in the checkout.
     * @param task The task's name, or {@code null} for the one started from this checkout.
     * @param commit The full id of the commit to bring back, as an earlier run showed it, or {@code
     *     null} to bring back the one shown now, after asking.
     * @param yes Whether to bring it without asking; only with {@code commit}.
     * @param asker How the person is asked.
     * @return 0 when the branch holds the work, otherwise why nothing moved.
     */
    int run(
            final Path directory,
            final @Nullable String task,
            final @Nullable String commit,
            final boolean yes,
            final Asker asker) {
        final Path top = LocalRepository.topLevel(context.runner(), directory);
        if (top == null) {
            return refuse(
                    NOTHING,
                    directory.toAbsolutePath()
                            + " is in no git checkout; run it in the checkout a task"
                            + " was started from");
        }
        final GitGate gate;
        try {
            gate = gateOf(top);
        } catch (ProjectException ex) {
            return refuse(NOTHING, String.valueOf(ex.getMessage()));
        }
        if (gate == null || !Files.isDirectory(gate.mirror().resolve("objects"))) {
            return refuse(
                    NOTHING,
                    "no task was started from " + top + ", so nothing waits at the gate for it");
        }
        final List<PendingPush> waiting;
        try {
            waiting = waitingFor(top, gate);
        } catch (ProjectException ex) {
            return refuse(NOTHING, String.valueOf(ex.getMessage()));
        }
        final PendingPush chosen = choose(waiting, task, yes, top, asker);
        if (chosen == null) {
            // The exit of the refusal that was said: guessed from the input, a name mistyped at the
            // question read as ambiguous, under the sentence that no work of that name waits.
            return chosenRefusal;
        }
        // Captured once: what is shown, asked about and brought back is this one commit, against
        // this one base, however the task pushes meanwhile.
        final GitGate.Waiting captured;
        try {
            captured = new GitGate.Waiting(chosen.commit(), chosen.subject());
            if (commit != null && !commit.strip().equals(captured.commit())) {
                // Named in full, or refused as the gate refuses a short one; then refused as moved.
                final GitGate.Waiting named = new GitGate.Waiting(commit.strip(), "");
                throw new GateException.MovedSinceReview(
                        chosen.name(), named.commit(), captured.commit());
            }
        } catch (GateException ex) {
            return refuse(
                    UNBOUND, ex.getMessage() + "; nothing moved, the work still waits at the gate");
        }
        final String branch = branchOf(gate, chosen.name());
        show(gate, chosen.name(), captured);
        try {
            CheckoutPlace.refuse(context, gate, chosen.name(), branch, captured.commit());
        } catch (GateException ex) {
            return refuse(NOT_MOVED, String.valueOf(ex.getMessage()));
        }
        final String refused = refusal(top, gate.mirror(), branch, captured.commit());
        if (refused != null) {
            return refuse(NOT_MOVED, refused);
        }
        final String bound = bound(chosen.name(), captured);
        if (yes && commit == null) {
            // A script saw nothing: what waits now may be a push made after the person looked.
            return refuse(
                    UNBOUND,
                    "--yes brings back only the commit it names, and none was named; nothing moved."
                            + " To bring back the commit shown: "
                            + bound);
        }
        if (!yes && !context.input().canPrompt()) {
            return refuse(
                    NOT_MOVED,
                    "there is no terminal to confirm; to bring back the commit shown: " + bound);
        }
        if (!yes) {
            final String answer =
                    asker.ask(
                            "Bring "
                                    + captured.commit()
                                    + " into "
                                    + TerminalText.line(top.toString())
                                    + " as "
                                    + TerminalText.line(branch)
                                    + "? [y/N]");
            if (answer == null
                    || !List.of("y", "yes")
                            .contains(answer.strip().toLowerCase(java.util.Locale.ROOT))) {
                out.println("nothing brought back; the work still waits at the gate");
                out.flush();
                return NOT_MOVED;
            }
        }
        try {
            // Again after the question: the person may have switched the checkout meanwhile.
            CheckoutPlace.refuse(context, gate, chosen.name(), branch, captured.commit());
        } catch (GateException.MovedSinceReview ex) {
            return refuse(UNBOUND, String.valueOf(ex.getMessage()));
        } catch (GateException ex) {
            return refuse(NOT_MOVED, String.valueOf(ex.getMessage()));
        }
        try {
            gate.approve(chosen.name(), branch, captured.commit());
            EventLog.record(
                    context,
                    EventLog.APPROVED,
                    gateProject == null ? "" : gateProject.name(),
                    chosen.name(),
                    "brought into " + top + " as " + branch + " at " + captured.commit(),
                    by);
        } catch (GateException.MovedSinceReview ex) {
            return refuse(UNBOUND, String.valueOf(ex.getMessage()));
        } catch (GateException ex) {
            return refuse(
                    NOT_MOVED,
                    ex.getMessage() + "; nothing moved, the work still waits at the gate");
        }
        out.println(
                TerminalText.line(
                        "brought   "
                                + chosen.name()
                                + " into "
                                + top
                                + " as "
                                + branch
                                + " ("
                                + captured.commit()
                                + ")"));
        final WorkTarget target = WorkTarget.waiting(gate.mirror(), chosen.name());
        final WorkTarget.PullRequest meant = target == null ? null : target.pullRequest();
        if (meant != null) {
            out.println(TerminalText.line("push it to " + meant.phrase()));
        }
        out.flush();
        if (gateProject != null) {
            try {
                new GateEnds(context)
                        .approved(
                                gateProject.name(), gate, chosen.name(), captured.commit(), branch);
            } catch (java.io.IOException ex) {
                return refuse(
                        GateEnds.UNKEPT,
                        "brought "
                                + chosen.name()
                                + " back, and its end could not be kept for the task: "
                                + ex.getMessage());
            }
        }
        return 0;
    }

    /**
     * The gate of the repository this checkout is the source of, forwarding to the checkout; {@code
     * null} when no task was started from it.
     */
    private @Nullable GitGate gateOf(final Path top) {
        final DefaultProject.Entry own = new DefaultProject(context).withUpstream(top.toString());
        if (own == null) {
            return null;
        }
        final Project project = GateSupport.byName(context, DefaultProject.NAME);
        final Repository repository = project.repository(own.name());
        gateProject = project;
        gateRepository = own.name();
        return repository == null
                ? null
                : GateSupport.gate(context, project, repository, null, null);
    }

    /** The pushes whose start settled on this checkout; one that goes elsewhere is not its own. */
    private List<PendingPush> waitingFor(final Path top, final GitGate gate) {
        final Project project = java.util.Objects.requireNonNull(gateProject);
        final Repository repository =
                java.util.Objects.requireNonNull(
                        project.repository(java.util.Objects.requireNonNull(gateRepository)));
        return gate.pendingDetail().stream()
                .filter(
                        push -> {
                            final WorkTarget target =
                                    WorkTarget.ofWaiting(context, project, repository, push.name());
                            return target != null
                                    && target.kind() == WorkTarget.Kind.CHECKOUT
                                    && target.address().equals(top.toString());
                        })
                .toList();
    }

    /** The project whose gate holds the work, once {@link #gateOf} found it. */
    private @Nullable Project gateProject;

    /** The repository whose gate holds the work. */
    private @Nullable String gateRepository;

    /**
     * Returns the branch a task's work arrives on in the checkout: the one its start recorded, or
     * {@code porelo/<task>} for a task started before it was recorded, or one already removed.
     *
     * @param task The task's name.
     * @return The branch.
     */
    private String branchOf(final GitGate gate, final String task) {
        final WorkTarget target = WorkTarget.waiting(gate.mirror(), task);
        if (target != null && !target.branch().isEmpty()) {
            return target.branch();
        }
        if (gateProject != null) {
            final String recorded = RecordedBranch.of(context, gateProject.name(), task);
            if (recorded != null) {
                return recorded;
            }
        }
        return PREFIX + task;
    }

    /** The exit of the refusal {@link #choose} said, when it chose nothing. */
    private int chosenRefusal = NOTHING;

    /** The push to bring back: the one named, the only one, or the one the person picks. */
    private @Nullable PendingPush choose(
            final List<PendingPush> waiting,
            final @Nullable String task,
            final boolean yes,
            final Path top,
            final Asker asker) {
        if (waiting.isEmpty()) {
            final String held = held(top);
            chosenRefusal =
                    refuse(
                            NOTHING,
                            "nothing waits at the gate for a task started from "
                                    + top
                                    + (held.isEmpty()
                                            ? "; the agent commits and pushes its work there when it is done"
                                            : "; but "
                                                    + held
                                                    + ". In the task, commit and 'git push' - its remote is the gate"));
            return null;
        }
        final List<String> names = waiting.stream().map(PendingPush::name).toList();
        String wanted = task;
        if (wanted == null && waiting.size() > 1) {
            if (yes || !context.input().canPrompt()) {
                chosenRefusal =
                        refuse(
                                AMBIGUOUS,
                                "work of several tasks waits at the gate: "
                                        + String.join(", ", names)
                                        + "; name the one to bring back with porelo approve <task>, which"
                                        + " shows its commit and the --yes --commit to give");
                return null;
            }
            wanted =
                    asker.ask(
                            "Work of several tasks waits: "
                                    + TerminalText.line(String.join(", ", names))
                                    + ". Which one?");
            if (wanted == null) {
                chosenRefusal = refuse(AMBIGUOUS, "no task named; nothing brought back");
                return null;
            }
        }
        if (wanted == null) {
            return waiting.getFirst();
        }
        final String name = wanted.strip();
        for (final PendingPush each : waiting) {
            if (each.name().equals(name)) {
                return each;
            }
        }
        chosenRefusal =
                refuse(
                        NOTHING,
                        "no work of '"
                                + name
                                + "' waits at the gate for "
                                + top
                                + "; waiting: "
                                + String.join(", ", names));
        return null;
    }

    /**
     * What the tasks started from this checkout hold that is not at the gate: what a running one
     * has, asked, and what a stopped one had when it stopped. "" when nothing is known to be held.
     */
    private String held(final Path top) {
        final DefaultProject.Entry entry = new DefaultProject(context).withUpstream(top.toString());
        if (entry == null) {
            return "";
        }
        final List<String> held = new java.util.ArrayList<>();
        for (final org.fuin.porelo.runtime.ContainerSummary task :
                context.containers().poreloTasks()) {
            if (!DefaultProject.NAME.equals(task.project())
                    || !entry.name().equals(task.repository())) {
                continue;
            }
            final UnhandedWork.Held work =
                    task.running()
                            ? UnhandedWork.ask(context.commands(), task.name())
                            : UnhandedWork.read(
                                    context.paths().tasks().containerState(task.name()));
            if (work.anything()) {
                held.add(
                        "the task "
                                + task.name()
                                + " holds "
                                + work.phrase()
                                + " that "
                                + (work.unpushedCommits() + work.changedFiles() == 1 ? "is" : "are")
                                + " not at the gate");
            }
        }
        return String.join("; ", held);
    }

    /**
     * The commit, its log and the start of its diff, before anybody is asked: all read from the
     * captured commit and one base, so a push meanwhile cannot pair one commit's log with another's
     * diff.
     */
    private void show(final GitGate gate, final String name, final GitGate.Waiting captured) {
        // The checkout's branch as the mirror follows it; none in a mirror made empty, and then
        // the whole history, as the log lists it.
        final String base = gate.reviewBase("HEAD");
        out.println("task      " + GateReviewCommand.shown(name));
        out.println("commit    " + captured.commit());
        out.println(GateReviewCommand.shown(gate.log(captured, base)).strip());
        out.println();
        final List<String> diff =
                GateReviewCommand.shown(
                                gate.rankedReview(
                                                captured,
                                                base,
                                                false,
                                                ForgeFactsView.shown(context).ciPaths())
                                        .patch())
                        .lines()
                        .toList();
        diff.stream().limit(SHOWN_LINES).forEach(out::println);
        if (diff.size() > SHOWN_LINES) {
            out.println(
                    "... "
                            + (diff.size() - SHOWN_LINES)
                            + " more lines; "
                            + TerminalText.line(
                                    GateReviewCommand.fullView(
                                            java.util.Objects.requireNonNull(gateProject).name(),
                                            java.util.Objects.requireNonNull(gateRepository),
                                            name,
                                            captured.commit(),
                                            base))
                            + " shows all of it");
        }
        out.flush();
    }

    /** The command that brings back exactly the captured commit without asking. */
    private static String bound(final String name, final GitGate.Waiting captured) {
        return "porelo approve "
                + TerminalText.line(GateApprovalHint.quoted(name))
                + " --yes --commit "
                + captured.commit();
    }

    /**
     * Why the branch must not move: it is the one checked out, or it holds work the push does not
     * extend.
     */
    private @Nullable String refusal(
            final Path top, final Path mirror, final String branch, final String commit) {
        final CommandResult existing =
                context.runner()
                        .run(
                                Command.of(
                                        "git",
                                        "-C",
                                        top.toString(),
                                        "rev-parse",
                                        "--verify",
                                        "--quiet",
                                        "refs/heads/" + branch));
        if (!existing.successful()) {
            return null;
        }
        // Asked in the gate's mirror, which holds the work and its history: a commit only the
        // checkout has is the person's own, and the work does not extend it.
        final CommandResult ancestor =
                context.runner()
                        .run(
                                Command.of(
                                        "git",
                                        "-C",
                                        mirror.toString(),
                                        "merge-base",
                                        "--is-ancestor",
                                        existing.standardOutput().strip(),
                                        commit));
        return ancestor.successful()
                ? null
                : branch
                        + " exists in "
                        + top
                        + " and the work does not fast-forward it;"
                        + " nothing moved, the work still waits at the gate";
    }

    private int refuse(final int code, final String why) {
        err.println("porelo: " + TerminalText.line(why));
        err.flush();
        return code;
    }

    /** Returns the worktree a branch is checked out in, or {@code null}. */
    static @Nullable String checkedOut(
            final CommandRunner runner, final Path place, final String branch) {
        final CommandResult listed =
                runner.run(
                        Command.of(
                                "git",
                                "-C",
                                place.toString(),
                                "worktree",
                                "list",
                                "--porcelain",
                                "-z"));
        if (!listed.successful()) {
            throw new GateException(
                    "the worktrees of "
                            + place
                            + " cannot be listed, so it cannot be said whether "
                            + branch
                            + " is checked out; nothing moved");
        }
        String worktree = place.toString();
        for (final String line : listed.standardOutput().split("\0", -1)) {
            if (line.startsWith("worktree ")) {
                worktree = line.substring("worktree ".length());
            } else if (line.equals("branch refs/heads/" + branch)) {
                return worktree;
            }
        }
        return null;
    }

    /**
     * Tells whether waiting work grew from a repository: whether that holds one of the commits the
     * work was put on top of, which another repository at the same place does not.
     *
     * @param runner Runs git.
     * @param place The repository.
     * @param mirror The gate's mirror, which holds the work.
     * @param commit The work.
     * @param startedEmpty Whether the task started before the repository held any commit.
     * @return Whether it did.
     */
    static boolean grewFrom(
            final CommandRunner runner,
            final Path place,
            final Path mirror,
            final String commit,
            final boolean startedEmpty) {
        final CommandResult listed =
                runner.run(
                        Command.of(
                                "git",
                                "-C",
                                mirror.toString(),
                                "rev-list",
                                "--boundary",
                                commit,
                                "--not",
                                "--branches"));
        if (!listed.successful()) {
            return false;
        }
        final List<String> under =
                listed.standardOutput().isBlank()
                        ? List.of(commit)
                        : listed.standardOutput()
                                .lines()
                                .filter(line -> line.startsWith("-"))
                                .map(line -> line.substring(1))
                                .toList();
        if (under.isEmpty()) {
            return startedEmpty;
        }
        for (final String each : under) {
            if (runner.run(
                            Command.of(
                                    "git",
                                    "-C",
                                    place.toString(),
                                    "cat-file",
                                    "-e",
                                    each + "^{commit}"))
                    .successful()) {
                return true;
            }
        }
        return false;
    }
}
