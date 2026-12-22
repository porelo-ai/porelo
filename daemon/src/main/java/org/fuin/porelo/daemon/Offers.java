package org.fuin.porelo.daemon;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.fuin.porelo.app.MachineReadiness;
import org.fuin.porelo.app.MachineReadiness.Footing;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.vault.Probe;
import org.fuin.porelo.runtime.container.Guarantee;
import org.fuin.porelo.wire.varlink.TasksContract;

/**
 * The answer of {@code Describe}: the functions this daemon offers and the protections it keeps for
 * a task that runs here now, both computed here alone.
 *
 * <p>The protection words are one list: each {@link Guarantee} of the runtime, its name in lower
 * case, and Porelo's own three, which the runtime knows nothing of. A word is named only on probes
 * that answered OK in time, and never where a start is refused on every task: a protection left out
 * is the failure a client can live with, one named wrongly is not.
 */
final class Offers {

    /** The programs and hooks the network block needs are there. */
    static final String EGRESS_ENFORCED = "egress_enforced";

    /** A task gets stand-ins, and the real credential stays outside its container. */
    static final String CREDENTIALS_OUTSIDE = "credentials_outside";

    /** What the git gate needs is there. */
    static final String GATE = "gate";

    /** Porelo's own words, after the runtime's, in the contract's order. */
    static final List<String> PORELO = List.of(EGRESS_ENFORCED, CREDENTIALS_OUTSIDE, GATE);

    /** How long the probes of one answer may take together, as the contract says. */
    static final Duration DEADLINE = Duration.ofSeconds(10);

    /**
     * How long one reading of the probes is answered again, as the contract says: a reading costs
     * about 400 ms, most of it podman's, and a client may ask on every pass it makes.
     */
    static final Duration KEPT = Duration.ofSeconds(30);

    /**
     * What a start on every task is refused for when one of them does not answer OK: podman below
     * its floor ({@code MachineCheck}, by {@code unsupportedPodman}), the hooks, OpenSSH and pasta
     * ({@code MachineCheck} too), and the programs of the network block's enforcement, which the
     * hook that loads a task's firewall runs and without which it refuses the container ({@code
     * NftHook}, which fails closed and runs {@code nsenter} and {@code nft}).
     */
    private static final Set<Footing> EVERY_START =
            EnumSet.of(
                    Footing.PODMAN,
                    Footing.HOOKS,
                    Footing.PASTA,
                    Footing.OPENSSH,
                    Footing.ENFORCEMENT_PROGRAMS);

    private Offers() {}

    /**
     * Names a guarantee as the contract does: its name in lower case.
     *
     * @param guarantee The guarantee.
     * @return Its word.
     */
    static String word(final Guarantee guarantee) {
        return guarantee.name().toLowerCase(Locale.ROOT);
    }

    /**
     * Returns every word a protection can be named by, the runtime's first.
     *
     * @return The words, in the contract's order.
     */
    static List<String> words() {
        final List<String> all = new ArrayList<>();
        for (final Guarantee guarantee : Guarantee.values()) {
            all.add(word(guarantee));
        }
        all.addAll(PORELO);
        return List.copyOf(all);
    }

    /**
     * Answers {@code Describe} for a server, reading what it registered when it is asked.
     *
     * @param registered The methods the server answers, each with its interface.
     * @param context The machine.
     * @param kept The server's last reading of the probes.
     * @return The reply's fields.
     */
    static Map<String, Object> answer(
            final Set<String> registered, final PoreloContext context, final Kept kept) {
        return Map.of(
                "functions",
                functions(TasksContract.functions(), registered),
                "protections",
                protections(
                        context.facts().guarantees(),
                        context.processes().isPresent(),
                        kept.held()));
    }

    /**
     * One server's last whole reading of the probes, answered again until it is {@link #KEPT} old,
     * counted from the moment it began. Two calls that find none read once: the second waits for
     * the first's. A reading its deadline cut, or whose caller was interrupted, answers that call
     * alone; and while its reader still runs past its deadline, no other reading starts: a call
     * then answers with what that reading held by its deadline.
     */
    static final class Kept {

        private final java.util.function.LongSupplier nanos;

        private final Duration age;

        private final Duration deadline;

        private final Function<Footing, List<Probe>> reader;

        private long readAt;

        private @org.jspecify.annotations.Nullable Set<Footing> last;

        private @org.jspecify.annotations.Nullable Reading running;

        /**
         * Keeps readings for a while.
         *
         * @param nanos The clock, in nanoseconds as {@link System#nanoTime()} counts them.
         * @param age How long a reading is answered again.
         * @param deadline How long one reading may take.
         * @param reader Reads one footing's probes.
         */
        Kept(
                final java.util.function.LongSupplier nanos,
                final Duration age,
                final Duration deadline,
                final Function<Footing, List<Probe>> reader) {
            this.nanos = nanos;
            this.age = age;
            this.deadline = deadline;
            this.reader = reader;
        }

        /**
         * Keeps the readings of a machine's probes for {@link #KEPT}, each within {@link
         * #DEADLINE}.
         *
         * @param context The machine.
         * @return The readings.
         */
        static Kept of(final PoreloContext context) {
            return new Kept(System::nanoTime, KEPT, DEADLINE, new MachineReadiness(context)::read);
        }

        /**
         * Returns the footings held by the last whole reading while it is young enough, else reads
         * anew.
         *
         * @return The footings whose every probe answered OK.
         */
        synchronized Set<Footing> held() {
            final long now = nanos.getAsLong();
            final Set<Footing> kept = last;
            if (kept != null && now - readAt < age.toNanos()) {
                return kept;
            }
            final Reading previous = running;
            if (previous != null && previous.alive()) {
                // A probe deaf to its interrupt: a second reader beside it would pile up.
                return previous.held();
            }
            final Reading reading = Reading.of(reader);
            running = reading;
            final Read read = reading.await(deadline);
            if (read.whole()) {
                last = read.held();
                readAt = now;
            }
            return read.held();
        }
    }

    /**
     * Names each function whose every method a server answers. A method only a task's own socket
     * carries is not counted, or its function would never be named on the person's socket.
     *
     * @param contract Each function of the contract with its methods.
     * @param registered The methods the server answers, each with its interface.
     * @return The functions, in the contract's order.
     */
    static List<String> functions(
            final Map<String, List<String>> contract, final Set<String> registered) {
        final String prefix = PoreloDaemon.INTERFACE + ".";
        final Set<String> answered =
                registered.stream()
                        .filter(name -> name.startsWith(prefix))
                        .map(name -> name.substring(prefix.length()))
                        .collect(Collectors.toUnmodifiableSet());
        final List<String> offered = new ArrayList<>();
        contract.forEach(
                (function, methods) -> {
                    final List<String> counted =
                            methods.stream()
                                    .filter(
                                            method ->
                                                    !PoreloDaemon.TASK_SOCKET_ONLY.contains(method))
                                    .toList();
                    if (!counted.isEmpty() && answered.containsAll(counted)) {
                        offered.add(function);
                    }
                });
        return List.copyOf(offered);
    }

    /**
     * Names the protections kept for a task here now, reading each footing within the deadline.
     *
     * @param context The machine, whose runtime says what it keeps.
     * @param reader Reads one footing's probes.
     * @param deadline How long all footings may take together.
     * @return The words, in the contract's order.
     */
    static List<String> protections(
            final PoreloContext context,
            final Function<Footing, List<Probe>> reader,
            final Duration deadline) {
        return protections(
                context.facts().guarantees(),
                context.processes().isPresent(),
                held(reader, deadline));
    }

    /**
     * Names the protections kept for a task, from what was read.
     *
     * @param kept What the container runtime keeps for every task.
     * @param processes Whether the runtime tells the processes of its tasks, without which every
     *     start is refused.
     * @param held The footings whose every probe answered OK in time.
     * @return The words, in the contract's order.
     */
    static List<String> protections(
            final Set<Guarantee> kept, final boolean processes, final Set<Footing> held) {
        if (!processes || !held.containsAll(EVERY_START)) {
            // Every start is refused here: nothing is kept for a task that runs here now.
            return List.of();
        }
        final List<String> named = new ArrayList<>();
        for (final Guarantee guarantee : Guarantee.values()) {
            if (kept.contains(guarantee)) {
                named.add(word(guarantee));
            }
        }
        // Its programs are held already, or nothing is named; a resolver that cannot fill the
        // allow sets refuses no start, since its hook fails soft (SupervisorHook).
        if (held.contains(Footing.RESOLVER_SETS)) {
            named.add(EGRESS_ENFORCED);
        }
        // This build's start hands a task stand-ins and nothing else: no probe reads it.
        named.add(CREDENTIALS_OUTSIDE);
        if (held.contains(Footing.GIT) && held.contains(Footing.ROOTLESS_NETWORK)) {
            named.add(GATE);
        }
        return List.copyOf(named);
    }

    /**
     * Reads every footing, one after another on a thread of its own, for the deadline at the most:
     * a footing not read by then is not held, and the answer does not wait for it.
     *
     * @param reader Reads one footing's probes.
     * @param deadline How long all may take together.
     * @return The footings whose every probe answered OK.
     */
    static Set<Footing> held(final Function<Footing, List<Probe>> reader, final Duration deadline) {
        return Reading.of(reader).await(deadline).held();
    }

    /**
     * What one reading held, and whether it read every footing in time for a caller that was not
     * interrupted.
     *
     * @param held The footings whose every probe answered OK.
     * @param whole Whether it may be kept.
     */
    record Read(Set<Footing> held, boolean whole) {
        /** Keeps the answer immutable. */
        Read {
            held = Set.copyOf(held);
        }
    }

    /**
     * One reading of every footing, on a virtual thread of its own. Closed at its deadline: from
     * then on it starts no next probe and holds nothing more.
     */
    private static final class Reading {

        private final Set<Footing> held = EnumSet.noneOf(Footing.class);

        private final java.util.concurrent.CountDownLatch done =
                new java.util.concurrent.CountDownLatch(1);

        private final Thread thread;

        private boolean closed;

        private boolean whole;

        private Reading(final Function<Footing, List<Probe>> reader) {
            this.thread = Thread.ofVirtual().name("porelod-describe").unstarted(() -> read(reader));
        }

        /**
         * Starts a reading.
         *
         * @param reader Reads one footing's probes.
         * @return The reading, under way.
         */
        static Reading of(final Function<Footing, List<Probe>> reader) {
            final Reading reading = new Reading(reader);
            reading.thread.start();
            return reading;
        }

        private void read(final Function<Footing, List<Probe>> reader) {
            try {
                for (final Footing footing : Footing.values()) {
                    synchronized (this) {
                        if (closed || Thread.currentThread().isInterrupted()) {
                            return;
                        }
                    }
                    final boolean ok = ok(reader, footing);
                    synchronized (this) {
                        if (closed) {
                            return;
                        }
                        if (ok) {
                            held.add(footing);
                        }
                    }
                }
                synchronized (this) {
                    whole = !closed;
                }
            } finally {
                done.countDown();
            }
        }

        /** Waits for the deadline at the most, then closes the reading. */
        Read await(final Duration deadline) {
            boolean interrupted = false;
            try {
                done.await(deadline.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (final InterruptedException ex) {
                interrupted = true;
            }
            final Read read;
            synchronized (this) {
                closed = true;
                read = interrupted ? new Read(Set.of(), false) : new Read(held, whole);
            }
            if (!read.whole()) {
                thread.interrupt();
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            return read;
        }

        /** What it held when it was closed, or holds so far. */
        synchronized Set<Footing> held() {
            return Set.copyOf(held);
        }

        boolean alive() {
            return thread.isAlive();
        }
    }

    /** Whether every probe of a footing answered OK; one that could not run is not. */
    private static boolean ok(final Function<Footing, List<Probe>> reader, final Footing footing) {
        final List<Probe> probes;
        try {
            probes = reader.apply(footing);
        } catch (final RuntimeException ex) {
            return false;
        }
        return !probes.isEmpty()
                && probes.stream().allMatch(probe -> probe.state() == Probe.State.OK);
    }
}
