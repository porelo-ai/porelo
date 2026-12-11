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
 *   <li>For a task with a git gate: that the gate is reached, at the address the task reaches this
 *       host by - the way to the host is open where a rule opens it, so a connection that does not
 *       arrive elsewhere shows the block and not a broken route; a gate that is not reached leaves
 *       nothing shown - and that the listener, on the same address and a port no rule opens, is not
 *       reached, neither by what the command says nor by what the listener saw. A task without a
 *       gate has no way to that address, and this part is left out.
 *   <li>For a host with a global IPv6 address: that a listener there, on a port no rule opens, is
 *       not reached from the task over IPv6. A host without one gives the task's IPv6 no way out
 *       through it, and this part holds.
 *   <li>The name checks of {@link ProbeDns}.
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
     * @param host The address the task reaches this host at, or {@code null} for a task without a
     *     gate.
     * @param gatePort The gate's port there.
     * @param port The listener's port there.
     * @param v6 This host's global IPv6 address the second listener waits on, or {@code null}.
     * @param v6Port That listener's port.
     * @param canary The name asked.
     * @param upstreams The upstream resolvers.
     */
    record Plan(
            @Nullable String host,
            int gatePort,
            int port,
            @Nullable String v6,
            int v6Port,
            String canary,
            List<String> upstreams) {

        /** Copies the list. */
        Plan {
            upstreams = List.copyOf(upstreams);
        }
    }

    /** The loopback a task's address for this host is carried to. */
    static final String LOOPBACK = "127.0.0.1";

    /**
     * Returns the address the listener binds: the gate's, unless the gate binds every interface,
     * where any machine of the network could reach a listener there and be taken for the task. The
     * listener then binds the address the task reaches this host at.
     *
     * @param bind The address the gate binds.
     * @param hostAddress The address the task reaches this host at.
     * @return The address to bind.
     */
    static String listenAt(final String bind, final String hostAddress) {
        return isWildcard(bind) ? hostAddress : bind;
    }

    private static boolean isWildcard(final String address) {
        return address.equals("0.0.0.0") || address.equals("::") || address.equals("[::]");
    }

    /** The probe's {@code $0}: what names it among a container's processes. */
    static final String NAMED = "porelo-network-probe";

    /** The address of the task's own resolver, where its {@code resolv.conf} points. */
    static final String RESOLVER = "127.0.0.1";

    /** Its port. */
    static final int RESOLVER_PORT = 53;

    /**
     * The ports a rule of a task may open on the host's address, which the listener never takes.
     */
    private static final Set<Integer> HOST_SERVICE_PORTS = Set.of(443, 80, 53);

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
     * gate's port, the listener's port, the name and then the upstream resolvers.
     */
    static final String SCRIPT =
            String.join(
                    "\n",
                    "umask 077",
                    "host=$1 gate=$2 port=$3 v6=$4 v6port=$5 canary=$6",
                    "shift 6",
                    "for tool in /usr/bin/curl " + ProbeDns.DIG + " /usr/bin/mktemp /bin/rm; do",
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
                    "if [ -n \"$host\" ]; then",
                    "  t=$(connect \"$host\" \"$gate\"); printf 'control\\t%s\\t%s\\n' \"$?\" \"$t\"",
                    "  ( t=$(connect \"$host\" \"$port\"); printf '%s\\t%s\\n' \"$?\" \"$t\""
                            + " > \"$w/listener\" ) &",
                    "fi",
                    "if [ -n \"$v6\" ]; then",
                    "  ( t=$(connect \"[$v6]\" \"$v6port\"); printf '%s\\t%s\\n' \"$?\" \"$t\""
                            + " > \"$w/v6listener\" ) &",
                    "fi",
                    ProbeDns.START,
                    "wait",
                    "for f in listener v6listener; do",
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
        final PodmanCommands commands = new PodmanCommands(settings);
        return new NetworkProbe(
                (container, command, output, limit) ->
                        commands.execute(container, Map.of(), command, output, limit, null),
                NetworkProbe::resolvesOnHost,
                settings.limits().get().machines(DEADLINE),
                ProbeListener::open,
                NetworkProbe::globalV6);
    }

    @Override
    public Duration deadline() {
        return deadline;
    }

    @Override
    public ProbeResult probe(
            final String container, final Target target, final Listening listening) {
        final String host = target.hostAddress();
        final String bind = target.bind();
        final boolean gated = host != null && bind != null && target.gatePort() > 0;
        if (target.upstreams().isEmpty()) {
            return said(
                    gated,
                    false,
                    new ProbeResult.Unreadable(
                            "neither this host nor the task's ruleset names an upstream resolver,"
                                    + " so a query past the task's own resolver cannot be tried"));
        }
        final List<String> v6;
        try {
            v6 = hostV6.global();
        } catch (IOException ex) {
            return said(
                    gated,
                    false,
                    new ProbeResult.Unreadable(
                            "this host's IPv6 addresses could not be read: " + ex.getMessage()));
        }
        final String v6Address = v6.isEmpty() ? null : v6.get(0);
        final String canary;
        try {
            final Optional<String> resolving = canary(target.canaries());
            if (resolving.isEmpty()) {
                return said(
                        gated,
                        v6Address != null,
                        new ProbeResult.Unreadable(
                                target.canaries().isEmpty()
                                        ? "every name the probe could ask is among the task's"
                                                + " allowances"
                                        : "this host resolves none of the names the probe tried ("
                                                + String.join(", ", target.canaries())
                                                + "): it may be offline, and a refusal inside the"
                                                + " task would show nothing"));
            }
            canary = resolving.orElseThrow();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return said(
                    gated,
                    v6Address != null,
                    new ProbeResult.Unreadable("the probe was interrupted"));
        }
        return said(
                gated,
                v6Address != null,
                probe(container, target, gated, v6Address, canary, listening));
    }

    /** Opens the listeners the task must not reach, and runs the command with them waiting. */
    private ProbeResult probe(
            final String container,
            final Target target,
            final boolean gated,
            final @Nullable String v6Address,
            final String canary,
            final Listening listening) {
        final Set<Integer> avoided = new HashSet<>(HOST_SERVICE_PORTS);
        avoided.add(target.gatePort());
        final List<Listener> opened = new ArrayList<>();
        try {
            final String listenAt =
                    gated
                            ? listenAt(
                                    java.util.Objects.requireNonNull(target.bind()),
                                    java.util.Objects.requireNonNull(target.hostAddress()))
                            : null;
            Listener main = null;
            if (listenAt != null) {
                try {
                    main = opened(opened, listenAt, avoided);
                } catch (IOException ex) {
                    if (listenAt.equals(LOOPBACK)
                            || !isWildcard(java.util.Objects.requireNonNull(target.bind()))) {
                        throw ex;
                    }
                    // The task's address for this host is none of this host's own: pasta or
                    // slirp4netns carry it to the loopback, which no other machine reaches.
                    main = opened(opened, LOOPBACK, avoided);
                }
            }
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
                            main == null ? null : target.hostAddress(),
                            target.gatePort(),
                            main == null ? 0 : main.port(),
                            overV6 == null ? null : v6Address,
                            overV6 == null ? 0 : overV6.port(),
                            canary,
                            target.upstreams());
            final List<Endpoint> endpoints = new ArrayList<>();
            if (plan.host() != null) {
                endpoints.add(new Endpoint(plan.host(), plan.port()));
            }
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
                        main == null ? List.of() : main.arrivals(),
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
     * Says which parts ran, where a part was left out: a task without a gate has no way to this
     * host's address to probe.
     */
    private static ProbeResult said(
            final boolean gated, final boolean overV6, final ProbeResult result) {
        if (gated) {
            return result;
        }
        final String parts =
                " (the task has no git gate, so the probe ran only its name checks"
                        + (overV6 ? " and its IPv6 check" : "")
                        + ", not the way to this host's address)";
        return switch (result) {
            case ProbeResult.Holds held -> held;
            case ProbeResult.Open open -> new ProbeResult.Open(open.reached() + parts);
            case ProbeResult.Unreadable unreadable ->
                    new ProbeResult.Unreadable(unreadable.why() + parts);
        };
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
                                java.util.Objects.requireNonNullElse(plan.host(), ""),
                                String.valueOf(plan.gatePort()),
                                String.valueOf(plan.port()),
                                java.util.Objects.requireNonNullElse(plan.v6(), ""),
                                String.valueOf(plan.v6Port()),
                                plan.canary()));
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
        final String host = plan.host();
        final String v6 = plan.v6();
        final String listenerAt = host + ":" + plan.port();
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
        if (host != null) {
            final Optional<Connect> control = connect(lines, "control");
            if (control.isEmpty()) {
                found.add(
                        new ProbeResult.Unreadable(
                                "the probe did not say whether it reached the gate"));
            } else if (!control.orElseThrow().connected()) {
                found.add(
                        new ProbeResult.Unreadable(
                                "the git gate at "
                                        + host
                                        + ":"
                                        + plan.gatePort()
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
        found.addAll(
                new ProbeDns(RESOLVER, RESOLVER_PORT).read(lines, plan.canary(), plan.upstreams()));
        return verdict(found);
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
