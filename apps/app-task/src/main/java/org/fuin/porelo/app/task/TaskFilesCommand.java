package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.Suggests;
import org.fuin.porelo.app.model.HandIns;
import org.fuin.porelo.app.model.TaskTarget;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Prints every file handed to a task under that name, taken back or replaced too - also once the
 * task is gone.
 *
 * <p>The record names the files and never holds their content; it says what Porelo did, so a file
 * copied into a container by other means is not in it.
 */
@Command(
        name = "files",
        mixinStandardHelpOptions = true,
        description =
                "Shows every file handed to a task, also after it is gone: who, when, size and sha256.")
public class TaskFilesCommand implements Callable<Integer>, PoreloFactory.ContextAware, Suggests {

    @Parameters(
            index = "0",
            paramLabel = "TASK",
            description = "A task's name, as 'porelo task list' showed it.")
    private String container;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public List<String> candidates() {
        return TaskCandidates.all(context);
    }

    @Override
    public String candidateLabel() {
        return "tasks";
    }

    @Override
    public Integer call() {
        // By the container's name or the task's own, as every task command takes it.
        container = TaskTarget.spelled(context, container);
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final List<HandIns.Entry> record;
        try {
            record = HandIns.of(context).record(container);
        } catch (IOException ex) {
            err.println(
                    "porelo: could not read what was handed to "
                            + container
                            + ": "
                            + ex.getMessage());
            err.flush();
            return 70;
        }
        if (record.isEmpty()) {
            out.println("nothing was handed to " + container);
            out.flush();
            return 0;
        }
        out.printf(
                "%-20s  %-10s  %-12s  %-12s  %10s  %-16s  %s%n",
                "WHEN", "EVENT", "BY", "RUN", "BYTES", "SHA256", "NAME");
        for (final HandIns.Entry entry : record) {
            final HandIns.HandedFile file = entry.file();
            out.printf(
                    "%-20s  %-10s  %-12s  %-12s  %10d  %-16s  %s%n",
                    file.at(),
                    entry.event(),
                    file.by(),
                    file.run().length() > 12 ? file.run().substring(0, 12) : file.run(),
                    file.bytes(),
                    file.sha256().substring(0, Math.min(16, file.sha256().length())),
                    file.name());
            if (file.from() != null) {
                // On a line of its own, which no file's name can imitate.
                out.println("    fetched from " + file.from() + ", as porelo-mcp reported");
            }
        }
        out.println();
        out.println(
                "What Porelo handed in. A file copied into a container by other means, such as podman cp, is not"
                        + " here.");
        out.flush();
        return 0;
    }
}
