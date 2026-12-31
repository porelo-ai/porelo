package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.TerminalQuestions;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.cli.Suggests;
import org.fuin.porelo.app.cli.TerminalText;
import org.fuin.porelo.app.model.Shown;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.runtime.ContainerSummary;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Takes a file out of a task, running or stopped, into a new file on this machine.
 *
 * <p>The same operation the daemon serves as TakeOut, run here at once since the file comes here.
 * What comes out is the agent's, so the person is reminded of it first, and the new file's name is
 * the one the person typed, never one the task chose.
 */
@Command(
        name = "take-out",
        mixinStandardHelpOptions = true,
        description =
                "Takes a file out of a task, running or stopped, into a new file on this machine.")
public class TaskTakeOutCommand implements Callable<Integer>, PoreloFactory.ContextAware, Suggests {

    private static final String REMINDER =
            "This file comes from an agent. It may do harm when it is opened or run.";

    private static final String ACCEPT = "--accept-reminder";

    @Parameters(
            index = "0",
            paramLabel = "TASK",
            description = "A task, running or stopped, as shown by 'porelo task list'.")
    private String container;

    @Parameters(
            index = "1",
            paramLabel = "PATH",
            description = "The file in the task, by its whole path from '/'.")
    private String path;

    @Parameters(
            index = "2",
            arity = "0..1",
            paramLabel = "DESTINATION",
            description =
                    "The new file, or a folder that is there. Default: the file's name in the"
                            + " current folder.")
    private @Nullable String destination;

    @Option(
            names = ACCEPT,
            description =
                    "Takes the file without asking: you know that it comes from an agent and may do"
                            + " harm when it is opened or run.")
    private boolean acceptReminder;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    private final Offer.Asker asker;

    /** Asks at this process's terminal, or nobody without one. */
    public TaskTakeOutCommand() {
        this(Offer.atTerminal() ? TerminalQuestions.asker() : Offer.Asker.NOBODY);
    }

    /**
     * Constructor with who is asked.
     *
     * @param asker Who.
     */
    TaskTakeOutCommand(final Offer.Asker asker) {
        this.asker = asker;
    }

    @Override
    public void setContext(final PoreloContext context) {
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
        final String task = TaskTarget.spelled(context, container);
        final Optional<ContainerSummary> found =
                context.containers().poreloTasks().stream()
                        .filter(each -> each.name().equals(task))
                        .findFirst();
        if (found.isEmpty()) {
            return refused(69, "no task named '" + task + "'; " + Shown.tasks(context));
        }
        final String asked = TaskPathText.asked(path);
        if (asked == null || asked.equals("/")) {
            return refused(65, "'" + path + "' is no whole path of a file in a task");
        }
        final Path file;
        try {
            file = file(asked.substring(asked.lastIndexOf('/') + 1));
        } catch (final InvalidPathException ex) {
            return refused(65, "'" + ex.getInput() + "' cannot be a file's name here");
        }
        final Path folder = file.getParent();
        if (folder == null || !Files.isDirectory(folder)) {
            return refused(73, folder + " is no folder here");
        }
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return refused(73, there(file));
        }
        if (!accepted()) {
            return 65;
        }
        return taken(task, found.get().running(), asked, file);
    }

    /** The new file: the one named, or the name asked for in the folder named. */
    private Path file(final String name) {
        final Path named = Path.of(destination == null ? "" : destination).toAbsolutePath();
        final boolean folder =
                destination == null || destination.endsWith("/") || Files.isDirectory(named);
        return (folder ? named.resolve(name) : named).normalize();
    }

    /** Reminds the person, and asks where nobody accepted it already. */
    private boolean accepted() {
        final PrintWriter err = spec.commandLine().getErr();
        err.println(REMINDER);
        err.flush();
        if (acceptReminder) {
            return true;
        }
        final String answer = asker.ask("Take it out? [y/N]");
        if (answer == null) {
            refused(65, "nobody can be asked here, so nothing was taken; accept it with " + ACCEPT);
            return false;
        }
        if (!List.of("y", "yes").contains(answer.strip().toLowerCase(Locale.ROOT))) {
            refused(65, "nothing was taken");
            return false;
        }
        return true;
    }

    private int taken(
            final String task, final boolean running, final String asked, final Path file) {
        try {
            final String said =
                    new TaskDownloads(TaskDownloads.Parts.of(context))
                            .whole(
                                    task,
                                    running,
                                    asked,
                                    System.getProperty("user.name", ""),
                                    whole -> {
                                        NewFile.make(
                                                file, whole.bytes(), whole.sha256(), whole::to);
                                        return whole.bytes() + " bytes, sha256 " + whole.sha256();
                                    });
            final PrintWriter out = spec.commandLine().getOut();
            out.println(shown("taken     " + task + ": " + asked + " to " + file + ", " + said));
            out.flush();
            return 0;
        } catch (final TaskDownloads.Refused refused) {
            return refused(refused, task, asked);
        } catch (final FileAlreadyExistsException ex) {
            return refused(73, there(file));
        } catch (final IOException ex) {
            return refused(70, "the file cannot be taken out: " + ex.getMessage());
        }
    }

    private int refused(final TaskDownloads.Refused why, final String task, final String asked) {
        return switch (why.why()) {
            case NO_SUCH_PATH -> refused(66, "there is no " + asked + " in " + task);
            case NOT_A_PLAIN_FILE ->
                    refused(65, asked + " in " + task + " is no plain file: " + why.word());
            case TOO_LARGE ->
                    refused(
                            65,
                            asked
                                    + " has "
                                    + why.bytes()
                                    + " bytes or more, and a file out of "
                                    + task
                                    + " may have "
                                    + why.limit()
                                    + " at most; 'limits.take_out' in the project file sets it for"
                                    + " new tasks");
            case OFFSET, COPY_GONE, FOLDER ->
                    refused(70, "the copy of the file went while it was read; take it out again");
            case FAILED -> refused(70, String.valueOf(why.getMessage()));
        };
    }

    private static String there(final Path file) {
        return file + " is already there, and nothing is replaced; name another DESTINATION";
    }

    private int refused(final int code, final String why) {
        final PrintWriter err = spec.commandLine().getErr();
        err.println(shown("porelo: " + why));
        err.flush();
        return code;
    }

    /** A line for a terminal: a name of the agent's or a path must not move it. */
    private static String shown(final String line) {
        return TerminalText.line(line);
    }
}
