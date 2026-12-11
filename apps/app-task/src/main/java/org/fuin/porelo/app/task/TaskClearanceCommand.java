package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.AccountOwner;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.Suggests;
import org.fuin.porelo.app.model.TaskCandidates;
import org.fuin.porelo.app.model.TaskTarget;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Turns enforcement on or off on a task that is already running.
 *
 * <p>The state was chosen when the task started and could not be changed, so somebody watching a
 * task ask about the same host for the twentieth time had to stop it and start again to make it
 * stop.
 */
@Command(
        name = "clearance",
        mixinStandardHelpOptions = true,
        description = "Changes what a running task does about a blocked connection.")
public class TaskClearanceCommand
        implements Callable<Integer>, PoreloFactory.ContextAware, Suggests {

    @Parameters(index = "0", paramLabel = "<task>", description = "Container name.")
    private String task;

    @Parameters(index = "1", paramLabel = "<mode>", description = "prompt, allow, deny or off.")
    private String mode;

    @Option(names = "--dry-run", description = "Says what would happen and changes nothing.")
    private boolean dryRun;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public List<String> candidates() {
        // Only the ones that are up. This changes enforcement on a RUNNING task, so a stopped one
        // offered here is a name that cannot be used.
        return TaskCandidates.running(context);
    }

    @Override
    public String candidateLabel() {
        return "running tasks";
    }

    @Override
    public Integer call() {
        // By the container's name or the task's own, as every task command takes it.
        task = TaskTarget.spelled(context, task);

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        final RunningClearance.Result result =
                RunningClearance.set(context, task, mode, dryRun, out, AccountOwner.current());
        out.flush();

        switch (result.outcome()) {
            case CHANGED -> out.println("clearance " + result.was() + " -> " + result.now());
            case UNCHANGED -> out.println("clearance already " + result.was() + ", unchanged");
            case PREVIEWED ->
                    out.println("would change clearance " + result.was() + " -> " + result.now());
            default -> {
                err.println("porelo: " + result.detail());
                err.flush();
                return result.outcome() == RunningClearance.Outcome.FAILED ? 70 : 69;
            }
        }
        out.flush();
        return 0;
    }
}
