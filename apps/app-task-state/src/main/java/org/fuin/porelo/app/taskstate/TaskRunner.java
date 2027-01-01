package org.fuin.porelo.app.taskstate;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.mailbox.Mailbox;
import org.fuin.porelo.app.signing.SigningShim;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.ContainerDescription.Volume.Purpose;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.RunAnswer;
import org.fuin.porelo.runtime.container.RuntimeFacts;
import org.fuin.porelo.runtime.container.Terminal;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/**
 * Runs one task: generate the policy, build the image, create the container, start it.
 *
 * <p>The order matters and is not an implementation detail. The ruleset and the sidecar are written
 * <em>before</em> the container is created, because the nft hook reads them while the container is
 * being created. Writing them afterwards would leave a window in which a container exists without
 * its firewall, and the hook would fail closed rather than wait.
 */
public class TaskRunner {

    /** Reports build and container transitions without depending on the model area. */
    public interface StartProgress extends org.fuin.porelo.runtime.container.ImageProgress {
        /** Reports that the image build is about to be taken. */
        void imageStarted();

        /** Reports a successful image build. */
        void imageDone();

        /** Reports that creation and startup of the container are about to begin. */
        void containerStarted();

        /** Reports a successfully started container. */
        void containerDone();
    }

    /** What the task's builds may start containers from and with, as its start settled it. */
    public static final String CONTAINERS_FILE = "containers.json";

    /**
     * The file in a task's state holding the bytes one handed-in file may have, fixed when the task
     * starts.
     */
    public static final String HAND_IN_LIMIT_FILE = "hand-in.limit";

    /**
     * The file in a task's state holding the bytes one file taken out of it may have, fixed when
     * the task starts.
     */
    public static final String TAKE_OUT_LIMIT_FILE = "take-out.limit";

    /**
     * The file in a task's state holding the address the task reaches this host at, which the
     * clearance watcher never asks about.
     */
    public static final String HOST_ADDRESS_FILE = "host-address";

    /** The log of the names the task asked for, in its state, as its resolver writes it. */
    public static final String RESOLVER_LOG = "resolver.log";

    private final ContainerRuntime podman;

    /** The agent's sessions, from the same runtime, so a container's terminal is asked once. */
    private final org.fuin.porelo.runtime.container.TaskSessions sessions;

    private final PoreloPaths paths;

    private final CommandRunner commands;

    private final java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> factors;

    private TaskReservations.@Nullable Lease reservation;

    /** Uses the start's already published claim when recording podman's id. */
    public void reserving(TaskReservations.@Nullable Lease lease) {
        reservation = lease;
    }

    private java.util.function.Consumer<String> created = id -> {};

    /**
     * Tells a start the id of the container it created, as podman gave it back: the one container a
     * start that fails may stop or remove, whatever a record on disk names for its name by then.
     *
     * @param listener Told the id as soon as podman gave it back, before either copy of it is
     *     recorded.
     */
    public void onCreated(java.util.function.Consumer<String> listener) {
        created = listener;
    }

    /**
     * What a start's container is made, recorded and first started through: the last thing between
     * a start and its running container, after its image is built. A gate may hold a lock from
     * before the container is made until it runs, or refuse by throwing, and then nothing is made.
     */
    @FunctionalInterface
    public interface StartGate {

        /** Lets every container be made and started. */
        StartGate OPEN = Start::run;

        /**
         * Makes and starts the container through {@code start}, or refuses.
         *
         * @param start Makes, records and first starts the container, answering its id.
         * @return The id.
         * @throws IOException When it cannot be made or started.
         */
        String starting(Start start) throws IOException;

        /**
         * Looks again once the container is made and recorded, right before it is first started,
         * and refuses by throwing: the start then removes the container it made, and nothing runs.
         *
         * @param container The container just made.
         * @throws IOException When the start is refused.
         */
        default void created(final String container) throws IOException {}

        /** Makes, records and first starts one container. */
        @FunctionalInterface
        interface Start {

            /**
             * Makes, records and starts it.
             *
             * @return Its id.
             * @throws IOException When it cannot be made or started.
             */
            String run() throws IOException;
        }
    }

    /**
     * Constructor with the default factors, for a test.
     *
     * @param runner Runs external programs.
     * @param paths Where files go.
     * @param podman The container runtime it acts through.
     */
    public TaskRunner(CommandRunner runner, PoreloPaths paths, ContainerRuntime podman) {
        this(runner, paths, podman, () -> org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Constructor with the context's container runtime: every act on a task goes to the container
     * id Porelo recorded where that runtime recognizes tasks, as every other act through the
     * context does. It builds no runtime of its own.
     *
     * @param runner Runs commands.
     * @param paths Where files go.
     * @param podman The container runtime it acts through.
     * @param limits The account's factors, asked for when a task needs them.
     */
    public TaskRunner(
            CommandRunner runner,
            PoreloPaths paths,
            ContainerRuntime podman,
            java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> limits) {
        this.podman = podman;
        this.sessions = podman.sessions();
        this.paths = paths;
        this.commands = runner;
        this.factors = limits;
    }

    /**
     * Creates a task runner with the context's runner, paths, runtime and limits.
     *
     * @param context The machine.
     * @return A new runner.
     */
    public static TaskRunner of(PoreloContext context) {
        return new TaskRunner(
                context.runner(), context.paths(), context.runtime(), context::limits);
    }

    /**
     * Returns the container name a new task is made under.
     *
     * <p>Only for a task that does not exist yet: one made before keeps the name it was made with,
     * which its identity records.
     *
     * @param project The project.
     * @param task Task name.
     * @return Container name.
     */
    public String containerName(Project project, String task) {
        return containerName(project, task, null);
    }

    /**
     * Returns the container name a new task is made under, with the short spelling its start was
     * given.
     *
     * @param project The project, with its own short spelling if it has one.
     * @param task Task name.
     * @param taskShort The task's short spelling, or {@code null}.
     * @return Container name.
     */
    public String containerName(Project project, String task, @Nullable String taskShort) {
        return ContainerName.encoded(
                project.name(),
                task,
                project.shortName(),
                taskShort,
                org.fuin.porelo.core.process.SocketPeer.ownUid());
    }

    /**
     * What of this host the task may reach beside the services its project declares: its gate, its
     * credential broker, its package repository broker, its resolver and its proxy.
     */
    private static List<org.fuin.porelo.shield.HostEndpoint> hostEndpoints(
            final TaskWiring wiring) {
        final List<org.fuin.porelo.shield.HostEndpoint> endpoints = new java.util.ArrayList<>();
        final String address = wiring.gateAddress();
        if (address != null) {
            endpoints.add(
                    new org.fuin.porelo.shield.HostEndpoint(
                            "gate",
                            address,
                            wiring.gatePort(),
                            org.fuin.porelo.shield.Destination.Protocol.TCP));
        }
        // On its own, not with the gate: a task without one has a broker too.
        if (wiring.brokerPort() > 0) {
            endpoints.add(
                    new org.fuin.porelo.shield.HostEndpoint(
                            "credential broker",
                            ContainerDescription.HOST_LOOPBACK,
                            wiring.brokerPort(),
                            org.fuin.porelo.shield.Destination.Protocol.TCP));
        }
        if (wiring.repositoryPort() > 0) {
            endpoints.add(
                    new org.fuin.porelo.shield.HostEndpoint(
                            "package repository broker",
                            ContainerDescription.HOST_LOOPBACK,
                            wiring.repositoryPort(),
                            org.fuin.porelo.shield.Destination.Protocol.TCP));
        }
        endpoints.addAll(wiring.services());
        return List.copyOf(endpoints);
    }

    /**
     * Prepares and starts a container for one task.
     *
     * <p>The name is part of the spec rather than returned, so that a caller can clean up a
     * container that was created but failed to start. Returning it would leave that container
     * behind, because the failure happens before the return.
     *
     * <p>It ends once the container runs, before anything enters it: the caller compares the rules
     * the hook loaded with the ones returned, and only then calls {@link #finishStart}, which
     * installs the task's authority, gives it the account's tmux settings and starts its screen
     * writer, as a resume does after its own comparison.
     *
     * @param spec What to start; see {@link StartSpec} for each part.
     * @return The rules the hook loaded into the task as it started, so the start compares the
     *     loaded rules with this decision before anything enters the task or serves its agent.
     * @throws IOException If a file cannot be written.
     */
    public org.fuin.porelo.shield.EgressEnforcement.Prepared start(final StartSpec spec)
            throws IOException {
        final Project project = spec.project();
        final org.fuin.porelo.core.project.Repository repository = spec.repository();
        final String commit = spec.commit();
        final String container = spec.container();
        final org.fuin.porelo.runtime.ImageLayers layers = spec.layers();
        final java.util.Map<String, String> environment = spec.environment();
        final java.util.List<String> allowedDomains =
                project.securityClass() == org.fuin.porelo.core.project.SecurityClass.OFFLINE
                        ? java.util.List.of()
                        : spec.allowedDomains();
        final TaskWiring wiring = spec.wiring();
        final PrintWriter out = spec.out();
        final StartProgress progress = spec.progress();
        final String task = spec.task();
        final @Nullable String shortName = spec.shortName();

        final Path state = paths.tasks().containerState(container);
        Directories.create(state);
        final Path authority = TaskCertificates.prepare(paths, state);

        final List<String> hostServices = project.egress().hostServices();
        // Written before the container is created: the hook loads the rules while the
        // container is coming up.
        final org.fuin.porelo.shield.EgressEnforcement.Prepared prepared =
                new org.fuin.porelo.shield.NftEgressEnforcement(
                                commands, () -> podman, paths.tasks()::containerState)
                        .prepare(
                                state,
                                new org.fuin.porelo.shield.EgressRules(
                                        project.securityClass(),
                                        hostEndpoints(wiring),
                                        ContainerDescription.HOST_LOOPBACK,
                                        hostServices));
        final Path ruleset = prepared.rules();
        out.println("policy    " + ruleset);
        Files.writeString(
                state.resolve(HOST_ADDRESS_FILE),
                ContainerDescription.HOST_LOOPBACK,
                StandardCharsets.UTF_8);
        out.println(
                "resolver  "
                        + state.resolve(RESOLVER_LOG)
                        + " ("
                        + (allowedDomains.isEmpty()
                                ? "no domains allowed"
                                : allowedDomains.size() + " domains")
                        + (hostServices.isEmpty()
                                ? ""
                                : ", host services "
                                        + String.join(" and ", hostServices)
                                        + " on port 443")
                        + ")");

        // Read once: the task and its sidecar keep the factors it started under.
        final org.fuin.porelo.wire.LimitFactors started = factors.get();
        final Path sidecarFile = state.resolve("sidecar.json");
        new Sidecar(
                        Sidecar.VERSION,
                        project.name(),
                        project.securityClass().name().toLowerCase(),
                        ruleset.toString(),
                        poreloBinary(),
                        state.toString(),
                        task,
                        project.shortName(),
                        shortName,
                        started,
                        Sidecar.NETWORK)
                .writeTo(sidecarFile);
        out.println("sidecar   " + sidecarFile);

        // One build of a project at a time: the daemon and a terminal starting it at once wrote one
        // Containerfile over the other and tagged one image with either's.
        final Path context = paths.tasks().buildContext(project.imageKey());
        final String image;
        progress.imageStarted();
        final java.util.Optional<org.fuin.porelo.runtime.container.TaskImages> images =
                podman.images();
        if (images.isPresent()) {
            try {
                image =
                        FileLocks.holding(
                                context.resolveSibling(context.getFileName() + ".build.lock"),
                                () ->
                                        images.get()
                                                .build(
                                                        project,
                                                        context,
                                                        layers,
                                                        org.fuin.porelo.runtime.container.Rebuild
                                                                .CACHED,
                                                        out::println,
                                                        progress));
            } catch (final java.io.IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
            out.println("image     " + image);
        } else {
            // Not refused, or no task could ever start over such a runtime: it starts the image
            // the project names, as it is.
            image = project.imageName();
            out.println(
                    "image     "
                            + image
                            + ", as it is: this machine's container runtime builds no images, so"
                            + " none was built");
        }
        loadContainerImages(spec.containerImages(), images, out);
        progress.imageDone();
        progress.containerStarted();

        final StartSpec.@Nullable Exchange exchange = spec.exchange();
        final ExchangeAccount account =
                exchange == null ? null : exchangeAccount(images.orElse(null), image);
        final ContainerDescription specification =
                new ContainerDescription(container, account == null ? image : account.image())
                        .command("sleep", "infinity")
                        // The project's alone, whichever of its repositories the task works on.
                        .limits(project.limits())
                        .runtime(project.runtime())
                        .sharingLimits(!spec.containerImages().isEmpty())
                        .resolver(ContainerDescription.TASK_LOOPBACK)
                        .annotation(Sidecar.ANNOTATION, sidecarFile.toString())
                        // The same two facts as in the sidecar, on the container itself. The
                        // sidecar is in the runtime directory and goes when the session does; these
                        // outlive a reboot, which is exactly as long as the thing they describe.
                        .label(Sidecar.PROJECT_LABEL, project.name())
                        .label(Sidecar.CLASS_LABEL, project.securityClass().name().toLowerCase())
                        // Which repository the agent has open. A task works on exactly one, fixed
                        // when the task is created, so it belongs on the container rather than
                        // being worked out again later from something that may have changed
                        // underneath it.
                        .label(Sidecar.REPOSITORY_LABEL, repository.name())
                        // What this task's configuration was verified at, so the question survives
                        // the project moving on. "" for a project nothing verified.
                        .label(Sidecar.COMMIT_LABEL, commit);
        final org.fuin.porelo.core.project.Limits limits = project.limits();
        // Fixed when the task starts, like the others: what the daemon refuses above and what a
        // client is told.
        Files.writeString(
                state.resolve(HAND_IN_LIMIT_FILE),
                String.valueOf(limits.handIn()),
                StandardCharsets.UTF_8);
        Files.writeString(
                state.resolve(TAKE_OUT_LIMIT_FILE),
                String.valueOf(limits.takeOut()),
                StandardCharsets.UTF_8);
        TaskLacks.record(state, project.runtime(), podman.facts());
        out.println(
                "limits    "
                        + (limits.memory() == null ? "no memory cap" : limits.memory() + " memory")
                        + (limits.cpus() == null ? "" : ", " + limits.cpus() + " cpus")
                        + ", "
                        + limits.pids()
                        + " processes"
                        + ", files handed in up to "
                        + limits.handIn() / (1024 * 1024)
                        + " MiB");
        environment.forEach(specification::environment);
        // Asked of the runtime this container is made for, and recorded for it: a container made
        // without mounts is given its files after each start, whatever the runtime says then.
        final boolean shared = podman.facts().sharesFolders(project.runtime());
        final List<CarriedFolders.Folder> carried = new java.util.ArrayList<>();
        // By name on the command line and by value in podman's environment, both from the spec.
        specification.environment(org.fuin.porelo.wire.LimitFactors.ENVIRONMENT, started.line());
        if (authority != null) {
            if (shared) {
                specification.volumeReadOnly(authority, TaskCertificates.MOUNT, Purpose.HAND_IN);
            } else {
                carried.add(CarriedFolders.Folder.CERTIFICATE);
            }
            specification.environment("NODE_EXTRA_CA_CERTS", TaskCertificates.MOUNT);
        }
        if (shared && wiring.mailbox() != null) {
            // The agent's own inbox and outbox, and nothing else of the mailbox: what the host
            // keeps on the other side of this mount includes the originals of refused messages,
            // which hold in clear text exactly what the filter refused to let out.
            specification.volume(wiring.mailbox(), Mailbox.MOUNT, Purpose.LIVE_CHANNEL);
        }
        // The agent's screen, written by the task's root where the agent cannot write, so reading
        // it costs a file.
        if (shared) {
            specification.volume(ScreenFile.prepare(state), ScreenFile.MOUNT, Purpose.LIVE_CHANNEL);
        }
        if (environment.containsValue(SigningShim.MOUNT)) {
            // A certified task's git signs through its gate with this, read-only: its key is on
            // the host, and the program that asks for a signature is not the agent's to change.
            final Path signing = SigningShim.prepare(state, factors.get());
            if (shared) {
                specification.volumeReadOnly(signing, SigningShim.MOUNT, Purpose.HAND_IN);
            } else {
                carried.add(CarriedFolders.Folder.SIGNING);
            }
        }
        final TaskGuide guide = new TaskGuide(paths, container);
        if (guide.exists()) {
            // What Porelo gives the agent here, which it takes in when it starts: written by the
            // launch before this.
            if (shared) {
                specification.volume(guide.directory(), TaskGuide.MOUNT, Purpose.HAND_IN);
            } else {
                carried.add(CarriedFolders.Folder.GUIDE);
            }
        }
        final TaskResult result = new TaskResult(paths);
        if (result.hasBox(container)) {
            // The one file the task hands back, written there by its agent and taken by the host
            // at its end; nothing else of the result's directory is mounted.
            if (shared) {
                specification.volume(result.box(container), TaskResult.MOUNT, Purpose.RESULT);
            } else {
                carried.add(CarriedFolders.Folder.RESULT);
                result.fetched(container);
            }
        }
        final TaskGiven given = new TaskGiven(paths);
        if (given.has(container)) {
            // The files it was given at its start, written by the launch before this: read only,
            // so what it reads there is what it was given.
            if (shared) {
                specification.volumeReadOnly(
                        given.files(container), TaskGiven.MOUNT, Purpose.HAND_IN);
            } else {
                carried.add(CarriedFolders.Folder.GIVEN);
            }
        }
        final TaskRepositories reading = new TaskRepositories(paths, container);
        if (reading.exists()) {
            // A task that reads its whole project: every repository's main, assembled by the launch
            // before this, and read only, so nothing the agent does there can be kept or pushed.
            if (shared) {
                specification.volumeReadOnly(
                        reading.directory(), TaskRepositories.MOUNT, Purpose.HAND_IN);
            } else {
                carried.add(CarriedFolders.Folder.REPOSITORIES);
            }
        }
        new CarriedFolders(paths, container).record(shared ? null : carried);
        if (!shared) {
            out.println(
                    "folders   none shared with this machine: what the task is given is copied into"
                            + " it, and its mailbox and its screen are not there");
        }
        if (exchange != null) {
            final String refused = exchangeRefusal(podman.facts(), project.runtime());
            if (refused != null) {
                // Refused by its launch before anything of the host was changed.
                throw new IOException(refused);
            }
            specification.volume(
                    exchange.directory().path(), HostDirectories.MOUNT, Purpose.EXCHANGE);
        }
        // The id podman gives back is what makes it Porelo's task, never its name: recorded before
        // it first starts, so every act on it after this, and its hooks, go to this container and
        // no other of the same name.
        // Through the start's gate, which may ask once more whether it may be made at all: after
        // the image's build, which can take minutes, and while the gate holds what a stop of every
        // task waits on, so such a stop finds this container running, or it is never made. Made
        // and first started in it: a stop that came between the two would not list a container
        // that is not running yet, and it would start after the stop.
        final StartGate gate = spec.startGate();
        final Making making =
                use -> {
                    final String id = podman.containers().create(specification);
                    if (use != null) {
                        use.made(id);
                    }
                    recordCreated(container, id);
                    out.println("container " + container);
                    // Asked once more with the container made: a stop that waited past
                    // its bound for the gate wrote its hold without it while podman made
                    // the container, and then this start removes it and runs nothing.
                    try {
                        gate.created(container);
                    } catch (IOException | RuntimeException refused) {
                        final String kept = podman.containers().forceRemove(container);
                        if (kept != null) {
                            refused.addSuppressed(
                                    new IOException("the container made is not removed: " + kept));
                        }
                        throw refused;
                    }

                    // If the nft hook fails, this is where it stops: the container never
                    // reaches running.
                    new TaskDone(paths).clear(container);
                    result.clear(container);
                    podman.containers().start(container);
                    return id;
                };
        gate.starting(
                () ->
                        exchange == null || account == null
                                ? making.run(null)
                                : exchanging(exchange, account.number(), container, making));
        out.println("started   yes");
        return prepared;
    }

    /** Why a task on a runtime that shares no folder has no directory of this host. */
    private static final String EXCHANGE_UNSHARED =
            "--host-directory: the runtime this task is made for shares no folder with this"
                    + " machine, so no directory of it can be mounted";

    /**
     * Why a task under gVisor has none: its kernel judges by owner, group and mode alone, and only
     * an entry in the access list opens the directory to the agent.
     */
    private static final String EXCHANGE_CLOSED =
            "--host-directory: this project's tasks run under gVisor, which ignores access lists, so"
                    + " the task could not open the directory. Give it files with 'porelo task give'"
                    + " and fetch them with 'porelo task take-out', or start it in a project without"
                    + " 'runtime: gvisor'";

    /**
     * Says why a task can have no directory of this host mounted.
     *
     * @param facts What the container runtime can do.
     * @param runtime The runtime the task is made for.
     * @return The reason, or {@code null} when it can.
     */
    public static @Nullable String exchangeRefusal(
            final RuntimeFacts facts, final TaskRuntime runtime) {
        if (runtime == TaskRuntime.GVISOR) {
            return EXCHANGE_CLOSED;
        }
        return facts.sharesFolders(runtime) ? null : EXCHANGE_UNSHARED;
    }

    /**
     * Puts what the task is given into its running container where that has no folder of this
     * machine mounted, and does nothing for any other. Called once the loaded rules are compared
     * and before anything else enters the container.
     *
     * @param container The task, running.
     * @param again Whether it was given it at an earlier start.
     * @throws CarriedFolders.NotCarried When a folder did not arrive, naming it; the caller stops
     *     the container.
     */
    public void carryIn(final String container, final boolean again) {
        new CarriedFolders(paths, container).carry(podman.files(), factors.get(), again);
    }

    /** Makes, records and first starts a container, for a use of a directory of this host. */
    @FunctionalInterface
    private interface Making {
        String run(HostDirectories.@Nullable Taken use) throws IOException;
    }

    /**
     * Whom a directory of this host is opened to.
     *
     * @param image The id of the image the number was read from, which the container is made from.
     * @param number The number of the task's user on this host.
     */
    private record ExchangeAccount(String image, long number) {}

    private static ExchangeAccount exchangeAccount(
            final org.fuin.porelo.runtime.container.@Nullable TaskImages images, final String image)
            throws IOException {
        final String id = images == null ? null : images.id(image).orElse(null);
        final java.util.OptionalLong number =
                images == null || id == null
                        ? java.util.OptionalLong.empty()
                        : images.hostUser(id, org.fuin.porelo.runtime.Podman.AGENT_USER);
        if (id == null || number.isEmpty()) {
            throw new IOException(
                    "which account of this host the task's user is cannot be told, so no directory"
                            + " is opened to it");
        }
        return new ExchangeAccount(id, number.getAsLong());
    }

    /**
     * Makes and starts a container that has a directory of this host. One that does not come to run
     * with exactly this directory is removed, since nobody worked in it yet, and then what was
     * changed for it is undone.
     */
    private String exchanging(
            final StartSpec.Exchange exchange,
            final long account,
            final String container,
            final Making making)
            throws IOException {
        final HostDirectories.Taken use =
                exchange.directory().take(account, container, exchange.accepted());
        try {
            exchange.directory().refuseReplaced();
            final String id = making.run(use);
            // Before anything of the task's user runs: the runtime took a path, and what stood
            // there at that moment is only told by what the container has.
            HostDirectories.refuseOther(
                    podman.files(),
                    podman.commands(),
                    container,
                    exchange.directory(),
                    factors.get());
            return id;
        } catch (final IOException | RuntimeException refused) {
            try {
                final String made = use.container();
                final String kept = made == null ? null : podman.containers().forceRemove(made);
                if (kept == null) {
                    use.release();
                } else {
                    refused.addSuppressed(
                            new IOException("the container made is not removed: " + kept));
                }
            } catch (final IOException | RuntimeException left) {
                refused.addSuppressed(left);
            }
            throw refused;
        }
    }

    /**
     * Finishes a start whose loaded rules were compared with the prepared ones: the first that
     * enters the container. Installs the task's authority where its start copied one into its
     * state, gives it the account's tmux settings and starts its screen writer and its virtual
     * screen.
     *
     * @param container The task, running.
     * @param out Where the start is said.
     * @param progress Told the container is done.
     */
    public void finishStart(
            final String container, final PrintWriter out, final StartProgress progress) {
        // Installs nothing where the start copied no authority into the task's state.
        trustCertificates(container);
        giveAccountTmux(container, out);
        startScreenWriter(container);
        final String unseen = startView(container);
        if (unseen != null) {
            out.println("view      " + unseen);
        }
        progress.containerDone();
    }

    /**
     * Reapplies the task's saved authority after a start, also when resuming after a reboot.
     *
     * @param container The task.
     */
    public void trustCertificates(String container) {
        TaskCertificates.install(podman.commands(), podman.containers(), paths, container);
    }

    /**
     * Copies the account's own tmux settings into a task that just started, before its session
     * does: the session reads them after Porelo's and before what Porelo depends on. Never fatal,
     * since a task without them is a task as before.
     *
     * @param container The task's container.
     * @param out Where the start is said.
     */
    void giveAccountTmux(final String container, final PrintWriter out) {
        if (!Files.isRegularFile(paths.tasks().accountTmux())) {
            return;
        }
        final String target = org.fuin.porelo.runtime.Containerfile.ACCOUNT_TMUX_CONF;
        try {
            asRoot(
                    container,
                    List.of("dd", "of=" + target, "status=none"),
                    paths.tasks().accountTmux(),
                    "the account's tmux settings could not be written");
            asRoot(
                    container,
                    List.of("chmod", "0644", target),
                    null,
                    "the account's tmux settings could not be made read-only");
            out.println(
                    "tmux      " + paths.tasks().accountTmux() + " (the account's own settings)");
        } catch (final IOException ex) {
            out.println(
                    "tmux      " + paths.tasks().accountTmux() + " not given: " + ex.getMessage());
        }
    }

    /**
     * Starts the task's screen writer, which lives as long as the container: after every start,
     * since a stop ends it. A task made before the screen's directory was mounted ends it at once,
     * and is read as before.
     *
     * @param container The task's container.
     */
    public void startScreenWriter(final String container) {
        try {
            if (podman.commands().asRootDetached(container, ScreenFile.writer(factors.get()))
                    != 0) {
                throw new IOException("the screen writer did not start");
            }
        } catch (IOException | org.fuin.porelo.runtime.ContainerException ex) {
            // Its screen is then asked of the task, as it always was.
        }
    }

    /**
     * Starts the virtual screen of a task that was made with one, after every start, since a stop
     * ends it. What the task was made with is read from its own record, never from its project's
     * settings of today: its image is the one it was made with too. Never fatal.
     *
     * @param container The task's container.
     * @return Why the screen is not there, or {@code null} when it is, or the task has none.
     */
    public @Nullable String startView(final String container) {
        final org.fuin.porelo.wire.TaskProfile made =
                org.fuin.porelo.wire.TaskProfile.readFrom(paths.tasks().containerState(container));
        if (made == null || made.view() == null) {
            return null;
        }
        final String why;
        try {
            final org.fuin.porelo.core.process.CommandResult started =
                    podman.commands()
                            .askAsRun(
                                    container,
                                    org.fuin.porelo.runtime.ViewScreen.start(),
                                    factors.get().machines(VIEW_LIMIT));
            if (started.exitCode() == 0) {
                return null;
            }
            // The agent's image wrote it: one line, printable.
            why =
                    started.standardError()
                            .lines()
                            .reduce((first, last) -> last)
                            .map(line -> line.replaceAll("\\p{Cntrl}", " ").strip())
                            .filter(line -> !line.isEmpty())
                            .orElse("exit " + started.exitCode());
        } catch (final org.fuin.porelo.core.process.CommandException ex) {
            return "the task's screen did not come up, so no view of it opens: " + ex.getMessage();
        }
        return "the task's screen did not come up, so no view of it opens: " + why;
    }

    /** How long the virtual screen has to come up, before the machine's limit factor. */
    private static final java.time.Duration VIEW_LIMIT = java.time.Duration.ofSeconds(30);

    /**
     * Returns the path of the running porelo binary, for the hooks to start helpers with.
     *
     * @return Absolute path, or the bare name if this process cannot see its own path - which
     *     happens under a JVM and is why the hooks check the file before using it.
     */
    private String poreloBinary() {
        return PoreloBinary.path();
    }

    /**
     * Returns the resolvers the host uses, which the probe of a task's network block must not reach
     * from inside it.
     *
     * @return Resolver addresses, falling back to a public one when /etc/resolv.conf names none a
     *     task could send to.
     */
    public static java.util.List<String> hostResolvers() {
        try {
            return resolvers(Files.readAllLines(Path.of("/etc/resolv.conf")));
        } catch (IOException ex) {
            return resolvers(java.util.List.of());
        }
    }

    /**
     * Reads the resolvers out of the lines of a {@code resolv.conf}, as the C library does: words
     * with any blank between them, the address the second.
     *
     * @param lines The lines.
     * @return Each address a task could send to, once, or a public one when there is none.
     */
    static java.util.List<String> resolvers(final java.util.List<String> lines) {
        final java.util.Set<String> found = new java.util.LinkedHashSet<>();
        for (final String line : lines) {
            final String[] words = line.split("[ \\t]+");
            if (words.length < 2 || !"nameserver".equals(words[0])) {
                continue;
            }
            // A comment may stand right behind the address.
            final String address = words[1].split("[#;]", 2)[0];
            if (!address.isEmpty() && !address.startsWith("127.") && !address.contains(":")) {
                found.add(address);
            }
        }
        return found.isEmpty() ? java.util.List.of("8.8.8.8") : java.util.List.copyOf(found);
    }

    /**
     * Runs an agent inside a running container.
     *
     * <p>The command is built by the agent itself, over its socket, from its own declared flags -
     * Porelo does not know how to invoke it and should not learn. The output is written to a file
     * so the same agent can be asked to render it afterwards.
     *
     * @param agent The installed agent.
     * @param binary Its binary, checked in this container by {@link #agentBinary}.
     * @param container Container to run in.
     * @param request What to ask the agent to do.
     * @param environment Variables for the run; phantom tokens only.
     * @param logFile Where the agent's raw output goes.
     * @param timeout How long the agent may run.
     * @return What became of the agent.
     * @throws AgentBinary.Refusal If the agent's command starts with another program.
     */
    public org.fuin.porelo.runtime.container.CommandOutcome runAgent(
            org.fuin.porelo.agent.api.InstalledAgent agent,
            AgentBinary.Pinned binary,
            String container,
            org.fuin.porelo.agent.api.RunRequest request,
            java.util.Map<String, String> environment,
            Path logFile,
            java.time.Duration timeout) {
        return runAgent(
                agent, binary, container, request, null, environment, logFile, timeout, null);
    }

    /**
     * Runs an agent inside a running container with a reasoning effort.
     *
     * <p>The effort's arguments are added by Porelo from the definition the agent described, never
     * by the agent's own command builder: an adapter built before efforts would drop one silently.
     *
     * @param agent The installed agent.
     * @param binary Its binary, checked in this container by {@link #agentBinary}.
     * @param container Container to run in.
     * @param request What to ask the agent to do.
     * @param effort One of the efforts its definition lists, or {@code null} for none.
     * @param environment Variables for the run; phantom tokens only.
     * @param logFile Where the agent's raw output goes.
     * @param timeout How long the agent may run.
     * @param client What its client leaves for whoever settles the run, or {@code null}.
     * @return What became of the agent.
     * @throws AgentBinary.Refusal If the agent's command starts with another program.
     */
    public org.fuin.porelo.runtime.container.CommandOutcome runAgent(
            org.fuin.porelo.agent.api.InstalledAgent agent,
            AgentBinary.Pinned binary,
            String container,
            org.fuin.porelo.agent.api.RunRequest request,
            @Nullable String effort,
            java.util.Map<String, String> environment,
            Path logFile,
            java.time.Duration timeout,
            org.fuin.porelo.runtime.container.@Nullable RunClient client) {
        // Told what Porelo gives it as an attended start is: the agent builds its command, and
        // Porelo adds the effort and the guide, both behind its sandboxed prefix.
        return podman.commands()
                .execute(
                        container,
                        environment,
                        binary.running(
                                new TaskGuide(paths, container)
                                        .instructing(
                                                agent.definition(),
                                                agent.definition()
                                                        .efforted(
                                                                agent.buildCommand(request),
                                                                effort))),
                        logFile,
                        timeout,
                        client);
    }

    /**
     * Checks, as the container's root, the binary an agent is started by in a running task.
     *
     * @param container The task.
     * @param definition The agent.
     * @return Its checked absolute path, or the refusal.
     */
    public AgentBinary.Checked agentBinary(
            String container, org.fuin.porelo.agent.api.AgentDefinition definition) {
        return AgentBinary.check(podman.commands(), container, definition);
    }

    /**
     * Writes a file inside the container, with its content on standard input.
     *
     * @param container Container name.
     * @param file What to write.
     * @throws IOException If the content cannot be handed over.
     */
    public void place(String container, org.fuin.porelo.agent.api.ContainerFile file)
            throws IOException {

        final Path temporary =
                Files.createTempFile(
                        "porelo-place",
                        "",
                        java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                                java.nio.file.attribute.PosixFilePermissions.fromString(
                                        "rw-------")));
        try {
            Files.writeString(temporary, file.content(), StandardCharsets.UTF_8);
            final @Nullable String failure;
            try {
                failure =
                        podman.files()
                                .write(
                                        container,
                                        file.path(),
                                        temporary,
                                        file.ownerOnly() ? "600" : "644");
            } catch (org.fuin.porelo.runtime.ContainerException ex) {
                throw new IOException("Could not write " + file.path() + " in " + container, ex);
            }
            if (failure != null) {
                throw new IOException(failure);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Runs a command as the container's root, failing with what it was trying to do.
     *
     * @param container The task's container.
     * @param command The command in it.
     * @param stdin A file to feed it, or {@code null}.
     * @param failure What to say when it does not succeed.
     * @throws IOException If it fails or cannot be started.
     */
    private void asRoot(
            String container, List<String> command, @Nullable Path stdin, String failure)
            throws IOException {
        final int exit;
        try {
            exit = podman.commands().asRoot(container, command, stdin);
        } catch (org.fuin.porelo.runtime.ContainerException ex) {
            throw new IOException(failure, ex);
        }
        if (exit != 0) {
            throw new IOException(failure);
        }
    }

    /**
     * Runs a command inside a running container.
     *
     * @param container Container name.
     * @param environment Variables for this command.
     * @param command Program and arguments.
     * @param log File the output goes to.
     * @param timeout How long it may run.
     * @return What became of the command.
     */
    public org.fuin.porelo.runtime.container.CommandOutcome execute(
            String container,
            java.util.Map<String, String> environment,
            java.util.List<String> command,
            Path log,
            java.time.Duration timeout) {
        return podman.commands().execute(container, environment, command, log, timeout, null);
    }

    /**
     * Reads a running container's {@code /etc/hosts}, as the agent sees it.
     *
     * @param container Container name.
     * @return What was read and the exit code; a runtime that cannot be run throws {@link
     *     org.fuin.porelo.core.process.CommandException}.
     */
    public org.fuin.porelo.core.process.CommandResult hosts(final String container) {
        return podman.commands()
                .ask(container, java.util.Map.of(), java.util.List.of("/bin/cat", "/etc/hosts"));
    }

    /**
     * Returns the attach of a shell to a running container, for the person's terminal.
     *
     * @param container Container name.
     * @param shell Shell to run.
     * @return The terminal to run.
     */
    public Terminal attachCommand(String container, String shell) {
        return sessions.attach(container, java.util.List.of(shell), java.util.List.of());
    }

    /**
     * Returns the attach that runs something and then leaves a shell.
     *
     * @param container Container name.
     * @param shell Shell to leave behind.
     * @param command What to run first.
     * @return The terminal to run.
     */
    public Terminal attachCommand(String container, String shell, String command) {
        return attachCommand(container, shell, command, null);
    }

    /**
     * Says whether the session's own shell reported that it ended.
     *
     * @param container Container name.
     * @return Whether the work finished, as opposed to somebody detaching.
     */
    public boolean sessionEnded(String container) {
        return sessions.ended(container);
    }

    /**
     * Returns the attach that runs something, then leaves a shell whose prompt names the task.
     *
     * @param container Container name.
     * @param shell Shell to leave behind.
     * @param command What to run first, or {@code null} for the shell alone.
     * @param label Text for the prompt.
     * @return The terminal to run.
     */
    public Terminal attachCommand(
            String container,
            String shell,
            @org.jspecify.annotations.Nullable String command,
            @org.jspecify.annotations.Nullable String label) {
        // Inside the task's one session rather than beside it. A plain exec ran the agent as a
        // child of this terminal: closing the window took the agent with it, and attaching from
        // anywhere else created a second, empty session and showed a bare shell in the workspace.
        return sessions.attach(container, shell, command, label, java.util.List.of());
    }

    /**
     * Stops and removes a container.
     *
     * @param container Container name.
     */
    public void remove(String container) {
        podman.containers().remove(container);
    }

    /**
     * Records the id podman gave back for a task's new container, in its runtime directory and
     * where a reboot does not reach: the rest of its state is saved only once it started, so a
     * container whose start was refused was, after a reboot, no task that {@code task remove} could
     * reach, and kept its name taken.
     *
     * @param container The task's name.
     * @param id What {@code podman create} printed.
     * @throws IOException If it printed no id, or the record cannot be written.
     */
    void recordCreated(final String container, final String id) throws IOException {
        final String made = id.strip();
        if (!Sidecar.isId(made)) {
            throw new IOException("podman gave back no container id: '" + made + "'");
        }
        // Told before anything is written: the container is this start's once podman made it, and
        // a start told only after both records held no id of its own when the second failed, took
        // its own container for another start's and cleaned up nothing of it.
        created.accept(made);
        Sidecar.recordId(paths.tasks().containerState(container), id);
        final Path durable = paths.tasks().taskRecord(container);
        if (!Files.isDirectory(durable)) {
            Directories.create(durable);
            Files.setPosixFilePermissions(
                    durable, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        Sidecar.recordId(durable, id);
        final TaskReservations.Lease held = reservation;
        if (held != null) held.created(id);
    }

    /**
     * Stops the helpers of a task whose container is not running.
     *
     * <p>A container that ran is reaped by the poststop hook, which stops everything the state
     * directory records a pid for. A container that never <em>started</em> - a refused ruleset, a
     * failed image build - fires no hook at all, and the vault proxy, gate and watcher started
     * before it then outlive the run with nobody to stop them. Measured: they hold their sockets,
     * and the next run fails for a reason that has nothing to do with what changed.
     *
     * <p>Only once the runtime says the task has ended: one still running, with or without an
     * attached shell, keeps its helpers, and so does one the runtime could not be asked about,
     * since the helpers' pid files are all that would stop them later.
     *
     * @param container Container name.
     * @return What the runtime answered; the helpers were stopped only for {@link RunAnswer#ENDED}.
     */
    public RunAnswer reapOrphans(String container) {
        final RunAnswer answer = podman.containers().runs(container);
        if (answer == RunAnswer.ENDED) {
            TaskLifecycle.stopHelpers(paths.tasks().containerState(container));
        }
        return answer;
    }

    /**
     * Returns the host part of a git remote, for the firewall and the resolver.
     *
     * <p>Handles the two shapes a git remote actually takes: an SSH one like {@code
     * git@forge.example:you/repo.git}, which is not a URL, and an ordinary {@code https://} URL.
     *
     * @param upstream Remote as written in the project file.
     * @return Host, or {@code null} if none can be read.
     */
    public static @Nullable String upstreamHost(@Nullable String upstream) {
        if (upstream == null || upstream.isBlank()) {
            return null;
        }
        final String value = upstream.strip();
        if (value.contains("://")) {
            final String rest = value.substring(value.indexOf("://") + 3);
            final String authority = rest.split("/", 2)[0];
            final String hostPort =
                    authority.contains("@")
                            ? authority.substring(authority.indexOf('@') + 1)
                            : authority;
            final String host = hostPort.split(":", 2)[0];
            return host.isBlank() ? null : host;
        }
        if (value.contains("@") && value.contains(":")) {
            final String afterUser = value.substring(value.indexOf('@') + 1);
            final String host = afterUser.split(":", 2)[0];
            return host.isBlank() ? null : host;
        }
        return null;
    }

    /**
     * Loads the images a task's builds may start containers from, before the task runs: nothing is
     * fetched for it later.
     */
    private static void loadContainerImages(
            final java.util.List<String> names,
            final java.util.Optional<org.fuin.porelo.runtime.container.TaskImages> images,
            final PrintWriter out) {
        if (names.isEmpty()) {
            return;
        }
        final org.fuin.porelo.runtime.container.TaskImages held =
                images.orElseThrow(
                        () ->
                                new org.fuin.porelo.runtime.ContainerException(
                                        "the project's 'containers' cannot be served: this"
                                                + " machine's container runtime loads no images"));
        for (final String name : names) {
            if (!held.has(name)) {
                // It can take minutes, so it is said before.
                out.println("loading   " + name + ", for the containers of a build");
                out.flush();
                held.load(name);
            }
        }
    }
}
