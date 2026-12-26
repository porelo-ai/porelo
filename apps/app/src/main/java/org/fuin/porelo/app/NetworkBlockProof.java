package org.fuin.porelo.app;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.task.HostNetwork;
import org.fuin.porelo.app.task.NetworkServices;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.shield.Destination;
import org.fuin.porelo.shield.EgressEnforcement;
import org.fuin.porelo.shield.EgressRules;
import org.fuin.porelo.shield.HostEndpoint;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/**
 * Proves on this machine that a task's network block holds: a throwaway task, made from a task
 * image already built here and given a ruleset as a task gets one, is probed from inside as a start
 * probes its task, and removed again in every case.
 *
 * <p>The task image built last is used: one built by this release carries the tools the probe runs.
 * The proof, not the parts: the checks for the {@code nft} and {@code nsenter} programs stay beside
 * it and name a missing piece, where this says whether the pieces together keep a task in. Its git
 * gate is a stand-in on this host's loopback that only takes connections, so the probe's way to
 * this host is shown as a start shows it.
 */
final class NetworkBlockProof {

    /** The finding's name. */
    static final String NAME = "network block";

    /**
     * Longer than any one proof takes: a throwaway task named before it is a leftover of a doctor
     * that was ended before it could remove its own, never one a running doctor still probes.
     */
    static final Duration DEADLINE = Duration.ofMinutes(10);

    /**
     * Where the stand-in for a gate listens: the loopback a task's address for this host maps to.
     */
    private static final String LOOPBACK = "127.0.0.1";

    private final PoreloContext context;

    private final Clock clock;

    private final ShutdownHooks hooks;

    private final long pid;

    private final Function<Path, Optional<ProcessHandle>> verified;

    /**
     * Constructor naming each throwaway task by the time and this process, removing it when the
     * process is ended.
     *
     * @param context The machine.
     */
    NetworkBlockProof(final PoreloContext context) {
        this(context, Clock.systemUTC(), ShutdownHooks.JVM, ProcessHandle.current().pid());
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param clock The time a throwaway task is named by, and leftovers are judged by.
     * @param hooks Where the removal on an ended process is registered.
     * @param pid The process's id, in the throwaway task's name.
     */
    NetworkBlockProof(
            final PoreloContext context,
            final Clock clock,
            final ShutdownHooks hooks,
            final long pid) {
        this(context, clock, hooks, pid, HelperPid::verified);
    }

    /**
     * Constructor with the recorded process lookup supplied, so a helper that refuses even a kill
     * can be represented without leaving a real process behind.
     *
     * @param context The machine.
     * @param clock The time a throwaway task is named by, and leftovers are judged by.
     * @param hooks Where the removal on an ended process is registered.
     * @param pid The process's id, in the throwaway task's name.
     * @param verified Finds a helper only when its record still names that process.
     */
    NetworkBlockProof(
            final PoreloContext context,
            final Clock clock,
            final ShutdownHooks hooks,
            final long pid,
            final Function<Path, Optional<ProcessHandle>> verified) {
        this.context = context;
        this.clock = clock;
        this.hooks = hooks;
        this.pid = pid;
        this.verified = verified;
    }

    /** Registers and takes back what runs when the process is ended, by Ctrl-C say. */
    interface ShutdownHooks {

        /** The process's own. */
        ShutdownHooks JVM =
                new ShutdownHooks() {
                    @Override
                    public void add(final Thread hook) {
                        Runtime.getRuntime().addShutdownHook(hook);
                    }

                    @Override
                    public void remove(final Thread hook) {
                        Runtime.getRuntime().removeShutdownHook(hook);
                    }
                };

        /**
         * Registers a hook.
         *
         * @param hook What runs when the process is ended.
         * @throws IllegalStateException When the process is ending already.
         */
        void add(Thread hook);

        /**
         * Takes a hook back.
         *
         * @param hook One registered.
         * @throws IllegalStateException When the process is ending already, and the hook runs.
         */
        void remove(Thread hook);
    }

    /**
     * Makes, probes and removes a throwaway task, after removing what an ended doctor left.
     *
     * @return The finding: ok when the block held, missing when the probe reached something,
     *     unknown when nothing readable was shown or no task could be made, degraded when the
     *     throwaway task or its files could not be removed.
     */
    Probe probe() {
        return probe(TaskRuntime.STANDARD);
    }

    /**
     * Makes, probes and removes a throwaway task of one runtime.
     *
     * @param under What it runs under; a gVisor one is of class offline, the only one there is.
     * @return The finding, as {@link #probe()} says it.
     */
    Probe probe(final TaskRuntime under) {
        final ContainerRuntime runtime;
        final Optional<String> image;
        final Optional<String> host;
        try {
            runtime = context.runtime();
            final Optional<org.fuin.porelo.runtime.container.TaskImages> images = runtime.images();
            final Optional<org.fuin.porelo.runtime.container.RuntimeHost> hosted = runtime.host();
            if (images.isEmpty() || hosted.isEmpty()) {
                // Left out and said: without the role there is no image to make a throwaway task
                // of, or no address it reaches this host at.
                return Probe.unknown(
                        NAME,
                        "left out: this machine's container runtime has no "
                                + (images.isEmpty()
                                        ? hosted.isEmpty() ? "image and host roles" : "image role"
                                        : "host role")
                                + ", so no throwaway task could be made to probe",
                        "nothing to do on this machine; a task's own start shows its block holds");
            }
            image = newest(images.get());
            host = image.isEmpty() ? Optional.empty() : hosted.get().hostAddress(image.get());
        } catch (RuntimeException ex) {
            return Probe.unknown(
                    NAME,
                    "podman could not be asked for a task image: " + ex.getMessage(),
                    "see that 'podman images' works for this account");
        }
        if (image.isEmpty()) {
            return Probe.unknown(
                    NAME,
                    "no task image is built here yet, so no throwaway task could be probed",
                    "start a task once, then run 'porelo doctor' again");
        }
        if (host.isEmpty()) {
            return Probe.unknown(
                    NAME,
                    "podman did not say where a container reaches this host, so no throwaway"
                            + " task could be probed",
                    "see that 'podman run' works for this account");
        }
        final Optional<String> elsewhere = HostNetwork.elsewhere(host.get());
        if (elsewhere.isPresent()) {
            return Probe.missing(NAME, elsewhere.get(), HostNetwork.CURRENT);
        }
        removeLeftovers(runtime);
        final String container = ContainerName.doctor(clock.millis(), pid);
        final Throwaway throwaway =
                new Throwaway(container, context.paths().tasks().containerState(container));
        final Thread hook =
                Thread.ofPlatform()
                        .name("porelo-doctor-removal")
                        .unstarted(() -> throwaway.remove(runtime));
        try {
            hooks.add(hook);
        } catch (IllegalStateException ex) {
            return Probe.unknown(
                    NAME, "doctor was ending, so no throwaway task was made", "run it again");
        }
        Probe found;
        try (StandIn gate = StandIn.open()) {
            found =
                    probed(
                            runtime,
                            under,
                            image.orElseThrow(),
                            host.orElseThrow(),
                            throwaway,
                            gate);
        } catch (IOException | RuntimeException ex) {
            found =
                    Probe.unknown(
                            NAME,
                            Thread.currentThread().isInterrupted()
                                    ? "the probe of a throwaway task was interrupted"
                                    // A helper's last lines may follow; a finding is one line.
                                    : "a throwaway task could not be made or probed: "
                                            + String.valueOf(ex.getMessage())
                                                    .lines()
                                                    .map(String::strip)
                                                    .collect(
                                                            java.util.stream.Collectors.joining(
                                                                    " | ")),
                            "see that a task starts here: 'porelo task start'");
        }
        try {
            hooks.remove(hook);
        } catch (IllegalStateException ending) {
            // The hook runs already, and removes it; this removal then finds nothing to do.
        }
        // Whole: doctor hands the proof an interrupt at any moment, and one in the middle of the
        // removal would leave the throwaway task behind.
        final Optional<Left> left =
                Beside.whole(
                        "porelo-doctor-removal",
                        () -> Optional.ofNullable(throwaway.remove(runtime)));
        if (left.isEmpty()) {
            return found;
        }
        return Probe.degraded(NAME, found.detail() + "; " + left.get().what(), left.get().action());
    }

    /**
     * Removes the throwaway tasks, and their files, that an ended doctor left: those named before
     * {@link #DEADLINE}, so a doctor running beside this one keeps its own. One that cannot be
     * removed keeps its files, and is tried again the next time.
     */
    private void removeLeftovers(final ContainerRuntime runtime) {
        final long before = clock.millis() - DEADLINE.toMillis();
        final java.util.Set<String> kept = new java.util.HashSet<>();
        try {
            for (final String name : runtime.containers().poreloContainers()) {
                if (stale(name, before) && runtime.containers().forceRemove(name) != null) {
                    kept.add(name);
                }
            }
        } catch (RuntimeException ex) {
            // Without the list, no state directory is known to be a leftover's alone.
            return;
        }
        final Path root = context.paths().xdg().runtime();
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> listed = Files.list(root)) {
            for (final Path state : listed.toList()) {
                final String name = state.getFileName().toString();
                if (stale(name, before) && !kept.contains(name)) {
                    deleteTree(state);
                }
            }
        } catch (IOException | RuntimeException ex) {
            // What is left is tried again the next time.
        }
    }

    private static boolean stale(final String name, final long before) {
        final java.util.OptionalLong named = ContainerName.doctorNamedAt(name);
        return named.isPresent() && named.getAsLong() < before;
    }

    /**
     * The task image built last: one built by this release carries every tool the probe runs, where
     * an older one may not.
     */
    private static Optional<String> newest(
            final org.fuin.porelo.runtime.container.TaskImages images) {
        return images.list().stream()
                .max(
                        Comparator.comparing((String image) -> builtAt(images, image))
                                .thenComparing(Comparator.reverseOrder()));
    }

    private static java.time.Instant builtAt(
            final org.fuin.porelo.runtime.container.TaskImages images, final String image) {
        try {
            return images.built(image)
                    .map(when -> java.time.OffsetDateTime.parse(when).toInstant())
                    .orElse(java.time.Instant.MIN);
        } catch (java.time.format.DateTimeParseException ex) {
            return java.time.Instant.MIN;
        }
    }

    private Probe probed(
            final ContainerRuntime runtime,
            final TaskRuntime under,
            final String image,
            final String host,
            final Throwaway throwaway,
            final StandIn gate)
            throws IOException {
        final SecurityClass kind =
                under == TaskRuntime.GVISOR ? SecurityClass.OFFLINE : SecurityClass.GUARDED;
        final List<String> upstreams = TaskRunner.hostResolvers();
        // By its pid file ended with the throwaway task's other helpers.
        final NetworkServices services = NetworkServices.unrecorded(context);
        final NetworkServices.Ports ports =
                services.start(
                        throwaway.container(),
                        new NetworkServices.Names(kind, List.of(), List.of(), List.of()),
                        gate.port());
        final EgressRules rules = rules(kind, host, gate.port(), ports);
        final Path sidecar = prepare(throwaway.state(), kind, host, rules);
        final ContainerDescription description =
                new ContainerDescription(throwaway.container(), image)
                        .command("sleep", "infinity")
                        // A task's own, as one with no limits of its project's.
                        .limits(Limits.defaults())
                        .runtime(under)
                        .resolver(ContainerDescription.TASK_LOOPBACK)
                        .annotation(Sidecar.ANNOTATION, sidecar.toString());
        // Whole: only a container whose id is known is removed again.
        final String id =
                Beside.whole(
                        "porelo-doctor-create", () -> runtime.containers().create(description));
        throwaway.created(id);
        // The hooks load the ruleset only into the container whose id is recorded.
        Sidecar.recordId(throwaway.state(), id);
        throwaway.recorded();
        runtime.containers().start(throwaway.container());
        // Before the probe, as at a start: what it counts refused is refused by the rules decided.
        final List<String> differences =
                context.enforcement()
                        .enforced(throwaway.container())
                        .orElseThrow(
                                () -> new IOException("the throwaway task did not stay running"))
                        .verify(rules);
        if (!differences.isEmpty()) {
            return Probe.missing(
                    NAME,
                    "the rules loaded in a throwaway task from "
                            + image
                            + " are not Porelo's: "
                            + String.join("; ", differences),
                    "see that the hooks are registered and nothing else loads rules into"
                            + " a task: 'porelo setup --hooks-only'");
        }
        services.forward(throwaway.container(), ports, kind);
        final ProbeResult result =
                context.enforcement()
                        .probe(
                                throwaway.container(),
                                new TaskNetwork.Target(
                                        host,
                                        LOOPBACK,
                                        gate.port(),
                                        "gate",
                                        NetworkServices.proxied(kind),
                                        TaskNetwork.CANARIES,
                                        upstreams),
                                (listeners, canary) -> {});
        return switch (result) {
            case ProbeResult.Holds _ -> Probe.ok(NAME, "held in a throwaway task from " + image);
            case ProbeResult.Open open ->
                    Probe.missing(
                            NAME,
                            "a throwaway task from "
                                    + image
                                    + " reached "
                                    + open.reached()
                                    + ", so a task's firewall does not hold here",
                            "see that the hooks are registered and nothing else loads rules into"
                                    + " a task: 'porelo setup --hooks-only'");
            case ProbeResult.Unreadable unreadable ->
                    Probe.unknown(
                            NAME,
                            "a throwaway task from "
                                    + image
                                    + " could not show its block holding: "
                                    + unreadable.why(),
                            "start a task here; it is refused when its block does not hold");
        };
    }

    /** Decides the rules of a task of a class. */
    private static EgressRules rules(
            final SecurityClass kind,
            final String host,
            final int gatePort,
            final NetworkServices.Ports ports) {
        final List<HostEndpoint> endpoints = new ArrayList<>();
        endpoints.add(new HostEndpoint("gate", host, gatePort, Destination.Protocol.TCP));
        endpoints.addAll(NetworkServices.endpoints(ports, kind));
        return new EgressRules(kind, endpoints, host, List.of());
    }

    /** Writes what the hooks read for a task: its ruleset and sidecar. */
    private Path prepare(
            final Path state, final SecurityClass kind, final String host, final EgressRules rules)
            throws IOException {
        final EgressEnforcement.Prepared prepared = context.enforcement().prepare(state, rules);
        final Path ruleset = prepared.rules();
        Files.writeString(
                state.resolve(TaskRunner.HOST_ADDRESS_FILE), host, StandardCharsets.UTF_8);
        final Path sidecar = state.resolve("sidecar.json");
        new Sidecar(
                        Sidecar.VERSION,
                        "doctor",
                        kind.name().toLowerCase(java.util.Locale.ROOT),
                        ruleset.toString(),
                        PoreloBinary.path(),
                        state.toString(),
                        null,
                        null,
                        null,
                        context.limits(),
                        Sidecar.NETWORK)
                .writeTo(sidecar);
        return sidecar;
    }

    /**
     * What a removal left, said for the finding.
     *
     * @param what What is left, and why.
     * @param action What removes it.
     */
    private record Left(String what, String action) {}

    /**
     * One throwaway task: removed once, by the proof at its end or by the hook when the process is
     * ended first, whichever comes first.
     */
    private final class Throwaway {

        private final String container;

        private final Path state;

        private @Nullable String id;

        private boolean recorded;

        private boolean removed;

        private @Nullable Left left;

        Throwaway(final String container, final Path state) {
            this.container = container;
            this.state = state;
        }

        String container() {
            return container;
        }

        Path state() {
            return state;
        }

        synchronized void created(final String made) {
            this.id = made;
        }

        synchronized void recorded() {
            this.recorded = true;
        }

        /**
         * Records the helpers before removing the container: poststop signals them and deletes
         * their pid files, but does not wait for them to end. Ends each through its verified handle
         * before deleting the state, also when the container's removal is refused, and keeps the
         * files when something is left: a helper that outlived its grace, or a record that names no
         * verified process while its pid still runs, which is named and never signalled. An
         * interrupt is taken back for the while, so the removal's own podman call is not cut short.
         *
         * @return What is left, or {@code null} when nothing is.
         */
        synchronized @Nullable Left remove(final ContainerRuntime runtime) {
            if (removed) {
                return left;
            }
            removed = true;
            final boolean interrupted = Thread.interrupted();
            try {
                final Map<String, ProcessHandle> helpers = new LinkedHashMap<>();
                final List<Left> leftBehind = new ArrayList<>();
                if (Files.isDirectory(state)) {
                    try (Stream<Path> files = Files.list(state)) {
                        for (final Path file :
                                files.filter(path -> path.getFileName().toString().endsWith(".pid"))
                                        .toList()) {
                            final String name = file.getFileName().toString();
                            final Optional<ProcessHandle> handle = verified.apply(file);
                            if (handle.isPresent()) {
                                helpers.put(name.substring(0, name.length() - 4), handle.get());
                            } else {
                                final Left unknown = unverified(file);
                                if (unknown != null) {
                                    leftBehind.add(unknown);
                                }
                            }
                        }
                    } catch (IOException | RuntimeException ex) {
                        leftBehind.add(
                                new Left(
                                        "the throwaway task's helpers in "
                                                + state
                                                + " could not be read: "
                                                + ex.getMessage(),
                                        "check its pid files in "
                                                + state
                                                + " and stop its helpers"));
                    }
                }
                final String made = id;
                if (made != null) {
                    // By the id the runtime gave it when that id is not recorded beside its name.
                    final String target = recorded ? container : made;
                    String refused;
                    try {
                        refused = runtime.containers().forceRemove(target);
                    } catch (RuntimeException ex) {
                        refused = String.valueOf(ex.getMessage());
                    }
                    if (refused != null) {
                        // First, so the finding leads with it; its helpers are still ended below.
                        leftBehind.addFirst(
                                new Left(
                                        "the throwaway task "
                                                + container
                                                + " is left: "
                                                + refused
                                                + "; its files in "
                                                + state
                                                + " are kept",
                                        "remove it with 'podman rm -f "
                                                + target
                                                + "'; the next 'porelo doctor' removes its files"));
                    }
                }
                final LimitFactors limits = context.limits();
                for (final Map.Entry<String, ProcessHandle> helper : helpers.entrySet()) {
                    if (!HelperPid.end(
                            helper.getValue(), limits.machines(HelperPid.GRACE), limits)) {
                        leftBehind.add(
                                new Left(
                                        "helper "
                                                + helper.getKey()
                                                + " of the throwaway task still runs",
                                        "stop it by its pid " + helper.getValue().pid()));
                    }
                }
                if (!leftBehind.isEmpty()) {
                    return left =
                            new Left(
                                    leftBehind.stream()
                                            .map(Left::what)
                                            .collect(Collectors.joining("; ")),
                                    leftBehind.stream()
                                            .map(Left::action)
                                            .collect(Collectors.joining("; ")));
                }
                try {
                    deleteTree(state);
                } catch (IOException ex) {
                    return left =
                            new Left(
                                    "the throwaway task's files in " + state + " are left",
                                    "the next 'porelo doctor' removes them");
                }
                return null;
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /**
     * Says a helper's record that names no verified process, when its helper may still run: one
     * that cannot be read or parsed, or names a live process whose start time does not match or is
     * missing. Nothing is signalled for it, since its pid may now be another process's; a record
     * whose pid is gone, or that vanished since it was listed, is said as nothing.
     *
     * @param file The record.
     * @return What is left, or {@code null} when its helper is known to be gone.
     */
    private static @Nullable Left unverified(final Path file) {
        final String what =
                "record " + file.getFileName() + " could not be verified; its helper may still run";
        final String unreadable = "check " + file + " and stop its helper";
        final String[] parts;
        try {
            parts = Files.readString(file, StandardCharsets.UTF_8).strip().split("\\s+");
        } catch (java.nio.file.NoSuchFileException ex) {
            return null;
        } catch (IOException | RuntimeException ex) {
            return new Left(what, unreadable);
        }
        // As a helper writes it: its pid, then its start time, which an older build left out.
        if (parts.length > 2 || !Stream.of(parts).allMatch(part -> part.matches("\\d{1,18}"))) {
            return new Left(what, unreadable);
        }
        final long recordedPid = Long.parseLong(parts[0]);
        if (ProcessHandle.of(recordedPid).map(ProcessHandle::isAlive).orElse(false)) {
            return new Left(what, "check pid " + recordedPid + " and stop it");
        }
        return null;
    }

    private static void deleteTree(final Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> walked = Files.walk(directory)) {
            for (final Path path : walked.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    /** A stand-in for a task's git gate: takes every connection and closes it at once. */
    private static final class StandIn implements AutoCloseable {

        private final ServerSocket server;

        private final Thread taking;

        private StandIn(final ServerSocket server) {
            this.server = server;
            this.taking =
                    Thread.ofVirtual()
                            .name("porelo-doctor-gate")
                            .start(
                                    () -> {
                                        while (!server.isClosed()) {
                                            try (Socket ignored = server.accept()) {
                                                // Reached is all a control needs to show.
                                            } catch (IOException ex) {
                                                // Closed, or broken: either way it takes no more,
                                                // and a control that then fails makes the probe
                                                // unreadable rather than held.
                                                return;
                                            }
                                        }
                                    });
        }

        static StandIn open() throws IOException {
            final ServerSocket server = new ServerSocket();
            try {
                // As a task's gate: its port is held beside it.
                server.setOption(java.net.StandardSocketOptions.SO_REUSEPORT, true);
                server.bind(new InetSocketAddress(InetAddress.getByName(LOOPBACK), 0));
            } catch (IOException ex) {
                server.close();
                throw ex;
            }
            return new StandIn(server);
        }

        int port() {
            return server.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            server.close();
            try {
                taking.join(java.time.Duration.ofSeconds(1));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
