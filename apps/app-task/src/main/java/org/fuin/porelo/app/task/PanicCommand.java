package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Stops every running task and every helper any of them started.
 *
 * <p><strong>It stops; it never removes.</strong> The reason for reaching for this is that
 * something is going wrong and nobody yet knows what, which is exactly when destroying the evidence
 * is worst: the workspace, the logs and what never reached the gate all survive, and {@code task
 * attach} offers to bring a task back with the work it had. Discarding is a separate decision, made
 * afterwards, by name.
 *
 * <p>No container names, on purpose. Somebody reaching for this is not in a position to list what
 * is running first, and a stop that needs an inventory is one they will get wrong.
 */
@Command(
        name = "panic",
        mixinStandardHelpOptions = true,
        description = "Stops every running task and every helper, without removing anything.")
public class PanicCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(names = "--dry-run", description = "Lists what would be stopped and stops nothing.")
    private boolean dryRun;

    @Spec private CommandSpec spec;

    /** Whether the stop holds unattended starts; 'task stop --all' stops only. */
    private boolean holding = true;

    /**
     * Stops without holding the account's unattended starts, as 'task stop --all' does.
     *
     * @return This command.
     */
    PanicCommand stopOnly() {
        holding = false;
        return this;
    }

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        // The operation itself lives in TaskPanic, which the daemon serves too: this is the one
        // command somebody reaches for without knowing what is wrong, and two implementations of
        // "stop everything" is the last place a difference should be discovered.
        final TaskPanic.Result result = new TaskPanic(context).panic(dryRun, "cli", holding);

        if (result.tasks().isEmpty()) {
            out.println(
                    "nothing is running"
                            + (result.journalled().isEmpty()
                                    ? ""
                                    : "; journalled in " + context.paths().stopJournal()));
            return held(result, out, err) ? 0 : 70;
        }

        if (dryRun) {
            result.tasks()
                    .forEach(
                            task ->
                                    out.println(
                                            "would stop "
                                                    + task.name()
                                                    + " ("
                                                    + task.helpers()
                                                    + " helpers)"));
            return held(result, out, err) ? 0 : 70;
        }

        result.tasks()
                .forEach(
                        task ->
                                out.println(
                                        "stopped   "
                                                + task.name()
                                                + " ("
                                                + task.helpers()
                                                + " helpers)"));
        final List<String> surviving = result.surviving();

        out.println();
        out.println("stopped   " + result.clean() + " of " + result.tasks().size() + " tasks");
        // Never removed, and said every time: an operator who believes this cleaned up would go
        // looking for work that is still exactly where it was.
        out.println(
                "kept      every workspace, log and unpushed commit; 'porelo task list' shows"
                        + " them, 'porelo task attach <name>' offers to bring one back");
        out.println(
                result.journalled().isEmpty()
                        ? "journal   could not be written to " + context.paths().stopJournal()
                        : "journal   " + context.paths().stopJournal());
        final boolean held = held(result, out, err);

        result.unrecorded().forEach(why -> err.println("porelo: " + why));
        err.flush();
        if (!surviving.isEmpty()) {
            // Named rather than counted: these are processes an operator has to kill themselves.
            surviving.forEach(alive -> err.println("porelo: still running: " + alive));
            err.flush();
            return 70;
        }
        return result.unrecorded().isEmpty() && held ? 0 : 70;
    }

    /**
     * Says what holds the account's unattended starts after the stop, or what a stop would hold.
     *
     * @return false when the hold, or its event, could not be written: the stop happened, and the
     *     command says so with a non-zero exit.
     */
    private boolean held(
            final TaskPanic.Result result, final PrintWriter out, final PrintWriter err) {
        final StartsHolds.@org.jspecify.annotations.Nullable Hold hold = result.hold();
        if (!holding) {
            // 'task stop --all' holds nothing, so it says nothing of a hold either.
            return true;
        }
        if (result.previewed()) {
            out.println(
                    hold == null
                            ? "would hold every unattended start of this account until 'porelo"
                                    + " lift emergency'"
                            : "held      unattended starts of this account, since "
                                    + hold.since()
                                    + "; 'porelo lift emergency' lets them go on");
            out.flush();
            return true;
        }
        if (hold != null) {
            out.println(
                    "held      unattended starts of this account, since "
                            + hold.since()
                            + "; attended starts go on, and 'porelo lift emergency' lets them go"
                            + " on");
        }
        out.flush();
        final @org.jspecify.annotations.Nullable String failed = result.holdFailed();
        if (failed == null) {
            return true;
        }
        err.println(
                hold == null
                        ? "porelo: unattended starts are not held: " + failed
                        : "porelo: unattended starts are held, but " + failed);
        err.flush();
        return false;
    }
}
