package org.fuin.porelo.app.gate;

import java.io.PrintWriter;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.gate.review.Decision;
import org.fuin.porelo.gate.review.Direction;
import org.fuin.porelo.gate.review.Held;
import org.fuin.porelo.gate.review.HeldState;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.HoldRefused;
import org.fuin.porelo.gate.review.ReviewHolds;
import org.fuin.porelo.gate.review.Task;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/** Decides one held review item, if its content is still the one shown. */
@Command(
        name = "decide",
        mixinStandardHelpOptions = true,
        description =
                "Decides one held review item: release or refuse an outgoing one, pass or dismiss"
                        + " an incoming one, if its digest is still the one shown. A release waits"
                        + " for the answer and says when the item did not go out.")
public class GateDecideCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            paramLabel = "<task>",
            description = "The task, by its own name or its container's.")
    private String task;

    @Parameters(index = "1", paramLabel = "<id>", description = "The held item's id.")
    private String id;

    @Parameters(
            index = "2",
            paramLabel = "<decision>",
            description = "release, refuse, pass or dismiss.")
    private String decision;

    @Option(
            names = "--digest",
            paramLabel = "<digest>",
            required = true,
            description = "The digest 'porelo gate held' showed for the item.")
    private String digest;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    private @Nullable ReviewHolds holds;

    private ReleasedDelivery.@Nullable Daemon daemon;

    private ReleasedDelivery.Pause pause = ReleasedDelivery::sleep;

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
     * Uses this daemon and this wait instead of the machine's.
     *
     * @param daemon Is told of a release.
     * @param pause Waits between two looks.
     */
    void use(final ReleasedDelivery.Daemon daemon, final ReleasedDelivery.Pause pause) {
        this.daemon = daemon;
        this.pause = pause;
    }

    @Override
    public Integer call() {
        final PrintWriter err = spec.commandLine().getErr();
        if (!task.matches(Task.NAME)) {
            err.println("porelo: the task given is no task's container name");
            err.flush();
            return 64;
        }
        final Decision decided;
        try {
            decided = HeldItemRows.decision(decision);
        } catch (IllegalArgumentException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 64;
        }
        try {
            final ReviewHolds used =
                    holds == null ? new HoldJournal(context.paths().gate().reviewHolds()) : holds;
            final TaskTarget.Found meant =
                    holds == null ? HeldTask.of(context, task) : HeldTask.taken(task);
            if (HeldTask.several(meant)) {
                err.println("porelo: " + TerminalText.line(meant.refusal()));
                err.flush();
                return meant.code();
            }
            // A name no task has is refused by the store, as an item it does not hold.
            final String container = Objects.requireNonNullElse(meant.container(), task);
            if (decided == Decision.RELEASE) {
                return released(used, container, err);
            }
            used.decide(container, id, digest, decided);
            return 0;
        } catch (ContractException ex) {
            // The daemon's own refusal, by the names the store's have.
            err.println("porelo: " + TerminalText.line(ex.error()) + ": " + TerminalText.line(id));
            err.flush();
            return 70;
        } catch (HoldRefused ex) {
            err.println("porelo: " + ex.reason().wireName() + ": " + TerminalText.line(ex.id()));
            err.flush();
            return 70;
        } catch (IllegalArgumentException ex) {
            // A decision for the other direction: the person named the wrong one.
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            return 64;
        } catch (RuntimeException ex) {
            err.println("porelo: " + TerminalText.line(String.valueOf(ex.getMessage())));
            err.flush();
            return 70;
        }
    }

    /** Releases the item and says when it did not arrive. */
    private int released(final ReviewHolds used, final String container, final PrintWriter err)
            throws HoldRefused {
        final Held shown = used.find(container, id).orElse(null);
        final ReleasedDelivery.Daemon told =
                daemon == null ? ReleasedDelivery.Daemon.of(context) : daemon;
        // What the store refuses is refused by it, in its words; only a release that can be taken
        // goes through the daemon, which sends it at once.
        final boolean sent =
                shown != null
                        && shown.direction() == Direction.OUTGOING
                        && shown.digest().equals(digest)
                        && told.release(shown);
        if (!sent) {
            used.decide(container, id, digest, Decision.RELEASE);
            err.println(
                    "porelo: released, and not sent yet: porelod does not answer, and it is what"
                            + " sends it; start porelod, and 'porelo gate held' shows the item"
                            + " again if it does not arrive");
            err.flush();
            return 0;
        }
        final Held now = new ReleasedDelivery(used, pause).awaited(container, id);
        final String undelivered = Undelivered.said(now);
        if (undelivered != null) {
            err.println("porelo: " + undelivered);
            if (now.state() == HeldState.NOT_DELIVERED) {
                err.println(
                        "porelo: it waits for your decision again; 'porelo gate held "
                                + TerminalText.line(task)
                                + "' shows it");
            }
            err.flush();
            return 70;
        }
        if (now.state() == HeldState.SENDING) {
            err.println(
                    "porelo: released, and still being sent: the forge has not answered yet, so"
                            + " the comment may be there already; 'porelo gate held' shows the item"
                            + " again if nothing says that it arrived");
            err.flush();
        } else if (ReleasedDelivery.underway(now)) {
            err.println(
                    "porelo: released, and not sent yet: porelod has not come to it; 'porelo gate"
                            + " held' shows the item again if it does not arrive");
            err.flush();
        }
        return 0;
    }
}
