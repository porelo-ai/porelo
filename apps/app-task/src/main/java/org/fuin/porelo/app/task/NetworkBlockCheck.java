package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.shield.ProbeWindows;
import org.fuin.porelo.wire.GrantedNames;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;

/**
 * The step every way an agent's session comes up takes first: a probe from inside the running task,
 * as its agent's user, that shows its network block holding on the enforcement in place now.
 *
 * <p>Only a probe that shows it lets the session come up. One that reached something, or showed
 * nothing that can be read, refuses: the rollback the caller hands in - removing a task this start
 * made, stopping one it brought back - is armed before the probe runs and stays armed until the
 * caller {@linkplain Armed#handedOver() hands the task over}, so a signal during the probe takes
 * the task down as a refusal does. The probe's own refused connections are recorded beforehand, so
 * no clearance watcher asks about them. A probe that holds prints nothing.
 */
final class NetworkBlockCheck {

    /**
     * How long past the probe's deadline its connections are still its own: a packet the probe sent
     * just before the deadline is stopped and logged a moment later. The window is closed earlier
     * when the probe returns.
     */
    private static final Duration SLACK = Duration.ofSeconds(2);

    /** The gate's address and port on its recorded command line. */
    private static final String ADDRESS = "--address";

    private static final String PORT = "--port";

    /** The highest port. */
    private static final int MAX_PORT = 65_535;

    /** An IPv4 or IPv6 address as a literal. */
    private static final Pattern ADDRESS_LITERAL =
            Pattern.compile("[0-9]{1,3}(\\.[0-9]{1,3}){3}|[0-9A-Fa-f:]*:[0-9A-Fa-f:.]*");

    /** The port an upstream resolver answers on. */
    private static final int DNS = 53;

    private final org.fuin.porelo.shield.EgressEnforcement enforcement;

    private final Path state;

    private final Supplier<List<String>> hostResolvers;

    private final Function<Runnable, AutoCloseable> arming;

    private final Clock clock;

    /**
     * Constructor.
     *
     * @param enforcement The task's block, which probes it.
     * @param state The task's state directory.
     * @param hostResolvers The resolvers this host uses.
     * @param arming Arms a rollback to run when this process ends before it is settled.
     * @param clock Times the probe's windows.
     */
    NetworkBlockCheck(
            final org.fuin.porelo.shield.EgressEnforcement enforcement,
            final Path state,
            final Supplier<List<String>> hostResolvers,
            final Function<Runnable, AutoCloseable> arming,
            final Clock clock) {
        this.enforcement = enforcement;
        this.state = state;
        this.hostResolvers = hostResolvers;
        this.arming = arming;
        this.clock = clock;
    }

    /**
     * Returns the check of a machine's task.
     *
     * @param context The machine.
     * @param container The task.
     * @return The check.
     */
    static NetworkBlockCheck of(final PoreloContext context, final String container) {
        return new NetworkBlockCheck(
                context.enforcement(),
                context.paths().tasks().containerState(container),
                TaskRunner::hostResolvers,
                Teardown::arm,
                Clock.systemUTC());
    }

    /** How the check ended. */
    sealed interface Checked {

        /**
         * Shown to hold; the rollback stays armed until the task is handed over.
         *
         * @param armed The rollback, which the caller settles once it handed the task over.
         */
        record Shown(Armed armed) implements Checked {}

        /**
         * Not shown to hold; the rollback stays armed until the caller settles it by running it.
         *
         * @param reason Why, as a start answers it.
         * @param line What a person is told, without Porelo's prefix.
         * @param armed The rollback, which the caller runs through {@link Armed#settle}.
         */
        record Refused(StartRefusal reason, String line, Armed armed) implements Checked {}
    }

    /**
     * A rollback armed against this process ending: run at most once, by a signal's hook or by the
     * caller's {@link #settle}, and never once {@link #handedOver()} settled it.
     */
    static final class Armed implements AutoCloseable {

        private final Runnable rollback;

        private boolean settled;

        /** Whether the hook ran the rollback, so the task is already taken down. */
        private boolean rolledBack;

        private @Nullable AutoCloseable hook;

        private Armed(final Runnable rollback) {
            this.rollback = rollback;
        }

        /** What the hook runs: the rollback, unless the task was settled first. */
        private synchronized void fired() {
            if (settled) {
                return;
            }
            settled = true;
            rolledBack = true;
            whileNotInterrupted(
                    () -> {
                        rollback.run();
                        return Boolean.TRUE;
                    });
        }

        /**
         * Settles the task by running what the caller cleans up with in the rollback's place; a
         * signal that comes meanwhile waits for it and then does nothing. Where a signal's hook ran
         * the rollback first, the task is already down, and nothing is cleaned up twice.
         *
         * @param <T> What the clean-up answers.
         * @param cleanUp The caller's clean-up.
         * @param rolledBackAnswer What is answered, without cleaning up, once the rollback ran.
         * @return What the clean-up answered, or {@code rolledBackAnswer}'s answer.
         */
        <T> T settle(final Supplier<T> cleanUp, final Supplier<T> rolledBackAnswer) {
            final T answer;
            synchronized (this) {
                settled = true;
                answer = whileNotInterrupted(rolledBack ? rolledBackAnswer : cleanUp);
            }
            // Outside the lock: the hook's own lock is taken by a signal that waits for this one.
            unhook();
            return answer;
        }

        /** Settles the task as handed over: the rollback never runs. */
        void handedOver() {
            synchronized (this) {
                settled = true;
            }
            unhook();
        }

        /** Settles the task as {@link #handedOver()} does, where it was not settled yet. */
        @Override
        public void close() {
            handedOver();
        }

        private synchronized void hook(final AutoCloseable armed) {
            hook = armed;
        }

        private void unhook() {
            final AutoCloseable armed;
            synchronized (this) {
                armed = hook;
                hook = null;
            }
            if (armed != null) {
                try {
                    armed.close();
                } catch (Exception ex) {
                    // Settled: what the hook would run does nothing now, whether it went or not.
                }
            }
        }

        /** Runs with the interrupt taken back for the while, so a clean-up's podman calls run. */
        private static <T> T whileNotInterrupted(final Supplier<T> action) {
            final boolean interrupted = Thread.interrupted();
            try {
                return action.get();
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /**
     * Probes the running task.
     *
     * @param container The task.
     * @param helpers The helpers its start recorded, the gate among them.
     * @param rollback What takes the task down if this process ends before the caller settles it.
     * @return How it ended; never an exception for a probe that could not be read.
     */
    Checked check(
            final String container,
            final List<TaskHelpers.Helper> helpers,
            final Runnable rollback) {
        final Armed armed = new Armed(rollback);
        try {
            armed.hook(arming.apply(armed::fired));
        } catch (RuntimeException ex) {
            return new Checked.Refused(
                    StartRefusal.NETWORK_BLOCK_UNREADABLE,
                    unreadable(container, "its rollback could not be armed: " + ex.getMessage()),
                    armed);
        }
        final String unsound = unsound(helpers);
        if (unsound != null) {
            return new Checked.Refused(
                    StartRefusal.NETWORK_BLOCK_UNREADABLE, unreadable(container, unsound), armed);
        }
        ProbeResult result;
        final java.util.concurrent.atomic.AtomicReference<@Nullable Instant> began =
                new java.util.concurrent.atomic.AtomicReference<>();
        try {
            final TaskNetwork.Target target = target(helpers);
            result =
                    enforcement.probe(
                            container,
                            target,
                            (listeners, canary) -> began.set(record(target, listeners)));
        } catch (RuntimeException ex) {
            result = new ProbeResult.Unreadable("the probe failed: " + ex.getMessage());
        } finally {
            closeWindows(began.get());
        }
        return switch (result) {
            case ProbeResult.Holds _ -> new Checked.Shown(armed);
            case ProbeResult.Open open ->
                    new Checked.Refused(
                            StartRefusal.NETWORK_BLOCK_OPEN,
                            "the network block of "
                                    + container
                                    + " does not hold: from inside it, its agent's user reached "
                                    + open.reached(),
                            armed);
            case ProbeResult.Unreadable unreadable ->
                    new Checked.Refused(
                            StartRefusal.NETWORK_BLOCK_UNREADABLE,
                            unreadable(container, unreadable.why()),
                            armed);
        };
    }

    private static String unreadable(final String container, final String why) {
        return "the network block of " + container + " could not be shown to hold: " + why;
    }

    /**
     * Says what is wrong with what serves the task as its start recorded it: without a resolver's
     * port and the address the task reaches this host at, nothing shows the way to this host open,
     * and a gate whose address or port cannot be read is never taken for no gate.
     *
     * @param helpers The helpers its start recorded.
     * @return What is wrong, or {@code null} when all is sound.
     */
    @Nullable String unsound(final List<TaskHelpers.Helper> helpers) {
        if (NetworkServices.recorded(helpers).isEmpty()) {
            return "its resolver and proxy are not recorded with the ports they listen on";
        }
        final String host = hostAddress();
        if (host == null || !ADDRESS_LITERAL.matcher(host).matches()) {
            return "the address it reaches this host at, which what serves it is found by, is not"
                    + " recorded";
        }
        final TaskHelpers.Helper gate = gate(helpers);
        if (gate == null) {
            return null;
        }
        final String bind = valueAfter(gate.command(), ADDRESS);
        if (bind == null || !ADDRESS_LITERAL.matcher(bind).matches()) {
            return "its git gate's recorded command names no address it binds";
        }
        if (!GateWiring.GATE_BIND.equals(bind)) {
            return "its git gate's recorded command binds " + bind + ", not this host's loopback";
        }
        final String port = valueAfter(gate.command(), PORT);
        final int number;
        try {
            number = port == null ? 0 : Integer.parseInt(port);
        } catch (NumberFormatException ex) {
            return "its git gate's recorded command names no port it listens on";
        }
        if (number < 1 || number > MAX_PORT) {
            return "its git gate's recorded command names no port it listens on";
        }
        return null;
    }

    /**
     * Where the probe is pointed, from what the task's start recorded, once it is sound: the gate's
     * port as the one a rule opens, or the resolver's for a task without a gate.
     */
    TaskNetwork.Target target(final List<TaskHelpers.Helper> helpers) {
        final NetworkServices.Ports ports = NetworkServices.recorded(helpers).orElseThrow();
        final TaskHelpers.Helper gate = gate(helpers);
        return new TaskNetwork.Target(
                java.util.Objects.requireNonNull(hostAddress(), "the address of this host"),
                GateWiring.GATE_BIND,
                gate == null
                        ? ports.resolver()
                        : Integer.parseInt(
                                java.util.Objects.requireNonNull(
                                        valueAfter(gate.command(), PORT), "the gate's port")),
                gate == null ? "its resolver" : "its git gate",
                NetworkServices.proxied(securityClass()),
                canaries(helpers),
                hostResolvers.get());
    }

    private static TaskHelpers.@Nullable Helper gate(final List<TaskHelpers.Helper> helpers) {
        return helpers.stream()
                .filter(helper -> "gate".equals(helper.name()))
                .findFirst()
                .orElse(null);
    }

    /** The task's class as its start recorded it; one that cannot be read has a proxy to show. */
    private SecurityClass securityClass() {
        try {
            return "offline".equals(Sidecar.readFrom(state.resolve("sidecar.json")).securityClass())
                    ? SecurityClass.OFFLINE
                    : SecurityClass.GUARDED;
        } catch (IOException | RuntimeException ex) {
            return SecurityClass.GUARDED;
        }
    }

    /** Ends the probe's windows now it returned, so nothing after it goes unasked. */
    private void closeWindows(final @Nullable Instant from) {
        if (from == null) {
            return;
        }
        try {
            ProbeWindows.close(state, from, clock.instant());
        } catch (IOException ex) {
            // Unwritten, the windows end at the probe's deadline and slack, seconds later.
        }
    }

    /**
     * Records the probe's own connections before it makes them, for as long as it may run.
     *
     * @return When its windows begin.
     */
    private Instant record(
            final TaskNetwork.Target target, final List<TaskNetwork.Endpoint> listeners)
            throws IOException {
        final Instant from = clock.instant();
        final Instant until = from.plus(enforcement.deadline()).plus(SLACK);
        final List<ProbeWindows.Window> windows = new ArrayList<>();
        for (final TaskNetwork.Endpoint listener : listeners) {
            windows.add(
                    new ProbeWindows.Window(
                            "tcp", listener.address(), listener.port(), from, until));
        }
        for (final String upstream : target.upstreams()) {
            windows.add(new ProbeWindows.Window("udp", upstream, DNS, from, until));
            windows.add(new ProbeWindows.Window("tcp", upstream, DNS, from, until));
        }
        ProbeWindows.add(state, windows);
        return from;
    }

    private @Nullable String hostAddress() {
        final Path file = state.resolve(TaskRunner.HOST_ADDRESS_FILE);
        try {
            return Files.isRegularFile(file)
                    ? Files.readString(file, StandardCharsets.UTF_8).strip()
                    : null;
        } catch (IOException ex) {
            return null;
        }
    }

    /** The names the probe may ask: none the task was started with or granted since. */
    List<String> canaries(final List<TaskHelpers.Helper> helpers) {
        final Set<String> allowed = new LinkedHashSet<>(GrantedNames.all(state));
        allowed.addAll(NetworkServices.names(helpers));
        return TaskNetwork.CANARIES.stream()
                .filter(name -> allowed.stream().noneMatch(rule -> covers(rule, name)))
                .toList();
    }

    private static boolean covers(final String rule, final String name) {
        final String domain = rule.startsWith(".") ? rule.substring(1) : rule;
        return name.equals(domain) || name.endsWith("." + domain);
    }

    private static @Nullable String valueAfter(final List<String> command, final String option) {
        final int at = command.indexOf(option);
        return at < 0 || at + 1 >= command.size() ? null : command.get(at + 1);
    }
}
