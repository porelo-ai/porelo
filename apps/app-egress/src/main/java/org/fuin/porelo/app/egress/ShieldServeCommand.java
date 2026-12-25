package org.fuin.porelo.app.egress;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.process.ServedTask;
import org.fuin.porelo.shield.NamePolicy;
import org.fuin.porelo.supervisor.EgressProxy;
import org.fuin.porelo.supervisor.HeldPorts;
import org.fuin.porelo.supervisor.HostName;
import org.fuin.porelo.supervisor.NameResolver;
import org.fuin.porelo.supervisor.PeerOwners;
import org.fuin.porelo.supervisor.PortRelay;
import org.fuin.porelo.supervisor.ProcNetTcp;
import org.fuin.porelo.supervisor.SameAccount;
import org.fuin.porelo.supervisor.SupervisorException;
import org.fuin.porelo.supervisor.TaskNames;
import org.fuin.porelo.wire.GrantedNames;
import org.fuin.porelo.wire.HelperPid;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Answers one task's name lookups and carries its web connections, both on this host's loopback and
 * both by the one decision of {@link NamePolicy}.
 *
 * <p>What was granted to the task or withdrawn from it while it ran is read from its state
 * directory at each decision, so a program started again over the same records decides the same.
 */
@Command(
        name = "serve",
        hidden = true,
        mixinStandardHelpOptions = true,
        description = "Helper: answers a task's name lookups and carries its web connections.")
public class ShieldServeCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    /** The log of the questions, in the task's state directory. */
    static final String RESOLVER_LOG = "resolver.log";

    /** The log of the connections, beside it. */
    static final String PROXY_LOG = "proxy.log";

    private static final String LOOPBACK = "127.0.0.1";

    /** How many connections may wait to be accepted: a build opens many at once. */
    private static final int WAITING = 256;

    /**
     * The same for lookups, which come in larger bursts and share the queue with whatever another
     * account opens; the kernel cuts it to its own limit.
     */
    private static final int LOOKUPS_WAITING = 4096;

    @Option(
            names = "--state",
            paramLabel = "<directory>",
            required = true,
            description =
                    "The task's state directory: its grants are read there, its logs written.")
    private Path state;

    @Option(
            names = "--pid-file",
            paramLabel = "<file>",
            required = true,
            description = "Where to write this process's id, so it is reaped with the task.")
    private Path pidFile;

    @Option(
            names = "--resolver-port",
            paramLabel = "<port>",
            required = true,
            description = "Port on loopback for standard DNS over TCP.")
    private int resolverPort;

    @Option(
            names = "--lookup-port",
            paramLabel = "<port>",
            required = true,
            description =
                    "Port on loopback for single name lookups: one question for each connection,"
                            + " ended by the end of its stream.")
    private int lookupPort;

    @Option(
            names = "--http-port",
            paramLabel = "<port>",
            description =
                    "Port on loopback for what the task sends to port 80; without both web ports"
                            + " the task has no proxy.")
    private @Nullable Integer httpPort;

    @Option(
            names = "--https-port",
            paramLabel = "<port>",
            description =
                    "Port on loopback for what the task sends to port 443; without both web ports"
                            + " the task has no proxy.")
    private @Nullable Integer httpsPort;

    @Option(
            names = "--answer",
            paramLabel = "<ipv4>",
            required = true,
            description = "The address every allowed name has for the task.")
    private String answer;

    @Option(
            names = "--host-address",
            paramLabel = "<ipv4>",
            description = "The address a declared host service has for the task.")
    private @Nullable String hostAddress;

    @Option(
            names = "--allow",
            paramLabel = "<domain>",
            split = ",",
            description = "Names the task may reach, each with every name under it.")
    private List<String> allowed = List.of();

    @Option(
            names = "--refuse",
            paramLabel = "<domain>",
            split = ",",
            description = "Names refused whatever allows them, each with every name under it.")
    private List<String> refused = List.of();

    @Option(
            names = "--host-service",
            paramLabel = "<name>",
            split = ",",
            description = "Declared services of this host; needs --host-address.")
    private List<String> hostServices = List.of();

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    private PeerOwners connecting = new ProcNetTcp();

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() throws Exception {
        final Inet4Address answered = address(answer);
        final Inet4Address host = hostAddress == null ? null : address(hostAddress);
        if (answered == null || hostAddress != null && host == null) {
            return refuse(2, "--answer and --host-address take an IPv4 address");
        }
        if (host == null && !hostServices.isEmpty()) {
            return refuse(2, "--host-service needs --host-address");
        }
        for (final List<String> names : List.of(allowed, refused, hostServices)) {
            for (final String name : names) {
                if (HostName.plain(name) == null) {
                    // One that matches nothing would allow nothing, and refuse nothing either.
                    return refuse(
                            2,
                            "--allow, --refuse and --host-service take plain host names, not '"
                                    + name.replaceAll("[^ -~]", "?")
                                    + "'");
                }
            }
        }
        final Integer plain = httpPort;
        final Integer secure = httpsPort;
        if ((plain == null) != (secure == null)) {
            return refuse(2, "--http-port and --https-port are given together or not at all");
        }
        final List<AutoCloseable> opened = new ArrayList<>();
        try {
            final Consumer<String> questions = log(RESOLVER_LOG, opened);
            final Consumer<String> connections = log(PROXY_LOG, opened);
            final PortRelay.Admission admission =
                    inTurn(
                            SameAccount.ofThisProcess(
                                    connecting,
                                    uid ->
                                            refused(
                                                    connections,
                                                    "another account connected, uid " + uid)),
                            connections);
            final SameAccount asking =
                    SameAccount.ofThisProcess(
                            connecting,
                            uid -> {
                                // One that is refused has no line, since there could be any number.
                                if (SameAccount.UNREAD.equals(uid)) {
                                    refused(
                                            connections,
                                            "the accounts lookups come from cannot be looked up, so none"
                                                    + " is answered");
                                }
                            });
            final TaskNames names = names();
            final NameResolver resolver =
                    opened(
                            new NameResolver(
                                    listener(lookupPort, LOOKUPS_WAITING, opened),
                                    listener(resolverPort, WAITING, opened),
                                    names,
                                    answered,
                                    host,
                                    admission,
                                    asking::admitted,
                                    questions,
                                    context.limits()),
                            opened);
            final List<EgressProxy> proxies = new ArrayList<>();
            if (plain != null && secure != null) {
                for (final EgressProxy.Speaks speaks :
                        List.of(EgressProxy.Speaks.HTTP, EgressProxy.Speaks.TLS)) {
                    proxies.add(
                            opened(
                                    new EgressProxy(
                                            listener(
                                                    speaks == EgressProxy.Speaks.HTTP
                                                            ? plain
                                                            : secure,
                                                    WAITING,
                                                    opened),
                                            speaks,
                                            names,
                                            admission,
                                            connections,
                                            context.limits()),
                                    opened));
                }
            }
            return serve(resolver, proxies);
        } catch (IOException ex) {
            return refuse(73, "cannot serve the task's names and connections: " + ex);
        } catch (SupervisorException ex) {
            return refuse(70, String.valueOf(ex.getMessage()));
        } finally {
            for (final AutoCloseable each : opened.reversed()) {
                each.close();
            }
        }
    }

    /** Serves until it is stopped; one part that ends by itself ends them all. */
    private int serve(NameResolver resolver, List<EgressProxy> proxies)
            throws IOException, InterruptedException {
        final CountDownLatch ended = new CountDownLatch(1);
        final CountDownLatch stopped = new CountDownLatch(1);
        try (Teardown closing =
                Teardown.arm(
                        ServedTask.ending(
                                () -> {
                                    stopped.countDown();
                                    resolver.close();
                                    proxies.forEach(EgressProxy::close);
                                }))) {
            HelperPid.record(pidFile);
            final PrintWriter out = spec.commandLine().getOut();
            out.println("resolver  " + LOOPBACK + ":" + resolverPort);
            out.println("lookups   " + LOOPBACK + ":" + lookupPort);
            if (!proxies.isEmpty()) {
                out.println("http      " + LOOPBACK + ":" + httpPort);
                out.println("https     " + LOOPBACK + ":" + httpsPort);
            }
            out.flush();
            final List<Runnable> serving = new ArrayList<>(proxies);
            serving.add(resolver);
            for (final Runnable each : serving) {
                Thread.ofPlatform()
                        .name("porelo-egress-serve")
                        .daemon(true)
                        .start(
                                () -> {
                                    try {
                                        each.run();
                                    } finally {
                                        ended.countDown();
                                    }
                                });
            }
            ended.await();
            return stopped.getCount() == 0
                    ? 0
                    : refuse(70, "a listener failed, so the task's names and connections end");
        }
    }

    /**
     * Has the connections' owners looked up one after another: the socket tables are read for each,
     * and a lookup that has to wait for its turn there is refused after a moment.
     */
    private PortRelay.Admission inTurn(
            PortRelay.Admission admission, Consumer<String> connections) {
        final ReentrantLock turn = new ReentrantLock(true);
        final long patience = context.limits().machines(java.time.Duration.ofSeconds(10)).toNanos();
        return client -> {
            try {
                if (!turn.tryLock(patience, TimeUnit.NANOSECONDS)) {
                    refused(connections, "too many connections wait for their account's check");
                    return false;
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
            try {
                return admission.admits(client);
            } finally {
                turn.unlock();
            }
        };
    }

    /** Writes the line of a connection refused before anything of it was read. */
    private static void refused(Consumer<String> connections, String why) {
        connections.accept(
                java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                        + " - - refused: "
                        + why);
    }

    /**
     * Has the owners of connections looked up elsewhere, for a test.
     *
     * @param connections Where the owner of a connection's far end is looked up.
     */
    void ownersFrom(PeerOwners connections) {
        this.connecting = connections;
    }

    private TaskNames names() {
        final NamePolicy policy =
                new NamePolicy(
                        allowed,
                        refused,
                        hostServices,
                        () -> {
                            try {
                                return new NamePolicy.Changes(
                                        GrantedNames.all(state), GrantedNames.withdrawn(state));
                            } catch (IOException ex) {
                                throw new UncheckedIOException(ex);
                            }
                        });
        return new TaskNames() {
            @Override
            public boolean reaches(String name) {
                return is(name, NamePolicy.Answer.REACHED);
            }

            @Override
            public boolean hostService(String name) {
                return is(name, NamePolicy.Answer.HOST_SERVICE);
            }

            private boolean is(String name, NamePolicy.Answer wanted) {
                try {
                    return policy.of(name) == wanted;
                } catch (UncheckedIOException ex) {
                    // What was withdrawn is not known, so nothing is let through.
                    ProgramLog.failed(
                            "the task's withdrawn names do not read, so every name is refused: "
                                    + ex.getMessage(),
                            "a task's withdrawn names do not read",
                            ex);
                    return false;
                }
            }
        };
    }

    /** Opens one of the logs, which only this account reads. */
    private Consumer<String> log(String name, List<AutoCloseable> opened) throws IOException {
        final FileChannel file =
                opened(
                        FileChannel.open(
                                state.resolve(name),
                                Set.of(
                                        StandardOpenOption.CREATE,
                                        StandardOpenOption.WRITE,
                                        StandardOpenOption.APPEND),
                                PosixFilePermissions.asFileAttribute(
                                        PosixFilePermissions.fromString("rw-------"))),
                        opened);
        return line -> {
            final ByteBuffer bytes =
                    ByteBuffer.wrap((line + "\n").getBytes(StandardCharsets.UTF_8));
            synchronized (file) {
                try {
                    while (bytes.hasRemaining()) {
                        file.write(bytes);
                    }
                } catch (java.nio.channels.ClosedChannelException ex) {
                    // This process is ending.
                } catch (IOException ex) {
                    ProgramLog.failed(
                            "a line of " + state.resolve(name) + " is lost: " + ex.getMessage(),
                            "a line of a task's network log is lost",
                            ex);
                }
            }
        };
    }

    private static ServerSocketChannel listener(int port, int waiting, List<AutoCloseable> opened)
            throws IOException {
        return opened(HeldPorts.listener(loopback(port), waiting), opened);
    }

    private static <T extends AutoCloseable> T opened(T each, List<AutoCloseable> opened) {
        opened.add(each);
        return each;
    }

    private static InetSocketAddress loopback(int port) {
        return new InetSocketAddress(InetAddress.ofLiteral(LOOPBACK), port);
    }

    /** Reads an IPv4 address written as four numbers, and nothing else. */
    private static @Nullable Inet4Address address(String text) {
        try {
            return InetAddress.ofLiteral(text) instanceof Inet4Address address
                            && address.getHostAddress().equals(text)
                    ? address
                    : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private int refuse(int code, String why) {
        final PrintWriter err = spec.commandLine().getErr();
        err.println("porelo: " + why);
        err.flush();
        return code;
    }
}
