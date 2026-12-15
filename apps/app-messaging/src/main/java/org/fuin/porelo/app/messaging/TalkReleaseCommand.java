package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.AccountOwner;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.model.TaskTarget;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Sends a held message on its way, or refuses it for good.
 *
 * <p>The two halves of one decision, in one place, because an operator looking at a hold list is
 * deciding between them and not looking for two commands.
 */
@Command(
        name = "release",
        mixinStandardHelpOptions = true,
        description =
                "Releases a held message, or one the filter refused, after reading it; or refuses it.")
public class TalkReleaseCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(index = "0", paramLabel = "<task>", description = "Container name of the task.")
    private String container;

    @Parameters(
            index = "1",
            paramLabel = "<id>",
            description = "Message id or file name, as 'talk held' lists it.")
    private String id;

    @Option(names = "--refuse", description = "Refuses it for good. The sender is told.")
    private boolean refuse;

    @Option(
            names = "--reason",
            description =
                    "With --refuse: why, in your words, read from standard input like"
                            + " 'talk say' reads its text - a process list is world-readable. The sender is told them.")
    private boolean reason;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() throws IOException {
        // By the container's name or the task's own, as every task command takes it.
        container = TaskTarget.spelled(context, container);
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        if (!mailbox.exists()) {
            err.println("porelo: " + container + " has no mailbox");
            err.flush();
            return 1;
        }
        final String said =
                reason
                        ? new String(
                                        System.in.readAllBytes(),
                                        java.nio.charset.StandardCharsets.UTF_8)
                                .strip()
                        : null;
        final MessageRelease.Result result =
                new MessageRelease()
                        .because(said)
                        .enrolledIn(MessageRelease.enrolled(context, container))
                        .reading(ReadingTasks.readsAnothersWork(context, container))
                        .decide(
                                mailbox,
                                id,
                                refuse,
                                MessageRelease.peersOf(context, container),
                                AccountOwner.current());
        return switch (result.outcome()) {
            case RELEASED -> {
                out.println(
                        "released  "
                                + TerminalText.line(result.message())
                                + " - "
                                + (result.detail().isEmpty()
                                        ? "the next pass sends it; only a peer set to deny still refuses it"
                                        : TerminalText.line(result.detail())));
                out.flush();
                yield 0;
            }
            case DELIVERED_DESPITE_FILTER -> {
                // Said as what it is, never as 'released': the filter refused it and a person sent
                // it.
                out.println(
                        "delivered "
                                + TerminalText.line(result.message())
                                + " despite the filter's refusal, as you decided;"
                                + " a peer that checks what it receives may refuse it again");
                out.flush();
                yield 0;
            }
            case NOT_DELIVERABLE -> {
                err.println(
                        "porelo: "
                                + TerminalText.line(result.message())
                                + " cannot be sent: "
                                + TerminalText.line(result.detail()));
                err.flush();
                yield 1;
            }
            case REFUSED -> {
                out.println(
                        "refused   "
                                + TerminalText.line(result.message())
                                + " - the sender has been told");
                out.flush();
                yield 0;
            }
            case AMBIGUOUS -> {
                err.println(
                        "porelo: more than one held message answers to '"
                                + id
                                + "'; name the file instead");
                err.flush();
                yield 1;
            }
            case NO_SUCH_MESSAGE -> {
                err.println("porelo: nothing held in " + container + " is called '" + id + "'");
                err.flush();
                yield 1;
            }
        };
    }
}
