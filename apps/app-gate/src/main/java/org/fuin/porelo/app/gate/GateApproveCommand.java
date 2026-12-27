package org.fuin.porelo.app.gate;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.TerminalQuestions;
import org.fuin.porelo.app.base.AccountOwner;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.GitGate;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Forwards a reviewed push to the upstream. */
@Command(
        name = "approve",
        mixinStandardHelpOptions = true,
        description = "Forwards a reviewed push to the upstream.")
public class GateApproveCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(
            names = {"-p", "--project"},
            paramLabel = "<name>",
            required = true,
            description = "Project name, as 'porelo project list' prints it.")
    private String projectName;

    @Option(
            names = {"-r", "--repository"},
            paramLabel = "<name>",
            description =
                    "Which of the project's repositories. Default: the one the task worked on.")
    private @Nullable String repository;

    @Option(
            names = "--upstream",
            paramLabel = "<url>",
            description = "Upstream repository to forward approved pushes to.")
    private @Nullable String upstream;

    @Parameters(index = "0", paramLabel = "<name>", description = "Name of the pending push.")
    private String name;

    @Option(
            names = "--branch",
            paramLabel = "<name>",
            description =
                    "Upstream branch. Default: the task's branch, porelo/<task> unless its start named another,"
                            + " on every upstream; --branch main for the starting branch. With a branch block, a named"
                            + " one must match its branch.pattern.")
    private @Nullable String branch;

    /** The branch this run approves onto, settled before anything is forwarded. */
    private String onto = "";

    @Option(
            names = "--commit",
            paramLabel = "<id>",
            description =
                    "The commit you reviewed, as 'gate review' shows it; required. Refused when the push has"
                            + " moved since, so what goes is what you read.")
    private @org.jspecify.annotations.Nullable String commit;

    @Option(
            names = "--signed",
            description =
                    "Merge the work onto the branch as a commit signed with your own git's signing key, and"
                            + " push that - for what the project's configuration is made of, which every machine accepts"
                            + " only signed.")
    private boolean signed;

    @Option(
            names = "--no-input",
            description = "Ask nothing: refuse a branch that already holds work.")
    private boolean noInput;

    /**
     * Who is asked to take the next free branch: this process's terminal, or nobody without one.
     */
    Offer.Asker asker = Offer.atTerminal() ? TerminalQuestions.asker() : Offer.Asker.NOBODY;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    GitGate gate(final Project project) {
        return GateSupport.gateOf(
                context,
                project,
                GateSupport.repository(context, project, repository, name),
                name,
                upstream);
    }

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final Offer offer =
                noInput || !context.input().canPrompt() || asker == Offer.Asker.NOBODY
                        ? Offer.NOBODY
                        : new Offer(asker, false, false, err);
        // Each branch taken is offered the next free one once, so a run of taken names ends rather
        // than loops.
        try {
            final Project project = GateSupport.byName(context, projectName);
            onto =
                    ApprovalBranch.of(
                            context,
                            project,
                            GateSupport.repository(context, project, repository, name),
                            name,
                            branch);
        } catch (RuntimeException ex) {
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            return 64;
        }
        final String bound;
        try {
            final Project project = GateSupport.byName(context, projectName);
            final GitGate gate = gate(project);
            GateSupport.held(gate);
            final String named = commit;
            if (named == null || named.isBlank()) {
                // Refused here as the approval would refuse it - a mistyped name, an offline
                // project, no upstream - so nobody is asked, or handed a command, for nothing.
                final GitGate.Waiting waiting = gate.approvable(name);
                final String command =
                        new GateApprovalHint(
                                        project.name(),
                                        GateSupport.repository(context, project, repository, name)
                                                .name(),
                                        name,
                                        waiting.commit(),
                                        upstream,
                                        onto,
                                        signed)
                                .command();
                err.println(
                        "porelo: waiting "
                                + TerminalText.line(name)
                                + " at "
                                + waiting.commit()
                                + " "
                                + TerminalText.line(waiting.subject()));
                err.println(
                        "porelo: approval requires the reviewed commit; after reviewing it, run "
                                + TerminalText.line(command));
                err.flush();
                return 70;
            } else {
                bound = named.strip();
            }
        } catch (GateException ex) {
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            return ex.exitCode();
        } catch (RuntimeException ex) {
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            return 2;
        }
        for (int tries = 0; tries < 10; tries++) {
            final String next = approveOnce(out, err, offer, bound);
            if (next == null) {
                return exit;
            }
            onto = next;
        }
        return exit;
    }

    /** The exit code of the last try. */
    private int exit;

    /**
     * Approves onto {@link #onto} once.
     *
     * @param out Where to report.
     * @param err Where to refuse.
     * @param offer Who is asked to take the next free branch.
     * @param bound The full id of the commit the person reviewed; nothing else goes.
     * @return The branch to try next when the person took it, or {@code null} when this try is the
     *     last.
     */
    private @org.jspecify.annotations.Nullable String approveOnce(
            final PrintWriter out, final PrintWriter err, final Offer offer, final String bound) {
        try {
            final Project project = GateSupport.byName(context, projectName);
            final GitGate gate = gate(project);
            GateSupport.held(gate);
            final GateApproving.Approved approved =
                    GateApproving.of(context)
                            .approve(
                                    new GateApproving.Request(
                                            projectName,
                                            gate,
                                            name,
                                            onto,
                                            bound,
                                            signed,
                                            GateCaller.TERMINAL,
                                            AccountOwner.current()));
            out.println(
                    TerminalText.line(
                            !approved.forwarded()
                                    ? "released  " + name + " to its sources"
                                    : signed
                                            ? "merged    "
                                                    + name
                                                    + " onto "
                                                    + onto
                                                    + ", signed, and forwarded"
                                            : "forwarded " + name + " to " + onto));
            approved.sources().forEach(push -> out.println(SourceApproval.line(push)));
            approved.outside()
                    .forEach(
                            path ->
                                    out.println(
                                            TerminalText.line(
                                                    "left out  "
                                                            + path
                                                            + ": it lies in no source's"
                                                            + " directory")));
            final WorkTarget target = WorkTarget.waiting(gate.mirror(), name);
            final WorkTarget.PullRequest meant = target == null ? null : target.pullRequest();
            if (target != null && meant != null && target.kind() == WorkTarget.Kind.CHECKOUT) {
                out.println(TerminalText.line("push it to " + meant.phrase()));
            }
            if (approved.pullRequest() != null) {
                out.println("pull request " + TerminalText.line(approved.pullRequest()));
            }
            out.flush();
            final java.io.IOException unkept = approved.endUnkept();
            if (unkept != null) {
                err.println(
                        "porelo: forwarded "
                                + TerminalText.line(name)
                                + ", and its end could not be kept for the task: "
                                + TerminalText.line(String.valueOf(unkept.getMessage())));
                err.flush();
                exit = GateEnds.UNKEPT;
                return null;
            }
            exit = 0;
            return null;
        } catch (SourcesNotReleased ex) {
            ex.sources().forEach(push -> err.println("porelo: " + SourceApproval.line(push)));
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            exit = ex.exitCode();
            return null;
        } catch (GateException.BranchExists ex) {
            // The next free branch is offered at a terminal; the words the contract names, and that
            // branch, otherwise. Never a force over the one that is taken.
            final String next = suggested(ex.branch());
            // Offered only where the forge's rules cover it.
            final boolean offerable = offerable(next);
            final String taken =
                    offerable ? instead(ex.branch(), String.valueOf(ex.at()), next, offer) : null;
            if (taken != null) {
                return taken;
            }
            err.println(
                    "porelo: "
                            + TerminalText.line(ex.branch())
                            + " already holds "
                            + ex.at()
                            + ", from earlier work; approve onto"
                            + " another branch with --branch"
                            + (offerable
                                    ? " " + TerminalText.line(next)
                                    : " the project's branch.pattern accepts"));
            err.flush();
            exit = 70;
            return null;
        } catch (GateException ex) {
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            exit = ex.exitCode();
            return null;
        } catch (RuntimeException ex) {
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            exit = 2;
            return null;
        }
    }

    /**
     * Asks whether to approve onto the next free branch instead of one that already holds earlier
     * work.
     *
     * @param branch The branch taken.
     * @param at What it holds.
     * @param next The next free branch.
     * @param offer Who is asked.
     * @return {@code next} on a yes, {@code null} when nobody took it.
     */
    static @org.jspecify.annotations.Nullable String instead(
            final String branch, final String at, final String next, final Offer offer) {
        return offer != Offer.NOBODY
                        && offer.confirm(
                                TerminalText.line(
                                        branch + " already holds " + at + ", from earlier work"),
                                TerminalText.line("Approve onto " + next + " instead?"),
                                "",
                                false)
                ? next
                : null;
    }

    /**
     * Returns the next free branch after one that holds earlier work: {@code <branch>-2}, then
     * {@code -3}, as the upstream lists them, or {@code -2} when it cannot be asked.
     *
     * @param taken The branch that holds earlier work.
     * @return A suggestion only; the person chooses.
     */
    private boolean offerable(final String next) {
        try {
            final Project project = GateSupport.byName(context, projectName);
            return ApprovalBranch.offerable(
                    project, GateSupport.repository(context, project, repository, name), next);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private String suggested(final String taken) {
        try {
            final Project project = GateSupport.byName(context, projectName);
            final GitGate gate = gate(project);
            return gate.nextFreeBranch(taken);
        } catch (RuntimeException ex) {
            return taken + "-2";
        }
    }
}
