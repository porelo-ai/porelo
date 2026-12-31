package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.TaskFiles;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/**
 * Reads one folder of a task's container. Started by {@link TaskDownloads} where the container's
 * files can be mounted; mounting them, reading and letting them go again all happen in this one
 * short program, which ends its reading itself before its starter would end it.
 *
 * <p>The question comes on standard input and the answer goes to standard output, both as UTF-8
 * whatever this machine's language setting: a name of the agent's is in both.
 */
@Command(
        name = TaskReadFolderCommand.NAME,
        hidden = true,
        mixinStandardHelpOptions = true,
        description = "Helper: reads one folder of a task's container.")
public class TaskReadFolderCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** Its name. */
    static final String NAME = "read-folder";

    /** The most bytes of a question. */
    private static final int MOST = 1024 * 1024;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        return answer(System.in, System.out, spec.commandLine().getErr(), context.files());
    }

    /**
     * Answers one question.
     *
     * @param in Where the question comes from.
     * @param out Where the answer goes.
     * @param err Where it is said why there is none, or what was left behind.
     * @param files The containers' files.
     * @return The exit code.
     */
    static int answer(
            final InputStream in,
            final OutputStream out,
            final PrintWriter err,
            final TaskFiles files) {
        try {
            final TaskFolder.Question question =
                    TaskFolder.Question.read(
                            new String(in.readNBytes(MOST), StandardCharsets.UTF_8));
            final TaskFolder.Answer answer =
                    files.mounted(
                            question.id(),
                            root -> TaskFolder.list(question, root),
                            left -> err.println("the files stayed mounted: " + left));
            out.write(answer.json().getBytes(StandardCharsets.UTF_8));
            out.flush();
            return 0;
        } catch (final IOException | CommandException | ContainerException ex) {
            err.println(ex.getMessage());
            return 1;
        } finally {
            err.flush();
        }
    }
}
