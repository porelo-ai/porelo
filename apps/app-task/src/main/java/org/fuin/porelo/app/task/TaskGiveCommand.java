package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.Suggests;
import org.fuin.porelo.app.messaging.AgentWake;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.Shown;
import org.fuin.porelo.app.model.TaskCandidates;
import org.fuin.porelo.app.model.TaskTarget;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Hands a file on this machine to a running task, where the agent reads it in {@code
 * /porelo/files}.
 *
 * <p>The same operation the daemon serves as HandIn, run here at once since the file is here:
 * placed whole, read-only to the agent, and written down - who, when, the name, the size and the
 * sha256, never the content.
 */
@Command(
        name = "give",
        mixinStandardHelpOptions = true,
        description = "Hands a file to a running task: it appears, read-only, in /porelo/files.")
public class TaskGiveCommand implements Callable<Integer>, PoreloFactory.ContextAware, Suggests {

    @Parameters(
            index = "0",
            paramLabel = "TASK",
            description = "A running task, as shown by 'porelo task list'.")
    private String container;

    @Parameters(index = "1", paramLabel = "FILE", description = "The file on this machine.")
    private Path file;

    @Option(
            names = "--as",
            paramLabel = "NAME",
            description = "Its name in /porelo/files. Default: the file's own name.")
    private @Nullable String name;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public List<String> candidates() {
        return TaskCandidates.running(context);
    }

    @Override
    public String candidateLabel() {
        return "running tasks";
    }

    @Override
    public Integer call() {
        // By the container's name or the task's own, as every task command takes it.
        container = TaskTarget.spelled(context, container);
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        if (!TaskCandidates.running(context).contains(container)) {
            err.println(
                    "porelo: no running task named '"
                            + container
                            + "' - a file goes only to a running task; "
                            + Shown.tasks(context));
            err.flush();
            return 69;
        }
        if (!Files.isRegularFile(file)) {
            err.println("porelo: " + file + " is not a file here");
            err.flush();
            return 66;
        }
        final String as = name == null ? String.valueOf(file.getFileName()) : name;
        try {
            final HandIns.HandedFile given =
                    HandIns.of(context)
                            .give(container, as, file, System.getProperty("user.name", ""));
            out.println(
                    "given     "
                            + container
                            + ": /porelo/files/"
                            + given.name()
                            + ", "
                            + given.bytes()
                            + " bytes, sha256 "
                            + given.sha256());
            out.flush();
            // Its agent, when it waits at its prompt; otherwise the daemon's next pass tells it.
            new AgentWake(context).announceFiles(container);
            return 0;
        } catch (HandIns.Refused refused) {
            err.println("porelo: " + refused.getMessage());
            err.flush();
            return 65;
        } catch (IOException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
    }
}
