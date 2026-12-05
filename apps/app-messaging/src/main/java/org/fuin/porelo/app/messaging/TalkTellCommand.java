package org.fuin.porelo.app.messaging;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.TaskTarget;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Puts a person's own words straight into a task's inbox, where its agent reads.
 *
 * <p>Where {@code say} speaks for a person in a task's conversation with a peer, this speaks to the
 * task itself. The text is read from standard input, as {@code say} reads it: a process list is
 * world-readable.
 */
@Command(
        name = "tell",
        mixinStandardHelpOptions = true,
        description =
                "Puts your words into a task's inbox, for its agent. The text is read from stdin.")
public class TalkTellCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(index = "0", paramLabel = "<task>", description = "Container name of the task.")
    private String container;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() throws Exception {
        // By the container's name or the task's own, as every task command takes it.
        container = TaskTarget.spelled(context, container);
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final Talking talking = Talking.of(context);
        if (!talking.reachable(container)) {
            err.println("porelo: " + container + " has no mailbox");
            err.flush();
            return 1;
        }
        final String text = new String(System.in.readAllBytes(), StandardCharsets.UTF_8).strip();
        if (text.isEmpty()) {
            err.println("porelo: nothing to tell - the text is read from standard input");
            err.flush();
            return 1;
        }
        if (!(talking.tell(container, text) instanceof Talking.Delivered told)) {
            // Removed since it was looked at: its mailbox is not made again for the note.
            err.println("porelo: " + container + " has no mailbox");
            err.flush();
            return 1;
        }
        out.println("told      " + told.message() + " - in the task's inbox now");
        // A person's word to this one task: its agent at rest is told it is there, as for a message
        // that names it.
        if (told.woken()) {
            out.println("woken     its agent, at its prompt");
        }
        out.flush();
        return 0;
    }
}
