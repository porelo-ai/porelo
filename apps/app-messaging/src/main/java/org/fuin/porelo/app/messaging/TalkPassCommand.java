package org.fuin.porelo.app.messaging;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.Mailbox;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.TaskIdentities;
import org.fuin.porelo.app.model.GateSupport;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Moves a task's messages along once: out through the filter and a transport, in through the
 * signature check, and the filter's answers into the agent's inbox.
 *
 * <p>By hand, for now. Nothing runs this on a schedule yet, which is worth knowing rather than
 * discovering: a message sits in the outbox until somebody - or later the daemon - moves it.
 */
@Command(
        name = "pass",
        mixinStandardHelpOptions = true,
        description = "Moves this task's messages along once.")
public class TalkPassCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(index = "0", paramLabel = "<task>", description = "Container name of the task.")
    private String container;

    @Option(
            names = {"-p", "--project"},
            paramLabel = "<name>",
            description =
                    "The project whose peers apply, as 'porelo project list' prints it."
                            + " Default: the task's own.")
    private @Nullable String projectName;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    private final java.util.function.Function<PoreloContext, ReviewReplies> replies;

    /**
     * Constructor with what takes a task's reply in a review thread. The command line's assembly
     * adds this command, since only it knows the review's parts.
     *
     * @param replies Makes the reply path for the machine the command is given.
     */
    public TalkPassCommand(
            final java.util.function.Function<PoreloContext, ReviewReplies> replies) {
        this.replies = java.util.Objects.requireNonNull(replies, "replies");
    }

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() throws Exception {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        if (projectName != null
                && !projectName.matches(org.fuin.porelo.core.project.Project.NAME_PATTERN)) {
            err.println("porelo: the project given is no project name");
            return 64;
        }
        if (!container.matches(
                org.fuin.porelo.runtime.ContainerName.isPorelo(container)
                        ? org.fuin.porelo.runtime.ContainerName.NAME_PATTERN
                        : org.fuin.porelo.core.project.Project.TASK_NAME_PATTERN)) {
            err.println("porelo: " + container + " is no task's container name");
            err.flush();
            return 64;
        }
        final TaskIdentities.Result selected =
                new TaskIdentities(context).lookup(container, projectName);
        if (!(selected instanceof TaskIdentities.Found found)) {
            final var refusal = (TaskIdentities.Refused) selected;
            err.println(
                    "porelo: "
                            + container
                            + ": "
                            + refusal.said()
                            + "; name a task with verified ownership");
            err.flush();
            return 66;
        }
        container = found.identity().container();
        projectName = found.identity().project();
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        if (!mailbox.exists()) {
            err.println("porelo: " + container + " has no mailbox");
            err.flush();
            return 1;
        }
        final String project = found.identity().project();
        // As the daemon's pass does it: the project's conversation first, the task's siblings as
        // its peers, and sending as the task - so a pass by hand and one by the timer cannot
        // disagree. Read first, so a project whose file is gone stops here and is named, rather
        // than passing with no peers.
        // The project given, never one derived again from the container's name, which may name
        // none: a removed task of a project whose name begins another's, say.
        final org.fuin.porelo.core.project.Project resolved = GateSupport.byName(context, project);
        final MessageWatch watch =
                new MessageWatch(context, java.time.Duration.ZERO, replies.apply(context));
        // The daemon's own pass, marks and all: one made here sent an unverified task's line
        // unmarked where the daemon marked it.
        final MessagePass pass = watch.pass();
        watch.conversations(pass, java.util.List.of(mailbox.root()), resolved)
                .forEach(failure -> err.println("porelo: " + TalkReadCommand.shown(failure)));
        final MessageSigners keys = MessageSigners.of(context, container, resolved);
        final MessagePass.Report report =
                pass.run(
                        mailbox,
                        watch.withSiblings(resolved, container),
                        keys::own,
                        keys,
                        Moderation.of(context, resolved));

        report.polled()
                .failures()
                .forEach(
                        (transport, why) ->
                                err.println(
                                        "transport "
                                                + transport
                                                + " - "
                                                + TalkReadCommand.shown(why)));
        if (!report.polled().arrivals().isEmpty()) {
            out.println(
                    "fetched   "
                            + report.polled().arrivals().size()
                            + " by "
                            + String.join(
                                    ", ",
                                    new java.util.TreeSet<>(report.polled().arrivals().values())));
        }
        out.println("taken     " + report.taken().size());
        if (!report.filtered().ran()) {
            // Not a warning among others: this is the reason nothing left, and it is the state an
            // operator has to act on.
            err.println("porelo: " + TalkReadCommand.shown(report.filtered().detail()));
            err.flush();
        } else if (!report.filtered().detail().isEmpty()) {
            err.println("porelo: " + TalkReadCommand.shown(report.filtered().detail()));
            err.flush();
        }
        out.println(
                "queued    "
                        + report.dispatched().queued().size()
                        + (report.dispatched().held().isEmpty()
                                ? ""
                                : ", held " + report.dispatched().held().size()));
        report.sent()
                .forEach(
                        (transport, result) ->
                                out.println(
                                        "sent      "
                                                + result.sent().size()
                                                + " by "
                                                + transport
                                                + (result.deferred().isEmpty()
                                                        ? ""
                                                        : ", "
                                                                + result.deferred().size()
                                                                + " waiting")
                                                + (result.refused().isEmpty()
                                                        ? ""
                                                        : ", "
                                                                + result.refused().size()
                                                                + " refused")));
        report.sent()
                .forEach(
                        (transport, result) -> {
                            if (!result.waiting().isEmpty()) {
                                err.println(
                                        "porelo: "
                                                + transport
                                                + " waits: "
                                                + TalkReadCommand.shown(result.waiting()));
                                err.flush();
                            }
                        });
        out.println(
                "delivered "
                        + report.delivered().delivered().size()
                        + (report.delivered().held().isEmpty()
                                ? ""
                                : ", held " + report.delivered().held().size()));
        report.delivered()
                .held()
                .forEach(
                        held ->
                                err.println(
                                        "held      "
                                                + TalkReadCommand.shown(held.message())
                                                + " - "
                                                + TalkReadCommand.shown(held.reason())));
        report.delivered()
                .duplicates()
                .forEach(
                        repeat ->
                                out.println(
                                        "dropped   "
                                                + repeat.message()
                                                + " - "
                                                + repeat.id()
                                                + " was delivered before"));
        out.println("answers   " + report.bounced().size());
        out.flush();
        err.flush();
        return 0;
    }
}
