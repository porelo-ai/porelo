package org.fuin.porelo.app.gate;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.AccountOwner;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.core.process.PersonWait;
import org.fuin.porelo.core.process.StepLog;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Brings the work of a task started in this checkout back into it, as the branch {@code
 * porelo/<task>}.
 */
@Command(
        name = "approve",
        mixinStandardHelpOptions = true,
        description =
                "Brings the work of a task started in this checkout back into it as the branch porelo/<task>,"
                        + " after showing what comes and asking. Run it in the checkout.")
public class ApproveCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            arity = "0..1",
            paramLabel = "<task>",
            description =
                    "The task whose work to bring back. Default: the one started from this checkout.")
    private @Nullable String task;

    @Option(
            names = {"-y", "--yes"},
            description =
                    "Brings it back without asking, for a script; only with --commit, so what comes"
                            + " is what a person saw.")
    private boolean yes;

    @Option(
            names = "--commit",
            paramLabel = "<id>",
            description =
                    "The full id of the commit to bring back, as an earlier 'porelo approve' showed it."
                            + " Refused when the work has moved past it, so what comes is what you saw.")
    private @Nullable String commit;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final BufferedReader in =
                new BufferedReader(
                        new InputStreamReader(context.input().stream(), StandardCharsets.UTF_8));
        return new CheckoutApproval(
                        context, out, spec.commandLine().getErr(), AccountOwner.current())
                .run(Path.of("."), task, commit, yes, question -> asked(question, out, in));
    }

    /**
     * Asks at the terminal, the only place this question is asked at; a failed read is no answer.
     */
    static @Nullable String asked(
            final String question, final PrintWriter out, final BufferedReader in) {
        try {
            return PersonWait.asked(
                    StepLog.Name.WAIT_QUESTION,
                    () -> {
                        out.print(question + " ");
                        out.flush();
                        return in.readLine();
                    });
        } catch (IOException ex) {
            return null;
        }
    }
}
