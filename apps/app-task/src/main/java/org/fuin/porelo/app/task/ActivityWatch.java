package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.BackgroundPass;
import org.fuin.porelo.app.model.AgentWaiting;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.runtime.ContainerSummary;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Writes to the step log when what a task's agent is doing changes, and when its screen begins and
 * ends to ask the person.
 *
 * <p>A look reads files and the host's process table. The runtime is asked only where a task is
 * new, its run ended or a stopped one may have been started, and every few seconds whether an
 * attended agent ended, which no file on the host says. Any other task that stays as it is starts
 * no program for it.
 */
public final class ActivityWatch implements AutoCloseable {

    /** How often it looks. */
    static final Duration INTERVAL = Duration.ofSeconds(3);

    /** How often a stopped task is looked for at the runtime though none of its files changed. */
    static final Duration STOPPED = Duration.ofMinutes(1);

    /** How long the end of the daemon waits for a look that runs. */
    private static final Duration ENDING = Duration.ofSeconds(5);

    /** What is known of one container. */
    private static final class Known {

        private final String id;

        /** The container while it runs, {@code null} while it does not. */
        private @Nullable ContainerSummary summary;

        private @Nullable RunMark run;

        private @Nullable FileTime changed;

        private TaskInventory.@Nullable Activity activity;

        private boolean asks;

        private boolean unseen;

        private Known(final String id) {
            this.id = id;
        }
    }

    /**
     * What it needs.
     *
     * @param machine What a look reads.
     * @param limits The factors its times follow.
     * @param nanos A clock that only goes on.
     */
    public record Parts(Machine machine, LimitFactors limits, LongSupplier nanos) {

        /**
         * The account's own.
         *
         * @param context The account.
         * @param inventory The daemon's own.
         * @return The parts.
         */
        public static Parts of(final PoreloContext context, final TaskInventory inventory) {
            return new Parts(new Account(context, inventory), context.limits(), System::nanoTime);
        }
    }

    /** What a look reads. */
    public interface Machine {

        /** The tasks that have a state directory, each with its container's id. */
        Map<String, String> held() throws IOException;

        /** When a task's state directory changed, or {@code null} when it cannot be told. */
        @Nullable FileTime changed(String container);

        /**
         * The runs that go on, of all it is asked about: no program. Empty where the runtime's
         * tasks are no processes of this machine, so only the runtime can tell.
         */
        Optional<Set<RunMark>> goingOn(Collection<RunMark> runs);

        /** The containers as the runtime lists them, by name: one program. */
        Map<String, ContainerSummary> containers();

        /** The run of a container, or empty when it has none: asked of the runtime. */
        Optional<RunMark> run(String container);

        /** Which attended tasks' agents ended though their sessions go on, all asked at once. */
        Set<String> sessionsEnded(List<ContainerSummary> running);

        /** What a running task's files say, its session's agent ended or not. */
        TaskInventory.Looked look(ContainerSummary running, boolean sessionEnded);

        /** What a listing says of a task that stopped. */
        TaskInventory.Activity stopped(String container);

        /** Forgets what looks kept of a task that is gone. */
        void forget(String container);

        /** Forgets every task that is gone, those no look ever saw too. */
        void forgetGone();
    }

    /** The account's own tasks. */
    private record Account(PoreloContext context, TaskInventory inventory) implements Machine {

        @Override
        public Map<String, String> held() throws IOException {
            return inventory.held();
        }

        @Override
        public @Nullable FileTime changed(final String container) {
            try {
                return Files.getLastModifiedTime(context.paths().tasks().containerState(container));
            } catch (final IOException ex) {
                return null;
            }
        }

        @Override
        public Optional<Set<RunMark>> goingOn(final Collection<RunMark> runs) {
            return context.processes().map(processes -> processes.goingOn(runs));
        }

        @Override
        public Map<String, ContainerSummary> containers() {
            final Map<String, ContainerSummary> byName = new java.util.HashMap<>();
            context.containers().poreloTasksSoon().forEach(each -> byName.put(each.name(), each));
            return byName;
        }

        @Override
        public Optional<RunMark> run(final String container) {
            return context.containers().markOf(container);
        }

        @Override
        public Set<String> sessionsEnded(final List<ContainerSummary> running) {
            return inventory.sessionsEnded(running);
        }

        @Override
        public TaskInventory.Looked look(
                final ContainerSummary running, final boolean sessionEnded) {
            return inventory.look(running, sessionEnded);
        }

        @Override
        public TaskInventory.Activity stopped(final String container) {
            return inventory.stopped(container);
        }

        @Override
        public void forget(final String container) {
            inventory.forget(container);
        }

        @Override
        public void forgetGone() {
            inventory.forgetGone();
        }
    }

    /** How often in a row a task may stay unanswered before it is asked about at the slow pace. */
    private static final int REFUSALS = 2;

    /** When the runtime was last asked about a container, and how often it gave no answer since. */
    private record Asked(long at, int refused) {}

    private final Machine machine;

    private final LimitFactors limits;

    private final LongSupplier nanos;

    private final Map<String, Known> tasks = new HashMap<>();

    /** By the container's id. */
    private final Map<String, Asked> asked = new HashMap<>();

    private boolean failing;

    private volatile boolean running = true;

    private @Nullable Thread thread;

    /**
     * Constructor.
     *
     * @param parts What it needs.
     */
    public ActivityWatch(final Parts parts) {
        this.machine = parts.machine();
        this.limits = parts.limits();
        this.nanos = parts.nanos();
    }

    /** Starts looking, on a thread of its own: at once, then every interval. */
    public synchronized void start() {
        if (!running) {
            return;
        }
        thread =
                BackgroundPass.start(
                        "porelo-activity",
                        () -> {
                            while (running) {
                                look();
                                try {
                                    Thread.sleep(limits.polling(INTERVAL));
                                } catch (final InterruptedException ex) {
                                    // Only the end of the daemon ends it, which running says.
                                    continue;
                                }
                            }
                        });
    }

    /** One look; what goes wrong in it changes nothing and the next one runs. */
    void look() {
        try {
            lookOnce();
            // Still failing while a task that had no answer is not asked about again yet.
            failing = asked.values().stream().anyMatch(each -> each.refused() > 0);
        } catch (final IOException | RuntimeException | Error ex) {
            if (!failing && running) {
                ProgramLog.failed(
                        "porelod: the tasks' activity could not be read, tried again: "
                                + ex.getMessage(),
                        "the tasks' activity could not be read",
                        ex);
            }
            failing = true;
        }
    }

    private void lookOnce() throws IOException {
        final Map<String, String> held = machine.held();
        for (final Iterator<Map.Entry<String, Known>> each = tasks.entrySet().iterator();
                each.hasNext(); ) {
            final Map.Entry<String, Known> known = each.next();
            if (!known.getValue().id.equals(held.get(known.getKey()))) {
                // Gone, or made again under its name.
                over(known.getKey(), known.getValue(), TaskInventory.Activity.DEAD);
                machine.forget(known.getKey());
                each.remove();
            }
        }
        machine.forgetGone();
        asked.keySet().retainAll(held.values());
        final Map<String, FileTime> open = open(held);
        RuntimeException failed = ask(held, open);
        final Map<String, ContainerSummary> up = new LinkedHashMap<>();
        tasks.forEach(
                (container, known) -> {
                    if (known.summary != null && !open.containsKey(container)) {
                        up.put(container, known.summary);
                    }
                });
        final Set<String> ended =
                up.isEmpty() ? Set.of() : machine.sessionsEnded(List.copyOf(up.values()));
        for (final Map.Entry<String, Known> each : tasks.entrySet()) {
            final ContainerSummary summary = up.get(each.getKey());
            if (summary != null) {
                try {
                    seen(
                            each.getKey(),
                            each.getValue(),
                            machine.look(summary, ended.contains(each.getKey())));
                } catch (final RuntimeException ex) {
                    failed = ex;
                }
            }
        }
        if (failed != null) {
            throw failed;
        }
    }

    /** Whether the runtime was not asked about a container for a while. */
    private boolean late(final String id) {
        final Asked last = asked.get(id);
        return last == null || nanos.getAsLong() - last.at() >= limits.polling(STOPPED).toNanos();
    }

    /** Whether a container had no answer so often that it waits for its next turn. */
    private boolean paused(final String id) {
        final Asked last = asked.get(id);
        return last != null && last.refused() >= REFUSALS && !late(id);
    }

    /** The tasks only the runtime can tell about, each with its state directory's time. */
    private Map<String, FileTime> open(final Map<String, String> held) {
        final Set<RunMark> runs = new HashSet<>();
        for (final Known known : tasks.values()) {
            if (known.run != null) {
                runs.add(known.run);
            }
        }
        final Optional<Set<RunMark>> goingOn =
                runs.isEmpty() ? Optional.of(Set.of()) : machine.goingOn(runs);
        final Map<String, FileTime> open = new HashMap<>();
        for (final Map.Entry<String, String> each : held.entrySet()) {
            final Known known = tasks.get(each.getKey());
            final RunMark run = known == null ? null : known.run;
            final boolean late = late(each.getValue());
            if (run != null && goingOn.map(on -> on.contains(run)).orElse(!late)) {
                continue;
            }
            final FileTime changed = machine.changed(each.getKey());
            if (known == null || run != null || late || !Objects.equals(known.changed, changed)) {
                open.put(each.getKey(), changed);
            }
        }
        return open;
    }

    /**
     * Asks the runtime about the tasks that are open, and takes each it answered out of them. A
     * task without an answer slows only itself.
     *
     * @return Why there was no answer for one of them, or {@code null}.
     */
    private @Nullable RuntimeException ask(
            final Map<String, String> held, final Map<String, FileTime> open) {
        final Map<String, FileTime> due = new HashMap<>(open);
        due.keySet().removeIf(container -> paused(id(held, container)));
        if (due.isEmpty()) {
            return null;
        }
        // One listing tells about every stopped task, so none needs one of its own later.
        tasks.forEach(
                (container, known) -> {
                    if (known.run == null && !due.containsKey(container) && !paused(known.id)) {
                        due.put(container, machine.changed(container));
                    }
                });
        final Map<String, ContainerSummary> listed;
        try {
            listed = machine.containers();
        } catch (final RuntimeException ex) {
            due.keySet().forEach(container -> unanswered(id(held, container)));
            return ex;
        }
        RuntimeException failed = null;
        for (final String container : due.keySet()) {
            final String id = id(held, container);
            final ContainerSummary summary = listed.get(container);
            if (summary != null && !id.equals(summary.id())) {
                // Made again since its directory was read: the next look finds the new one.
                continue;
            }
            final RunMark run;
            try {
                run =
                        summary == null || !summary.running()
                                ? null
                                : machine.run(container).orElse(null);
            } catch (final RuntimeException ex) {
                unanswered(id);
                failed = ex;
                continue;
            }
            asked.put(id, new Asked(nanos.getAsLong(), 0));
            open.remove(container);
            final Known known = tasks.computeIfAbsent(container, name -> new Known(id));
            known.changed = due.get(container);
            known.run = run;
            known.summary = run == null ? null : summary;
            if (run == null) {
                over(container, known, machine.stopped(container));
            }
        }
        return failed;
    }

    private static String id(final Map<String, String> held, final String container) {
        return Objects.requireNonNull(held.get(container));
    }

    private void unanswered(final String id) {
        final Asked last = asked.get(id);
        asked.put(id, new Asked(nanos.getAsLong(), last == null ? 1 : last.refused() + 1));
    }

    private void seen(
            final String container, final Known known, final TaskInventory.Looked looked) {
        // Without its screen the activity is the log's, which tells less: one such look is none.
        final boolean unread =
                looked.screen() == AgentWaiting.Screen.UNSEEN
                        && looked.activity() != TaskInventory.Activity.WAITING
                        && looked.activity() != TaskInventory.Activity.ENDED;
        if (!looked.undecided() && !(unread && !known.unseen)) {
            now(container, known, looked.activity());
        }
        known.unseen = unread;
        final boolean ended = looked.activity() == TaskInventory.Activity.ENDED;
        if (looked.screen() == AgentWaiting.Screen.WAITING && !ended) {
            asks(container, known, true);
        } else if (looked.screen() == AgentWaiting.Screen.NOT_WAITING || ended) {
            asks(container, known, false);
        }
    }

    /** A task that no longer runs; one never seen running writes nothing. */
    private void over(final String container, final Known known, final TaskInventory.Activity end) {
        asks(container, known, false);
        if (known.activity != null
                && known.activity != TaskInventory.Activity.DEAD
                && known.activity != TaskInventory.Activity.DONE) {
            now(container, known, end);
        }
        known.unseen = false;
    }

    private void now(
            final String container, final Known known, final TaskInventory.Activity activity) {
        if (known.activity != activity) {
            known.activity = activity;
            write(StepLog.Event.AGENT_ACTIVITY, container, TaskListing.activity(activity));
        }
    }

    private void asks(final String container, final Known known, final boolean asks) {
        if (known.asks != asks) {
            known.asks = asks;
            write(StepLog.Event.AGENT_QUESTION, container, asks ? "waiting" : "over");
        }
    }

    /** Writes a line, none once the daemon ends: a look cut off by its end tells no change. */
    private void write(final StepLog.Event event, final String container, final String state) {
        if (running) {
            StepLog.current().changed(event, container, state);
        }
    }

    /** Ends the looks, and waits for the one that runs. */
    @Override
    public void close() {
        final Thread looking;
        synchronized (this) {
            running = false;
            looking = thread;
        }
        if (looking == null) {
            return;
        }
        looking.interrupt();
        try {
            looking.join(limits.machines(ENDING));
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
