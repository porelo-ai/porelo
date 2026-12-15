package org.fuin.porelo.app.messaging;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.model.TaskTarget;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Says whether a task's record still holds together.
 *
 * <p>The question an operator asks after something went wrong: was this mailbox tampered with. It
 * is answered by walking rather than by trusting a flag somebody could set.
 */
@Command(
        name = "verify",
        mixinStandardHelpOptions = true,
        description = "Walks the record and names the first entry that does not check out.")
public class TalkVerifyCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(index = "0", paramLabel = "<task>", description = "Container name of the task.")
    private String container;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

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
        final Mailbox mailbox = new Mailbox(context.paths().messaging().mailbox(container));
        if (!mailbox.exists()) {
            err.println("porelo: " + container + " has no mailbox");
            err.flush();
            return 1;
        }
        final MessageVerify.Report report =
                new MessageVerify()
                        .check(mailbox, MessageSigners.of(context, container, null)::certified);
        out.println(
                "record    "
                        + report.lines()
                        + " line(s), "
                        + report.signatures()
                        + " signature(s) checked");
        if (report.faults().isEmpty()) {
            out.println("intact");
            out.flush();
            return 0;
        }
        out.flush();
        report.faults()
                .forEach(
                        fault -> err.println("broken    " + fault.what() + " - " + fault.detail()));
        err.flush();
        // A failure, because this command exists to be run by something that acts on the answer.
        return 1;
    }
}
