package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.containers.ContainerCleanup;
import org.fuin.porelo.containers.ContainerPolicy;
import org.fuin.porelo.containers.ContainerRecords;
import org.fuin.porelo.containers.ContainerServer;
import org.fuin.porelo.containers.EngineException;
import org.fuin.porelo.containers.PodmanEngine;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.ServedTask;
import org.fuin.porelo.runtime.ContainerCarrier;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.BuildContainers;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.supervisor.HeldPorts;
import org.fuin.porelo.supervisor.SameAccount;
import org.fuin.porelo.supervisor.SupervisorException;
import org.fuin.porelo.wire.HelperPid;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * The helper that answers a build's calls for containers. A task's launch starts it; it starts no
 * container but from an image the task's start settled, and none outlives it or the task's run.
 */
@Command(
        name = "serve-containers",
        hidden = true,
        mixinStandardHelpOptions = true,
        description =
                "Runs beside a task: starts the containers its builds ask for, from the images its"
                        + " project names. Started by the task's launch.")
public class TaskServeContainersCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** How many connections wait to be taken. */
    private static final int WAITING = 256;

    /** The most lines it writes into its log. */
    static final int MOST_LINES = 5000;

    /** How often it looks whether the task's run goes on. */
    private static final Duration LOOK = Duration.ofSeconds(2);

    @Parameters(
            index = "0",
            paramLabel = "TASK",
            description = "The task, as 'porelo task list' shows it.")
    private String container;

    @Option(
            names = "--port",
            paramLabel = "<port>",
            required = true,
            description = "The port of this host's loopback it answers at.")
    private int port;

    @Option(
            names = "--run",
            paramLabel = "<mark>",
            required = true,
            description = "The run of the task it serves, as its starter read it.")
    private String run;

    @Option(
            names = "--pid-file",
            paramLabel = "<file>",
            required = true,
            description = "Writes this process's id here, so the poststop hook can reap it.")
    private Path pidFile;

    @Spec private CommandSpec spec;

    /** The lines it said so far. */
    private final AtomicInteger said = new AtomicInteger();

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final RunMark mark;
        try {
            mark = new RunMark(run);
        } catch (final IllegalArgumentException ex) {
            return refuse(64, "--run '" + run + "' is no run's mark: " + ex.getMessage());
        }
        try {
            return serve(TaskWatchBuildsCommand.running(context.containers(), container, mark));
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return refuse(70, "interrupted");
        } catch (final IOException
                | EngineException
                | ContainerException
                | CommandException
                | SupervisorException ex) {
            return refuse(70, "a build's containers cannot be served: " + ex.getMessage());
        }
    }

    private int serve(final BooleanSupplier runs) throws IOException, InterruptedException {
        final Path state = context.paths().tasks().containerState(container);
        final Path records = state.resolve(ContainerService.RECORDS);
        final String task = ContainerService.id(context, container);
        final BuildContainers runtime = ContainerService.runtime(context);
        final ContainerPolicy policy =
                ContainerPolicy.read(state.resolve(TaskRunner.CONTAINERS_FILE));
        final PodmanEngine engine = ContainerService.engine(context, runtime, state);
        final ContainerCleanup cleanup = new ContainerCleanup(engine);
        // What an earlier run's helper left, which this run's build must not find.
        requireNothing(cleanup.clean(task));
        PodmanEngine.removeLeftVariables(state);
        delete(records);
        carrier(runtime, policy);
        final AtomicBoolean told = new AtomicBoolean();
        try (ServerSocketChannel listener =
                        HeldPorts.listener(
                                new InetSocketAddress(
                                        InetAddress.ofLiteral(ContainerService.TASK_ADDRESS), port),
                                WAITING);
                ContainerServer server =
                        new ContainerServer(
                                listener,
                                SameAccount.ofThisProcess(
                                        uid -> say("another account connected, uid " + uid)),
                                new ContainerServer.Parts(
                                        task,
                                        policy,
                                        ContainerRecords.create(records),
                                        engine,
                                        new TaskForwards(
                                                task,
                                                port,
                                                context.commands(),
                                                context.limits(),
                                                () ->
                                                        ThreadLocalRandom.current()
                                                                .nextInt(
                                                                        TaskForwards.FIRST,
                                                                        TaskForwards.END)),
                                        this::say));
                Teardown closing =
                        Teardown.arm(
                                ServedTask.ending(
                                        () -> {
                                            told.set(true);
                                            server.close();
                                            ended(cleanup, task, records);
                                        }))) {
            HelperPid.record(pidFile);
            final Thread serving =
                    Thread.ofPlatform()
                            .name("porelo-containers-serve")
                            .daemon(true)
                            .start(server::serve);
            while (!serving.join(context.limits().polling(LOOK))) {
                if (!runs.getAsBoolean()) {
                    return 0;
                }
            }
            return told.get()
                    ? 0
                    : refuse(70, "the listener failed, so no build is answered any more");
        }
    }

    /** Copies the carrying program anew where a reboot took it. */
    private static void carrier(final BuildContainers runtime, final ContainerPolicy policy)
            throws IOException {
        final Path folder = policy.carrier().folder();
        final ContainerCarrier made =
                Files.isDirectory(folder)
                        ? ContainerCarrier.read(folder)
                        : runtime.carrier(policy.taskImage(), folder);
        if (!made.loader().equals(policy.carrier().loader())) {
            throw new IOException("the task's image gives another loader than at its start");
        }
    }

    private void ended(final ContainerCleanup cleanup, final String task, final Path records) {
        try {
            requireNothing(cleanup.clean(task));
            delete(records);
        } catch (final IOException | EngineException | CommandException ex) {
            // The task's stop asks again and says what is left.
            say(String.valueOf(ex.getMessage()));
        }
    }

    /** Fails, naming what is left, unless nothing is. */
    static void requireNothing(final ContainerCleanup.Left left) throws IOException {
        if (!left.nothing()) {
            throw new IOException("what a build of the task started is left: " + left.said());
        }
    }

    /** Deletes the records' folder, which holds files, and folders of files alone. */
    static void delete(final Path folder) throws IOException {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        for (final Path each : in(folder)) {
            if (Files.isDirectory(each, LinkOption.NOFOLLOW_LINKS)) {
                for (final Path file : in(each)) {
                    Files.delete(file);
                }
            }
            Files.delete(each);
        }
        Files.delete(folder);
    }

    private static List<Path> in(final Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.toList();
        }
    }

    /** Bounded, since what a build does causes the lines and the log lies on this host. */
    private void say(final String line) {
        final int now = said.incrementAndGet();
        if (now > MOST_LINES) {
            return;
        }
        final PrintWriter err = spec.commandLine().getErr();
        err.println("porelo: " + (line.length() > 2000 ? line.substring(0, 2000) : line));
        if (now == MOST_LINES) {
            err.println("porelo: what follows is not written any more");
        }
        err.flush();
    }

    private int refuse(final int code, final @Nullable String line) {
        say(String.valueOf(line));
        return code;
    }
}
