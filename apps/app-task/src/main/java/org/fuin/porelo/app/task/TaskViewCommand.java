package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.app.cli.Suggests;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.taskstate.OpenView;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.OutputWatch;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.ViewScreen;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Joins its standard input and output to the virtual screen of a running task, for a viewer that
 * started it here or through ssh.
 *
 * <p><strong>No port, no token.</strong> Nothing on the machine listens: who can run this command
 * as the task's account sees the screen, and nobody else. The join is made inside the container, by
 * a program that runs as the agent's user in the task's profile, so this machine never opens a path
 * the agent can put something else at.
 *
 * <p><strong>One view of a task at a time.</strong> The command holds {@link OpenView}'s lock for
 * as long as the view is open. It ends with either side, with the task, or when it is told to end.
 * The program in the container ends with its input, which this process holds: so none is left there
 * when this process is killed.
 *
 * <p>Standard output carries the screen alone; everything said goes to standard error.
 */
@Command(
        name = "view",
        mixinStandardHelpOptions = true,
        description = "Joins standard input and output to a task's virtual screen, for a viewer.")
public class TaskViewCommand implements Callable<Integer>, PoreloFactory.ContextAware, Suggests {

    /** How long the program in the task has to end once its input did. */
    private static final Duration LAST_BYTES = Duration.ofSeconds(2);

    private static final int BUFFER = 64 * 1024;

    @Parameters(
            index = "0",
            paramLabel = "TASK",
            description = "A running task's name, as 'porelo task list' showed it.")
    private String container;

    @Option(
            names = "--stdio",
            required = true,
            description = "Speaks the screen's protocol (RFB) on standard input and output.")
    private boolean stdio;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    private final @Nullable InputStream in;

    private final @Nullable OutputStream out;

    /** Joins this process's own standard input and output. */
    public TaskViewCommand() {
        this(null, null);
    }

    /**
     * Joins given streams.
     *
     * @param in What goes to the screen, or {@code null} for standard input.
     * @param out Where the screen's bytes go, or {@code null} for standard output.
     */
    TaskViewCommand(final @Nullable InputStream in, final @Nullable OutputStream out) {
        this.in = in;
        this.out = out;
    }

    @Override
    public void setContext(final PoreloContext context) {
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
        final PrintWriter err = spec.commandLine().getErr();
        container = TaskTarget.spelled(context, container);
        // The whole name, before any path is built from it, as a port's forward checks it.
        if (!container.matches(ContainerName.NAME_PATTERN) || !ContainerName.isTask(container)) {
            err.println("porelo: '" + container + "' is not a task of this machine");
            Suggests.offer(err, this);
            err.flush();
            return 64;
        }
        final ContainerSummary task;
        try {
            task =
                    context.containers().poreloTasks().stream()
                            .filter(each -> each.name().equals(container))
                            .findFirst()
                            .orElse(null);
        } catch (final CommandException ex) {
            return refused(
                    err,
                    "no view was opened, since the container runtime could not be asked: "
                            + ex.getMessage());
        }
        final Path state = context.paths().tasks().containerState(container);
        if (task == null
                || !task.running()
                || !Files.isDirectory(state, LinkOption.NOFOLLOW_LINKS)) {
            return refused(
                    err, container + " is not running - 'porelo task start' brings it back first");
        }
        if (TaskRuntime.GVISOR.word().equals(task.runtime())) {
            return refused(
                    err,
                    "no view was opened: "
                            + container
                            + " runs under gVisor, which keeps the task's screen to itself");
        }
        final TaskProfile made = TaskProfile.readFrom(state);
        if (made == null || made.view() == null) {
            return refused(
                    err,
                    "no view was opened: "
                            + container
                            + " was started without a screen. A repository asks for one with 'view'"
                            + " in its porelo.yml, and a task started after that is allowed has it");
        }
        try {
            final Optional<Integer> ended =
                    OpenView.holding(state, context.limits(), () -> held(task, err));
            return ended.orElseGet(() -> alreadyOpen(state, err));
        } catch (final IOException ex) {
            err.println("porelo: the view of " + container + " failed: " + ex.getMessage());
            err.flush();
            return 70;
        }
    }

    private int refused(final PrintWriter err, final String why) {
        err.println("porelo: " + why);
        err.flush();
        return 69;
    }

    private int alreadyOpen(final Path state, final PrintWriter err) {
        return refused(
                err,
                "a view of "
                        + container
                        + " is already open"
                        + HelperPid.verified(OpenView.record(state))
                                .map(found -> ", by process " + found.pid())
                                .orElse(""));
    }

    /** Opens the view under its lock and holds it until it ends. */
    private int held(final ContainerSummary task, final PrintWriter err) throws IOException {
        final String project = task.project() == null ? "" : task.project();
        // Kept with the task's lasting record, since a restart empties its runtime directory: a
        // view that was killed wrote no end, and it is written now.
        final Path open = context.paths().tasks().taskRecord(container).resolve("view-open");
        if (Files.exists(open, LinkOption.NOFOLLOW_LINKS)) {
            EventLog.recordOrRefuse(
                    context,
                    EventLog.VIEW_ENDED,
                    project,
                    container,
                    "view ended, which its own command did not record");
            Files.delete(open);
        }
        // Recorded before the screen is reached: a view nobody can account for is not opened.
        EventLog.recordOrRefuse(context, EventLog.VIEW_OPENED, project, container, "view opened");
        org.fuin.porelo.wire.Directories.create(open.getParent());
        Files.writeString(open, "");
        final Joined joined = new Joined();
        // Run once, on the way out or from the shutdown hook when a signal ends this process.
        try (Teardown closing = Teardown.arm(() -> close(joined, open, project))) {
            final Process relay = context.commands().relay(container, ViewScreen.relay());
            joined.relay = relay;
            return carry(relay, err);
        }
    }

    /** What the view holds while it is open, for its close. */
    private static final class Joined {

        private volatile @Nullable Process relay;
    }

    /** Copies both ways until the screen's side ends, nobody reads any more, or a copy fails. */
    private int carry(final Process relay, final PrintWriter err) throws IOException {
        final InputStream from = in == null ? System.in : in;
        final OutputStream to = out == null ? System.out : out;
        // A daemon thread: a read of standard input cannot be called off.
        Thread.ofPlatform().name("porelo-view").daemon(true).start(() -> send(from, relay));
        final OutputWatch watch =
                out != null
                        ? null
                        : OutputWatch.start(
                                () -> end(relay),
                                why -> {
                                    err.println(
                                            "porelo: standard output cannot be watched, so this"
                                                    + " may go on after its viewer is gone: "
                                                    + why);
                                    err.flush();
                                });
        try (InputStream screen = relay.getInputStream()) {
            final byte[] buffer = new byte[BUFFER];
            int read;
            while ((read = screen.read(buffer)) >= 0) {
                to.write(buffer, 0, read);
                to.flush();
                // Standard output keeps its failures to itself.
                if (to instanceof PrintStream print && print.checkError()) {
                    return 0;
                }
            }
            return relay.waitFor() == 0 ? 0 : 70;
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return 130;
        } finally {
            if (watch != null) {
                watch.close();
            }
        }
    }

    /** Sends what the viewer says, and its end, after which the program in the task ends too. */
    private void send(final InputStream from, final Process relay) {
        try (OutputStream screen = relay.getOutputStream()) {
            final byte[] buffer = new byte[BUFFER];
            int read;
            while ((read = from.read(buffer)) >= 0) {
                screen.write(buffer, 0, read);
                screen.flush();
            }
        } catch (final IOException ex) {
            // Either side is gone, and the view with it.
        }
        end(relay);
    }

    /** Ends the program in the task by the end of its input, then its client here. */
    private void end(final Process relay) {
        // Beside this thread: the close waits for a write the program in the task no longer reads.
        Thread.ofPlatform()
                .name("porelo-view-end")
                .daemon(true)
                .start(
                        () -> {
                            try {
                                relay.getOutputStream().close();
                            } catch (final IOException ex) {
                                // It is gone already.
                            }
                        });
        try {
            if (!relay.waitFor(
                    context.limits().machines(LAST_BYTES).toMillis(), TimeUnit.MILLISECONDS)) {
                HelperPid.end(
                        relay.toHandle(), context.limits().machines(LAST_BYTES), context.limits());
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void close(final Joined joined, final Path open, final String project) {
        final Process relay = joined.relay;
        if (relay != null) {
            end(relay);
        }
        try {
            Files.deleteIfExists(
                    OpenView.record(context.paths().tasks().containerState(container)));
            EventLog.recordOrRefuse(context, EventLog.VIEW_ENDED, project, container, "view ended");
            Files.deleteIfExists(open);
        } catch (final IOException | RuntimeException ex) {
            // What says the view is open stays, so the next one records this one's end.
            ProgramLog.failed(
                    "porelo: the end of the view could not be recorded: " + ex.getMessage(),
                    "the end of a view could not be recorded",
                    ex);
        }
    }
}
