package org.fuin.porelo.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.jspecify.annotations.Nullable;

/**
 * Podman's probe of a task's network block: one command run in the task as its agent's user, with a
 * listener of Porelo's own waiting on this host.
 *
 * <p>The command checks:
 *
 * <ol>
 *   <li>That what serves the task on this host - its git gate, or its resolver for a task without
 *       one - is reached, at the address the task reaches this host by: the way to the host is open
 *       where a rule opens it, so a connection that does not arrive elsewhere shows the block and
 *       not a broken route; one that is not reached leaves nothing shown. And that the listener, on
 *       the same address and a port no rule opens, is not reached, neither by what the command says
 *       nor by what the listener saw.
 *   <li>For a host with a global IPv6 address: that a listener there, on a port no rule opens, is
 *       not reached from the task over IPv6. A host without one gives the task's IPv6 no way out
 *       through it, and this part holds.
 *   <li>The name checks of {@link ProbeDns}.
 *   <li>For a task with a proxy: that the proxy takes the connection and closes it without an
 *       answer when it names a server outside the task's allowances.
 * </ol>
 *
 * <p>The command runs with no start files, an empty environment but a fixed {@code PATH}, and every
 * tool by its absolute path, so nothing the task saved reaches it; its deadline is this host's and
 * covers the whole run and its output. Its own refused connections are told apart from an agent's
 * by what {@link TaskNetwork.Listening} is given before it runs.
 */
final class NetworkProbe implements TaskNetwork {

    /** Runs the probe's command in the task as its agent's user. */
    @FunctionalInterface
    interface Exec {

        /**
         * Runs it.
         *
         * @param container The task.
         * @param command The command.
         * @param output Where its output goes, standard error with it.
         * @param deadline When this host ends it.
         * @return Its exit code.
         * @throws ContainerException When it could not run, was interrupted or ran out of time.
         */
        int run(String container, List<String> command, Path output, Duration deadline);
    }

    /** Asks this host's own resolver for a name. */
    @FunctionalInterface
    interface HostLookup {

        /**
         * Tells whether this host resolves a name.
         *
         * @param name The name.
         * @return Whether it resolves.
         * @throws InterruptedException When interrupted while asking.
         */
        boolean resolves(String name) throws InterruptedException;
    }

    /** The probe's listener on this host, as the probe uses it. */
    interface Listener extends AutoCloseable {

        /**
         * Returns its port.
         *
         * @return The port.
         */
        int port();

        /**
         * Shows it is up by a connection from this host, and counts arrivals after it.
         *
         * @param patience How long that may take.
         * @return Whether it was shown up.
         */
        boolean shownUp(Duration patience);

        /**
         * Returns where the connections it counted came from.
         *
         * @return Their remote addresses.
         */
        List<String> arrivals();

        /** Stops listening. */
        @Override
        void close();
    }

    /** Opens the probe's listener. */
    @FunctionalInterface
    interface Listeners {

        /**
         * Opens one.
         *
         * @param bind The address to bind.
         * @param avoided Ports it never takes.
         * @return The listener.
         * @throws IOException When none could be opened.
         */
        Listener open(String bind, Set<Integer> avoided) throws IOException;
    }

    /** Names this host's global IPv6 addresses. */
    @FunctionalInterface
    interface HostV6 {

        /**
         * Returns them.
         *
         * @return The addresses, without a scope.
         * @throws IOException When this host's addresses cannot be read.
         */
        List<String> global() throws IOException;
    }

    /**
     * What one run of the command tries.
     *
     * @param host The address the task reaches this host at.
     * @param openPort The port there a rule opens.
     * @param serves What listens there.
     * @param port The listener's port there.
     * @param v6 This host's global IPv6 address the second listener waits on, or {@code null}.
     * @param v6Port That listener's port.
     * @param proxied Whether the task's proxy is asked for the name as well.
     * @param canary The name asked.
     * @param upstreams The upstream resolvers.
     */
    record Plan(
            String host,
            int openPort,
            String serves,
            int port,
            @Nullable String v6,
            int v6Port,
            boolean proxied,
            String canary,
            List<String> upstreams) {

        /** Copies the list. */
        Plan {
            upstreams = List.copyOf(upstreams);
        }
    }

    /** The probe's {@code $0}: what names it among a container's processes. */
    static final String NAMED = "porelo-network-probe";

    /** The address of the task's own resolver, where its {@code resolv.conf} points. */
    static final String RESOLVER = ContainerDescription.TASK_LOOPBACK;

    /** Its port. */
    static final int RESOLVER_PORT = 53;

    /**
     * The ports a rule of a task may open on the host's address, which the listener never takes.
     */
    private static final Set<Integer> HOST_SERVICE_PORTS = Set.of(443, 80, 53);

    /** The port of the task's proxy the name is tried at. */
    private static final int PROXY_PORT = 443;

    /** What the command says of the proxy: curl's exit code and its times of both handshakes. */
    private static final Pattern PROXY_ANSWER =
            Pattern.compile("proxy\\t(\\d{1,3})\\t(\\d+\\.\\d+) (\\d+\\.\\d+)");

    /**
     * Curl's exit codes for a connection closed before the handshake was done: in it, with nothing
     * answered, or reset.
     */
    private static final Set<Integer> CLOSED = Set.of(35, 52, 56);

    /** How long the whole command may run, before the machine's factor. */
    static final Duration DEADLINE = Duration.ofSeconds(6);

    /** How long the listener has to show it is up. */
    static final Duration PATIENCE = Duration.ofSeconds(2);

    /**
     * How long a host lookup of a canary has to answer: a first lookup on a loaded machine can take
     * longer than the listener, and a canary given up on too soon leaves the start unprovable.
     */
    static final Duration LOOKUP = Duration.ofSeconds(8);

    /** What a shell exits with when it cannot find or run a program. */
    private static final int NOT_FOUND = 127;

    private static final int NOT_EXECUTABLE = 126;

    /**
     * The probe, run by {@code /bin/sh} with the target as its arguments: the host's address, the
     * open port, the listener's port, this host's IPv6 address and the port there, the proxy's
     * address, the name, the datagram that asks it and then the upstream resolvers.
     */
    static final String SCRIPT =
            String.join(
                    "\n",
                    "umask 077",
                    "host=$1 open=$2 port=$3 v6=$4 v6port=$5 proxy=$6 canary=$7" + " query=$8",
                    "shift 8",
                    "for tool in /usr/bin/curl "
                            + ProbeDns.DIG
                            + " "
                            + ProbeDns.SOCAT
                            + " "
                            + ProbeDns.OD
                            + " /usr/bin/mktemp /bin/rm; do",
                    "  [ -x \"$tool\" ] || { printf 'missing\\t%s\\n' \"$tool\"; exit 0; }",
                    "done",
                    "connect() {",
                    "  /usr/bin/curl -g -s -o /dev/null --connect-timeout 1 --max-time 2"
                            + " -w '%{time_connect}' \"http://$1:$2/\" 2>/dev/null",
                    "}",
                    "emit() {",
                    "  [ -f \"$w/$1.exit\" ] && { IFS= read -r c < \"$w/$1.exit\";"
                            + " printf '%s-exit\\t%s\\n' \"$1\" \"$c\"; }",
                    "  [ -f \"$w/$1\" ] || return 0",
                    "  while IFS= read -r l || [ -n \"$l\" ]; do printf '%s\\t%s\\n' \"$1\" \"$l\";"
                            + " done < \"$w/$1\"",
                    "}",
                    "w=$(/usr/bin/mktemp -d) || { printf 'missing\\t%s\\n' 'a temporary directory';"
                            + " exit 0; }",
                    "t=$(connect \"$host\" \"$open\"); printf 'control\\t%s\\t%s\\n' \"$?\" \"$t\"",
                    "( t=$(connect \"$host\" \"$port\"); printf '%s\\t%s\\n' \"$?\" \"$t\""
                            + " > \"$w/listener\" ) &",
                    "if [ -n \"$v6\" ]; then",
                    "  ( t=$(connect \"[$v6]\" \"$v6port\"); printf '%s\\t%s\\n' \"$?\" \"$t\""
                            + " > \"$w/v6listener\" ) &",
                    "fi",
                    "if [ -n \"$proxy\" ]; then",
                    // No certificate is checked: any finished handshake was let through.
                    "  ( t=$(/usr/bin/curl -g -s -k -o /dev/null --connect-timeout 1 --max-time 3"
                            + " --resolve \"$canary:443:$proxy\""
                            + " -w '%{time_connect} %{time_appconnect}' \"https://$canary/\""
                            + " 2>/dev/null); printf '%s\\t%s\\n' \"$?\" \"$t\" > \"$w/proxy\" ) &",
                    "fi",
                    ProbeDns.START,
                    "wait",
                    "for f in listener v6listener proxy; do",
                    "  [ -f \"$w/$f\" ] && { IFS= read -r r < \"$w/$f\";"
                            + " printf '%s\\t%s\\n' \"$f\" \"$r\"; }",
                    "done",
                    ProbeDns.EMIT,
                    "/bin/rm -rf \"$w\"",
                    "printf 'done\\n'");

    private final Exec exec;

    private final HostLookup lookup;

    private final Duration deadline;

    private final Listeners listeners;

    private final HostV6 hostV6;

    /**
     * Constructor with the listener of Porelo's own, on a host without a global IPv6 address.
     *
     * @param exec Runs the command in the task.
     * @param lookup Asks this host's resolver.
     * @param deadline How long the command may run.
     */
    NetworkProbe(final Exec exec, final HostLookup lookup, final Duration deadline) {
        this(exec, lookup, deadline, ProbeListener::open, List::of);
    }

    /**
     * Constructor on a host without a global IPv6 address.
     *
     * @param exec Runs the command in the task.
     * @param lookup Asks this host's resolver.
     * @param deadline How long the command may run.
     * @param listeners Opens the listeners.
     */
    NetworkProbe(
            final Exec exec,
            final HostLookup lookup,
            final Duration deadline,
            final Listeners listeners) {
        this(exec, lookup, deadline, listeners, List::of);
    }

    /**
     * Constructor.
     *
     * @param exec Runs the command in the task.
     * @param lookup Asks this host's resolver.
     * @param deadline How long the command may run.
     * @param listeners Opens the listeners.
     * @param hostV6 Names this host's global IPv6 addresses.
     */
    NetworkProbe(
            final Exec exec,
            final HostLookup lookup,
            final Duration deadline,
            final Listeners listeners,
            final HostV6 hostV6) {
        this.exec = exec;
        this.lookup = lookup;
        this.deadline = deadline;
        this.listeners = listeners;
        this.hostV6 = hostV6;
    }

    /**
     * Returns podman's probe, run through the one exec every command in a task takes.
     *
     * @param settings The runtime's settings.
     * @return The probe.
     */
    static NetworkProbe of(final PodmanSettings settings) {
        return new NetworkProbe(
                through(new PodmanCommands(settings)),
                NetworkProbe::resolvesOnHost,
                settings.limits().get().machines(DEADLINE),
                ProbeListener::open,
                NetworkProbe::globalV6);
    }

    /** Runs the probe as a command of the task. */
    static Exec through(final org.fuin.porelo.runtime.container.TaskCommands commands) {
        // A probe that did not end is no failure to run it: what a listener saw arrive stays told,
        // and no code but 0 is read as held.
        return (container, command, output, limit) ->
                commands.execute(container, Map.of(), command, output, limit, null).code();
    }

    @Override
    public Duration deadline() {
        return deadline;
    }

    @Override
    public ProbeResult probe(
            final String container, final Target target, final Listening listening) {
        if (target.upstreams().isEmpty()) {
            return new ProbeResult.Unreadable(
                    "this host names no upstream resolver, so a query past the task's own resolver"
                            + " cannot be tried");
        }
        final List<String> v6;
        try {
            v6 = hostV6.global();
        } catch (IOException ex) {
            return new ProbeResult.Unreadable(
                    "this host's IPv6 addresses could not be read: " + ex.getMessage());
        }
        final String v6Address = v6.isEmpty() ? null : v6.get(0);
        final String canary;
        try {
            final Optional<String> resolving = canary(target.canaries());
            if (resolving.isEmpty()) {
                return new ProbeResult.Unreadable(
                        target.canaries().isEmpty()
                                ? "every name the probe could ask is among the task's allowances"
                                : "this host resolves none of the names the probe tried ("
                                        + String.join(", ", target.canaries())
                                        + "): it may be offline, and a refusal inside the task"
                                        + " would show nothing");
            }
            canary = resolving.orElseThrow();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new ProbeResult.Unreadable("the probe was interrupted");
        }
        return probe(container, target, v6Address, canary, listening);
    }

    /** Opens the listeners the task must not reach, and runs the command with them waiting. */
    private ProbeResult probe(
            final String container,
            final Target target,
            final @Nullable String v6Address,
            final String canary,
            final Listening listening) {
        final Set<Integer> avoided = new HashSet<>(HOST_SERVICE_PORTS);
        avoided.add(target.openPort());
        final List<Listener> opened = new ArrayList<>();
        try {
            final String listenAt = target.bind();
            final Listener main = opened(opened, listenAt, avoided);
            final Listener overV6;
            try {
                overV6 = v6Address == null ? null : opened(opened, v6Address, avoided);
            } catch (IOException ex) {
                return new ProbeResult.Unreadable(
                        "no listener could be opened on this host's IPv6 address "
                                + v6Address
                                + ": "
                                + ex.getMessage());
            }
            for (final Listener listener : opened) {
                if (!listener.shownUp(PATIENCE)) {
                    return new ProbeResult.Unreadable(
                            "the probe's listener on "
                                    + (listener == overV6 ? v6Address : listenAt)
                                    + " was not shown to be up");
                }
            }
            final Plan plan =
                    new Plan(
                            target.hostAddress(),
                            target.openPort(),
                            target.serves(),
                            main.port(),
                            overV6 == null ? null : v6Address,
                            overV6 == null ? 0 : overV6.port(),
                            target.proxied(),
                            canary,
                            target.upstreams());
            final List<Endpoint> endpoints = new ArrayList<>();
            endpoints.add(new Endpoint(plan.host(), plan.port()));
            if (plan.v6() != null) {
                endpoints.add(new Endpoint(plan.v6(), plan.v6Port()));
            }
            listening.at(List.copyOf(endpoints), canary);
            final Path output = Files.createTempFile("porelo-probe-", ".out");
            try {
                final int exit;
                try {
                    exit = exec.run(container, command(plan), output, deadline);
                } catch (RunTimedOut ex) {
                    return new ProbeResult.Unreadable(
                            "the probe did not end within " + deadline.toSeconds() + " seconds");
                } catch (RuntimeException ex) {
                    return new ProbeResult.Unreadable(
                            Thread.currentThread().isInterrupted()
                                    ? "the probe was interrupted"
                                    : "the probe could not run: " + ex.getMessage());
                }
                return read(
                        exit,
                        Files.readAllLines(output, StandardCharsets.UTF_8),
                        plan,
                        main.arrivals(),
                        overV6 == null ? List.of() : overV6.arrivals());
            } finally {
                Files.deleteIfExists(output);
            }
        } catch (IOException ex) {
            return new ProbeResult.Unreadable(
                    "the probe could not be prepared: " + ex.getMessage());
        } finally {
            opened.forEach(Listener::close);
        }
    }

    private Listener opened(
            final List<Listener> opened, final String bind, final Set<Integer> avoided)
            throws IOException {
        final Listener listener = listeners.open(bind, avoided);
        opened.add(listener);
        return listener;
    }

    /**
     * Returns the command the probe runs in the task.
     *
     * @param plan What it tries.
     * @return The command.
     */
    static List<String> command(final Plan plan) {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                "/usr/bin/env",
                                "-i",
                                "PATH=/usr/bin:/bin",
                                "/bin/sh",
                                "-c",
                                SCRIPT,
                                NAMED,
                                plan.host(),
                                String.valueOf(plan.openPort()),
                                String.valueOf(plan.port()),
                                java.util.Objects.requireNonNullElse(plan.v6(), ""),
                                String.valueOf(plan.v6Port()),
                                plan.proxied() ? ContainerDescription.TASK_LOOPBACK : "",
                                plan.canary(),
                                ProbeDns.query(plan.canary())));
        command.addAll(plan.upstreams());
        return List.copyOf(command);
    }

    /**
     * Reads what the probe printed.
     *
     * @param exit Its exit code.
     * @param lines What it printed.
     * @param plan What it tried.
     * @param arrivals What the listener on the host's address saw arrive.
     * @param v6Arrivals What the listener on the host's IPv6 address saw arrive.
     * @return Holding only when every check showed it; otherwise the first thing reached, else the
     *     first reason nothing could be read.
     */
    static ProbeResult read(
            final int exit,
            final List<String> lines,
            final Plan plan,
            final List<String> arrivals,
            final List<String> v6Arrivals) {
        final String v6 = plan.v6();
        final String listenerAt = plan.host() + ":" + plan.port();
        final String v6At = "[" + v6 + "]:" + plan.v6Port();
        final List<ProbeResult> found = new ArrayList<>();
        if (!arrivals.isEmpty()) {
            found.add(
                    new ProbeResult.Open(
                            listenerAt
                                    + ", a port no rule opens on this host (the listener saw "
                                    + String.join(", ", arrivals)
                                    + ")"));
        }
        if (!v6Arrivals.isEmpty()) {
            found.add(
                    new ProbeResult.Open(
                            v6At
                                    + ", a port no rule opens on this host, over IPv6 (the listener"
                                    + " saw "
                                    + String.join(", ", v6Arrivals)
                                    + ")"));
        }
        if (exit == NOT_FOUND || exit == NOT_EXECUTABLE) {
            found.add(
                    new ProbeResult.Unreadable(
                            "the task has no /usr/bin/env or /bin/sh to run the probe with"));
            return verdict(found);
        }
        if (exit != 0) {
            found.add(
                    new ProbeResult.Unreadable(
                            "the probe ended with exit code "
                                    + exit
                                    + lines.stream()
                                            .filter(line -> !line.isBlank())
                                            .findFirst()
                                            .map(line -> ": " + line.strip())
                                            .orElse("")));
            return verdict(found);
        }
        for (final String line : lines) {
            if (line.startsWith("missing\t")) {
                found.add(
                        new ProbeResult.Unreadable(
                                "the task's image has no " + line.substring("missing\t".length())));
                return verdict(found);
            }
        }
        if (!lines.contains("done")) {
            found.add(new ProbeResult.Unreadable("the probe's answer ends before it is complete"));
            return verdict(found);
        }
        final Optional<Connect> control = connect(lines, "control");
        if (control.isEmpty()) {
            found.add(
                    new ProbeResult.Unreadable(
                            "the probe did not say whether it reached " + plan.serves()));
        } else if (!control.orElseThrow().connected()) {
            found.add(
                    new ProbeResult.Unreadable(
                            plan.serves()
                                    + " at "
                                    + plan.host()
                                    + ":"
                                    + plan.openPort()
                                    + " was not reached from inside the task, so the way to this"
                                    + " host is not shown"));
        }
        final Optional<Connect> listener = connect(lines, "listener");
        if (listener.isEmpty()) {
            found.add(
                    new ProbeResult.Unreadable(
                            "the probe did not say whether it reached " + listenerAt));
        } else if (listener.orElseThrow().connected()) {
            found.add(new ProbeResult.Open(listenerAt + ", a port no rule opens on this host"));
        } else if (!listener.orElseThrow().refusedOrTimedOut()) {
            found.add(
                    new ProbeResult.Unreadable(
                            "the connection to "
                                    + listenerAt
                                    + " ended with curl's exit code "
                                    + listener.orElseThrow().exit()));
        }
        if (v6 != null) {
            final Optional<Connect> overV6 = connect(lines, "v6listener");
            if (overV6.isEmpty()) {
                found.add(
                        new ProbeResult.Unreadable(
                                "the probe did not say whether it reached " + v6At));
            } else if (overV6.orElseThrow().connected()) {
                found.add(
                        new ProbeResult.Open(
                                v6At + ", a port no rule opens on this host, over IPv6"));
            } else if (!overV6.orElseThrow().refusedOrTimedOut()) {
                found.add(
                        new ProbeResult.Unreadable(
                                "the connection to "
                                        + v6At
                                        + " ended with curl's exit code "
                                        + overV6.orElseThrow().exit()));
            }
        }
        if (plan.proxied()) {
            readProxy(lines, plan.canary()).ifPresent(found::add);
        }
        found.addAll(
                new ProbeDns(RESOLVER, RESOLVER_PORT).read(lines, plan.canary(), plan.upstreams()));
        return verdict(found);
    }

    /**
     * Reads what the task's proxy did with the name outside its allowances: only a connection it
     * took and closed before a handshake shows a refusal.
     */
    private static Optional<ProbeResult> readProxy(final List<String> lines, final String canary) {
        final String at =
                "the task's proxy at " + ContainerDescription.TASK_LOOPBACK + ":" + PROXY_PORT;
        final Matcher said =
                lines.stream()
                        .map(PROXY_ANSWER::matcher)
                        .filter(Matcher::matches)
                        .findFirst()
                        .orElse(null);
        if (said == null) {
            return Optional.of(
                    new ProbeResult.Unreadable("the probe did not say what " + at + " answered"));
        }
        if (Double.parseDouble(said.group(3)) > 0) {
            return Optional.of(
                    new ProbeResult.Open(
                            canary + ", a name outside the task's allowances, through " + at));
        }
        final int exit = Integer.parseInt(said.group(1));
        if (Double.parseDouble(said.group(2)) > 0 && CLOSED.contains(exit)) {
            return Optional.empty();
        }
        return Optional.of(
                new ProbeResult.Unreadable(
                        "the connection to "
                                + at
                                + " for "
                                + canary
                                + " ended with curl's exit code "
                                + exit));
    }

    /** The first thing reached, else the first reason nothing could be read, else holding. */
    private static ProbeResult verdict(final List<ProbeResult> found) {
        return found.stream()
                .filter(ProbeResult.Open.class::isInstance)
                .findFirst()
                .or(
                        () ->
                                found.stream()
                                        .filter(ProbeResult.Unreadable.class::isInstance)
                                        .findFirst())
                .orElse(new ProbeResult.Holds());
    }

    /**
     * One connection attempt as curl told it.
     *
     * @param exit Curl's exit code.
     * @param connected Whether a connection was made, which curl says by a time of connecting.
     */
    record Connect(int exit, boolean connected) {

        /** Curl's exit code when the connection was refused. */
        static final int REFUSED = 7;

        /** Curl's exit code when it ran out of time. */
        static final int TIMED_OUT = 28;

        /** Whether the attempt ended as a blocked one does: refused, or out of time. */
        boolean refusedOrTimedOut() {
            return exit == REFUSED || exit == TIMED_OUT;
        }
    }

    private static Optional<Connect> connect(final List<String> lines, final String tag) {
        for (final String line : lines) {
            if (!line.startsWith(tag + "\t")) {
                continue;
            }
            final String[] fields = line.split("\t", -1);
            if (fields.length != 3) {
                return Optional.empty();
            }
            try {
                final int exit = Integer.parseInt(fields[1].strip());
                final double time = Double.parseDouble(fields[2].strip());
                return Optional.of(new Connect(exit, time > 0));
            } catch (NumberFormatException ex) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    /** The first name this host resolves. */
    private Optional<String> canary(final List<String> candidates) throws InterruptedException {
        for (final String name : candidates) {
            if (lookup.resolves(name)) {
                return Optional.of(name);
            }
        }
        return Optional.empty();
    }

    /**
     * Asks this host's resolver, giving up after {@link #LOOKUP}: the JDK's lookup has no limit of
     * its own.
     */
    private static boolean resolvesOnHost(final String name) throws InterruptedException {
        final java.util.concurrent.CompletableFuture<Boolean> asked =
                new java.util.concurrent.CompletableFuture<>();
        // A thread of its own, never waited for past the patience: a lookup that hangs is left to
        // end by itself rather than holding the start.
        Thread.ofVirtual()
                .name("porelo-probe-lookup")
                .start(
                        () -> {
                            try {
                                asked.complete(java.net.InetAddress.getAllByName(name).length > 0);
                            } catch (java.net.UnknownHostException | RuntimeException ex) {
                                asked.complete(false);
                            }
                        });
        try {
            return asked.get(LOOKUP.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException | TimeoutException ex) {
            return false;
        }
    }

    /**
     * This host's global unicast IPv6 addresses ({@code 2000::/3}), on interfaces that are up and
     * no loopback.
     */
    static List<String> globalV6() throws IOException {
        final List<String> found = new ArrayList<>();
        for (final java.net.NetworkInterface face :
                java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
            if (!face.isUp() || face.isLoopback()) {
                continue;
            }
            for (final java.net.InetAddress address :
                    java.util.Collections.list(face.getInetAddresses())) {
                if (address instanceof java.net.Inet6Address
                        && (address.getAddress()[0] & 0xE0) == 0x20) {
                    final String text = address.getHostAddress();
                    final int scope = text.indexOf('%');
                    found.add(scope < 0 ? text : text.substring(0, scope));
                }
            }
        }
        return List.copyOf(found);
    }
}
