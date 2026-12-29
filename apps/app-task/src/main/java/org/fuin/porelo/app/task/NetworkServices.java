package org.fuin.porelo.app.task;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.HelperScope;
import org.fuin.porelo.core.process.SocketPeer;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.runtime.ContainerDescription;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.Containerfile;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.shield.Destination;
import org.fuin.porelo.shield.HostEndpoint;
import org.fuin.porelo.supervisor.HeldPorts;
import org.fuin.porelo.supervisor.HostName;
import org.fuin.porelo.supervisor.NameResolver;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.HelperPid;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * What a task's names and web connections go through: one program on this host, the task's resolver
 * and proxy, and a forwarder inside the task that carries port 53, 80 and 443 to it.
 *
 * <p>All ports of a task are chosen together, its gate's and its credential broker's with them, and
 * held before any other helper starts: no two tasks of the account ever get the same, and none that
 * another task is recorded with, whose firewall opens it once it comes back. The program comes
 * next, since the firewall's rules name its ports. The forwarder comes once the container runs and
 * before anything of the agent's user does, which could otherwise bind a port in its place. A task
 * of class offline has the resolver alone, which knows its declared host services.
 *
 * <p>Whatever does not come up is ended again before it is said.
 */
public final class NetworkServices {

    /** The helper's name, which is also its pid and log file name. */
    static final String HELPER = "egress";

    /** What holds the task's ports, by its name in the task's record. */
    static final String KEEPER = "ports";

    private static final String TCP = "--tcp";

    /** Where the program listens, and the only place it does. */
    private static final String LOOPBACK = "127.0.0.1";

    /** How often other ports are tried when another program took one between choice and use. */
    private static final int TRIES = 5;

    /** What the program ends with when it could not bind a port. */
    private static final int NOT_BOUND = 73;

    /** How long the forwarder has to listen once it was started, before the machine's factor. */
    private static final Duration LISTENING = Duration.ofSeconds(10);

    /**
     * How long one call into the task may take, before the machine's factor. Each has it whole: on
     * a slow machine one call takes seconds, and a time shared by all is gone before the last.
     */
    private static final Duration CALL = Duration.ofSeconds(20);

    private static final Duration LOOK = Duration.ofMillis(50);

    /** How long one side of a connection may go on once the other sent its last, as the proxy. */
    private static final Duration HALF = Duration.ofMinutes(10);

    private static final int DNS = 53;

    private static final int HTTP = 80;

    private static final int HTTPS = 443;

    /** A listening TCP socket's state in {@code /proc/net/tcp}. */
    private static final String LISTENS = "0A";

    private static final String RESOLVER_PORT = "--resolver-port";

    private static final String LOOKUP_PORT = "--lookup-port";

    private static final String HTTP_PORT = "--http-port";

    private static final String HTTPS_PORT = "--https-port";

    private static final String ALLOW = "--allow";

    private static final String HOST_SERVICE = "--host-service";

    /** What the package repository broker is called where one of its ports is named. */
    private static final String REPOSITORIES = "package repository broker";

    /** What the server for a build's containers is called where its port is named. */
    private static final String CONTAINERS = "container server";

    /** The task's network services did not come up, so it must not run. */
    public static final class Down extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Down(final String why) {
            super(why);
        }
    }

    /**
     * A task's ports on this host's loopback.
     *
     * @param resolver For what the task asks as standard DNS over TCP.
     * @param lookup For each lookup it asks as a datagram, carried over a connection of its own.
     * @param http For what the task sends to port 80, or zero for a task without a proxy.
     * @param https For what the task sends to port 443, or zero as well.
     * @param gate The git gate's, or zero for a task without one.
     * @param broker The credential broker's, or zero where nothing is brokered.
     * @param repositories The package repository broker's, or zero where it serves none.
     * @param containers The one that starts a build's containers, or zero where the project names
     *     no image for them.
     */
    public record Ports(
            int resolver,
            int lookup,
            int http,
            int https,
            int gate,
            int broker,
            int repositories,
            int containers) {

        /**
         * The program's own ports, without a gate's or a broker's.
         *
         * @param resolver For what the task asks as standard DNS over TCP.
         * @param lookup For each lookup it asks as a datagram.
         * @param http For what the task sends to port 80, or zero.
         * @param https For what the task sends to port 443, or zero.
         */
        public Ports(final int resolver, final int lookup, final int http, final int https) {
            this(resolver, lookup, http, https, 0, 0, 0, 0);
        }

        /** Each port by what it serves, as a refusal names it. */
        private Map<String, Integer> named() {
            final Map<String, Integer> named = new LinkedHashMap<>();
            named.put("resolver", resolver);
            named.put("lookup listener", lookup);
            if (http > 0) {
                named.put("http proxy", http);
            }
            if (https > 0) {
                named.put("https proxy", https);
            }
            if (gate > 0) {
                named.put("git gate", gate);
            }
            if (broker > 0) {
                named.put("credential broker", broker);
            }
            if (repositories > 0) {
                named.put(REPOSITORIES, repositories);
            }
            if (containers > 0) {
                named.put(CONTAINERS, containers);
            }
            return named;
        }
    }

    /**
     * Which names a task reaches. An address among them is left out: neither the resolver nor the
     * proxy is asked for one, and the firewall opens a bare address only once a person allowed it.
     *
     * @param securityClass The class; offline reaches the host services alone.
     * @param allowed Names it may reach, each with every name under it.
     * @param refused Names refused whatever allows them.
     * @param hostServices Declared services of this host.
     */
    public record Names(
            SecurityClass securityClass,
            List<String> allowed,
            List<String> refused,
            List<String> hostServices) {

        /** Copies the names of each list. */
        public Names {
            allowed = named(allowed);
            refused = named(refused);
            hostServices = named(hostServices);
        }

        private static List<String> named(final List<String> entries) {
            return entries.stream().filter(Names::isName).toList();
        }

        /** Whether the program takes an entry: one it does not take ends it at its start. */
        private static boolean isName(final String entry) {
            return HostName.plain(entry) != null;
        }
    }

    /**
     * Chooses ports nothing on this host's loopback has, and that the kernel gives to no program by
     * itself.
     */
    @FunctionalInterface
    interface PortChoice {

        /**
         * Chooses them.
         *
         * @param count How many.
         * @param leftOut Ports never to choose.
         * @return Them, each another one.
         * @throws IOException When not enough could be found.
         */
        List<Integer> choose(int count, Set<Integer> leftOut) throws IOException;
    }

    /** The account's other tasks, whose ports a task never gets. */
    interface OtherTasks {

        /**
         * Returns the lock every choice of ports and every return of a task is made under.
         *
         * @return The lock file.
         */
        Path lock();

        /**
         * Returns the ports other tasks are recorded with, running or stopped.
         *
         * @param container The task that asks.
         * @return Them.
         * @throws IOException When the tasks cannot be listed.
         */
        Set<Integer> recorded(String container) throws IOException;
    }

    /**
     * What it works through.
     *
     * @param states The state directory of each container.
     * @param others The account's other tasks.
     * @param choice Chooses the ports.
     * @param starter Starts the program.
     * @param recorder Records it, so a resume starts the same.
     * @param commands Runs commands in the task.
     * @param limits The account's factors.
     * @param secrets What must not be said of a program's log: the values of an open vault.
     */
    record Parts(
            Function<String, Path> states,
            OtherTasks others,
            PortChoice choice,
            HelperStarts.Starter starter,
            CredentialWiring.Recorder recorder,
            Supplier<TaskCommands> commands,
            Supplier<LimitFactors> limits,
            Supplier<List<String>> secrets) {}

    private final Parts parts;

    /**
     * Constructor.
     *
     * @param parts What it works through.
     */
    NetworkServices(final Parts parts) {
        this.parts = parts;
    }

    /**
     * Returns the network services of a start.
     *
     * @param context The machine.
     * @param recorder Records the program.
     * @param starter Starts it.
     * @return Them.
     */
    static NetworkServices of(
            final PoreloContext context,
            final CredentialWiring.Recorder recorder,
            final HelperStarts.Starter starter) {
        return new NetworkServices(
                new Parts(
                        context.paths().tasks()::containerState,
                        new TaskPorts(context),
                        NetworkServices::free,
                        starter,
                        recorder,
                        context::commands,
                        context::limits,
                        () -> CredentialWiring.openVaultValues(context)));
    }

    /**
     * Returns the network services of a container nobody resumes, whose helpers are ended by the
     * pid files in its state.
     *
     * @param context The machine.
     * @return Them.
     */
    public static NetworkServices unrecorded(final PoreloContext context) {
        return of(context, (name, command, environment, phase) -> {}, ProcessBuilder::start);
    }

    /** What holds a task's ports, and which they are. */
    private record Kept(Process keeper, Ports ports) {}

    /**
     * Has a task's ports held and starts the program on them, for a container that no launch wires.
     *
     * @param container The task.
     * @param names What it reaches.
     * @param gate The port what stands in for its gate listens on, or zero for none.
     * @return The ports.
     * @throws Down When it did not come up; nothing of it runs then.
     */
    public Ports start(final String container, final Names names, final int gate) {
        final Kept kept =
                held(
                        container,
                        proxied(names.securityClass()),
                        new Wanted(false, false, false, false),
                        gate);
        boolean served = false;
        try {
            serve(container, names, kept.ports());
            served = true;
            return kept.ports();
        } finally {
            if (!served) {
                end(kept.keeper(), parts.limits().get());
            }
        }
    }

    /**
     * Chooses all ports of a task and has them held, before any other helper of it starts: from
     * here to the task's end no other account's program takes one, whatever becomes of the program
     * that serves it, and no other task of this account is given one.
     *
     * @param container The task.
     * @param securityClass Its class; offline has no proxy.
     * @param wanted What else of this host it is given a port for.
     * @return Them.
     * @throws Down When they could not be held; nothing holds one then.
     */
    Ports hold(final String container, final SecurityClass securityClass, final Wanted wanted) {
        return held(container, proxied(securityClass), wanted, 0).ports();
    }

    /**
     * What of this host a task is given a port for beside its resolver and its proxy.
     *
     * @param gate Whether it has a git gate.
     * @param broker Whether anything is brokered for it.
     * @param repositories Whether it reads a package repository through its broker.
     * @param containers Whether its builds may start containers.
     */
    record Wanted(boolean gate, boolean broker, boolean repositories, boolean containers) {

        private int count() {
            return (gate ? 1 : 0)
                    + (broker ? 1 : 0)
                    + (repositories ? 1 : 0)
                    + (containers ? 1 : 0);
        }
    }

    private Kept held(
            final String container, final boolean web, final Wanted wanted, final int standIn) {
        try {
            Directories.create(parts.states().apply(container));
            return FileLocks.holding(
                    parts.others().lock(), () -> kept(container, web, wanted, standIn));
        } catch (IOException ex) {
            throw new Down("the task's ports on this host could not be held: " + ex.getMessage());
        }
    }

    private Kept kept(
            final String container, final boolean web, final Wanted wanted, final int standIn)
            throws IOException {
        final Path state = parts.states().apply(container);
        final LimitFactors limits = parts.limits().get();
        final Set<Integer> leftOut = new HashSet<>(parts.others().recorded(container));
        if (standIn > 0) {
            leftOut.add(standIn);
        }
        final int count = 2 + (web ? 2 : 0) + wanted.count();
        for (int attempt = 1; ; attempt++) {
            final Iterator<Integer> free = parts.choice().choose(count, leftOut).iterator();
            final Ports ports =
                    new Ports(
                            free.next(),
                            free.next(),
                            web ? free.next() : 0,
                            web ? free.next() : 0,
                            wanted.gate() ? free.next() : standIn,
                            wanted.broker() ? free.next() : 0,
                            wanted.repositories() ? free.next() : 0,
                            wanted.containers() ? free.next() : 0);
            final List<String> holding = holding(state, ports);
            final Process keeper = begin(container, KEEPER, holding, state);
            boolean recorded = false;
            try {
                final HelperWait wait = new HelperWait(keeper, limits);
                if (wait.recorded(state.resolve(KEEPER + ".pid"))) {
                    // Under the lock still: the next choice reads it.
                    parts.recorder().record(KEEPER, holding, Map.of(), TaskHelpers.BEFORE);
                    recorded = true;
                    return new Kept(keeper, ports);
                }
                // Asked before it is ended: ended here, its exit code would say nothing.
                if (keeper.isAlive() || keeper.exitValue() != NOT_BOUND || attempt == TRIES) {
                    throw new Down(
                            HelperLogEnd.after(
                                    wait.failed("the task's ports on this host could not be held"),
                                    state.resolve(KEEPER + ".log"),
                                    parts.secrets().get()));
                }
            } finally {
                if (!recorded) {
                    end(keeper, limits);
                }
            }
        }
    }

    /**
     * Starts the program on ports that are held, before the container is made, and records it for a
     * resume.
     *
     * @param container The task.
     * @param names What it reaches.
     * @param ports The ports held for it.
     * @throws Down When it did not come up; it is ended then, and what holds the ports is not.
     */
    void serve(final String container, final Names names, final Ports ports) {
        final Path state = parts.states().apply(container);
        final LimitFactors limits = parts.limits().get();
        final List<String> command = command(state, names, ports);
        try {
            final Process begun = begin(container, HELPER, command, state);
            final HelperWait wait = new HelperWait(begun, limits);
            if (!wait.recorded(state.resolve(HELPER + ".pid"))) {
                final String failed = wait.failed("the task's resolver and proxy did not come up");
                end(begun, limits);
                throw new Down(
                        HelperLogEnd.after(
                                failed, state.resolve(HELPER + ".log"), parts.secrets().get()));
            }
        } catch (IOException ex) {
            throw new Down("the task's resolver and proxy could not start: " + ex.getMessage());
        }
        parts.recorder().record(HELPER, command, Map.of(), TaskHelpers.BEFORE);
    }

    private Process begin(
            final String container,
            final String helper,
            final List<String> command,
            final Path state)
            throws IOException {
        final ProcessBuilder builder =
                new ProcessBuilder(HelperScope.command(container, helper, command))
                        .redirectErrorStream(true)
                        .redirectOutput(RunLog.into(state.resolve(helper + ".log")));
        return parts.starter().start(HelperStarts.traced(helper, builder));
    }

    private static void end(final Process begun, final LimitFactors limits) {
        HelperPid.end(begun.toHandle(), limits.machines(GateWiring.HELPER_GRACE), limits);
    }

    /** The command line of what holds a task's ports, which a resume starts again as it is. */
    static List<String> holding(final Path state, final Ports ports) {
        final List<Integer> held = List.copyOf(ports.named().values());
        return List.of(
                PoreloBinary.path(),
                "shield",
                "hold",
                "--pid-file",
                state.resolve(KEEPER + ".pid").toString(),
                TCP,
                String.join(",", held.stream().map(String::valueOf).toList()));
    }

    /**
     * What holds a task's ports.
     *
     * @param command Its command line.
     * @param ports The ports it holds.
     */
    record Keeper(List<String> command, List<Integer> ports) {}

    /**
     * Reads what holds a task's ports from what its start recorded.
     *
     * @param helpers The recorded helpers.
     * @return It, or empty when none is recorded that names its ports.
     */
    static Optional<Keeper> keeper(final List<TaskHelpers.Helper> helpers) {
        return helpers.stream()
                .filter(helper -> KEEPER.equals(helper.name()))
                .map(TaskHelpers.Helper::command)
                .map(command -> new Keeper(command, ports(command)))
                .filter(keeper -> !keeper.ports().isEmpty())
                .findFirst();
    }

    private static List<Integer> ports(final List<String> command) {
        final int at = command.indexOf(TCP);
        if (at < 0 || at + 1 >= command.size()) {
            return List.of();
        }
        try {
            return java.util.Arrays.stream(command.get(at + 1).split(","))
                    .map(Integer::valueOf)
                    .toList();
        } catch (NumberFormatException ex) {
            return List.of();
        }
    }

    /** The program's command line, which a resume starts again as it is. */
    static List<String> command(final Path state, final Names names, final Ports ports) {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                PoreloBinary.path(),
                                "shield",
                                "serve",
                                "--state",
                                state.toString(),
                                "--pid-file",
                                state.resolve(HELPER + ".pid").toString(),
                                RESOLVER_PORT,
                                String.valueOf(ports.resolver()),
                                LOOKUP_PORT,
                                String.valueOf(ports.lookup()),
                                "--answer",
                                ContainerDescription.TASK_LOOPBACK,
                                "--host-address",
                                ContainerDescription.HOST_LOOPBACK));
        if (proxied(names.securityClass())) {
            command.addAll(
                    List.of(
                            HTTP_PORT,
                            String.valueOf(ports.http()),
                            HTTPS_PORT,
                            String.valueOf(ports.https())));
            add(command, ALLOW, names.allowed());
        }
        add(command, "--refuse", names.refused());
        add(command, HOST_SERVICE, names.hostServices());
        return List.copyOf(command);
    }

    private static void add(
            final List<String> command, final String option, final List<String> names) {
        if (!names.isEmpty()) {
            command.add(option);
            command.add(String.join(",", names));
        }
    }

    /**
     * Says whether a task of a class has a proxy: one that reaches nothing outside this host has
     * none.
     *
     * @param securityClass The class.
     * @return Whether it has one.
     */
    public static boolean proxied(final SecurityClass securityClass) {
        return securityClass != SecurityClass.OFFLINE;
    }

    /**
     * Returns where the task reaches the program, for its firewall's rules.
     *
     * @param ports The program's ports.
     * @param securityClass The task's class.
     * @return The endpoints: the resolver's two, and the proxy's where the class has one.
     */
    public static List<HostEndpoint> endpoints(
            final Ports ports, final SecurityClass securityClass) {
        final List<HostEndpoint> endpoints = new ArrayList<>();
        endpoints.add(endpoint("resolver", ports.resolver()));
        endpoints.add(endpoint("lookup listener", ports.lookup()));
        if (proxied(securityClass)) {
            endpoints.add(endpoint("http proxy", ports.http()));
            endpoints.add(endpoint("https proxy", ports.https()));
        }
        if (ports.containers() > 0) {
            endpoints.add(endpoint(CONTAINERS, ports.containers()));
        }
        return List.copyOf(endpoints);
    }

    private static HostEndpoint endpoint(final String name, final int port) {
        return new HostEndpoint(
                name, ContainerDescription.HOST_LOOPBACK, port, Destination.Protocol.TCP);
    }

    /**
     * Starts the forwarder in the running task as its root, before anything of the agent's user
     * runs there, and shows that it listens. The programs it runs there are the system's own by a
     * path of this class's: the image's may begin with a folder the agent writes.
     *
     * @param container The task.
     * @param ports The program's ports.
     * @param securityClass The task's class.
     * @throws Down When it could not be shown to listen.
     */
    public void forward(
            final String container, final Ports ports, final SecurityClass securityClass) {
        final LimitFactors limits = parts.limits().get();
        final boolean proxied = proxied(securityClass);
        final TaskCommands commands = parts.commands().get();
        final Duration call = limits.machines(CALL);
        try {
            if (commands.askAsRoot(container, clean("test", "-x", Containerfile.SOCAT), call)
                            .exitCode()
                    != 0) {
                throw new Down(
                        "the task's image has no "
                                + Containerfile.SOCAT
                                + ", which carries its names and web connections to this host;"
                                + " install the package socat in the image");
            }
            if (commands.asRootDetached(
                            container,
                            clean("/bin/sh", "-c", forwarder(ports, proxied, limits)),
                            call)
                    != 0) {
                throw new Down("the task's forwarder could not be started in " + container);
            }
            final long deadline = HelperPid.deadline(limits.machines(LISTENING));
            final Duration look = limits.polling(LOOK);
            while (true) {
                // Asked before the look: the last one begins only once the time is over.
                final boolean last = System.nanoTime() - deadline >= 0;
                final CommandResult sockets =
                        commands.askAsRoot(
                                container, clean("cat", "/proc/net/tcp", "/proc/net/udp"), call);
                final boolean read = sockets.exitCode() == 0;
                final List<String> missing =
                        missing(sockets.standardOutput(), proxied, ports.containers() > 0);
                if (read && missing.isEmpty()) {
                    return;
                }
                if (last) {
                    throw new Down(
                            read
                                    ? "the task's forwarder does not listen on "
                                            + String.join(" and ", missing)
                                            + " in "
                                            + container
                                    : "the task's forwarder was not shown to listen: the sockets"
                                            + " of "
                                            + container
                                            + " could not be read");
                }
                Thread.sleep(look);
            }
        } catch (ContainerException | CommandException ex) {
            throw new Down("the task's forwarder could not be started: " + ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Down("the start of the task's forwarder was interrupted");
        }
    }

    /** A command found and run with nothing of the image's environment. */
    private static List<String> clean(final String... command) {
        final List<String> clean =
                new ArrayList<>(List.of("/usr/bin/env", "-i", "PATH=/usr/bin:/bin"));
        clean.addAll(List.of(command));
        return List.copyOf(clean);
    }

    /**
     * Returns the forwarder's script: one listener for each port, each of which hands every lookup
     * and connection to a process of its own.
     */
    static String forwarder(final Ports ports, final boolean proxied, final LimitFactors limits) {
        final List<String> lines = new ArrayList<>();
        // Over TCP: a datagram is lost where another program of this host has the port pasta sends
        // it from. The question ends with its stream and the answer comes as one write, so it goes
        // back as one datagram; the process waits no longer for it than the resolver takes.
        lines.add(
                Containerfile.SOCAT
                        + " -t "
                        + Math.max(1, NameResolver.limit(limits).toSeconds())
                        + " UDP4-RECVFROM:"
                        + DNS
                        + ",bind="
                        + ContainerDescription.TASK_LOOPBACK
                        + ",fork TCP4:"
                        + ContainerDescription.HOST_LOOPBACK
                        + ":"
                        + ports.lookup()
                        + " &");
        lines.add(tcp(DNS, ports.resolver(), limits));
        if (proxied) {
            lines.add(tcp(HTTP, ports.http(), limits));
            lines.add(tcp(HTTPS, ports.https(), limits));
        }
        if (ports.containers() > 0) {
            // At the address a build looks for a container's own ports, which it reads from here.
            lines.add(
                    ContainerWay.listener(
                                    ContainerService.TASK_PORT,
                                    ContainerWay.CALLS,
                                    ContainerService.TASK_PORT,
                                    ports.containers(),
                                    limits)
                            + " &");
        }
        lines.add("wait");
        return String.join("\n", lines);
    }

    private static String tcp(final int from, final int to, final LimitFactors limits) {
        // Its own half second would cut a download whose request side is closed already.
        return Containerfile.SOCAT
                + " -t "
                + limits.services(HALF).toSeconds()
                + " TCP4-LISTEN:"
                + from
                + ",bind="
                + ContainerDescription.TASK_LOOPBACK
                + ",backlog=256,fork TCP4:"
                + ContainerDescription.HOST_LOOPBACK
                + ":"
                + to
                + " &";
    }

    private static List<String> expected(final boolean proxied, final boolean containers) {
        final List<String> expected = new ArrayList<>(List.of("udp " + DNS, "tcp " + DNS));
        if (proxied) {
            expected.add("tcp " + HTTP);
            expected.add("tcp " + HTTPS);
        }
        if (containers) {
            expected.add(CONTAINERS + " " + ContainerService.TASK_PORT);
        }
        return expected;
    }

    /**
     * Names the ports the task's root does not listen on yet at the task's address.
     *
     * @param sockets What the kernel's socket tables say, {@code tcp} first, then {@code udp}.
     * @param proxied Whether the web ports are expected too.
     * @param containers Whether the port of the container server is expected too.
     * @return Them, none when the forwarder is up.
     */
    static List<String> missing(
            final String sockets, final boolean proxied, final boolean containers) {
        final List<String> missing = expected(proxied, containers);
        boolean udp = false;
        int tables = 0;
        for (final String line : sockets.lines().toList()) {
            final String[] fields = line.strip().split("\\s+");
            if ("sl".equals(fields[0])) {
                // Each table begins with its own heading.
                tables++;
                udp = tables > 1;
                continue;
            }
            if (fields.length < 8 || !"0".equals(fields[7])) {
                continue;
            }
            if (!udp && !LISTENS.equals(fields[3])) {
                continue;
            }
            final String[] local = fields[1].split(":");
            if (local.length == 2 && LOCAL.equalsIgnoreCase(local[0])) {
                missing.remove((udp ? "udp " : "tcp ") + port(local[1]));
            } else if (!udp && local.length == 2 && FIRST_LOCAL.equalsIgnoreCase(local[0])) {
                missing.remove(CONTAINERS + " " + port(local[1]));
            }
        }
        return missing;
    }

    /**
     * Returns whether a program listens on a port of this host's loopback.
     *
     * @param sockets What the kernel's tables of TCP sockets say.
     * @param port The port.
     * @return Whether one does.
     */
    static boolean listensOnHost(final String sockets, final int port) {
        return sockets.lines()
                .map(line -> line.strip().split("\\s+"))
                .filter(fields -> fields.length > 3 && LISTENS.equals(fields[3]))
                .map(fields -> fields[1].split(":"))
                .anyMatch(
                        local ->
                                local.length == 2
                                        && HOST.contains(local[0].toUpperCase(Locale.ROOT))
                                        && port(local[1]) == port);
    }

    /** This host's loopback as the kernel's tables write it, for a socket of either family. */
    private static final Set<String> HOST = Set.of("0100007F", "0000000000000000FFFF00000100007F");

    /** The task's address as the kernel's tables write it: its bytes as one little-endian word. */
    private static final String LOCAL = "0200007F";

    /** The address a build finds its containers at, as the kernel's tables write it. */
    private static final String FIRST_LOCAL = "0100007F";

    private static int port(final String hex) {
        try {
            return Integer.parseInt(hex, 16);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    /**
     * Reads the ports a task's program was started with from what its start recorded.
     *
     * @param helpers The recorded helpers.
     * @return The ports, or empty when none is recorded that names the resolver's two and both or
     *     neither of the proxy's.
     */
    static Optional<Ports> recorded(final List<TaskHelpers.Helper> helpers) {
        return helpers.stream()
                .filter(helper -> HELPER.equals(helper.name()))
                .findFirst()
                .flatMap(
                        helper -> {
                            final int resolver = port(helper.command(), RESOLVER_PORT);
                            final int lookup = port(helper.command(), LOOKUP_PORT);
                            final int http = port(helper.command(), HTTP_PORT);
                            final int https = port(helper.command(), HTTPS_PORT);
                            final boolean web =
                                    helper.command().contains(HTTP_PORT)
                                            || helper.command().contains(HTTPS_PORT);
                            return resolver > 0 && lookup > 0 && (!web || http > 0 && https > 0)
                                    ? Optional.of(
                                            new Ports(
                                                    resolver,
                                                    lookup,
                                                    http,
                                                    https,
                                                    0,
                                                    0,
                                                    0,
                                                    ContainerService.port(helpers)))
                                    : Optional.empty();
                        });
    }

    /**
     * Says whether a task's program was recorded without a port for lookups: its forwarder and its
     * firewall send them where nothing answers any more.
     *
     * @param helpers The recorded helpers.
     * @return Whether it was; {@code false} where no such program is recorded at all.
     */
    static boolean withoutLookupPort(final List<TaskHelpers.Helper> helpers) {
        return helpers.stream()
                .filter(helper -> HELPER.equals(helper.name()))
                .anyMatch(helper -> port(helper.command(), LOOKUP_PORT) <= 0);
    }

    /**
     * Reads the names a task was started with, those it reaches and its host services, from what
     * its start recorded.
     *
     * @param helpers The recorded helpers.
     * @return The names, none when the program is not recorded.
     */
    static List<String> names(final List<TaskHelpers.Helper> helpers) {
        final List<String> names = new ArrayList<>();
        for (final TaskHelpers.Helper helper : helpers) {
            if (HELPER.equals(helper.name())) {
                for (final String option : List.of(ALLOW, HOST_SERVICE)) {
                    final int at = helper.command().indexOf(option);
                    if (at >= 0 && at + 1 < helper.command().size()) {
                        names.addAll(List.of(helper.command().get(at + 1).split(",")));
                    }
                }
            }
        }
        return List.copyOf(names);
    }

    /** The port a recorded command names after an option, or zero where it names none. */
    static int port(final List<String> command, final String option) {
        final int at = command.indexOf(option);
        try {
            final int port =
                    at < 0 || at + 1 >= command.size() ? 0 : Integer.parseInt(command.get(at + 1));
            return port <= 65_535 ? port : 0;
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /** The relays into a task that a broker had before it was reached at a port of this host. */
    private static final Set<String> RELAYS = Set.of("relay", "repository-relay");

    /**
     * Says whether a task's credential or package repository broker was recorded without a port, or
     * beside a relay: its container looks for it at a socket or a relay that nothing serves any
     * more.
     *
     * @param helpers The recorded helpers.
     * @return Whether one was; {@code false} where no broker is recorded at all.
     */
    static boolean withoutBrokerPort(final List<TaskHelpers.Helper> helpers) {
        return helpers.stream()
                .anyMatch(
                        helper ->
                                RELAYS.contains(helper.name())
                                        || CredentialWiring.isBroker(helper.name())
                                                && port(helper.command(), CredentialWiring.PORT)
                                                        <= 0);
    }

    /** Every port a task is recorded with, by what it serves. */
    private static Map<String, Integer> named(final List<TaskHelpers.Helper> helpers) {
        final Map<String, Integer> named =
                new LinkedHashMap<>(recorded(helpers).map(Ports::named).orElse(Map.of()));
        for (final TaskHelpers.Helper helper : helpers) {
            final String serves =
                    switch (helper.name()) {
                        case "gate" -> "git gate";
                        case CredentialWiring.BROKER -> "credential broker";
                        case CredentialWiring.REPOSITORY_BROKER -> REPOSITORIES;
                        default -> null;
                    };
            final int port = serves == null ? 0 : port(helper.command(), CredentialWiring.PORT);
            if (serves != null && port > 0) {
                named.put(serves, port);
            }
        }
        keeper(helpers).stream()
                .flatMap(keeper -> keeper.ports().stream())
                .filter(port -> !named.containsValue(port))
                .forEach(port -> named.put("port " + port, port));
        return named;
    }

    /**
     * Says which of a stopped task's recorded ports another program or another running task has
     * meanwhile: the task's firewall opens these and no other, so it cannot come back on different
     * ones. What of this account still holds them for the task is no other program.
     *
     * @param helpers The recorded helpers.
     * @param running The ports of the account's other running tasks, each with its task's name: a
     *     task of the account shares a port with another without being refused one.
     * @return The refusal, or {@code null} when all are free.
     */
    static @Nullable String taken(
            final List<TaskHelpers.Helper> helpers, final Map<Integer, String> running) {
        for (final Map.Entry<String, Integer> each : named(helpers).entrySet()) {
            final String what =
                    "port "
                            + each.getValue()
                            + " of this host, which the task's "
                            + each.getKey()
                            + " is recorded with, is taken by ";
            final String other = running.get(each.getValue());
            if (other != null) {
                return what
                        + "the running task "
                        + other
                        + "; stop that task and bring this one back again";
            }
            try (HeldPorts shared = new HeldPorts()) {
                if (!shared.take(List.of(each.getValue())).isEmpty()) {
                    return what + "another program; end that program and bring the task back again";
                }
            } catch (final IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
        }
        return null;
    }

    /**
     * Free ports outside those the kernel hands out by itself, which any program's next connection
     * may get while the task is stopped. One that another task's holder has is never among them.
     */
    static List<Integer> free(final int count, final Set<Integer> leftOut) throws IOException {
        return free(
                count,
                leftOut,
                KernelPorts.current(),
                SocketPeer.ownUid(),
                NetworkServices::isFree);
    }

    /** Says whether nothing has a port of this host's loopback. */
    @FunctionalInterface
    interface Look {

        /**
         * Looks.
         *
         * @param port The port.
         * @return Whether it is free.
         * @throws IOException When a socket cannot be made at all, which says nothing of the port.
         */
        boolean isFree(int port) throws IOException;
    }

    /** As above, with the kernel's own ports, the account and what is free given, for a test. */
    static List<Integer> free(
            final int count,
            final Set<Integer> leftOut,
            final KernelPorts kernel,
            final long account,
            final Look look)
            throws IOException {
        final List<Integer> ports = new ArrayList<>();
        for (final int port : kernel.outside(account)) {
            if (ports.size() == count) {
                break;
            }
            if (!leftOut.contains(port) && look.isFree(port)) {
                ports.add(port);
            }
        }
        if (ports.size() < count) {
            throw new IOException(
                    "a task needs "
                            + count
                            + " free ports on "
                            + LOOPBACK
                            + " outside "
                            + kernel.first()
                            + " to "
                            + kernel.last()
                            + ", which this host's kernel hands to any program"
                            + " (net.ipv4.ip_local_port_range), and "
                            + ports.size()
                            + " are left; narrow that range, or remove tasks no longer needed");
        }
        return List.copyOf(ports);
    }

    static boolean isFree(final int port) throws IOException {
        try (ServerSocket socket = new ServerSocket()) {
            // As the holder binds it, which does not share a port with a program that lets others.
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(InetAddress.ofLiteral(LOOPBACK), port));
            return true;
        } catch (BindException ex) {
            return false;
        }
    }
}
