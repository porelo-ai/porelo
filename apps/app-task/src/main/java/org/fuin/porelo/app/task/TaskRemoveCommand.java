package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.TerminalQuestions;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.Suggests;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Removes a task: its container, its state, and the workspace inside it.
 *
 * <p><strong>Its own verb, not a flag on stop.</strong> Stopping ends an agent's session; removing
 * destroys its work. Those were one command with {@code --purge} between them, which is a verb
 * whose meaning depends on a word people do not read.
 *
 * <p>It refuses a running task rather than stopping one as a side effect, and it refuses a task
 * whose work exists nowhere else. Both refusals are answers, not errors: the caller decides and
 * asks again.
 */
@Command(
        name = "remove",
        mixinStandardHelpOptions = true,
        description = "Removes a stopped task, its container and its workspace.")
public class TaskRemoveCommand implements Callable<Integer>, PoreloFactory.ContextAware, Suggests {

    @Override
    public java.util.List<String> candidates() {
        // Every task, not only the stopped ones: a running task is a refusal with a named way out,
        // and offering no candidate for it would hide that the command applies at all.
        return TaskCandidates.all(context);
    }

    @Override
    public String candidateLabel() {
        return "tasks";
    }

    @Parameters(
            index = "0",
            arity = "0..1",
            paramLabel = "TASK",
            description =
                    "Container name, as shown by 'porelo task list'. Default: the task started from the checkout you stand in.")
    private @org.jspecify.annotations.Nullable String container;

    @Option(
            names = "--rescue",
            description =
                    "Pushes work the agent never handed back to the gate first, under its"
                            + " own ref, so removing the task does not destroy it.")
    private boolean rescue;

    @Option(
            names = "--force",
            description =
                    "Removes it anyway: stops it if it runs, and discards work that never"
                            + " reached the gate.")
    private boolean force;

    @Option(
            names = "--no-input",
            description = "Asks nothing: a refusal names the option, as without a terminal.")
    private boolean noInput;

    @Option(
            names = "--yes",
            description =
                    "Stops or starts the task where that is what removing it needs, without asking; never"
                            + " discards.")
    private boolean yes;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        try {
            return removeTask();
        } catch (TaskReservations.ContainerNameTaken ex) {
            spec.commandLine().getErr().println("porelo: " + ex.getMessage());
            spec.commandLine().getErr().flush();
            return 64;
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException("Cannot resolve an unfinished task", ex);
        }
    }

    private Integer removeTask() throws java.io.IOException {
        TaskTarget.Found found =
                TaskTarget.stoppable(
                        context,
                        container,
                        TaskTarget.resolve(
                                context,
                                container,
                                java.nio.file.Path.of("."),
                                TaskTarget.console(spec.commandLine().getOut())));
        if (found.container() == null
                && container != null
                && org.fuin.porelo.core.project.ContainerName.isTask(container.strip())
                && new TaskReservations(context).pendingRemoval(container.strip())) {
            found = new TaskTarget.Found(container.strip(), "", 0);
        }
        if ((found.reason() == TaskIdentities.Reason.MISSING
                        || found.reason() == TaskIdentities.Reason.MISSING_RECORD)
                && container != null
                && !org.fuin.porelo.core.project.ContainerName.isTask(container.strip())) {
            // A start refused before its container exists, or a container removed outside Porelo,
            // has no identity to find it by, only its claim, which says whether it is unmade.
            final java.util.List<String> unmade =
                    new TaskReservations(context).unmadeNamed(container.strip());
            if (unmade.size() == 1) {
                found = new TaskTarget.Found(unmade.getFirst(), "", 0);
            } else if (unmade.size() > 1) {
                final PrintWriter err = spec.commandLine().getErr();
                err.println(
                        "porelo: unfinished starts of several projects are called "
                                + container.strip()
                                + ": "
                                + String.join(", ", unmade)
                                + "; name one");
                err.flush();
                return TaskTarget.SEVERAL;
            }
        }
        if (found.reason() == TaskIdentities.Reason.MISSING && container != null) {
            final PrintWriter out = spec.commandLine().getOut();
            final PrintWriter err = spec.commandLine().getErr();
            if (!org.fuin.porelo.core.project.ContainerName.isTask(container.strip())) {
                err.println("porelo: '" + container.strip() + "' is not a task Porelo created");
                Suggests.offer(err, this);
                err.flush();
                return 64;
            }
            out.println("No task " + container.strip() + "; nothing to remove.");
            out.flush();
            return 0;
        }
        if (found.container() == null) {
            spec.commandLine().getErr().println("porelo: " + found.refusal());
            if ((Object) this instanceof Suggests suggests) {
                Suggests.offer(spec.commandLine().getErr(), suggests);
            }
            spec.commandLine().getErr().flush();
            return found.code();
        }
        container = found.container();

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        // Decided by TaskControl, which the daemon calls too: a refusal that exists in one caller
        // and not the other is a task removed, over the other surface, with work in it.
        TaskControl.Stopped result = new TaskControl(context).remove(container, rescue, force);
        if (!noInput && (yes || Offer.atTerminal())) {
            // What a refusal would name is offered instead, and the removal tried again after it:
            // at most once per kind of refusal, so a remedy that did not help ends in that refusal
            // rather than in a loop.
            final Offer offer = new Offer(TerminalQuestions.asker(), noInput, yes, err);
            final java.util.Set<TaskControl.Outcome> offered =
                    java.util.EnumSet.noneOf(TaskControl.Outcome.class);
            String next;
            // Nothing a person settles here answers a runtime that could not be asked.
            while (!result.unasked()
                    && !result.resultNotKept()
                    && offered.add(result.outcome())
                    && (next =
                                    nextTry(
                                            result.outcome(),
                                            container,
                                            result.work() == null
                                                    ? ""
                                                    : String.valueOf(result.work()),
                                            offer))
                            != null) {
                switch (next) {
                    case "stop" -> {
                        final TaskControl.Stopped stopped =
                                new TaskControl(context).stop(container);
                        for (final String alive : stopped.surviving()) {
                            err.println("porelo: still running: " + alive);
                        }
                        if (!stopped.recorded()) err.println("porelo: " + stopped.unrecorded());
                        err.flush();
                        if (!stopped.clean() || !stopped.recorded()) return 70;
                    }
                    case "start" ->
                            context.exec()
                                    .applyAsInt(
                                            java.util.List.of(
                                                    PoreloBinary.path(),
                                                    "task",
                                                    "start",
                                                    container,
                                                    "--detach"));
                    case "rescue" -> rescue = true;
                    default -> force = true;
                }
                if (next.equals("start")) {
                    rescue = true;
                }
                result = new TaskControl(context).remove(container, rescue, force);
            }
        }

        if (result.work() != null && result.outcome() != TaskControl.Outcome.NOT_A_TASK) {
            out.println("work      " + result.work() + " that never reached the gate");
        }

        switch (result.outcome()) {
            case NOT_A_TASK -> {
                err.println("porelo: '" + container + "' is not a task Porelo created");
                Suggests.offer(err, this);
                err.flush();
                return 64;
            }
            case STILL_RUNNING -> {
                err.println("porelo: refusing to remove " + container + ": it is running");
                err.println(
                        "       stop it with 'porelo task stop "
                                + container
                                + "' first,"
                                + " or --force to stop and remove it in one step.");
                err.flush();
                return 65;
            }
            case NOTHING_KNOWS -> {
                err.println("porelo: refusing to remove " + container + ": " + result.why());
                if (result.unasked()) {
                    // Force changes nothing here: whether it runs is asked all the same.
                    err.flush();
                    return 69;
                }
                if (result.resultNotKept()) {
                    err.println("       --force removes the task, and its result is lost with it.");
                    err.flush();
                    return 65;
                }
                // Not "start it to see": after a restart the record this needs is the one that is
                // gone, so that advice would name a way out that does not exist in this state.
                err.println("       --force discards it unseen.");
                err.flush();
                return 65;
            }
            case HOLDS_WORK -> {
                err.println(
                        "porelo: refusing to remove " + container + ": it holds " + result.work());
                err.println(
                        "       it exists nowhere else. Use --rescue to push it to the gate"
                                + " first, or --force to discard it.");
                err.flush();
                return 65;
            }
            case RESCUE_NEEDS_IT_RUNNING -> {
                err.println(
                        "porelo: "
                                + container
                                + " is stopped, so its work cannot be pushed."
                                + " Start it with 'porelo task start' first.");
                err.flush();
                return 70;
            }
            case RESCUE_FAILED -> {
                if (result.detail() != null) {
                    err.println("porelo: " + result.detail());
                }
                err.println("porelo: nothing was removed, because the work could not be rescued");
                err.flush();
                return 70;
            }
            case NOTHING_TO_STOP -> {
                out.println("No task " + container + "; nothing to remove.");
                out.flush();
                return 0;
            }
            default -> {
                // Removed, which is everything below.
            }
        }

        if (result.rescuedRef() != null) {
            out.println("rescued   " + result.rescuedRef());
            out.println("          review it with 'porelo gate pending'");
        }
        for (final String alive : result.surviving()) {
            err.println("porelo: still running: " + alive);
        }
        err.flush();
        if (result.removed()) out.println("removed   " + container);
        final Long discarded = result.discarded();
        if (result.removed() && discarded == null) {
            // Said, never left out: a count that could not be read is no count of zero.
            out.println(
                    "discarded an unknown number of files the agent added inside the container -"
                            + " the runtime could not count them");
        } else if (discarded != null && discarded > 0) {
            // The other half of what a removal costs. The workspace has the gate to arrive in; what
            // the agent installed in the container has nowhere at all, and nothing else records
            // that it existed.
            out.println(
                    "discarded "
                            + discarded
                            + " files the agent added inside the"
                            + " container - packages, caches, a built toolchain");
        }
        out.flush();
        return result.clean() ? 0 : 70;
    }

    /**
     * Returns what to do before removing again, where a removal was refused for something a person
     * can settle here: {@code stop}, {@code start}, {@code rescue} or {@code force}; {@code null}
     * when nothing is offered or it was declined. Discarding is destructive: no by default, never
     * by {@code --yes}.
     *
     * @param outcome Why the removal was refused.
     * @param container The task.
     * @param work What it holds that never reached the gate, as said, or "".
     * @param offer Who is asked.
     * @return What to do, or {@code null}.
     */
    static @org.jspecify.annotations.Nullable String nextTry(
            final TaskControl.Outcome outcome,
            final String container,
            final String work,
            final Offer offer) {
        return switch (outcome) {
            case STILL_RUNNING ->
                    offer.confirm(container + " is running", "Stop it, then remove it?", "", false)
                            ? "stop"
                            : null;
            case HOLDS_WORK -> {
                final String chosen =
                        offer.choose(
                                container + " holds " + work + ", which exists nowhere else",
                                java.util.List.of(
                                        "push it to the gate, then remove the task",
                                        "discard it with the task",
                                        "keep the task"),
                                "porelo task remove " + container + " --rescue");
                yield chosen == null || chosen.startsWith("keep")
                        ? null
                        : chosen.startsWith("push") ? "rescue" : "force";
            }
            case NOTHING_KNOWS ->
                    offer.confirm(
                                    container + " is stopped and nothing recorded what it holds",
                                    "Discard it unseen?",
                                    "whatever the task holds, unseen",
                                    true)
                            ? "force"
                            : null;
            case RESCUE_NEEDS_IT_RUNNING ->
                    offer.confirm(
                                    container + " is stopped, so its work cannot be pushed",
                                    "Start it, push its work to the gate, then remove it?",
                                    "",
                                    false)
                            ? "start"
                            : null;
            default -> null;
        };
    }
}
