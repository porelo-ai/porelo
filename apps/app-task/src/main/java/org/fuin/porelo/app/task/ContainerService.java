package org.fuin.porelo.app.task;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloBinary;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.containers.ContainerCleanup;
import org.fuin.porelo.containers.ContainerPolicy;
import org.fuin.porelo.containers.Engine;
import org.fuin.porelo.containers.EngineException;
import org.fuin.porelo.containers.ImageName;
import org.fuin.porelo.containers.PodmanEngine;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.HelperScope;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.runtime.ContainerCarrier;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.RuntimeUnreachable;
import org.fuin.porelo.runtime.container.BuildContainers;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskImages;
import org.fuin.porelo.wire.HelperPid;
import org.jspecify.annotations.Nullable;

/**
 * Starts the helper that answers a build's calls for containers, for a task whose project names the
 * images it may start, and says how the build finds it.
 */
final class ContainerService {

    /** The helper's name: its pid file, its log and its entry in the resume record. */
    static final String HELPER = "containers";

    /**
     * Where the build finds the helper in its task. A build looks for a container's own ports at
     * the same address, so it is the one every program there listens on by itself.
     */
    static final String TASK_ADDRESS = "127.0.0.1";

    /** The port at that address, the one container tools know by custom. */
    static final int TASK_PORT = 2375;

    /** The folder of a task's state with the program that carries connections. */
    static final String CARRIER = "container-carrier";

    /** The folder of a task's state with the records of its builds' containers. */
    static final String RECORDS = "container-records";

    private ContainerService() {}

    /** Makes what podman is asked through. */
    interface Engines {

        /**
         * Makes it.
         *
         * @param context The machine.
         * @param runtime The runtime's role.
         * @param folder A folder of the task's that this account alone may enter.
         * @return It.
         * @throws IOException When the folder is missing or open to others.
         */
        Engine engine(PoreloContext context, BuildContainers runtime, Path folder)
                throws IOException;
    }

    /**
     * Says whether a task's builds may start containers: its project names images for them, and it
     * is no reviewer, which gets nothing else of this host either.
     *
     * @param parts The parts the task records.
     * @param project The project.
     * @return Whether the helper is started for it.
     */
    static boolean wanted(final TaskParts parts, final Project project) {
        return ReviewerStart.serviced(parts) && !project.containerImages().isEmpty();
    }

    /**
     * Returns the full names of the images a task's builds may start containers from.
     *
     * @param project The project.
     * @return The names, each with its registry.
     */
    static List<String> names(final Project project) {
        return project.containerImages().stream()
                .map(each -> ImageName.parse(each).normalized())
                .toList();
    }

    /**
     * Writes what the helper may do for the task's builds, once the task's container is made: the
     * images as they are now, the task's own limits and the program that carries connections.
     *
     * @param context The machine.
     * @param container The task.
     * @param project The project, whose images are on this machine.
     * @return One line on each image, with the digest it was settled to.
     * @throws IOException When it cannot be settled or written.
     */
    static List<String> settle(
            final PoreloContext context, final String container, final Project project)
            throws IOException {
        final BuildContainers runtime = runtime(context);
        final TaskImages images =
                context.images()
                        .orElseThrow(() -> new IOException("this machine's runtime has no images"));
        final Path state = context.paths().tasks().containerState(container);
        final List<ContainerPolicy.Image> settled = new ArrayList<>();
        final List<String> said = new ArrayList<>();
        try {
            final BuildContainers.Place place = runtime.place(id(context, container));
            if (place.slice() == null) {
                throw new IOException(
                        "the task was made without limits it could share with its builds'"
                                + " containers");
            }
            final Set<String> named = new HashSet<>();
            for (final String reference : project.containerImages()) {
                final String name = ImageName.parse(reference).normalized();
                if (!named.add(name)) {
                    // A repository's file may name an image of the project's another way.
                    continue;
                }
                final String digest =
                        images.digest(name)
                                .orElseThrow(() -> new IOException("no digest for " + reference));
                settled.add(
                        ContainerPolicy.Image.of(
                                reference,
                                images.id(name)
                                        .orElseThrow(() -> new IOException(reference + " is gone")),
                                digest));
                said.add(reference + " " + digest);
            }
            final ContainerCarrier carrier = runtime.carrier(place.image(), state.resolve(CARRIER));
            new ContainerPolicy(
                            settled,
                            processors(project),
                            place.slice(),
                            place.gvisor(),
                            place.image(),
                            new ContainerPolicy.Carrier(carrier.folder(), carrier.loader()))
                    .write(state.resolve(TaskRunner.CONTAINERS_FILE));
        } catch (final ContainerException | CommandException | IllegalArgumentException ex) {
            throw new IOException(ex.getMessage(), ex);
        }
        return said;
    }

    /** How many processors a program in a container is told of: as many as the task may use. */
    private static int processors(final Project project) {
        final String cpus = project.limits().cpus();
        return cpus == null
                ? Runtime.getRuntime().availableProcessors()
                : Math.max(
                        1, new BigDecimal(cpus).setScale(0, RoundingMode.CEILING).intValueExact());
    }

    /**
     * Ends and removes every container a task's builds left, as the end of the task does. The
     * helper does so itself when it ends; this is for one that was killed, and asks podman anew.
     *
     * @param context The machine.
     * @param container The task.
     * @return What is left and why, or {@code null} when nothing is.
     */
    static @Nullable String clean(final PoreloContext context, final String container) {
        return clean(context, container, ContainerService::engine);
    }

    /** As {@link #clean(PoreloContext, String)}, asking through what is made for it. */
    static @Nullable String clean(
            final PoreloContext context, final String container, final Engines engines) {
        final Path state = context.paths().tasks().containerState(container);
        final Path record = context.paths().tasks().taskRecord(container);
        // Told by either: a reboot empties the first, and the second is written later.
        final Path held =
                Files.isRegularFile(state.resolve(TaskRunner.CONTAINERS_FILE))
                        ? state
                        : Files.isRegularFile(record.resolve(TaskRunner.CONTAINERS_FILE))
                                ? record
                                : null;
        if (held == null) {
            return null;
        }
        try {
            PodmanEngine.removeLeftVariables(held);
            final ContainerCleanup.Left left =
                    new ContainerCleanup(engines.engine(context, runtime(context), held))
                            .clean(id(context, container));
            return left.nothing()
                    ? null
                    : "containers a build of "
                            + container
                            + " started are left: "
                            + String.join(", ", left.containers())
                            + (left.secrets().isEmpty()
                                    ? ""
                                    : " and secrets " + String.join(", ", left.secrets()))
                            + left.reasons().stream()
                                    .map(reason -> "; " + reason)
                                    .collect(Collectors.joining());
        } catch (final IOException | EngineException | CommandException ex) {
            return "whether a build of "
                    + container
                    + " left containers could not be told: "
                    + ex.getMessage();
        }
    }

    /**
     * Makes what podman is asked through.
     *
     * @param context The machine.
     * @param runtime The runtime's role.
     * @param folder A folder of the task's that this account alone may enter.
     * @return It.
     * @throws IOException When the folder is missing or open to others.
     */
    static PodmanEngine engine(
            final PoreloContext context, final BuildContainers runtime, final Path folder)
            throws IOException {
        return new PodmanEngine(
                context.runner(),
                runtime.program(),
                folder,
                System::getenv,
                context.limits(),
                runtime.gvisorOptions());
    }

    /** The runtime's role for a build's containers. */
    static BuildContainers runtime(final PoreloContext context) throws IOException {
        return context.buildContainers()
                .orElseThrow(
                        () ->
                                new IOException(
                                        "this machine's container runtime starts no containers"
                                                + " beside a task"));
    }

    /** The full id of the task's container, which its builds' containers are labelled with. */
    static String id(final PoreloContext context, final String container) throws IOException {
        final String id = context.recordedId(container);
        if (id == null) {
            throw new IOException("Porelo recorded no container for " + container);
        }
        return id;
    }

    /**
     * Returns what a build reads to find the helper.
     *
     * @return The variables of the task's environment.
     */
    static Map<String, String> environment() {
        return Map.of(
                "DOCKER_HOST",
                "tcp://" + TASK_ADDRESS + ":" + TASK_PORT,
                // Its clean-up container asks for the engine's own socket; Porelo ends what is
                // left.
                "TESTCONTAINERS_RYUK_DISABLED",
                "true");
    }

    /**
     * Returns the helper's command line.
     *
     * @param context The machine.
     * @param container The task.
     * @param port The port of this host held for it.
     * @param run The run of the task it serves and ends with.
     * @return Command and arguments.
     */
    static List<String> command(
            final PoreloContext context,
            final String container,
            final int port,
            final RunMark run) {
        return List.of(
                PoreloBinary.path(),
                "task",
                "serve-containers",
                container,
                CredentialWiring.PORT,
                String.valueOf(port),
                "--pid-file",
                context.paths()
                        .tasks()
                        .containerState(container)
                        .resolve(HELPER + ".pid")
                        .toString(),
                "--run=" + run.value());
    }

    /**
     * Starts the helper, once the task's container runs.
     *
     * @param context The machine.
     * @param container The task.
     * @param port The port of this host held for it.
     * @param recorder Where it is written down, so a resumed task starts it again.
     * @param starter Starts it and keeps its handle, so a start that fails after it ends it.
     * @return Why it did not come up, or {@code null} when it serves.
     * @throws IOException When it cannot be started.
     */
    static @Nullable String start(
            final PoreloContext context,
            final String container,
            final int port,
            final CredentialWiring.Recorder recorder,
            final HelperStarts.Starter starter)
            throws IOException {
        // Read now the container runs: one the helper read itself could be a later run's.
        final Optional<RunMark> run;
        try {
            run = context.containers().markOf(container);
        } catch (final RuntimeUnreachable ex) {
            return "the container server was not started, since "
                    + TaskControl.UNASKED
                    + ": "
                    + ex.getMessage();
        }
        if (run.isEmpty()) {
            return "the container server was not started, since the task does not run";
        }
        final List<String> command = command(context, container, port, run.get());
        final Path state = context.paths().tasks().containerState(container);
        final Process started =
                starter.start(
                        new ProcessBuilder(HelperScope.command(container, HELPER, command))
                                .redirectErrorStream(true)
                                .redirectOutput(RunLog.into(state.resolve(HELPER + ".log"))));
        recorder.record(HELPER, command, Map.of(), TaskHelpers.AFTER);
        // Until it recorded its pid nothing that cleans up can find it.
        if (HelperPid.await(
                        state.resolve(HELPER + ".pid"),
                        HelperPid.deadline(context.limits().machines(GateWiring.HELPER_PATIENCE)),
                        context.limits())
                .isPresent()) {
            return null;
        }
        HelperPid.end(
                started.toHandle(),
                context.limits().machines(GateWiring.HELPER_GRACE),
                context.limits());
        return HelperLogEnd.after(
                "the container server did not come up", state.resolve(HELPER + ".log"), List.of());
    }

    /**
     * Reads the port the helper was started with from what the task's start recorded.
     *
     * @param helpers The recorded helpers.
     * @return The port, or zero for a task without the helper.
     */
    static int port(final List<TaskHelpers.Helper> helpers) {
        return helpers.stream()
                .filter(helper -> HELPER.equals(helper.name()))
                .mapToInt(helper -> NetworkServices.port(helper.command(), CredentialWiring.PORT))
                .findFirst()
                .orElse(0);
    }
}
