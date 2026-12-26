package org.fuin.porelo.containers;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** The life of a task's containers, from their making to their removal. */
final class Containers implements AutoCloseable {

    /** How many containers a task has at most, the ended ones that are not removed included. */
    static final int MOST = 32;

    private static final Pattern NAME = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,254}");

    private final String task;

    private final ContainerPolicy policy;

    private final ContainerRecords records;

    private final Engine engine;

    private final Forwards forwards;

    private final Consumer<String> log;

    private final Networks networks;

    private final CarriedTools tools;

    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    /** The names of the containers that are being made. */
    private final Set<String> making = new HashSet<>();

    /** How many calls change something now. */
    private int changing;

    private boolean closed;

    /**
     * One container.
     *
     * @param record Its record.
     * @param seen How podman says it is.
     * @param environment Its variables, or {@code null} once the server is closed.
     */
    record Look(ContainerRecord record, Engine.Seen seen, @Nullable Environment environment) {}

    Containers(final ContainerServer.Parts parts) {
        this.task = parts.task();
        this.policy = parts.policy();
        this.records = parts.records();
        this.engine = parts.engine();
        this.forwards = parts.forwards();
        this.log = parts.log();
        this.networks = new Networks(parts);
        this.tools = new CarriedTools(policy.carrier());
    }

    /** The task's networks, to look at; what changes one goes through this class. */
    Networks networks() {
        return networks;
    }

    NetworkRecord createNetwork(final NetworkRequest asked) {
        return changing(() -> networks.create(asked));
    }

    void removeNetwork(final String asked) {
        changing(() -> networks.remove(asked));
    }

    List<String> pruneNetworks(final List<NetworkRecord> some) {
        return changing(() -> networks.prune(some));
    }

    ContainerRecord find(final String asked) {
        return records.find(asked);
    }

    List<ContainerRecord> all() {
        return records.all();
    }

    static Refused takenDown() {
        return new Refused(503, "the task's containers are being taken down");
    }

    /** Runs a call that changes something, unless the task is being taken down. */
    private <T> T changing(final Supplier<T> change) {
        synchronized (this) {
            if (closed) {
                throw takenDown();
            }
            changing++;
        }
        try {
            return change.get();
        } finally {
            synchronized (this) {
                changing--;
                notifyAll();
            }
        }
    }

    private <T> T locked(final String id, final Supplier<T> work) {
        final ReentrantLock lock = locks.computeIfAbsent(id, any -> new ReentrantLock());
        lock.lock();
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Makes a container.
     *
     * @param asked What the build asks for.
     * @param wanted The name it wants, or an empty text for any.
     * @return Its record, which is written.
     */
    ContainerRecord create(final CreateRequest asked, final String wanted) {
        if (!wanted.isEmpty()) {
            requireName(wanted, !asked.networks().isEmpty());
        }
        return changing(
                () -> {
                    final NetworkRecord network = networks.join(asked.networks());
                    try {
                        if (network != null) {
                            settled(network.id());
                        }
                        reserve(wanted);
                        try {
                            return made(asked, wanted, network);
                        } finally {
                            release(wanted);
                        }
                    } finally {
                        networks.joined(network);
                    }
                });
    }

    private static void requireName(final String wanted, final boolean inNetwork) {
        if (!NAME.matcher(wanted).matches()) {
            throw new Refused(400, "a container's name holds letters, digits, _, . and - alone");
        }
        if (inNetwork && !NetworkRequest.alias(wanted)) {
            throw new Refused(
                    400, "the name of a container in a network has at most 63 characters");
        }
    }

    /**
     * Gives a container another name, in its record alone: podman has it under a name of Porelo's.
     *
     * @param asked What the build calls it now.
     * @param wanted The name it wants.
     */
    void rename(final String asked, final String wanted) {
        requireName(wanted, false);
        final String id = records.find(asked).id();
        changing(() -> locked(id, () -> renamed(look(id).record(), wanted)));
    }

    /** Under the monitor a new container's name is reserved under, so a name is given once. */
    private synchronized ContainerRecord renamed(
            final ContainerRecord record, final String wanted) {
        final NetworkRecord.Joined network = record.network();
        requireName(wanted, network != null);
        if (record.name().equals(wanted)) {
            throw new Refused(409, "the container has the name '" + wanted + "' already");
        }
        requireFree(wanted);
        if (network != null && !network.aliases().contains(wanted)) {
            throw new Refused(
                    403,
                    "the container "
                            + record.name()
                            + " is not renamed to '"
                            + wanted
                            + "': in the network "
                            + network.name()
                            + " it takes only a name it was given as an alias when it was created");
        }
        final ContainerRecord renamed = record.named(wanted);
        records.put(renamed);
        return renamed;
    }

    /** Called under this object's monitor, which the caller keeps until the name is taken. */
    private void requireFree(final String wanted) {
        if (making.contains(wanted)
                || records.all().stream().anyMatch(each -> each.name().equals(wanted))) {
            throw new Refused(409, "the name '" + wanted + "' is in use by another container");
        }
    }

    /** An unnamed one counts too, under a text no name has. */
    private synchronized void reserve(final String wanted) {
        if (records.all().size() + making.size() >= MOST) {
            throw new Refused(
                    409, "a task has at most " + MOST + " containers at once: remove one first");
        }
        if (!wanted.isEmpty()) {
            requireFree(wanted);
        }
        making.add(reserved(wanted));
    }

    private synchronized void release(final String wanted) {
        making.remove(reserved(wanted));
    }

    private static String reserved(final String wanted) {
        return wanted.isEmpty() ? "?" + Thread.currentThread().threadId() : wanted;
    }

    private ContainerRecord made(
            final CreateRequest asked, final String wanted, final @Nullable NetworkRecord network) {
        final Variables variables = Variables.of(asked.variables());
        final Engine.Image image = engine.image(asked.image().id());
        final List<String> entrypoint =
                asked.entrypoint() == null ? image.entrypoint() : asked.entrypoint();
        // An entrypoint of the build's own replaces the image's command too, as Docker has it.
        final List<String> command =
                asked.command() != null
                        ? asked.command()
                        : asked.entrypoint() == null ? image.command() : List.of();
        if (entrypoint.isEmpty() && command.isEmpty()) {
            throw new Refused(400, "neither the image nor the build names a command");
        }
        policy.carrier().require();
        final Set<String> names = new TreeSet<>(image.variables().keySet());
        names.addAll(asked.variables().keySet());
        final List<String> dropped = FirstProgram.dropped(tools, names);
        final List<String> program = new ArrayList<>(entrypoint);
        program.addAll(command);
        final Map<String, String> secrets = new LinkedHashMap<>();
        String holder = null;
        String waiting = null;
        boolean done = false;
        try {
            if (policy.gvisor() || network != null) {
                holder =
                        engine.createHolder(
                                task,
                                policy.taskImage(),
                                policy.cgroupParent(),
                                network == null ? null : place(network, wanted, asked.aliases()));
            }
            variables
                    .secrets()
                    .forEach((name, value) -> secrets.put(name, engine.createSecret(task, value)));
            if (dropped.isEmpty()) {
                waiting = records.waiting();
            }
            final String id =
                    engine.create(
                            new Engine.Creation(
                                    task,
                                    asked.image().id(),
                                    waiting == null
                                            ? asked.entrypoint()
                                            : FirstProgram.waiting(tools),
                                    waiting == null ? command : program,
                                    asked.user(),
                                    asked.workingDir(),
                                    variables.plain(),
                                    secrets,
                                    policy.cgroupParent(),
                                    policy.gvisor(),
                                    holder,
                                    policy.carrier(),
                                    waiting == null ? null : records.waiting(waiting)));
            final ContainerRecord record =
                    record(
                            id,
                            wanted,
                            asked,
                            image,
                            entrypoint,
                            command,
                            policy.gvisor(),
                            holder,
                            network,
                            waiting,
                            dropped,
                            secrets);
            try {
                records.put(record, Environment.of(asked.variables(), image.variables()));
            } catch (RuntimeException ex) {
                // One without a record would be nobody's until the task's clean-up.
                suppressed(ex, () -> engine.remove(id));
                throw ex;
            }
            done = true;
            return record;
        } finally {
            if (!done) {
                final String left = holder;
                if (left != null) {
                    quietly(() -> engine.remove(left));
                }
                if (waiting != null) {
                    records.waited(waiting);
                }
                forget(List.copyOf(secrets.values()));
            }
        }
    }

    /** A container is reached by its own name, where the build gave one, and by its aliases. */
    private static Engine.Place place(
            final NetworkRecord network, final String wanted, final List<String> aliases) {
        final Set<String> names = new LinkedHashSet<>();
        if (!wanted.isEmpty()) {
            names.add(wanted);
        }
        names.addAll(aliases);
        return new Engine.Place(network.network(), List.copyOf(names));
    }

    private static ContainerRecord record(
            final String id,
            final String wanted,
            final CreateRequest asked,
            final Engine.Image image,
            final List<String> entrypoint,
            final List<String> command,
            final boolean gvisor,
            final @Nullable String holder,
            final @Nullable NetworkRecord network,
            final @Nullable String waiting,
            final List<String> dropped,
            final Map<String, String> secrets) {
        final Map<Integer, Integer> ports = new TreeMap<>(asked.ports());
        final Set<Integer> exposed = new TreeSet<>(asked.exposed());
        if (asked.publishAll()) {
            image.ports().stream()
                    .filter(each -> !each.contains("/") || each.endsWith("/tcp"))
                    .map(CreateRequest::port)
                    .forEach(exposed::add);
            exposed.forEach(each -> ports.putIfAbsent(each, 0));
        }
        exposed.removeAll(ports.keySet());
        return new ContainerRecord(
                id,
                wanted.isEmpty() ? "container-" + id.substring(0, 12) : wanted,
                asked.image().name().familiar(),
                asked.image().id(),
                entrypoint,
                command,
                asked.user() == null ? image.user() : asked.user(),
                asked.workingDir() == null ? image.workingDir() : asked.workingDir(),
                asked.labels(),
                List.copyOf(exposed),
                ports,
                Map.of(),
                gvisor,
                holder,
                network == null
                        ? null
                        : new NetworkRecord.Joined(
                                network.id(), network.name(), asked.aliases(), ""),
                waiting,
                dropped,
                List.copyOf(secrets.values()),
                Instant.now().getEpochSecond(),
                ContainerState.RECORDED);
    }

    /**
     * Starts a container that was never started.
     *
     * @param asked What the build calls it.
     * @return {@code false} when it runs already.
     */
    boolean start(final String asked) {
        final ContainerRecord wanted = records.find(asked);
        final String id = wanted.id();
        return changing(
                () -> {
                    // Before this one is locked, so that two starts never wait for each other.
                    if (wanted.network() != null) {
                        settled(wanted.network().id());
                    }
                    return locked(
                            id,
                            () -> {
                                final ContainerRecord record = look(id).record();
                                return switch (record.state()) {
                                    case STARTED -> false;
                                    case RECORDED, PREPARED -> {
                                        begin(record);
                                        yield true;
                                    }
                                    default ->
                                            throw new Refused(
                                                    409,
                                                    "the container "
                                                            + record.name()
                                                            + " has ended, and an ended one is"
                                                            + " not started again: create a new"
                                                            + " one");
                                };
                            });
                });
    }

    /**
     * Returns the containers in a network once those that ended by themselves have left it: until
     * somebody looks, the holder of such a one keeps its names and its address there.
     *
     * @param network The network's id.
     * @return Their records.
     */
    List<ContainerRecord> settled(final String network) {
        for (final ContainerRecord each : networks.in(network)) {
            if (each.state() == ContainerState.STARTED || each.state() == ContainerState.PREPARED) {
                try {
                    look(each.id());
                } catch (Refused ex) {
                    // It was removed meanwhile.
                    continue;
                }
            }
        }
        return networks.in(network);
    }

    /**
     * Has a container run so that files can be copied into it or out of it. One that was not
     * started yet waits in its first program, and is still not started for the build.
     *
     * @param asked What the build calls it.
     * @return Its record.
     */
    ContainerRecord copied(final String asked) {
        final ContainerRecord wanted = records.find(asked);
        final String id = wanted.id();
        return changing(
                () -> {
                    // As before a start: it joins its network now.
                    if (wanted.network() != null && wanted.state() == ContainerState.RECORDED) {
                        settled(wanted.network().id());
                    }
                    return locked(
                            id,
                            () -> {
                                final ContainerRecord record = look(id).record();
                                return switch (record.state()) {
                                    case STARTED, PREPARED -> record;
                                    case RECORDED -> waiting(record);
                                    default ->
                                            throw new Refused(
                                                    409,
                                                    "the container "
                                                            + record.name()
                                                            + " has ended, and files are only"
                                                            + " copied while it runs or before"
                                                            + " its start");
                                };
                            });
                });
    }

    private ContainerRecord waiting(final ContainerRecord record) {
        if (record.waiting() == null) {
            throw new Refused(
                    409,
                    "files are copied into the container "
                            + record.name()
                            + " only after its start: the shell of the task's image, in which it"
                            + " would wait for them, does not hand on its variable '"
                            + StrictObject.shown(String.join("', '", record.dropped()))
                            + "' as it is"
                            + (record.dropped().stream().allMatch(FirstProgram::kept)
                                    ? "; with bash in the task's image it does"
                                    : ""));
        }
        return orEnded(record.id(), () -> prepared(record));
    }

    private void begin(final ContainerRecord asked) {
        final String id = asked.id();
        orEnded(
                id,
                () -> {
                    final ContainerRecord record =
                            asked.state() == ContainerState.PREPARED ? asked : prepared(asked);
                    final String waiting = record.waiting();
                    if (waiting != null) {
                        final String program =
                                record.entrypoint().isEmpty()
                                        ? record.command().getFirst()
                                        : record.entrypoint().getFirst();
                        FirstProgram.require(
                                engine.run(id, FirstProgram.check(tools, program)), program);
                    }
                    final Map<Integer, Integer> bound = new TreeMap<>();
                    for (final Map.Entry<Integer, Integer> each :
                            new TreeMap<>(record.ports()).entrySet()) {
                        bound.put(each.getKey(), opened(id, each.getKey(), each.getValue()));
                    }
                    if (waiting == null) {
                        engine.start(id, slice(record));
                    } else {
                        records.go(waiting);
                    }
                    final ContainerRecord begun =
                            record.with(ContainerState.STARTED, bound, record.secrets());
                    records.put(begun);
                    return begun;
                });
        final ContainerRecord begun = records.find(id);
        records.put(begun.with(ContainerState.STARTED, begun.bound(), forget(begun.secrets())));
    }

    /** Sets a container up, and has one that waits run its first program. */
    private ContainerRecord prepared(final ContainerRecord asked) {
        ContainerRecord record = asked;
        final String holder = record.holder();
        if (holder != null) {
            engine.startHolder(holder);
            final NetworkRecord.Joined network = record.network();
            if (network != null) {
                record = guarded(record, holder, network);
            }
        }
        engine.prepare(record.id(), slice(record));
        record = record.with(ContainerState.PREPARED);
        records.put(record);
        if (record.waiting() != null) {
            engine.start(record.id(), slice(record));
        }
        return record;
    }

    private ContainerRecord orEnded(final String id, final Supplier<ContainerRecord> work) {
        boolean done = false;
        try {
            final ContainerRecord record = work.get();
            done = true;
            return record;
        } finally {
            if (!done && records.has(id)) {
                ended(records.find(id), true);
            }
        }
    }

    /**
     * Has the rule of a container's network stand before anything of the container runs. Where it
     * does not, the container goes with its holder.
     */
    private ContainerRecord guarded(
            final ContainerRecord record, final String holder, final NetworkRecord.Joined joined) {
        try {
            final Engine.Network network = networks.find(joined.id()).network();
            engine.guard(network);
            return record.at(joined.at(engine.address(holder, network)));
        } catch (RuntimeException ex) {
            suppressed(ex, () -> withdrawn(record));
            throw ex;
        }
    }

    private void withdrawn(final ContainerRecord record) {
        engine.remove(record.id());
        gone(record);
    }

    private @Nullable String slice(final ContainerRecord record) {
        return record.gvisor() ? policy.cgroupParent() : null;
    }

    private int opened(final String id, final int port, final int wanted) {
        try {
            return forwards.open(id, port, wanted);
        } catch (IOException ex) {
            throw new EngineException(
                    "no port of the task could be opened for the container's port "
                            + port
                            + (wanted == 0 ? "" : ", " + wanted + " being asked for")
                            + ": "
                            + ex.getMessage(),
                    ex);
        }
    }

    /** Takes down what a container had while it ran; its log and its exit code stay. */
    private ContainerRecord ended(final ContainerRecord record, final boolean stop) {
        forwards.end(record.id());
        if (stop) {
            quietly(() -> engine.stop(record.id(), Duration.ZERO));
        }
        final String holder = record.holder();
        if (holder != null) {
            quietly(() -> engine.stop(holder, Duration.ZERO));
        }
        final ContainerRecord ended =
                record.with(ContainerState.ENDED, Map.of(), forget(record.secrets()));
        records.put(ended);
        return ended;
    }

    /**
     * Drops what is kept of a container that is gone; its record not while a secret of it stays.
     */
    private boolean gone(final ContainerRecord record) {
        // First, since each step after it can fail.
        records.withoutEnvironment(record.id());
        withoutHolder(record);
        final List<String> left = forget(record.secrets());
        if (left.isEmpty()) {
            records.removed(record);
            return true;
        }
        // It goes on counting, so that failures in a row cannot fill podman's store.
        records.put(record.with(ContainerState.ENDED, Map.of(), left));
        return false;
    }

    /** Removes secrets and returns those that stay, for a later try. */
    private List<String> forget(final List<String> secrets) {
        final List<String> left = new ArrayList<>();
        for (final String each : secrets) {
            if (!quietly(() -> engine.removeSecret(each))) {
                left.add(each);
            }
        }
        return left;
    }

    private boolean quietly(final Runnable work) {
        try {
            work.run();
            return true;
        } catch (EngineException ex) {
            log.accept("porelo: containers: " + ex.getMessage());
            return false;
        }
    }

    static void suppressed(final RuntimeException first, final Runnable work) {
        try {
            work.run();
        } catch (RuntimeException ex) {
            first.addSuppressed(ex);
        }
    }

    /**
     * Looks at a container, and notes that it ended where it did.
     *
     * @param asked What the build calls it.
     * @return Its record and how it is.
     */
    Look look(final String asked) {
        final String id = records.find(asked).id();
        return locked(
                id,
                () -> {
                    final ContainerRecord record = records.find(id);
                    final Optional<Engine.Seen> seen = engine.inspect(id);
                    if (seen.isEmpty()) {
                        forwards.end(id);
                        gone(record);
                        throw new Refused(404, "No such container: " + StrictObject.shown(asked));
                    }
                    final boolean begun =
                            record.state() == ContainerState.STARTED
                                    || record.state() == ContainerState.PREPARED;
                    if (begun && !seen.get().running()) {
                        return new Look(ended(record, false), seen.get(), records.environment(id));
                    }
                    return new Look(
                            record,
                            record.state() == ContainerState.PREPARED
                                    ? seen.get().notStarted()
                                    : seen.get(),
                            records.environment(id));
                });
    }

    /**
     * Ends a container's program.
     *
     * @param asked What the build calls it.
     * @param grace How long it may take before it is killed.
     * @return {@code false} when it does not run.
     */
    boolean stop(final String asked, final Duration grace) {
        final String id = records.find(asked).id();
        return changing(
                () ->
                        locked(
                                id,
                                () -> {
                                    if (!look(id).seen().running()) {
                                        return false;
                                    }
                                    engine.stop(id, grace);
                                    if (look(id).seen().running()) {
                                        throw new EngineException("the container did not stop");
                                    }
                                    return true;
                                }));
    }

    /**
     * Removes a container.
     *
     * @param asked What the build calls it.
     * @param force Whether one that runs is ended first.
     * @return Its record.
     */
    ContainerRecord remove(final String asked, final boolean force) {
        final String id = records.find(asked).id();
        return changing(
                () ->
                        locked(
                                id,
                                () -> {
                                    final Look look = look(id);
                                    if (look.seen().running() && !force) {
                                        throw new Refused(
                                                409,
                                                "the container "
                                                        + look.record().name()
                                                        + " runs: stop it first, or force its"
                                                        + " removal");
                                    }
                                    forwards.end(id);
                                    engine.remove(id);
                                    // Before the look, which can fail.
                                    records.withoutEnvironment(id);
                                    if (engine.inspect(id).isPresent()) {
                                        throw new EngineException("the container is still there");
                                    }
                                    if (!gone(look.record())) {
                                        throw new EngineException(
                                                "the container is gone, but variables of it are"
                                                        + " still stored: ask again");
                                    }
                                    locks.remove(id);
                                    return look.record();
                                }));
    }

    /** After its container, which podman would not let it go before. */
    private void withoutHolder(final ContainerRecord record) {
        final String holder = record.holder();
        if (holder != null) {
            engine.remove(holder);
        }
    }

    /** Takes no further change, waits for those at work, and ends every forward. */
    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            boolean interrupted = false;
            while (changing > 0) {
                try {
                    wait();
                } catch (InterruptedException ex) {
                    // Each is bounded by podman's own limit, and a create must not be left behind.
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        records.withoutEnvironments();
        records.all().forEach(each -> forwards.end(each.id()));
    }
}
