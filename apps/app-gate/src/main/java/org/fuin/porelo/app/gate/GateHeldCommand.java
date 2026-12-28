package org.fuin.porelo.app.gate;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Predicate;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.ReviewHolds;
import org.fuin.porelo.gate.review.Task;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Lists the review items held for the owner account's decision. */
@Command(
        name = "held",
        mixinStandardHelpOptions = true,
        description =
                "Lists the review items held for your decision, both ways, oldest first: each with"
                        + " its destination, operation, pinned commit, digest and exact text.")
public class GateHeldCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            arity = "0..1",
            paramLabel = "<task>",
            description =
                    "The task, by its own name or its container's. Default: every task of this machine.")
    private @Nullable String task;

    @Option(names = "--json", description = "Prints the items as a JSON array of HeldItem.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    private @Nullable ReviewHolds holds;

    private @Nullable Predicate<String> known;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Uses this store instead of the machine's.
     *
     * @param holds The held items.
     */
    void use(final ReviewHolds holds) {
        this.holds = holds;
    }

    /**
     * Uses this store and this answer to whether a name is a task of the machine.
     *
     * @param holds The held items.
     * @param known Whether a container name is a task of this machine.
     */
    void use(final ReviewHolds holds, final Predicate<String> known) {
        this.holds = holds;
        this.known = known;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final String named = task;
        if (named != null && !named.matches(Task.NAME)) {
            err.println("porelo: the task given is no task's container name");
            err.flush();
            return 64;
        }
        final String container;
        try {
            final TaskTarget.Found meant = named == null ? null : found(named);
            if (meant != null && HeldTask.several(meant)) {
                err.println("porelo: " + TerminalText.line(meant.refusal()));
                err.flush();
                return meant.code();
            }
            container = meant == null ? null : meant.container();
        } catch (RuntimeException ex) {
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            return 70;
        }
        if (named != null && container == null) {
            // "Nothing held" would read as an answer about a task that is not there.
            err.println(
                    "porelo: no task called "
                            + TerminalText.line(named)
                            + "; 'porelo task list' names this machine's tasks");
            err.flush();
            return 69;
        }
        try {
            final ReviewHolds used =
                    holds == null ? new HoldJournal(context.paths().gate().reviewHolds()) : holds;
            final ReviewHolds.Undecided found =
                    container == null
                            ? used.everyUndecided()
                            : new ReviewHolds.Undecided(used.undecided(container), List.of());
            final List<org.fuin.porelo.gate.review.Held> undecided = found.items();
            for (final String entry : found.unreadable()) {
                err.println(
                        "porelo: the held items of "
                                + TerminalText.line(entry)
                                + " cannot be read; porelo doctor names it too");
            }
            err.flush();
            // Nothing listed and something not read is no answer at all; anything listed is one.
            if (undecided.isEmpty() && !found.unreadable().isEmpty()) {
                return 70;
            }
            if (json) {
                final List<Map<String, Object>> rows = new ArrayList<>();
                undecided.forEach(held -> rows.add(HeldItemRows.row(held)));
                out.println(Json.write(rows));
            } else {
                out.print(HeldItemRows.shown(undecided));
            }
            out.flush();
            return 0;
        } catch (RuntimeException ex) {
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            return 70;
        }
    }

    /** A task of this machine keeps its record until it is removed. */
    private TaskTarget.Found found(final String named) {
        final Predicate<String> given = known;
        if (given != null) {
            return given.test(named)
                    ? HeldTask.taken(named)
                    : new TaskTarget.Found(null, "", TaskTarget.NONE);
        }
        return HeldTask.of(context, named);
    }
}
