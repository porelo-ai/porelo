package org.fuin.porelo.app.agents;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.process.AdapterCalls;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.jspecify.annotations.Nullable;

/**
 * The agents a daemon knows, kept between its calls, so that an unchanged machine is answered
 * without starting any of them.
 *
 * <p><strong>Kept by its program.</strong> Each call looks at the file {@value
 * AdapterDirectory#EXECUTABLE} of every adapter directory: its path and real path, size,
 * modification and change time, file (device and inode) and mode, and its directory's mode. That
 * takes milliseconds. Only an agent whose program is new or changed is started, handshaken, asked
 * what it finds of itself and closed again.
 *
 * <p><strong>Refusals.</strong> An agent that would not start for a lasting reason - its protocol,
 * its definition, its name - is kept refused by the same key and asked again only once its program
 * changed. One that timed out or failed to start leaves what is known unsettled, so the next call
 * looks again. So does a refusal of the adapter directory's, which starts no process when it lasts:
 * the directory keeps a refused describe by its own key, and a refusal for the file's shape asks
 * nothing.
 *
 * <p><strong>Sign-ins as of the previous reading.</strong> What each agent found of itself is read
 * when it is started, and again in the background after an answer, the vault read once for all of
 * them. Readings are at least {@link #WINDOW} apart, under the polling factor: an answer within it
 * of the last reading's end has one reading run when it has passed, for every answer in between. An
 * answer carries what the previous reading found, so a sign-in shows within about that window and
 * one call.
 *
 * <p><strong>One at a time.</strong> One scan and one reading run at once, each shared by whoever
 * waits for it, so concurrent calls start a changed agent once. What is known is an immutable
 * snapshot swapped whole, and a scan keeps what a reading that ended while it ran found; no lock is
 * held while an agent starts.
 */
public final class KnownAgents implements AutoCloseable {

    /** The least time between the end of one reading and the start of the next. */
    public static final Duration WINDOW = Duration.ofSeconds(10);

    /** How often a call scans again when a scan it waited for missed a change after it began. */
    private static final int ROUNDS = 3;

    private static final String ATTRIBUTES = "unix:size,lastModifiedTime,ctime,dev,ino,mode";

    private final PoreloContext context;

    private final Consumer<String> log;

    private final Duration window;

    private final AtomicReference<State> state = new AtomicReference<>(State.NONE);

    private final Object lock = new Object();

    private volatile boolean closed;

    private @Nullable CompletableFuture<State> scanning;

    private @Nullable CompletableFuture<Void> reading;

    private @Nullable Thread reader;

    private boolean running;

    private boolean readAgain;

    private boolean everRead;

    private long lastEnd;

    /**
     * One agent as it was started.
     *
     * @param name The name it calls itself by.
     * @param definition What it declares.
     * @param description What it described.
     * @param executable Its program.
     * @param found What it found of itself at the latest reading.
     */
    public record Agent(
            String name,
            AgentDefinition definition,
            AdapterDescription description,
            Path executable,
            AgentChoice.Found found) {

        private Agent finding(final AgentChoice.Found again) {
            return new Agent(name, definition, description, executable, again);
        }
    }

    /**
     * What is known of the machine's agents.
     *
     * @param agents Those that started, one per name, ordered by name.
     * @param failures Each that did not, by its directory's name, with why.
     * @param shadowed Each program that never runs, with the one that runs instead.
     */
    public record Snapshot(
            List<Agent> agents, Map<String, String> failures, Map<Path, Path> shadowed) {

        /** Copies what it is given. */
        public Snapshot {
            agents = List.copyOf(agents);
            failures = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(failures));
            shadowed = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(shadowed));
        }
    }

    /** What a program is, as far as a change to it matters. */
    private record Program(
            Path executable,
            String real,
            long size,
            long modified,
            long changed,
            String file,
            String mode) {}

    /**
     * What a program's start gave: the agent, or why it gave none.
     *
     * @param agent The agent, or {@code null} when it did not start.
     * @param refusal Why it did not, or {@code null}.
     * @param lasting Whether it stays as it is until the program changes.
     * @param readAt When what the agent found was read, as {@link System#nanoTime()}.
     */
    private record Outcome(
            @Nullable Agent agent, @Nullable String refusal, boolean lasting, long readAt) {}

    /**
     * What is known.
     *
     * @param programs Every adapter program as it was looked at.
     * @param outcomes Each agent program's start, in the order the directory found them.
     * @param failures The refusals, by directory name.
     * @param shadowed Each program that never runs, with the one that runs instead.
     * @param settled Whether nothing was refused for a reason that may pass.
     */
    private record State(
            Map<Path, Program> programs,
            Map<Program, Outcome> outcomes,
            Map<String, String> failures,
            Map<Path, Path> shadowed,
            boolean settled) {

        static final State NONE = new State(Map.of(), Map.of(), Map.of(), Map.of(), true);

        Snapshot snapshot() {
            // One per name, the first the directory found: the scan said the others' refusal.
            final Map<String, Agent> named = new java.util.TreeMap<>();
            for (final Outcome outcome : outcomes.values()) {
                final Agent agent = outcome.agent();
                if (agent != null) {
                    named.putIfAbsent(agent.name(), agent);
                }
            }
            return new Snapshot(List.copyOf(named.values()), failures, shadowed);
        }

        /** Takes each outcome of the same program that was read later than this one's. */
        State finding(final Map<Program, Outcome> read) {
            final Map<Program, Outcome> again = new LinkedHashMap<>();
            outcomes.forEach(
                    (program, outcome) -> {
                        final Outcome other = read.get(program);
                        again.put(
                                program,
                                other != null
                                                && other.agent() != null
                                                && other.readAt() > outcome.readAt()
                                        ? other
                                        : outcome);
                    });
            return new State(programs, again, failures, shadowed, settled);
        }
    }

    /**
     * Knows nothing yet: the first call, or {@link #fill()}, scans. A failed fill is said on the
     * standard error.
     *
     * @param context The machine.
     */
    public KnownAgents(final PoreloContext context) {
        this(context, ProgramLog.lines("porelo: ", "the agents could not be read at the start"));
    }

    /**
     * Knows nothing yet: the first call, or {@link #fill()}, scans.
     *
     * @param context The machine.
     * @param log Where a failed fill is said, once.
     */
    public KnownAgents(final PoreloContext context, final Consumer<String> log) {
        this.context = context;
        this.log = log;
        this.window = context.limits().polling(WINDOW);
    }

    /**
     * Scans in the background, so that the first call finds the agents already known.
     *
     * @return What ends with the scan, failed or not; a failure is said once, and the first call
     *     scans again.
     */
    public CompletableFuture<Void> fill() {
        final CompletableFuture<Void> filled = new CompletableFuture<>();
        Thread.ofVirtual()
                .name("porelo-known-agents-fill")
                .start(
                        () -> {
                            try {
                                current();
                            } catch (RuntimeException ex) {
                                log.accept(
                                        "the agents could not be read at the start ("
                                                + ex.getClass().getSimpleName()
                                                + "): "
                                                + ex.getMessage()
                                                + "; the first call reads them again");
                            } finally {
                                filled.complete(null);
                            }
                        });
        return filled;
    }

    /**
     * Returns what is known, after starting each agent whose program is new or changed.
     *
     * @return The snapshot.
     * @throws AgentException If an adapter directory cannot be read.
     * @throws UncheckedIOException If an adapter directory cannot be listed.
     * @throws IllegalStateException Once closed, when anything would have to be started.
     */
    public Snapshot current() {
        State latest = state();
        for (int round = 0; round < ROUNDS; round++) {
            // A scan waited for is taken unsettled or not: only a change after it is scanned for.
            if ((latest.settled() || round > 0) && latest.programs().equals(programs())) {
                return latest.snapshot();
            }
            final CompletableFuture<State> shared;
            final boolean mine;
            synchronized (lock) {
                mine = scanning == null;
                if (mine) {
                    scanning = new CompletableFuture<>();
                }
                shared = Objects.requireNonNull(scanning, "a scan is running or was just begun");
            }
            if (mine) {
                return scanned(shared).snapshot();
            }
            latest = joined(shared);
        }
        return latest.snapshot();
    }

    /**
     * Reads again in the background what each agent finds of itself: at once when the last reading
     * ended at least {@link #WINDOW} ago, otherwise once that has passed, for every call until
     * then. A call while a reading runs has one more run, a window after it.
     */
    public void readAgain() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            if (reading != null) {
                // A reading still waiting for its window covers this call; one running does not.
                if (running) {
                    readAgain = true;
                }
                return;
            }
            final CompletableFuture<Void> mine = new CompletableFuture<>();
            reading = mine;
            final Thread thread =
                    Thread.ofVirtual()
                            .name("porelo-known-agents-reading")
                            // In no trace: it waits, and then reads for later callers as well.
                            .unstarted(() -> readings(mine));
            reader = thread;
            thread.start();
        }
    }

    /**
     * Returns the reading that waits or runs, for a caller that must see it end.
     *
     * @return It, or a completed one when none does.
     */
    public CompletableFuture<Void> reading() {
        synchronized (lock) {
            return reading == null ? CompletableFuture.completedFuture(null) : reading;
        }
    }

    /** Stops: no scan or reading starts another agent, and a reading that waits or runs ends. */
    @Override
    public void close() {
        final Thread thread;
        synchronized (lock) {
            closed = true;
            thread = reader;
        }
        if (thread != null) {
            thread.interrupt();
        }
    }

    /**
     * Says whether a start refusal stays until the program changes: not for a timeout, nor for a
     * start or a read that failed.
     *
     * @param refusal Why an agent did not start.
     * @return Whether it lasts.
     */
    static boolean lasting(final AgentException refusal) {
        final Throwable cause = refusal.getCause();
        return !(cause instanceof java.util.concurrent.TimeoutException
                || cause instanceof IOException);
    }

    private State state() {
        return Objects.requireNonNull(state.get(), "always set");
    }

    private State scanned(final CompletableFuture<State> shared) {
        final State next;
        try {
            final State made = scan(state());
            // What a reading that ended while this ran found is newer than what it began from.
            next =
                    Objects.requireNonNull(
                            state.accumulateAndGet(
                                    made,
                                    (current, scan) ->
                                            Objects.requireNonNull(scan, "made")
                                                    .finding(
                                                            Objects.requireNonNull(
                                                                            current, "always set")
                                                                    .outcomes())),
                            "always set");
        } catch (RuntimeException | Error ex) {
            scanEnded();
            shared.completeExceptionally(ex);
            throw ex;
        }
        scanEnded();
        shared.complete(next);
        return next;
    }

    /**
     * Says that no scan runs any more. Said before a scan's end is told: a call that waited for it
     * and finds a program changed would otherwise join the ended scan again, up to its last round,
     * and answer what was there before the change.
     */
    private void scanEnded() {
        synchronized (lock) {
            scanning = null;
        }
    }

    private static State joined(final CompletableFuture<State> shared) {
        try {
            return shared.join();
        } catch (CompletionException ex) {
            if (ex.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw ex;
        }
    }

    private void open() {
        if (closed) {
            throw new IllegalStateException("the agents are no longer read: the daemon stops");
        }
    }

    private State scan(final State previous) {
        open();
        // Looked at before the directory is asked: a program changed after this is the next
        // call's.
        final Map<Path, Program> programs = new LinkedHashMap<>(programs());
        final AgentDirectory directory = new AgentDirectory(context.paths().adapterRoots());
        final List<AdapterDirectory.Found> found = directory.found();
        final Map<Path, Path> shadowed = directory.shadowedBy();
        final Supplier<Optional<Map<String, VaultEntry>>> stored = AgentChoice.vaultOnce(context);
        final Map<Program, Outcome> outcomes = new LinkedHashMap<>();
        final Map<String, String> failures = new LinkedHashMap<>();
        final Map<String, Path> claimed = new HashMap<>();
        boolean settled = true;
        for (final AdapterDirectory.Found each : found) {
            if (!each.usable()) {
                failures.put(each.name(), String.valueOf(each.refusal()));
                settled = false;
                continue;
            }
            Program program = programs.get(each.executable());
            if (program == null) {
                // Installed after it was looked at: taken as it is now.
                program = program(each.executable());
                if (program == null) {
                    failures.put(each.name(), each.executable() + " cannot be read");
                    settled = false;
                    continue;
                }
                programs.put(each.executable(), program);
            }
            final Outcome kept = previous.outcomes().get(program);
            final Outcome outcome =
                    kept != null && kept.lasting() ? kept : started(each.executable(), stored);
            outcomes.put(program, outcome);
            if (outcome.refusal() != null) {
                failures.put(each.name(), outcome.refusal());
                settled &= outcome.lasting();
                continue;
            }
            final Agent agent = Objects.requireNonNull(outcome.agent(), "started");
            // The directory names each adapter after its directory, but what a program says in
            // its handshake is its own: the first that says a name has it, as InstalledAgents
            // rules.
            final Path winner = claimed.putIfAbsent(agent.name(), each.executable());
            if (winner != null) {
                failures.put(
                        each.name(),
                        InstalledAgents.nameTaken(each.executable(), agent.name(), winner));
            }
        }
        return new State(Map.copyOf(programs), outcomes, failures, shadowed, settled);
    }

    private Outcome started(
            final Path executable, final Supplier<Optional<Map<String, VaultEntry>>> stored) {
        open();
        // Each agent is a process, closed again once it answered: one left running per change
        // would leak.
        try (InstalledAgent agent =
                new InstalledAgent(
                        executable,
                        context.paths().xdg().runtime(),
                        context.limits(),
                        AdapterCalls.to(executable))) {
            final AgentChoice.Found found = AgentChoice.found(context, agent, stored);
            return new Outcome(
                    new Agent(
                            agent.name(),
                            agent.definition(),
                            agent.description(),
                            executable,
                            found),
                    null,
                    true,
                    System.nanoTime());
        } catch (AgentException ex) {
            return new Outcome(null, String.valueOf(ex.getMessage()), lasting(ex), 0);
        }
    }

    private void readings(final CompletableFuture<Void> mine) {
        try {
            boolean again = true;
            while (again) {
                final long wait;
                synchronized (lock) {
                    wait = everRead ? lastEnd + window.toNanos() - System.nanoTime() : 0;
                }
                if (wait > 0) {
                    Thread.sleep(Duration.ofNanos(wait));
                }
                synchronized (lock) {
                    if (closed) {
                        return;
                    }
                    running = true;
                }
                try {
                    read();
                } catch (RuntimeException ex) {
                    // What was found stays as it was; a later answer reads again.
                }
                synchronized (lock) {
                    running = false;
                    everRead = true;
                    lastEnd = System.nanoTime();
                    again = readAgain && !closed;
                    readAgain = false;
                }
            }
        } catch (InterruptedException ex) {
            // Closed while it waited: nothing more is read.
            Thread.currentThread().interrupt();
        } finally {
            synchronized (lock) {
                if (reading == mine) {
                    reading = null;
                    reader = null;
                    running = false;
                    readAgain = false;
                }
            }
            mine.complete(null);
        }
    }

    private void read() {
        final State known = state();
        final Supplier<Optional<Map<String, VaultEntry>>> stored = AgentChoice.vaultOnce(context);
        final Map<Program, Outcome> read = new HashMap<>();
        for (final Map.Entry<Program, Outcome> each : known.outcomes().entrySet()) {
            final Agent agent = each.getValue().agent();
            if (agent == null) {
                continue;
            }
            if (closed || Thread.currentThread().isInterrupted()) {
                return;
            }
            final AgentChoice.Found found;
            if (agent.definition().configDirectory() == null) {
                // Nothing of its own to look in: answered without starting it.
                found =
                        AgentChoice.found(
                                context,
                                agent.name(),
                                agent.definition(),
                                directory -> List.of(),
                                stored);
            } else {
                // A program changed since is the next scan's, which starts it.
                if (!each.getKey().equals(program(agent.executable()))) {
                    continue;
                }
                try (InstalledAgent started =
                        new InstalledAgent(
                                agent.executable(),
                                context.paths().xdg().runtime(),
                                context.limits(),
                                AdapterCalls.to(agent.executable()))) {
                    found = AgentChoice.found(context, started, stored);
                } catch (AgentException ex) {
                    // What it found before stays; a program that no longer starts is the next
                    // scan's.
                    continue;
                }
            }
            read.put(
                    each.getKey(),
                    new Outcome(agent.finding(found), null, true, System.nanoTime()));
        }
        state.updateAndGet(current -> Objects.requireNonNull(current, "always set").finding(read));
    }

    /** Every adapter program under the directories, as it is now. */
    private Map<Path, Program> programs() {
        final Map<Path, Program> found = new HashMap<>();
        for (final Path root : new AgentDirectory(context.paths().adapterRoots()).locations()) {
            if (Files.notExists(root)) {
                continue;
            }
            try (Stream<Path> entries = Files.list(root)) {
                for (final Path directory : (Iterable<Path>) entries::iterator) {
                    final Path executable = directory.resolve(AdapterDirectory.EXECUTABLE);
                    final Program program = program(executable);
                    if (program != null) {
                        found.put(executable, program);
                    }
                }
            } catch (IOException ex) {
                throw new UncheckedIOException("Cannot list " + root, ex);
            }
        }
        return found;
    }

    /** What a program is now, or {@code null} when there is none. */
    private static @Nullable Program program(final Path executable) {
        if (!Files.exists(executable, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            Map<String, Object> file;
            String real;
            try {
                file = Files.readAttributes(executable, ATTRIBUTES);
                real = executable.toRealPath().toString();
            } catch (IOException ex) {
                // A link that leads nowhere: the link itself, which the directory refuses.
                file = Files.readAttributes(executable, ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
                real = "";
            }
            final Path parent = Objects.requireNonNull(executable.getParent(), "in a directory");
            return new Program(
                    executable,
                    real,
                    (Long) Objects.requireNonNull(file.get("size"), "size"),
                    nanos(file.get("lastModifiedTime")),
                    nanos(file.get("ctime")),
                    file.get("dev") + ":" + file.get("ino"),
                    file.get("mode") + " " + Files.readAttributes(parent, "unix:mode").get("mode"));
        } catch (IOException ex) {
            // Gone while it was looked at.
            return null;
        }
    }

    private static long nanos(final @Nullable Object time) {
        return ((java.nio.file.attribute.FileTime) Objects.requireNonNull(time, "a time"))
                .to(java.util.concurrent.TimeUnit.NANOSECONDS);
    }
}
