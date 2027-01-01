package org.fuin.porelo.app.messaging;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.taskstate.TaskProtection;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Lists what in this task's mailbox waits for a person, or is kept because nobody may send it.
 *
 * <p>The same list the daemon's {@code Held} answers, found exactly as {@code talk read} and {@code
 * talk release} find a message: held ones, ones the filter refused, and ones it could not check -
 * each with where it stands and why, never with what it says. Reading one is {@code talk read}.
 */
@Command(
        name = "held",
        mixinStandardHelpOptions = true,
        description =
                "Lists the messages waiting for a person, and the ones kept that nobody may send.")
public class TalkHeldCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(index = "0", paramLabel = "<task>", description = "Container name of the task.")
    private String container;

    @Option(
            names = "--json",
            description =
                    "Prints one JSON array, an entry per message with where it stands and why,"
                            + " never what it says.")
    private boolean json;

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
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        if (!mailbox.exists()) {
            spec.commandLine().getErr().println("porelo: " + container + " has no mailbox");
            spec.commandLine().getErr().flush();
            return 1;
        }
        final List<MessageRead.Held> listed = new MessageRead().list(mailbox);
        if (json) {
            out.println(
                    org.fuin.porelo.contracts.base.Json.write(
                            listed.stream().map(TalkHeldCommand::entry).toList()));
            out.flush();
            return 0;
        }
        if (listed.isEmpty()) {
            out.println("nothing held");
        }
        for (final MessageRead.Held held : listed) {
            final TaskProtection sender = held.sender();
            // Everything shown is escaped: peer and reason come from files a task or a filter
            // wrote.
            out.println(
                    TerminalText.line(held.message())
                            + "   "
                            + held.standing()
                            + (held.mark().isEmpty() ? "" : "   " + TerminalText.line(held.mark()))
                            + (sender != null && sender.weaker()
                                    ? "   " + TaskProtection.WEAKER
                                    : "")
                            + (held.direction().isEmpty() ? "" : "   " + held.direction())
                            + (held.peer().isEmpty() ? "" : "   " + TerminalText.line(held.peer()))
                            + (held.reason().isEmpty()
                                    ? ""
                                    : "   " + TerminalText.line(held.reason())));
        }
        out.flush();
        return 0;
    }

    /** One held message as a program reads it: every field but its text. */
    private static Map<String, Object> entry(final MessageRead.Held held) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("message", held.message());
        entry.put("standing", held.standing());
        entry.put("id", held.id());
        entry.put("role", held.role());
        entry.put("peer", held.peer());
        entry.put("kind", held.kind());
        entry.put("at", held.at());
        entry.put("reason", held.reason());
        entry.put("cause", held.cause());
        entry.put(
                "explanations",
                held.explanations().stream()
                        .map(org.fuin.porelo.contracts.daemon.messaging.HeldExplanation::toDocument)
                        .toList());
        entry.put("direction", held.direction());
        entry.put("mark", held.mark());
        final TaskProtection sender = held.sender();
        if (sender != null) {
            sender.into(entry);
        }
        return entry;
    }
}
