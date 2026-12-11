package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.wire.varlink.TasksContract;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Lists the tasks on this machine, once or for as long as somebody watches.
 *
 * <p>The container runtime knows the containers; only Porelo knows which project and security class
 * each belongs to, which is what an operator with several tasks running actually needs to tell them
 * apart. Both come from the task's own state directory rather than from the container name, because
 * a project name may contain the separator the name is built with.
 */
@Command(
        name = "list",
        mixinStandardHelpOptions = true,
        description = "Lists the tasks on this machine.")
public class TaskListCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** What the command answers when the daemon a watch needs does not: EX_UNAVAILABLE. */
    static final int NO_DAEMON = 69;

    /** How often a watching view at a terminal works its ages out again. */
    static final Duration AGES = Duration.ofMinutes(1);

    @Option(
            names = "--project",
            paramLabel = "<name>",
            description = "Lists only this project's tasks.")
    private @Nullable String project;

    @Option(
            names = "--watch",
            description = "Keeps the list on screen, as the daemon reports changes, until Ctrl-C.")
    private boolean watch;

    @Option(
            names = "--json",
            description =
                    "Answers a program as the daemon's List does: the tasks, and what holds this"
                            + " account's unattended starts; needs no daemon.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        if (json) {
            if (watch) {
                final PrintWriter err = spec.commandLine().getErr();
                err.println("porelo: --json answers once, so it does not go with --watch");
                err.flush();
                return 64;
            }
            return json(context, project, out, spec.commandLine().getErr());
        }
        if (watch) {
            return watch(
                    context,
                    project,
                    context.input().outputTerminal(),
                    out,
                    spec.commandLine().getErr(),
                    Clock.systemUTC());
        }
        return render(out);
    }

    /**
     * Renders the listing.
     *
     * <p>Separate from {@link #call()} so the bare command and the {@code list} verb produce the
     * same bytes rather than two renderings that drift.
     *
     * @param out Where to write.
     * @return Exit code.
     */
    Integer render(PrintWriter out) {
        return render(context, project, out);
    }

    /**
     * Renders the listing once, from this process's own inventory.
     *
     * @param context The machine.
     * @param project The one project whose tasks are listed, or {@code null} for every task.
     * @param out Where to write.
     * @return Exit code.
     */
    static int render(
            final PoreloContext context, final @Nullable String project, final PrintWriter out) {
        // Asked of the inventory rather than assembled here: the daemon answers the same question
        // for the interface, and two implementations of it would drift.
        final TaskInventory inventory = new TaskInventory(context);
        final List<TaskInventory.Task> tasks = TaskInventory.derivingOnce(context).tasks();
        // Named like a task and not listed: a container Porelo holds no id for. Said under every
        // listing, a project's too, since such a container has no project anything could read.
        final List<String> unlisted = inventory.unrecognized(tasks);
        TaskListing.print(TaskListing.of(tasks, project), unlisted, java.time.Instant.now(), out);
        // Not a row: no container answers for it, and its name stays taken until it is removed.
        for (final TaskInventory.Gone gone : inventory.gone()) {
            if (project == null || project.equals(gone.project())) {
                out.println(TaskInventory.goneNote(gone));
            }
        }
        out.flush();
        return 0;
    }

    /**
     * Answers the listing once as one JSON object, from this process's own inventory and the
     * account's own lasting state, with no daemon: tasks, unrecognized, startsHeld (an empty list
     * being none), restartedAt where it reads, usageReached where the limit records read, and
     * deputy.
     *
     * @param context The machine.
     * @param project The one project whose tasks are listed, or {@code null} for every task.
     * @param out Where to write.
     * @param err Where a task whose hold journal does not read is named.
     * @return Exit code.
     */
    static int json(
            final PoreloContext context,
            final @Nullable String project,
            final PrintWriter out,
            final PrintWriter err) {
        final TaskInventory inventory = new TaskInventory(context);
        final List<TaskInventory.Task> found = TaskInventory.derivingOnce(context).tasks();
        final List<TaskInventory.Task> listed = TaskListing.of(found, project);
        final Map<String, Object> answer = new java.util.LinkedHashMap<>();
        answer.put(
                "tasks",
                new RestartReturns(context)
                        .afterRestart(
                                listed,
                                inventory.rows(listed, line -> err.println("porelo: " + line))));
        answer.put("unrecognized", inventory.unrecognized(found));
        final StartsHolds holds = new StartsHolds(context);
        answer.put("startsHeld", holds.holds().stream().map(StartsHolds.Hold::asMap).toList());
        final String at = holds.restartedAt();
        if (at != null) {
            answer.put("restartedAt", at);
        }
        UsageStanding.put(context, answer, line -> err.println("porelo: " + line));
        err.flush();
        out.println(org.fuin.porelo.wire.Json.write(answer));
        out.flush();
        return 0;
    }

    /**
     * Shows the listing and keeps it showing, from the daemon's {@code Watch}, until Ctrl-C.
     *
     * <p>What it shows is what the interface is sent, and it asks for nothing on its own: the list
     * arrives when something other than an age changed, the clearance questions from {@code
     * Prompts}, and the ages are worked out here once a minute. Without a daemon it says so, prints
     * the listing once and answers {@link #NO_DAEMON}.
     *
     * @param context The machine.
     * @param project The one project whose tasks are shown, or {@code null} for every task.
     * @param terminal Whether the output is a terminal, drawn over in place; otherwise each change
     *     is a line.
     * @param out Where to show it.
     * @param err Where to say what could not be done.
     * @param clock What "now" is.
     * @return 0 when stopped or when the daemon ended the stream; {@link #NO_DAEMON} when it could
     *     not be watched.
     */
    static int watch(
            final PoreloContext context,
            final @Nullable String project,
            final boolean terminal,
            final PrintWriter out,
            final PrintWriter err,
            final Clock clock) {
        final Path socket = context.paths().daemonSocket();
        final VarlinkClient tasks;
        try {
            tasks = new VarlinkClient(socket, context.limits());
        } catch (VarlinkException ex) {
            return once(context, project, out, err, "porelod does not answer at " + socket);
        }
        final TaskWatch view =
                new TaskWatch(
                        terminal
                                ? new TaskWatch.Screen(new TaskWatch.Ansi(out))
                                : new TaskWatch.Log(out),
                        project);
        // Ctrl-C ends the process from a signal, where no finally runs: the terminal is given back
        // there too, and stopping is not a failure.
        final Thread reset =
                new Thread(
                        () -> {
                            view.close();
                            Runtime.getRuntime().halt(0);
                        },
                        "porelo-watch-reset");
        Runtime.getRuntime().addShutdownHook(reset);
        final AtomicReference<@Nullable VarlinkClient> prompts = new AtomicReference<>();
        final AtomicBoolean ended = new AtomicBoolean();
        final Thread questions =
                Thread.ofPlatform()
                        .daemon()
                        .name("porelo-watch-prompts")
                        .start(
                                () ->
                                        followPrompts(
                                                socket,
                                                context.limits(),
                                                view,
                                                prompts,
                                                ended,
                                                clock));
        final Duration agesEvery = context.limits().polling(AGES);
        final Thread ages =
                Thread.ofPlatform()
                        .daemon()
                        .name("porelo-watch-ages")
                        .start(
                                () -> {
                                    try {
                                        while (!ended.get()) {
                                            Thread.sleep(agesEvery);
                                            view.tick(clock.instant());
                                        }
                                    } catch (InterruptedException ex) {
                                        Thread.currentThread().interrupt();
                                    }
                                });
        final boolean[] arrived = {false};
        try (tasks) {
            tasks.callMore(
                    TasksContract.INTERFACE + ".Watch",
                    Map.of(),
                    reply -> {
                        arrived[0] = true;
                        view.listed(
                                TaskRows.read(list(reply.get("tasks"))),
                                list(reply.get("unrecognized")).stream()
                                        .map(String::valueOf)
                                        .toList(),
                                clock.instant());
                        return true;
                    });
            return 0;
        } catch (VarlinkException | java.io.IOException ex) {
            view.close();
            if (!arrived[0]) {
                return once(
                        context,
                        project,
                        out,
                        err,
                        "porelod at "
                                + socket
                                + " does not send the task list: "
                                + ex.getMessage());
            }
            err.println(
                    "porelo: porelod stopped sending the task list ("
                            + ex.getMessage()
                            + "); what was shown is no longer current");
            err.flush();
            return NO_DAEMON;
        } finally {
            ended.set(true);
            view.close();
            ages.interrupt();
            questions.interrupt();
            closeQuietly(prompts.get());
            try {
                Runtime.getRuntime().removeShutdownHook(reset);
            } catch (IllegalStateException ex) {
                // Already shutting down, where the hook gives the terminal back itself.
            }
        }
    }

    /** Follows the open clearance questions until the view ends; a failure is said on the view. */
    private static void followPrompts(
            final Path socket,
            final org.fuin.porelo.wire.LimitFactors limits,
            final TaskWatch view,
            final AtomicReference<@Nullable VarlinkClient> held,
            final AtomicBoolean ended,
            final Clock clock) {
        try (VarlinkClient client = new VarlinkClient(socket, limits)) {
            held.set(client);
            client.callMore(
                    TasksContract.INTERFACE + ".Prompts",
                    Map.of(),
                    event -> {
                        view.prompted(event, clock.instant());
                        return !ended.get();
                    });
        } catch (VarlinkException | java.io.IOException ex) {
            if (!ended.get()) {
                view.unfollowed(String.valueOf(ex.getMessage()), clock.instant());
            }
        }
    }

    /** Says what could not be watched, and lists once instead. */
    private static int once(
            final PoreloContext context,
            final @Nullable String project,
            final PrintWriter out,
            final PrintWriter err,
            final String why) {
        err.println(
                "porelo: "
                        + why
                        + ", so the list cannot be watched; this is the list once."
                        + " Start the daemon with 'systemctl --user start porelod' to watch it");
        err.flush();
        render(context, project, out);
        return NO_DAEMON;
    }

    private static List<?> list(final @Nullable Object value) {
        return value instanceof List<?> items ? items : List.of();
    }

    private static void closeQuietly(final @Nullable VarlinkClient client) {
        if (client != null) {
            try {
                client.close();
            } catch (java.io.IOException | RuntimeException ex) {
                // Only unblocks the reader; there is nothing left to tell anybody.
            }
        }
    }
}
