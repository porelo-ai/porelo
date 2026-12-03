package org.fuin.porelo.app;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.runtime.ContainerSpec;
import org.fuin.porelo.runtime.Podman;
import org.fuin.porelo.shield.NftRuleset;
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
    public interface StartProgress {
        /** Reports that the image build is about to be taken. */
        void imageStarted();

        /** Reports a successful image build. */
        void imageDone();

        /** Reports that creation and startup of the container are about to begin. */
        void containerStarted();

        /** Reports a successfully started container. */
        void containerDone();
    }

    private static final StartProgress NO_PROGRESS =
            new StartProgress() {
                /** {@inheritDoc} */
                @Override
                public void imageStarted() {}

                /** {@inheritDoc} */
                @Override
                public void imageDone() {}

                /** {@inheritDoc} */
                @Override
                public void containerStarted() {}

                /** {@inheritDoc} */
                @Override
                public void containerDone() {}
            };

    /**
     * The file in a task's state holding the bytes one handed-in file may have, fixed when the task
     * starts.
     */
    public static final String HAND_IN_LIMIT_FILE = "hand-in.limit";

    /**
     * The file in a task's state holding the address the task reaches this host at, which the
     * clearance watcher never asks about.
     */
    public static final String HOST_ADDRESS_FILE = "host-address";

    private final Podman podman;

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
     * Constructor.
     *
     * @param runner Runs external programs.
     * @param paths Where files go.
     */
    public TaskRunner(CommandRunner runner, PoreloPaths paths) {
        this(runner, paths, name -> null, () -> org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Constructor with the environment the operator's terminal is read from.
     *
     * @param runner Runs commands.
     * @param paths Where files go.
     * @param environment Reads an environment variable.
     * @param limits The account's factors, asked for when a task needs them.
     */
    public TaskRunner(
            CommandRunner runner,
            PoreloPaths paths,
            java.util.function.UnaryOperator<String> environment,
            java.util.function.Supplier<org.fuin.porelo.wire.LimitFactors> limits) {
        // The agent's starts go into the AppArmor task profile where it holds.
        this.podman =
                new Podman(runner, "podman", paths.egress().networkConfiguration(), environment)
                        .confining(org.fuin.porelo.wire.AppArmorProfile.real().taskProfile())
                        .limitedBy(limits);
        this.paths = paths;
        this.commands = runner;
        this.factors = limits;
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
     * Prepares and starts a container for one task.
     *
     * <p>The name is passed in rather than returned, so that a caller can clean up a container that
     * was created but failed to start. Returning it would leave that container behind, because the
     * failure happens before the return.
     *
     * @param project The project.
     * @param container Container name.
     * @param out Where progress is reported.
     * @throws IOException If a file cannot be written.
     */
    public void start(Project project, String container, PrintWriter out) throws IOException {
        start(project, container, org.fuin.porelo.runtime.ImageLayers.none(), out);
    }

    /**
     * Prepares and starts a container for one task, with layers contributed by an agent and by the
     * project itself.
     *
     * @param project The project.
     * @param container Container name.
     * @param layers What the agent and the project add to the image.
     * @param out Where progress is reported.
     * @throws IOException If a file cannot be written.
     */
    public void start(
            Project project,
            String container,
            org.fuin.porelo.runtime.ImageLayers layers,
            PrintWriter out)
            throws IOException {
        start(project, container, layers, java.util.Map.of(), out);
    }

    /**
     * Prepares and starts a container for one task.
     *
     * @param project The project.
     * @param container Container name.
     * @param layers What the agent and the project add to the image.
     * @param environment Variables to set inside the container. Phantom tokens only.
     * @param out Where progress is reported.
     * @throws IOException If a file cannot be written.
     */
    public void start(
            Project project,
            String container,
            org.fuin.porelo.runtime.ImageLayers layers,
            java.util.Map<String, String> environment,
            PrintWriter out)
            throws IOException {
        start(project, container, layers, environment, java.util.List.of(), out);
    }

    /**
     * Prepares and starts a container for one task.
     *
     * @param project The project.
     * @param container Container name.
     * @param layers What the agent and the project add to the image.
     * @param environment Variables to set inside the container. Phantom tokens only.
     * @param allowedDomains Domains the container's resolver will answer for.
     * @param out Where progress is reported.
     * @throws IOException If a file cannot be written.
     */
    public void start(
            Project project,
            String container,
            org.fuin.porelo.runtime.ImageLayers layers,
            java.util.Map<String, String> environment,
            java.util.List<String> allowedDomains,
            PrintWriter out)
            throws IOException {
        start(project, container, layers, environment, allowedDomains, TaskWiring.none(), out);
    }

    /**
     * Prepares and starts a container for one task.
     *
     * @param project The project.
     * @param container Container name.
     * @param layers What the agent and the project add to the image.
     * @param environment Variables to set inside the container.
     * @param allowedDomains Domains the container's resolver will answer for.
     * @param wiring Host-side endpoints this container is attached to.
     * @param out Where progress is reported.
     * @throws IOException If a file cannot be written.
     */
    public void start(
            Project project,
            String container,
            org.fuin.porelo.runtime.ImageLayers layers,
            java.util.Map<String, String> environment,
            java.util.List<String> allowedDomains,
            TaskWiring wiring,
            PrintWriter out)
            throws IOException {
        start(
                project,
                project.ownRepository(),
                container,
                layers,
                environment,
                allowedDomains,
                wiring,
                out);
    }

    /**
     * Starts a task, naming the repository it works on.
     *
     * @param project The project.
     * @param repository Which of its repositories this task works on.
     * @param container Container name.
     * @param layers What the image is built from.
     * @param environment What the container is given.
     * @param allowedDomains What its resolver may answer.
     * @param wiring Host-side endpoints this container is attached to.
     * @param out Where progress is reported.
     * @throws IOException If a file cannot be written.
     */
    public void start(
            Project project,
            org.fuin.porelo.core.project.Repository repository,
            String container,
            org.fuin.porelo.runtime.ImageLayers layers,
            java.util.Map<String, String> environment,
            java.util.List<String> allowedDomains,
            TaskWiring wiring,
            PrintWriter out)
            throws IOException {
        start(project, repository, "", container, layers, environment, allowedDomains, wiring, out);
    }

    /**
     * Starts a task, naming the repository it works on.
     *
     * @param project The project.
     * @param repository Which of its repositories this task works on.
     * @param container Container name.
     * @param layers What the image is built from.
     * @param environment What the container is given.
     * @param allowedDomains What its resolver may answer.
     * @param wiring Host-side endpoints this container is attached to.
     * @param out Where progress is reported.
     * @throws IOException If a file cannot be written.
     */
    public void start(
            Project project,
            org.fuin.porelo.core.project.Repository repository,
            String commit,
            String container,
            org.fuin.porelo.runtime.ImageLayers layers,
            java.util.Map<String, String> environment,
            java.util.List<String> allowedDomains,
            TaskWiring wiring,
            PrintWriter out)
            throws IOException {

        start(
                project,
                repository,
                commit,
                container,
                layers,
                environment,
                allowedDomains,
                wiring,
                out,
                NO_PROGRESS);
    }

    /**
     * Starts a task while reporting build and container progress.
     *
     * @param project The project.
     * @param repository Its repository.
     * @param commit Verified commit.
     * @param container Container name.
     * @param layers Image layers.
     * @param environment Container variables.
     * @param allowedDomains Resolver names.
     * @param wiring Host endpoints.
     * @param out Existing output.
     * @param progress Build and container transitions.
     * @throws IOException If state cannot be written.
     */
    public void start(
            Project project,
            org.fuin.porelo.core.project.Repository repository,
            String commit,
            String container,
            org.fuin.porelo.runtime.ImageLayers layers,
            java.util.Map<String, String> environment,
            java.util.List<String> allowedDomains,
            TaskWiring wiring,
            PrintWriter out,
            StartProgress progress)
            throws IOException {

        start(
                project,
                repository,
                commit,
                container,
                layers,
                environment,
                allowedDomains,
                wiring,
                out,
                progress,
                org.fuin.porelo.runtime.ContainerName.taskIn(project.name(), container),
                null);
    }

    /** Starts a container with its logical task and original short spelling in its sidecar. */
    public void start(
            Project project,
            org.fuin.porelo.core.project.Repository repository,
            String commit,
            String container,
            org.fuin.porelo.runtime.ImageLayers layers,
            java.util.Map<String, String> environment,
            java.util.List<String> allowedDomains,
            TaskWiring wiring,
            PrintWriter out,
            StartProgress progress,
            String task,
            @org.jspecify.annotations.Nullable String shortName)
            throws IOException {

        final Path state = paths.tasks().containerState(container);
        Directories.create(state);
        final Path authority = TaskCertificates.prepare(paths, state);

        final List<String> hostServices = project.egress().hostServices();
        if (!hostServices.isEmpty()) {
            java.util.Objects.requireNonNull(
                    wiring.gateAddress(), "declared host services require the gate's address");
        }

        // No class opens a port to the upstream: an online task's remote is its gate, like a
        // guarded one's, and only the host reaches the upstream.
        final Path ruleset = state.resolve("ruleset.nft");
        Files.writeString(
                ruleset,
                rulesetFor(
                        project,
                        hostResolvers(),
                        wiring.gateAddress(),
                        wiring.gatePort(),
                        hostServices),
                StandardCharsets.UTF_8);
        out.println("policy    " + ruleset);
        if (wiring.gateAddress() != null) {
            Files.writeString(
                    state.resolve(HOST_ADDRESS_FILE), wiring.gateAddress(), StandardCharsets.UTF_8);
        }

        // Written before the container is created, like the ruleset: the supervisor hook reads it
        // while the container is coming up.
        final Path dnsConfig = state.resolve("dns.conf");
        final org.fuin.porelo.shield.DnsPolicy dns =
                dnsPolicyFor(project, allowedDomains, hostServices, wiring.gateAddress());
        dns.writeTo(dnsConfig);
        out.println(
                "resolver  "
                        + dnsConfig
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
                        dnsConfig.toString(),
                        poreloBinary(),
                        state.toString(),
                        task,
                        project.shortName(),
                        shortName,
                        started)
                .writeTo(sidecarFile);
        out.println("sidecar   " + sidecarFile);

        // One build of a project at a time: the daemon and a terminal starting it at once wrote one
        // Containerfile over the other and tagged one image with either's.
        final Path context = paths.tasks().buildContext(project.imageKey());
        final String image;
        progress.imageStarted();
        try {
            image =
                    FileLocks.holding(
                            context.resolveSibling(context.getFileName() + ".build.lock"),
                            () ->
                                    podman.buildImage(
                                            project,
                                            context,
                                            layers,
                                            org.fuin.porelo.runtime.Podman.Rebuild.CACHED,
                                            out::println));
        } catch (final java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        out.println("image     " + image);
        progress.imageDone();
        progress.containerStarted();

        final ContainerSpec specification =
                new ContainerSpec(container, image)
                        .command("sleep", "infinity")
                        // The project's alone, whichever of its repositories the task works on.
                        .limits(project.limits())
                        .resolver(org.fuin.porelo.shield.DnsPolicy.LISTEN_ADDRESS)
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
        // By name on the command line and by value in podman's environment, both from the spec.
        specification.environment(org.fuin.porelo.wire.LimitFactors.ENVIRONMENT, started.line());
        if (authority != null) {
            specification
                    .volumeReadOnly(authority, TaskCertificates.MOUNT)
                    .environment("NODE_EXTRA_CA_CERTS", TaskCertificates.MOUNT);
        }
        if (wiring.mailbox() != null) {
            // The agent's own inbox and outbox, and nothing else of the mailbox: what the host
            // keeps on the other side of this mount includes the originals of refused messages,
            // which hold in clear text exactly what the filter refused to let out.
            specification.volume(wiring.mailbox(), Mailbox.MOUNT);
        }
        // The agent's screen, written by the task's root where the agent cannot write, so reading
        // it costs a file.
        specification.volume(ScreenFile.prepare(state), ScreenFile.MOUNT);
        if (environment.containsValue(SigningShim.MOUNT)) {
            // A certified task's git signs through its gate with this, read-only: its key is on
            // the host, and the program that asks for a signature is not the agent's to change.
            specification.volumeReadOnly(
                    SigningShim.prepare(state, factors.get()), SigningShim.MOUNT);
        }
        final TaskGuide guide = new TaskGuide(paths, container);
        if (guide.exists()) {
            // What Porelo gives the agent here, which it takes in when it starts: written by the
            // launch before this.
            specification.volume(guide.directory(), TaskGuide.MOUNT);
        }
        final TaskResult result = new TaskResult(paths);
        if (result.hasBox(container)) {
            // The one file the task hands back, written there by its agent and taken by the host
            // at its end; nothing else of the result's directory is mounted.
            specification.volume(result.box(container), TaskResult.MOUNT);
        }
        final TaskGiven given = new TaskGiven(paths);
        if (given.has(container)) {
            // The files it was given at its start, written by the launch before this: read only,
            // so what it reads there is what it was given.
            specification.volumeReadOnly(given.files(container), TaskGiven.MOUNT);
        }
        final TaskRepositories reading = new TaskRepositories(paths, container);
        if (reading.exists()) {
            // A task that reads its whole project: every repository's main, assembled by the launch
            // before this, and read only, so nothing the agent does there can be kept or pushed.
            specification.volumeReadOnly(reading.directory(), TaskRepositories.MOUNT);
        }
        // The id podman gives back is what makes it Porelo's task, never its name: recorded before
        // it first starts, so every act on it after this, and its hooks, go to this container and
        // no other of the same name.
        recordCreated(container, podman.create(specification));
        out.println("container " + container);

        // If the nft hook fails, this is where it stops: the container never reaches running.
        new TaskDone(paths).clear(container);
        result.clear(container);
        podman.start(container);
        if (authority != null) {
            trustCertificates(container);
        }
        out.println("started   yes");
        giveAccountTmux(container, out);
        startScreenWriter(container);
        progress.containerDone();
    }

    /**
     * Reapplies the task's saved authority after a start, also when resuming after a reboot.
     *
     * @param container The task.
     */
    public void trustCertificates(String container) {
        TaskCertificates.install(
                commands,
                podman.recognizing(name -> Sidecar.recordedId(paths.tasks().containerState(name))),
                paths,
                container);
    }

    /**
     * Copies the account's own tmux settings into a task that just started, before its session
     * does: the session reads them after Porelo's and before what Porelo depends on. Never fatal,
     * since a task without them is a task as before.
     *
     * @param container The task's container.
     * @param out Where the start is said.
     */
    private void giveAccountTmux(final String container, final PrintWriter out) {
        final List<List<String>> steps = accountTmuxSteps(container);
        if (steps.isEmpty()) {
            return;
        }
        try {
            runOrFail(
                    steps.get(0),
                    paths.tasks().accountTmux(),
                    "the account's tmux settings could not be written");
            runOrFail(
                    steps.get(1), null, "the account's tmux settings could not be made read-only");
            out.println(
                    "tmux      " + paths.tasks().accountTmux() + " (the account's own settings)");
        } catch (final IOException ex) {
            out.println(
                    "tmux      " + paths.tasks().accountTmux() + " not given: " + ex.getMessage());
        }
    }

    /**
     * Returns what copies the account's tmux settings into a task: written as root and left
     * readable, so the agent reads them and cannot change them, and none when the account has no
     * such file.
     *
     * @param container The task's container.
     * @return The commands, in order; empty without the file.
     */
    List<List<String>> accountTmuxSteps(final String container) {
        if (!Files.isRegularFile(paths.tasks().accountTmux())) {
            return List.of();
        }
        final String target = org.fuin.porelo.runtime.Containerfile.ACCOUNT_TMUX_CONF;
        return List.of(
                podman.asRootWithInputArguments(
                        container, List.of("dd", "of=" + target, "status=none")),
                podman.asRootArguments(container, List.of("chmod", "0644", target)));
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
            runOrFail(
                    podman.asRootDetachedArguments(container, ScreenFile.writer(factors.get())),
                    null,
                    "the screen writer did not start");
        } catch (IOException ex) {
            // Its screen is then asked of the task, as it always was.
        }
    }

    /**
     * Returns the path of the running porelo binary, for the hooks to start helpers with.
     *
     * @return Absolute path, or the bare name if this process cannot see its own path - which
     *     happens under a JVM and is why the hooks check the file before using it.
     */
    private String poreloBinary() {
        return PoreloBinary.path();
    }

    /** Names this task's resolver refuses whatever allows them. */
    private java.util.List<String> refused = java.util.List.of();

    /**
     * Sets the names this task's resolver refuses, whatever allows them - the agent's, the
     * project's and the repository's, as the start report printed them.
     *
     * @param names Host names.
     */
    void refusing(java.util.List<String> names) {
        refused = java.util.List.copyOf(names);
    }

    private org.fuin.porelo.shield.DnsPolicy dnsPolicyFor(
            Project project,
            java.util.List<String> allowedDomains,
            List<String> hostServices,
            @Nullable String gateAddress) {
        final org.fuin.porelo.shield.DnsPolicy policy =
                new org.fuin.porelo.shield.DnsPolicy(project.securityClass());
        // Refused first in the reading, though the order does not decide it: dnsmasq takes the
        // longest match, so a refused name wins over any allowance of it or of its parent.
        refused.forEach(policy::refuse);
        // Every allowed domain, not just the upstream. Resolving a name and being allowed to reach
        // it are the same decision: a domain that resolves but is then dropped produces a clearance
        // prompt for a host the definition already declared, which is a prompt about nothing. The
        // prompt is for what an agent reached for that nobody declared.
        allowedDomains.forEach(policy::autoAllow);
        // The upstream resolvers the host itself uses. Anything the policy does not allow is
        // NXDOMAIN before it ever reaches them.
        hostResolvers().forEach(policy::upstream);
        for (final String name : hostServices) {
            policy.hostService(
                    name,
                    java.util.Objects.requireNonNull(
                            gateAddress, "declared host services require the gate's address"));
        }
        return policy;
    }

    /**
     * Returns the resolvers the host uses, so allowed queries go somewhere real.
     *
     * @return Resolver addresses, falling back to a public one when /etc/resolv.conf says nothing
     *     usable. The fallback matters: the container's own resolv.conf points at loopback, so
     *     inheriting it would make the resolver forward to itself.
     */
    static java.util.List<String> hostResolvers() {
        final java.util.List<String> found = new java.util.ArrayList<>();
        try {
            for (final String line : Files.readAllLines(Path.of("/etc/resolv.conf"))) {
                if (line.startsWith("nameserver ")) {
                    final String address = line.substring("nameserver ".length()).strip();
                    if (!address.startsWith("127.") && !address.contains(":")) {
                        found.add(address);
                    }
                }
            }
        } catch (IOException ex) {
            // Fall through to the default below.
        }
        return found.isEmpty() ? java.util.List.of("8.8.8.8") : found;
    }

    private String rulesetFor(
            Project project,
            java.util.List<String> upstreamResolvers,
            @Nullable String gateAddress,
            int gatePort,
            List<String> hostServices) {
        final NftRuleset ruleset = new NftRuleset(project.securityClass());
        if (gateAddress != null) {
            // Before the security-class check on purpose: the gate is on this machine, and an
            // offline project still has to be able to commit.
            ruleset.gate(gateAddress, gatePort);
            if (!hostServices.isEmpty()) {
                ruleset.hostService(gateAddress);
            }
        }
        if (project.securityClass() != SecurityClass.OFFLINE) {
            ruleset.localV4("127.0.0.0/8");
            // The resolver runs INSIDE this namespace, so its own upstream queries are subject to
            // this ruleset. Without these rules dnsmasq answers every query with REFUSED and the
            // container looks like it has no network at all - which is what happened the first time
            // this was wired up.
            upstreamResolvers.forEach(ruleset::resolver);
        }
        return ruleset.render();
    }

    /**
     * Runs an agent inside a running container.
     *
     * <p>The command is built by the agent itself, over varlink, from its own declared flags -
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
     * @return Exit code of the agent.
     * @throws AgentBinary.Refusal If the agent's command starts with another program.
     */
    public int runAgent(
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
     * @return Exit code of the agent.
     * @throws AgentBinary.Refusal If the agent's command starts with another program.
     */
    public int runAgent(
            org.fuin.porelo.agent.api.InstalledAgent agent,
            AgentBinary.Pinned binary,
            String container,
            org.fuin.porelo.agent.api.RunRequest request,
            @Nullable String effort,
            java.util.Map<String, String> environment,
            Path logFile,
            java.time.Duration timeout,
            Podman.@Nullable Client client) {
        // Told what Porelo gives it as an attended start is: the agent builds its command, and
        // Porelo adds the effort and the guide, both behind its sandboxed prefix.
        return podman.execute(
                container,
                environment,
                binary.running(
                        new TaskGuide(paths, container)
                                .instructing(
                                        agent.definition(),
                                        agent.definition()
                                                .efforted(agent.buildCommand(request), effort))),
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
        return AgentBinary.check(podman, container, definition);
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
            // Three calls rather than one shell script. The script concatenated the path into
            // quoted text three times, so a path containing a quote became commands; these pass it
            // as an argument, where it can only ever be a path.
            runOrFail(
                    podman.makeParentArguments(container, file.path()),
                    null,
                    "Could not create the directory for " + file.path() + " in " + container);
            runOrFail(
                    podman.writeFileArguments(container, file.path()),
                    temporary,
                    "Could not write " + file.path() + " in " + container);
            runOrFail(
                    podman.setModeArguments(
                            container, file.path(), file.ownerOnly() ? "600" : "644"),
                    null,
                    "Could not set the permissions of " + file.path() + " in " + container);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Runs one step of placing a file, failing with what it was trying to do.
     *
     * @param arguments The command.
     * @param stdin A file to feed it, or {@code null}.
     * @param failure What to say when it does not succeed.
     * @throws IOException If it fails.
     */
    private void runOrFail(List<String> arguments, @Nullable Path stdin, String failure)
            throws IOException {
        // The stand-in a test names, as Podman.execute takes it: without it, a unit test ran the
        // machine's own podman against whatever container has the task's name.
        final List<String> started = new java.util.ArrayList<>(arguments);
        final String named = System.getProperty(Podman.NAMED);
        if (named != null && !named.isBlank()) {
            started.set(0, named);
        }
        final ProcessBuilder builder = new ProcessBuilder(started);
        if (stdin != null) {
            builder.redirectInput(stdin.toFile());
        }
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        try {
            if (builder.start().waitFor() != 0) {
                throw new IOException(failure);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException(failure, ex);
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
     * @return Exit code.
     */
    public int execute(
            String container,
            java.util.Map<String, String> environment,
            java.util.List<String> command,
            Path log,
            java.time.Duration timeout) {
        return podman.execute(container, environment, command, log, timeout);
    }

    /**
     * Returns the host process id of a running container's init process.
     *
     * @param container Container name.
     * @return Process id, or empty if it is not running.
     */
    public java.util.Optional<Long> containerPid(String container) {
        return podman.pidOf(container);
    }

    /**
     * Returns the command that attaches a shell to a running container.
     *
     * @param container Container name.
     * @param shell Shell to run.
     * @return Argument list.
     */
    public List<String> attachCommand(String container, String shell) {
        return podman.attachArguments(
                container, java.util.List.of(shell), podman.terminalFor(container));
    }

    /**
     * Returns the command that runs something and then leaves a shell.
     *
     * @param container Container name.
     * @param shell Shell to leave behind.
     * @param command What to run first.
     * @return Command and arguments.
     */
    public List<String> attachCommand(String container, String shell, String command) {
        return attachCommand(container, shell, command, null);
    }

    /**
     * Says whether the session's own shell reported that it ended.
     *
     * @param container Container name.
     * @return Whether the work finished, as opposed to somebody detaching.
     */
    public boolean sessionEnded(String container) {
        return podman.sessionEnded(container);
    }

    /**
     * Returns the command that runs something, then leaves a shell whose prompt names the task.
     *
     * @param container Container name.
     * @param shell Shell to leave behind.
     * @param command What to run first, or {@code null} for the shell alone.
     * @param label Text for the prompt.
     * @return Command and arguments.
     */
    public List<String> attachCommand(
            String container,
            String shell,
            @org.jspecify.annotations.Nullable String command,
            @org.jspecify.annotations.Nullable String label) {
        // Inside the task's one session rather than beside it. A plain exec ran the agent as a
        // child of this terminal: closing the window took the agent with it, and attaching from
        // anywhere else created a second, empty session and showed a bare shell in the workspace.
        return podman.sessionArguments(
                container,
                podman.attachScript(shell, command, label),
                podman.terminalFor(container));
    }

    /**
     * Stops and removes a container.
     *
     * @param container Container name.
     */
    public void remove(String container) {
        podman.remove(container);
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
     * @param container Container name.
     */
    public void reapOrphans(String container) {

        if (podman.pidOf(container).orElse(0L) > 0) {
            // Still running, with or without an attached shell. Its helpers belong to it.
            return;
        }
        TaskLifecycle.stopHelpers(paths.tasks().containerState(container));
    }

    /**
     * Returns the host part of a git remote, for the firewall and the resolver.
     *
     * <p>Handles the two shapes a git remote actually takes: an SSH one like {@code
     * git@github.com:you/repo.git}, which is not a URL, and an ordinary {@code https://} URL.
     *
     * @param upstream Remote as written in the project file.
     * @return Host, or {@code null} if none can be read.
     */
    static @Nullable String upstreamHost(@Nullable String upstream) {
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
}
