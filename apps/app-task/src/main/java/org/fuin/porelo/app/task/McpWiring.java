package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.account.HelperEnvironment;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.messaging.TaskGuideText;
import org.fuin.porelo.app.model.NoAgent;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.HelperPid;
import org.jspecify.annotations.Nullable;

/**
 * The one {@code porelo-mcp} a task gets when its project allows it an MCP endpoint: started,
 * resumed and stopped as the task's gate is, as the same user and in a scope with {@link
 * org.fuin.porelo.core.process.HelperScope}.
 *
 * <p>Whether a task gets one is the daemon's, from the project's signed file, asked through {@link
 * McpDaemonSockets}: an empty answer starts nothing and changes nothing. What it is told follows
 * porelo-mcp's {@code doc/binding.md}: its arguments name the task, the socket it binds and the
 * daemon socket opened for it, and {@link #PRINCIPAL} its principal; its token comes as one line on
 * standard input, never in an argument, the environment or a log; and the task counts as started
 * with it once it printed {@code ready}.
 *
 * <p>The gateway reaches it as the destination {@link #DESTINATION}, {@code unix:<socket>}, adding
 * the token as {@code Authorization: Bearer <token>}; the agent in the task holds only its own
 * task-scoped token for that route.
 */
public final class McpWiring {

    /** Its helper name: its pid file, its log, and its entry in the task's resume record. */
    public static final String HELPER = "mcp";

    private static final String GONE = "absent - its process is gone";

    private static final String EXITED = "failed, exit ";

    /** Whether a {@link #statusLine} says of an endpoint that ran that its process is gone. */
    static boolean gone(final @Nullable String line) {
        return line != null && (line.equals(GONE) || line.startsWith(EXITED));
    }

    /** The program, as its package installs it. */
    static final String BINARY = "porelo-mcp";

    /** The package that installs it, which a refusal names. */
    static final String PACKAGE = "porelo-mcp";

    /** The route the gateway reaches it on, which is also the variables' suffix in the task. */
    static final String DESTINATION = "porelo-mcp";

    /** The path it speaks MCP on, behind its socket. */
    static final String PATH = "/mcp";

    /** The system property that names the program outright, for a test. */
    public static final String BINARY_PROPERTY = "porelo.mcp.binary";

    /** Where its standard output goes, which the start reads {@code ready} from. */
    static final String OUT = "mcp.out";

    /**
     * The variable that names the principal it serves, as {@code SignFor} answers it. Out of the
     * environment, since a porelo-mcp that does not know it ignores it, where it refuses an unknown
     * option.
     */
    static final String PRINCIPAL = "PORELO_TASK_PRINCIPAL";

    /** What it logs, on its standard error. */
    static final String LOG = "mcp.log";

    /** What became of it, for {@code task status}. */
    public static final String RECORD = "mcp.json";

    /** How long a stop waits for it to end. */
    static final Duration STOP_PATIENCE = Duration.ofSeconds(10);

    private static final SecureRandom RANDOM = new SecureRandom();

    /** Why a task's start with an endpoint was refused, as a value an interface renders. */
    enum Refusal {
        /** The project allows the task an endpoint, and this machine has no porelo-mcp. */
        NOT_INSTALLED,
        /** The daemon socket for it could not be opened. */
        NOT_OPENED,
        /** It exited 2: wrong arguments, a refused token, or a refused socket path. */
        REFUSED_AT_START,
        /** It exited 3: its daemon socket was not reachable, or its interface not readable. */
        DAEMON_UNREACHABLE,
        /** It ended otherwise before {@code ready}, or could not be started. */
        FAILED,
        /** It printed no {@code ready} in time. */
        NOT_READY,
        /** Its key could not be kept where the gateway reads it. */
        KEY_NOT_KEPT,
        /** The gateway could not take it as a destination. */
        NO_GATEWAY
    }

    /** A start refused for its endpoint, carrying the named refusal beside the sentence. */
    static final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final Refusal refusal;

        Refused(Refusal refusal, String message) {
            super(message);
            this.refusal = refusal;
        }

        /**
         * Returns which refusal this is.
         *
         * @return The refusal.
         */
        Refusal refusal() {
            return refusal;
        }

        /**
         * Returns the exit code a start refused for it ends with.
         *
         * @return 69 when something on this machine is missing, 70 otherwise.
         */
        int code() {
            return refusal == Refusal.NOT_INSTALLED || refusal == Refusal.DAEMON_UNREACHABLE
                    ? 69
                    : 70;
        }
    }

    /**
     * What one task's start gives its porelo-mcp.
     *
     * @param container The task.
     * @param binary The program.
     * @param socket The socket it binds and the gateway connects to.
     * @param daemonSocket The daemon socket opened for it.
     * @param token Its token, 64 hex characters.
     */
    public record Endpoint(
            String container, Path binary, Path socket, Path daemonSocket, String token) {
        /** Without the token, as a line must never carry it. */
        @Override
        public String toString() {
            return "Endpoint[" + container + ", " + socket + "]";
        }
    }

    private McpWiring() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Asks whether the task gets an endpoint, and opens its daemon socket when it does.
     *
     * @param context Where the paths come from.
     * @param container The task.
     * @param project Its project.
     * @param parts The parts this start records.
     * @return What to start it with, or empty without an agent or when the project allows none.
     * @throws Refused When it is allowed one and this machine cannot give it.
     */
    public static Optional<Endpoint> open(
            PoreloContext context,
            String container,
            String project,
            org.fuin.porelo.gate.review.TaskParts parts) {
        if (parts.noAgent()) {
            return Optional.empty();
        }
        if (McpDaemonSockets.current() == McpDaemonSockets.NONE && allowsOne(context, project)) {
            // Only porelod opens a task's daemon socket. Going on without it would look like a
            // project that allows none.
            throw new Refused(
                    Refusal.NOT_OPENED,
                    "this task's project allows it an MCP endpoint, which only porelod can give:"
                            + " start it through porelod (its socket, the window or MCP), not in"
                            + " this command's own process");
        }
        final Optional<Path> daemonSocket;
        try {
            daemonSocket = McpDaemonSockets.current().open(container, project);
        } catch (IOException ex) {
            throw new Refused(
                    Refusal.NOT_OPENED,
                    "the daemon socket for this task's MCP endpoint could not be opened: "
                            + ex.getMessage());
        }
        if (daemonSocket.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(endpoint(context, container, daemonSocket.get(), token()));
    }

    /**
     * Returns what a task's guide says of its endpoint: the methods the project's file has it carry
     * that the task's recorded rights allow, and the project's reports bound, read from the file
     * the daemon reads for it, so a task brought back is told the same.
     *
     * @param context Where the paths come from.
     * @param container The task.
     * @param project Its project.
     * @return What it is told, or {@code null} when its project gives it no endpoint, or its file
     *     cannot be read, whose start then says what is wrong.
     */
    static TaskGuideText.@Nullable Endpoint told(
            PoreloContext context, String container, String project) {
        final org.fuin.porelo.gate.review.TaskParts parts =
                EndpointRights.recorded(context, container);
        if (parts != null && parts.noAgent()) {
            return null;
        }
        try {
            final Path file = ProjectSource.require(context, project);
            final Optional<org.fuin.porelo.core.project.McpEndpoint> endpoint =
                    org.fuin.porelo.core.project.file.ProjectReader.endpoint(file);
            if (endpoint.isEmpty()) {
                return null;
            }
            // As the daemon holds each call: within the file's methods, what the task's rights
            // carry.
            return new TaskGuideText.Endpoint(
                    container,
                    EndpointRights.carried(parts, endpoint.get().methods()),
                    context.projectReader().read(file).limits().reports());
        } catch (RuntimeException ex) {
            // The start reads the file itself and says what is wrong with it.
            return null;
        }
    }

    /** Whether the project's file allows its tasks an endpoint; a file that cannot be read, not. */
    private static boolean allowsOne(PoreloContext context, String project) {
        try {
            return org.fuin.porelo.core.project.file.ProjectReader.endpoint(
                            ProjectSource.require(context, project))
                    .isPresent();
        } catch (RuntimeException ex) {
            // The start reads the file itself and says what is wrong with it.
            return false;
        }
    }

    private static Endpoint endpoint(
            PoreloContext context, String container, Path daemonSocket, String token) {
        final Path binary = binary().orElse(null);
        if (binary == null) {
            McpDaemonSockets.current().close(container);
            throw new Refused(
                    Refusal.NOT_INSTALLED,
                    "this task's project allows it an MCP endpoint, and this machine has no "
                            + BINARY
                            + ": install the "
                            + PACKAGE
                            + " package");
        }
        return new Endpoint(container, binary, socket(context, container), daemonSocket, token);
    }

    /**
     * Returns a new token: 32 bytes from a secure random source, as 64 hex characters.
     *
     * @return The token.
     */
    static String token() {
        final byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return java.util.HexFormat.of().formatHex(bytes);
    }

    /**
     * Returns the directory the endpoints' sockets are in, {@code $XDG_RUNTIME_DIR/porelo/mcp}.
     *
     * @param context Where the paths come from.
     * @return The directory.
     */
    static Path directory(PoreloContext context) {
        return context.paths().xdg().runtime().resolve("mcp");
    }

    /**
     * Returns the socket a task's porelo-mcp binds.
     *
     * @param context Where the paths come from.
     * @param container The task.
     * @return The socket.
     */
    static Path socket(PoreloContext context, String container) {
        return directory(context).resolve(container + ".sock");
    }

    /**
     * Finds porelo-mcp as porelo finds its own helpers: named by a test, beside the running
     * program, then on the path.
     *
     * @return The program, or empty when this machine has none.
     */
    static Optional<Path> binary() {
        final String named = System.getProperty(BINARY_PROPERTY);
        if (named != null && !named.isBlank()) {
            final Path path = Path.of(named);
            return Files.isExecutable(path) ? Optional.of(path) : Optional.empty();
        }
        final Optional<String> self = ProcessHandle.current().info().command();
        if (self.isPresent()) {
            final Path parent = Path.of(self.get()).toAbsolutePath().getParent();
            if (parent != null && Files.isExecutable(parent.resolve(BINARY))) {
                return Optional.of(parent.resolve(BINARY));
            }
        }
        if (org.fuin.porelo.core.config.RealAccount.refused()) {
            // In a test's JVM the one on the path is the person's own.
            return Optional.empty();
        }
        final String path = System.getenv("PATH");
        for (final String directory : (path == null ? "/usr/bin:/bin" : path).split(":")) {
            if (!directory.isBlank() && Files.isExecutable(Path.of(directory, BINARY))) {
                return Optional.of(Path.of(directory, BINARY));
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the command that serves a task's endpoint, which holds no token.
     *
     * <p>The limits line comes after the other options, as porelo-mcp's {@code doc/binding.md}
     * orders them, not before the verb.
     *
     * @param endpoint What it is started with.
     * @param limits The factors of the account that starts it.
     * @return The command.
     */
    static List<String> serving(Endpoint endpoint, org.fuin.porelo.wire.LimitFactors limits) {
        return List.of(
                endpoint.binary().toString(),
                "serve",
                "--task",
                endpoint.container(),
                "--socket",
                endpoint.socket().toString(),
                "--daemon-socket",
                endpoint.daemonSocket().toString(),
                org.fuin.porelo.wire.LimitFactors.OPTION,
                limits.line());
    }

    /**
     * Returns the destination the gateway reaches the endpoint as, keyed with its token.
     *
     * <p>{@code unix:<socket>}, with the agent's requests going to {@link #PATH} on it.
     *
     * @param socket The endpoint's socket.
     * @return The destination.
     * @throws Refused When {@link Destination} refuses the socket's address.
     */
    static Destination destination(Path socket) {
        try {
            return new Destination(
                    DESTINATION,
                    "Porelo's own API for this task",
                    "unix:" + socket,
                    "Authorization",
                    "Bearer ",
                    null);
        } catch (IllegalArgumentException ex) {
            throw new Refused(
                    Refusal.NO_GATEWAY,
                    "the gateway cannot reach this task's MCP endpoint: " + ex.getMessage());
        }
    }

    /**
     * Starts the task's porelo-mcp and waits for its {@code ready}.
     *
     * @param context Where the paths come from.
     * @param endpoint What it is started with.
     * @return The command it was started with, to be recorded for a resume.
     * @throws Refused When it ended or stayed silent before {@code ready}.
     */
    public static List<String> start(PoreloContext context, Endpoint endpoint) {
        return start(context, endpoint, ProcessBuilder::start);
    }

    /** As {@link #start(PoreloContext, Endpoint)}, with what starts the process. */
    static List<String> start(
            PoreloContext context, Endpoint endpoint, HelperStarts.Starter starter) {
        final Path log = context.paths().tasks().containerState(endpoint.container()).resolve(LOG);
        final long from = HelperLogEnd.now(log);
        // The start that fails may take the log with it.
        return start(
                context,
                endpoint,
                starter,
                what ->
                        HelperLogEnd.afterCredentials(
                                what,
                                log,
                                from,
                                CredentialWiring.vaultValues(context),
                                List.of(endpoint.token())));
    }

    /** As the other, with what is said of the log after why it did not come up. */
    private static List<String> start(
            PoreloContext context,
            Endpoint endpoint,
            HelperStarts.Starter starter,
            UnaryOperator<String> why) {
        final Path state = context.paths().tasks().containerState(endpoint.container());
        final List<String> command = serving(endpoint, context.limits());
        final Process process;
        try {
            final Path directory =
                    Directories.create(
                            directory(context),
                            PosixFilePermissions.asFileAttribute(
                                    PosixFilePermissions.fromString("rwx------")));
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
            // A socket a previous run left behind: porelo-mcp refuses a path that exists.
            Files.deleteIfExists(endpoint.socket());
            Files.deleteIfExists(state.resolve(OUT));
            final ProcessBuilder builder =
                    new ProcessBuilder(
                                    org.fuin.porelo.core.process.HelperScope.command(
                                            endpoint.container(), HELPER, command))
                            .redirectOutput(state.resolve(OUT).toFile())
                            .redirectError(
                                    ProcessBuilder.Redirect.appendTo(state.resolve(LOG).toFile()));
            HelperEnvironment.trace(builder.environment(), BINARY);
            principal(builder.environment(), context, endpoint.container());
            process = starter.start(builder);
        } catch (IOException ex) {
            write(state, endpoint.socket(), "failed", -1);
            throw new Refused(
                    Refusal.FAILED,
                    "could not start " + BINARY + " for this task: " + ex.getMessage());
        }
        try (OutputStream in = process.getOutputStream()) {
            in.write((endpoint.token() + "\n").getBytes(StandardCharsets.US_ASCII));
        } catch (IOException ex) {
            // One that ended before it read its token says why by its exit, read below.
        }
        awaitReady(process, state, endpoint.socket(), context.limits(), why);
        try {
            HelperPid.record(state.resolve(HELPER + ".pid"), process.toHandle());
        } catch (IOException ex) {
            process.toHandle().destroy();
            write(state, endpoint.socket(), "failed", -1);
            throw new Refused(
                    Refusal.FAILED,
                    "could not record "
                            + BINARY
                            + "'s process, so nothing could stop it: "
                            + ex.getMessage());
        }
        write(state, endpoint.socket(), "running", 0);
        final long pid = process.pid();
        process.onExit()
                .thenAccept(ended -> ended(state, endpoint.socket(), pid, ended.exitValue()));
        return command;
    }

    /**
     * Names the task by the full names of its records, as {@code SignFor} does: the container's
     * name may hold short ones. A task whose records do not read gets none, and never one left in
     * this process's own environment.
     */
    private static void principal(
            Map<String, String> environment, PoreloContext context, String container) {
        if (TaskIdentities.retained(context.paths(), container)
                instanceof TaskIdentities.Found found) {
            environment.put(
                    PRINCIPAL,
                    ServiceSigner.principal(found.identity().project(), found.identity().task()));
        } else {
            environment.remove(PRINCIPAL);
        }
    }

    /** Runs between an end's look at the record and its write; a test holds a stop there. */
    static volatile Runnable betweenLookAndWrite = () -> {};

    /**
     * Records how a task's porelo-mcp ended, only while the record is still this process's: a stop
     * or a later start has said what became of it since.
     */
    static void ended(Path state, Path socket, long pid, int code) {
        // Under the lock a stop takes to remove the pid file, so a stop's record always comes last.
        synchronized (OWNERSHIP) {
            if (pid == recordedPid(state)) {
                betweenLookAndWrite.run();
                write(state, socket, code == 0 ? "stopped" : stateOf(code), code);
            }
        }
    }

    /** Held while the pid file decides whose record it is: an end's look and write, a removal. */
    private static final Object OWNERSHIP = new Object();

    private static void awaitReady(
            Process process,
            Path state,
            Path socket,
            org.fuin.porelo.wire.LimitFactors limits,
            UnaryOperator<String> why) {
        final HelperWait wait = new HelperWait(process, limits);
        if (wait.until(() -> ready(state))) {
            return;
        }
        if (!process.isAlive()) {
            final int code = process.exitValue();
            write(state, socket, stateOf(code), code);
            throw refusedFor(code, why);
        }
        final String failed = wait.failed(BINARY + " said no 'ready'");
        process.toHandle().descendants().forEach(ProcessHandle::destroy);
        process.destroy();
        write(state, socket, "failed", -1);
        throw new Refused(Refusal.NOT_READY, why.apply(failed));
    }

    private static boolean ready(Path state) {
        try {
            return Files.readAllLines(state.resolve(OUT), StandardCharsets.UTF_8).stream()
                    .anyMatch(line -> "ready".equals(line.strip()));
        } catch (IOException ex) {
            return false;
        }
    }

    private static Refused refusedFor(int code, UnaryOperator<String> why) {
        return switch (code) {
            case 2 ->
                    new Refused(
                            Refusal.REFUSED_AT_START,
                            why.apply(BINARY + " refused to start (exit 2)"));
            case 3 ->
                    new Refused(
                            Refusal.DAEMON_UNREACHABLE,
                            why.apply(BINARY + " could not reach its daemon socket (exit 3)"));
            default ->
                    new Refused(
                            Refusal.FAILED,
                            why.apply(BINARY + " ended before it was ready (exit " + code + ")"));
        };
    }

    private static String stateOf(int code) {
        return code == 3 ? "unreachable" : "failed";
    }

    /**
     * Starts a resumed task's porelo-mcp again, on a daemon socket opened again, with the key the
     * gateway holds for it.
     *
     * @param context Where the paths come from.
     * @param container The task.
     * @param project Its project, or {@code null} when its records name none.
     * @param key The key kept for it, or empty when it cannot be read.
     * @return {@code null} when it runs, otherwise why it does not.
     */
    static @Nullable String resume(
            PoreloContext context,
            String container,
            @Nullable String project,
            Supplier<Optional<String>> key) {
        return resume(context, container, project, key, ProcessBuilder::start);
    }

    /** As {@link #resume(PoreloContext, String, String, Supplier)}, with what starts it. */
    static @Nullable String resume(
            PoreloContext context,
            String container,
            @Nullable String project,
            Supplier<Optional<String>> key,
            HelperStarts.Starter starter) {
        if (NoAgent.recorded(context, container)) {
            stop(context, container);
            return null;
        }
        final Path state = context.paths().tasks().containerState(container);
        final Path socket = socket(context, container);
        if (project == null) {
            return absent(state, socket, "its records name no project", "");
        }
        try {
            final Optional<Path> daemonSocket;
            try {
                daemonSocket = McpDaemonSockets.current().open(container, project);
            } catch (IOException ex) {
                throw new Refused(
                        Refusal.NOT_OPENED,
                        "the daemon socket for its MCP endpoint could not be opened: "
                                + ex.getMessage());
            }
            if (daemonSocket.isEmpty()) {
                return absent(state, socket, "its project allows it none now", "");
            }
            final Optional<String> kept = key.get();
            if (kept.isEmpty()) {
                McpDaemonSockets.current().close(container);
                return absent(
                        state,
                        socket,
                        "its key is not in the vault, which may be locked",
                        "; 'porelo vault unlock' and start it again");
            }
            // The task's folder stays, so its log is named.
            start(
                    context,
                    endpoint(context, container, daemonSocket.get(), kept.get()),
                    starter,
                    what -> what + "; see " + state.resolve(LOG));
            return null;
        } catch (Refused ex) {
            McpDaemonSockets.current().close(container);
            return ex.getMessage();
        }
    }

    /**
     * Stops a task's porelo-mcp, closes the daemon socket opened for it and removes its own socket.
     * Doing it twice, or for a task that had none, does nothing.
     *
     * @param context Where the paths come from.
     * @param container The task.
     */
    public static void stop(PoreloContext context, String container) {
        final Path state = context.paths().tasks().containerState(container);
        endProcess(state, context.limits());
        McpDaemonSockets.current().close(container);
        final Path socket = socket(context, container);
        try {
            // porelo-mcp removes the path it bound when it stops; this is what one that could not
            // left, which the next start would otherwise be refused for.
            Files.deleteIfExists(socket);
        } catch (IOException ex) {
            // The next start removes it.
        }
        if (Files.isRegularFile(state.resolve(RECORD), LinkOption.NOFOLLOW_LINKS)) {
            write(state, socket, "stopped", 0);
        }
    }

    /**
     * Opens a running task's daemon socket again, as a restarted {@code porelod} does: its
     * porelo-mcp still runs and connects to the same path at its next call. One that may no longer
     * have it is stopped and recorded as absent, so no process is left pointing at nothing.
     *
     * @param context Where the paths come from.
     * @param container The task.
     * @param project Its project, or {@code null} when its records name none.
     * @param opener Opens the socket, with the daemon's checks.
     * @return {@code null} when the task has no porelo-mcp running, otherwise what was done.
     */
    static @Nullable String reopen(
            PoreloContext context,
            String container,
            @Nullable String project,
            McpDaemonSockets.Opener opener) {
        if (NoAgent.recorded(context, container)) {
            opener.close(container);
            stop(context, container);
            return null;
        }
        final Path state = context.paths().tasks().containerState(container);
        final Map<?, ?> record = record(state);
        if (record == null
                || !"running".equals(record.get("state"))
                || HelperPid.verified(state.resolve(HELPER + ".pid")).isEmpty()) {
            return null;
        }
        final String why;
        if (project == null) {
            why = "its records name no project";
        } else {
            final Optional<Path> opened;
            try {
                opened = opener.open(container, project);
            } catch (IOException | RuntimeException ex) {
                opener.close(container);
                return ended(
                        context,
                        container,
                        "its daemon socket could not be opened again: " + ex.getMessage());
            }
            if (opened.isPresent()) {
                return "its MCP daemon socket is open again at " + opened.get();
            }
            why = "its project allows it none now";
        }
        return ended(context, container, why);
    }

    /** Stops a task's porelo-mcp, records it as absent for why, and says so. */
    private static String ended(PoreloContext context, String container, String why) {
        final Path state = context.paths().tasks().containerState(container);
        final Path socket = socket(context, container);
        endProcess(state, context.limits());
        try {
            Files.deleteIfExists(socket);
        } catch (IOException ex) {
            // The next start removes it.
        }
        absent(state, socket, why, "");
        return "its MCP endpoint was stopped: " + why;
    }

    /** Stops a task's porelo-mcp, when its pid file still names it, and removes that file. */
    private static void endProcess(Path state, org.fuin.porelo.wire.LimitFactors limits) {
        final Path pidFile = state.resolve(HELPER + ".pid");
        final Optional<ProcessHandle> process = HelperPid.verified(pidFile);
        process.ifPresent(HelperPid::stop);
        process.ifPresent(
                handle -> {
                    try {
                        handle.onExit()
                                .get(
                                        limits.machines(STOP_PATIENCE).toMillis(),
                                        java.util.concurrent.TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } catch (java.util.concurrent.ExecutionException
                            | java.util.concurrent.TimeoutException ex) {
                        // Said by the stop that counts what survived.
                    }
                });
        synchronized (OWNERSHIP) {
            try {
                Files.deleteIfExists(pidFile);
            } catch (IOException ex) {
                // A pid file left names a stopped process; it is verified before any signal.
            }
        }
    }

    /**
     * Returns what {@code task status} says of a task's porelo-mcp, as it says the gate's.
     *
     * @param context Where the paths come from.
     * @param container The task.
     * @return The line, or {@code null} for a task that never had one.
     */
    public static @Nullable String statusLine(PoreloContext context, String container) {
        final Path state = context.paths().tasks().containerState(container);
        final Map<?, ?> record = record(state);
        if (record == null) {
            return null;
        }
        final String said = String.valueOf(record.get("state"));
        final int code;
        try {
            code = org.fuin.porelo.wire.WholeNumbers.wholeIntOr(record.get("code"), "code", -1);
        } catch (IllegalArgumentException ex) {
            return "unreadable - its record's " + ex.getMessage();
        }
        return switch (said) {
            case "running" ->
                    TaskLifecycle.alive(state.resolve(HELPER + ".pid"))
                            ? "running, " + record.get("socket")
                            : GONE;
            case "stopped" -> "stopped";
            case "unreachable" -> "could not reach its daemon socket, exit " + code;
            case "failed" -> code < 0 ? "failed to start" : EXITED + code;
            default ->
                    record.get("why") instanceof String why && !why.isBlank()
                            ? "absent - " + why
                            : "absent";
        };
    }

    private static @Nullable Map<?, ?> record(Path state) {
        try {
            return Json.parseExact(Files.readString(state.resolve(RECORD), StandardCharsets.UTF_8))
                            instanceof Map<?, ?> map
                    ? map
                    : null;
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    /**
     * Returns the pid the record names, read as it is written and not verified: asked after the
     * process ended, when verifying it would always fail.
     */
    private static long recordedPid(Path state) {
        try {
            final String[] parts =
                    Files.readString(state.resolve(HELPER + ".pid"), StandardCharsets.UTF_8)
                            .strip()
                            .split("\\s+");
            return Long.parseLong(parts[0]);
        } catch (IOException | RuntimeException ex) {
            return -1L;
        }
    }

    /** Records the endpoint as absent for why, and returns the problem a resume says. */
    private static String absent(Path state, Path socket, String why, String then) {
        write(state, socket, "absent", -1, why);
        return "its MCP endpoint was not started: " + why + then;
    }

    static void write(Path state, Path socket, String said, int code) {
        write(state, socket, said, code, null);
    }

    private static void write(
            Path state, Path socket, String said, int code, @Nullable String why) {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("state", said);
        record.put("socket", socket.toString());
        record.put("code", code);
        if (why != null) {
            record.put("why", why);
        }
        Path part = null;
        try {
            // Whole or not at all: a process's end writes it while a stop or a status reads it.
            part = Files.createTempFile(state, RECORD, ".part");
            Files.writeString(part, Json.write(record), StandardCharsets.UTF_8);
            Files.move(part, state.resolve(RECORD), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            // Status then says nothing of it, which is what it says of a task without one.
            if (part != null) {
                try {
                    Files.deleteIfExists(part);
                } catch (IOException left) {
                    // A part left is never read as the record.
                }
            }
        }
    }
}
