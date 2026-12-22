package org.fuin.porelo.app.egress;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.ForgeFactsView;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.kernel.Offer;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.ProjectSource;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.shield.EgressSetException;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Shows what a project may reach, and what a change to it would open and how to write it.
 *
 * <p>The highest-consequence line in the project file, so both halves are here: what is open and
 * who decided it, and what a change would add or take away <em>in hosts</em> rather than in set
 * names. A set is a name for eight hosts, and an operator adding one is entitled to see the eight.
 * Porelo changes no project file: a change answers the section the person writes.
 *
 * <p>The deciding is {@link EgressControl}'s, which the daemon calls too. This class is the
 * terminal: it turns a request into words and an exit code, and decides nothing.
 */
@Command(
        name = "egress",
        mixinStandardHelpOptions = true,
        description =
                "Shows what a project may reach, and the egress section to write for adding or"
                        + " removing sets and hosts.")
public class ShieldEgressCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(
            names = {"-p", "--project"},
            paramLabel = "<name>",
            description =
                    "Project name, as 'porelo project list' prints it. Required unless"
                            + " --task says which running task to change, which names its own project.")
    private @Nullable String projectName;

    @Option(
            names = {"-r", "--repository"},
            paramLabel = "<name>",
            description =
                    "Which of the project's repositories the task works on. Egress is the"
                            + " project's alone: what is shown to write applies to every"
                            + " repository of the project.")
    private @Nullable String repository;

    @Option(
            names = "--add-set",
            paramLabel = "<name>",
            description = "Curated set to declare. Repeatable.")
    private List<String> addSets = new ArrayList<>();

    @Option(
            names = "--remove-set",
            paramLabel = "<name>",
            description = "Curated set to stop declaring. Repeatable.")
    private List<String> removeSets = new ArrayList<>();

    @Option(
            names = "--add-domain",
            paramLabel = "<host>",
            description = "Host to declare directly, for a mirror no set covers. Repeatable.")
    private List<String> addDomains = new ArrayList<>();

    @Option(
            names = "--remove-domain",
            paramLabel = "<host>",
            description = "Host to stop declaring. Repeatable.")
    private List<String> removeDomains = new ArrayList<>();

    @Option(
            names = "--agent",
            paramLabel = "<name>",
            description =
                    "Agent whose own grants to include. Default: the agent the project file names for"
                            + " the repository, else the only one installed.")
    private @Nullable String agentName;

    @Option(
            names = "--task",
            paramLabel = "<name>",
            description =
                    "Change what this RUNNING task may reach, rather than the project file."
                            + " The task as 'porelo task list' shows it, or its container's name."
                            + " Takes effect without stopping it.")
    private @Nullable String task;

    @Option(
            names = "--also-project",
            description =
                    "With --task: also show the egress section to write into the project file,"
                            + " so the next task starts with them.")
    private boolean alsoProject;

    @Option(
            names = "--dry-run",
            description =
                    "Shows what the change would do and the section to write, and refuses nothing.")
    private boolean dryRun;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final EgressControl control = new EgressControl(context);
        final EgressControl.Change change =
                new EgressControl.Change(addSets, removeSets, addDomains, removeDomains);

        if (change.isEmpty()) {
            return show(control, out, err);
        }
        if (task != null) {
            return widen(task, out, err);
        }
        if (projectName == null) {
            projectName =
                    ProjectSource.chosen(
                            context, offer(err), "porelo shield egress --project <name>");
        }
        if (projectName == null) {
            // Required for every path but one: a running task names its own project, and asking for
            // it again would be asking somebody to repeat what the machine already knows.
            err.println(
                    "porelo: say which project, with --project - or which running task, with"
                            + " --task.");
            err.flush();
            return 2;
        }
        final Path file = ProjectSource.require(context, projectName);
        return change(file, control.apply(file, repository, change, dryRun), out, err);
    }

    /**
     * Gives a task that is already running somewhere new to reach.
     *
     * <p>A separate path from the file edit because it is a different intention - "this run needs
     * it" rather than "this project needs it" - and the answer says which of the two happened. Only
     * names: a set is a name for several hosts and would need the resolver told about each, which
     * is the same operation repeated rather than a different one, and nobody has asked for it.
     *
     * @param out Where to report.
     * @param err Where to report a refusal.
     * @return Exit code.
     */
    private int widen(String running, PrintWriter out, PrintWriter err) {

        if (!addSets.isEmpty() || !removeSets.isEmpty()) {
            err.println(
                    "porelo: --task takes --add-domain and --remove-domain; sets are not"
                            + " granted or taken back one host at a time");
            err.flush();
            return 2;
        }
        if (!addDomains.isEmpty() && !removeDomains.isEmpty()) {
            // Refused rather than ordered. Opening and closing in one call would have to say which
            // happened first, and whichever answer it gave would be somebody's surprise.
            err.println(
                    "porelo: give --add-domain or --remove-domain for a running task, not both");
            err.flush();
            return 2;
        }
        if (!removeDomains.isEmpty()) {
            return narrow(running, out, err);
        }

        final RunningEgress.Effect effect =
                new RunningEgress(context)
                        .widen(
                                running,
                                addDomains,
                                alsoProject
                                        ? RunningEgress.Scope.RUN_AND_PROJECT
                                        : RunningEgress.Scope.RUN,
                                dryRun);

        switch (effect.outcome()) {
            case NOT_RUNNING, REFUSED_BY_CLASS, REFUSED_NAME, FAILED -> {
                err.println("porelo: " + effect.detail());
                err.flush();
                return effect.outcome() == RunningEgress.Outcome.FAILED ? 70 : 2;
            }
            case NO_CHANGE -> {
                out.println("no change      this run already reaches that");
                out.flush();
                return 0;
            }
            default -> {
                // Widened, previewed, or widened without the file. All three print what they open.
            }
        }

        String label = "opens";
        for (final String name : effect.opens()) {
            out.printf("%-14s %s%n", label, name);
            label = "";
        }
        if (effect.outcome() == RunningEgress.Outcome.PREVIEWED) {
            out.println("dry run        nothing was written");
            out.flush();
            return 0;
        }
        out.println("granted        to " + running + ", from its next attempt");
        // Said every time, because it is what the operator is about to see: the connection that
        // just failed is not retried by Porelo, and the packet that was dropped is gone.
        out.println(
                "               the attempt that was refused is not retried - the agent's next"
                        + " one goes through");
        if (effect.outcome() == RunningEgress.Outcome.NO_PROJECT_FILE) {
            err.println("porelo: " + effect.detail());
            err.flush();
        } else if (effect.detail() != null) {
            // The file the task's own project keeps: with --task nobody named a project.
            out.println(effect.detail());
        }
        out.flush();
        return 0;
    }

    /**
     * Takes names back from a running task.
     *
     * @param out Where to report.
     * @param err Where to report a refusal.
     * @return Exit code.
     */
    private int narrow(String running, PrintWriter out, PrintWriter err) {

        final RunningEgress.Withdrawal taken =
                new RunningEgress(context)
                        .narrow(
                                running,
                                removeDomains,
                                alsoProject
                                        ? RunningEgress.Scope.RUN_AND_PROJECT
                                        : RunningEgress.Scope.RUN,
                                dryRun,
                                err);

        switch (taken.outcome()) {
            case NOT_RUNNING, FAILED -> {
                err.println("porelo: " + taken.detail());
                err.flush();
                return taken.outcome() == RunningEgress.Outcome.FAILED ? 70 : 2;
            }
            case NO_CHANGE -> {
                out.println("no change      this run was not reaching that");
                out.flush();
                return 0;
            }
            default -> {
                // Narrowed, previewed, or narrowed without the file. All three print what closes.
            }
        }

        String label = "closes";
        for (final String name : taken.closes()) {
            out.printf("%-14s %s%n", label, name);
            label = "";
        }
        if (taken.outcome() == RunningEgress.Outcome.PREVIEWED) {
            out.printf("%-14s %d would come out of the firewall%n", "addresses", taken.addresses());
            out.println("dry run        nothing was written");
            out.flush();
            return 0;
        }
        out.printf("%-14s %d removed from the firewall%n", "addresses", taken.addresses());
        // Said every time, because it is the difference between what this did and what somebody may
        // believe it did. A transfer already running is not cut: the ruleset accepts established
        // traffic without consulting the set again.
        out.println(
                "stopped        new connections only - anything already transferring runs to"
                        + " its end; stop the task to end that");
        if (taken.outcome() == RunningEgress.Outcome.NO_PROJECT_FILE) {
            err.println("porelo: " + taken.detail());
            err.flush();
        } else if (taken.detail() != null) {
            out.println(taken.detail());
        }
        out.flush();
        return 0;
    }

    /**
     * Prints what the project may reach today.
     *
     * @param control What answers it.
     * @param out Where to report.
     * @param err Where to report a project file or a set this machine cannot resolve.
     * @return Exit code.
     */
    private int show(EgressControl control, PrintWriter out, PrintWriter err) {
        final String name =
                projectName != null
                        ? projectName
                        : ProjectSource.chosen(
                                context, offer(err), "porelo shield egress --project <name>");
        if (name == null) {
            // Showing is about a project, so there is nothing to show without one.
            err.println("porelo: say which project, with --project.");
            err.flush();
            return 2;
        }
        try {
            final Project project = GateSupport.byName(context, name);
            out.println("project        " + project.name());
            out.println(
                    "security class "
                            + project.securityClass().name().toLowerCase(java.util.Locale.ROOT));
            EgressReport.reportReachable(
                    project,
                    control.reachable(ProjectSource.require(context, name), repository, agentName),
                    control.refusals(ProjectSource.require(context, name), repository, agentName),
                    ForgeFactsView.shown(context),
                    out);
            out.println("declared in    " + ProjectSource.require(context, name));
            out.flush();
            return 0;
        } catch (ProjectException
                | EgressSetException
                | org.fuin.porelo.agent.api.AgentException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 2;
        }
    }

    /**
     * Prints what a change would do and the section to write for it, or why there is none.
     *
     * @param file The project file the change is for.
     * @param effect What the domain decided.
     * @param out Where to report.
     * @param err Where to report a refusal.
     * @return Exit code.
     */
    private int change(Path file, EgressControl.Effect effect, PrintWriter out, PrintWriter err) {

        switch (effect.outcome()) {
            case UNREADABLE, REFUSED_BY_CLASS, NO_SUCH_SET -> {
                err.println(
                        "porelo: "
                                + effect.detail()
                                + (effect.outcome() == EgressControl.Outcome.NO_SUCH_SET
                                        ? ". The sets are: "
                                                + String.join(
                                                        ", ",
                                                        context.paths()
                                                                .egress()
                                                                .egressSets()
                                                                .all()
                                                                .keySet())
                                        : ""));
                err.flush();
                return 2;
            }
            case NO_CHANGE -> {
                out.println("no change      the file already says that");
                out.flush();
                return 0;
            }
            default -> {
                // Everything below, which all print what the change does first.
            }
        }

        report(effect, out);

        if (effect.cost() != null) {
            out.println("cost           " + effect.cost());
        }
        if (effect.outcome() == EgressControl.Outcome.PREVIEWED) {
            out.println(
                    "dry run        nothing was written; the section to write in " + file + ":");
            out.print(effect.entry());
            out.flush();
            return 0;
        }
        out.flush();
        // Refused, since nothing changed: the file is the person's, and reviewed as theirs.
        err.println("porelo: " + effect.detail());
        // The change applies to the next task. A container's ruleset and resolver are built when it
        // starts and are not reloaded under a running agent.
        err.println(
                "porelo: once written, it applies to the next task, not to one already running");
        err.flush();
        return 2;
    }

    /**
     * Prints the hosts a change opens and closes.
     *
     * @param effect What the change does.
     * @param out Where to report.
     */
    private static void report(EgressControl.Effect effect, PrintWriter out) {
        final int width =
                java.util.stream.Stream.concat(
                                effect.opens().keySet().stream(), effect.closes().keySet().stream())
                        .mapToInt(String::length)
                        .max()
                        .orElse(0);
        String label = "opens";
        for (final Map.Entry<String, String> entry : effect.opens().entrySet()) {
            out.printf("%-14s %-" + width + "s  %s%n", label, entry.getKey(), entry.getValue());
            label = "";
        }
        label = "closes";
        for (final Map.Entry<String, String> entry : effect.closes().entrySet()) {
            out.printf("%-14s %-" + width + "s  %s%n", label, entry.getKey(), entry.getValue());
            label = "";
        }
    }

    /** Who is asked which project: this process's terminal, or nobody without one. */
    Offer.Asker asker = Offer.atTerminal() ? Offer.Asker.terminal() : Offer.Asker.NOBODY;

    private Offer offer(final PrintWriter err) {
        return asker == Offer.Asker.NOBODY ? Offer.NOBODY : new Offer(asker, false, false, err);
    }
}
