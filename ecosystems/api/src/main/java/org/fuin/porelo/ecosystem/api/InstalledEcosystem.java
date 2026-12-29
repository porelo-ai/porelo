package org.fuin.porelo.ecosystem.api;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.adapter.ecosystem.ConfigureRequest;
import org.fuin.porelo.contracts.adapter.ecosystem.DetectRequest;
import org.fuin.porelo.contracts.adapter.ecosystem.EcosystemClient;
import org.fuin.porelo.contracts.adapter.ecosystem.OfferedCredentialsRequest;
import org.fuin.porelo.contracts.adapter.ecosystem.OfferedSecretRequest;
import org.fuin.porelo.contracts.adapter.ecosystem.ResolveRequest;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.ChosenEnvironment;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * Porelo's side of {@link EcosystemProtocol}: one plugin executable, started, handshaken, and
 * asked.
 *
 * <p>A plugin that will not start, describes a contract Porelo does not speak, or calls itself
 * anything but its file's name is refused here, with its own name in the message, before anything
 * is asked of it. A plugin whose process has ended is started again at the next question.
 *
 * <p>One caller at a time: a question and its answer share one connection.
 */
public final class InstalledEcosystem implements AutoCloseable {

    /** How long a plugin may take to start and to describe itself. */
    static final long READY_SECONDS = 10;

    /** How long one question may take. */
    static final long CALL_SECONDS = 120;

    /** How long a plugin asked to end, or killed, has to be gone. */
    static final Duration END_WAIT = Duration.ofSeconds(5);

    /**
     * Returns how long a plugin may take to start and to describe itself.
     *
     * @param limits The factors.
     * @return {@link #READY_SECONDS} under {@code machines}.
     */
    static Duration readyLimit(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(Duration.ofSeconds(READY_SECONDS));
    }

    /**
     * Returns how long one question may take.
     *
     * @param limits The factors.
     * @return {@link #CALL_SECONDS} under {@code services}.
     */
    static Duration callLimit(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.services(Duration.ofSeconds(CALL_SECONDS));
    }

    /**
     * Returns how long Porelo waits for a whole {@code Resolve}.
     *
     * @param limits The factors.
     * @return {@link EcosystemProtocol#RESOLVE_CALL_SECONDS} under {@code services}.
     */
    static Duration resolveLimit(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.services(Duration.ofSeconds(EcosystemProtocol.RESOLVE_CALL_SECONDS));
    }

    /**
     * Returns how long a plugin asked to end, or killed, has to be gone.
     *
     * @param limits The factors.
     * @return {@link #END_WAIT} under {@code machines}.
     */
    static Duration endWait(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(END_WAIT);
    }

    /**
     * Writes a limit in seconds, as a refusal names it.
     *
     * @param limit The limit.
     * @return Its seconds, with a fraction only when it has one.
     */
    static String seconds(final Duration limit) {
        return java.math.BigDecimal.valueOf(limit.toMillis(), 3)
                        .stripTrailingZeros()
                        .toPlainString()
                + " seconds";
    }

    private final org.fuin.porelo.wire.LimitFactors limits;

    private final Duration readyLimit;

    private final Duration callLimit;

    private final Duration endWait;

    /** The longest diagnostic that holds a plugin's words. */
    static final int MESSAGE = 2048;

    private static final String DESCRIBED_WRONGLY = "what it says of itself is refused";

    private static final String UNREADABLE = "its answer cannot be read";

    /** The longest version of its own a plugin is shown with. */
    static final int VERSION_LENGTH = 128;

    /** An error's name as a contract has it: the one word of a plugin's answered error shown. */
    private static final Pattern ERROR_NAME = Pattern.compile("[A-Z][A-Za-z0-9]{0,63}");

    private static final byte[] READY = "ready ".getBytes(StandardCharsets.US_ASCII);

    private final Path executable;

    private final Path own;

    private final Path socket;

    private final String ecosystem;

    private final Map<String, String> environment;

    private final @Nullable ClientTracer tracer;

    private final List<Contract> known;

    private Running running;

    private @Nullable AdapterDescription description;

    /** The plugin's process and the connection to it. */
    private record Running(Process process, HttpClient client, PrintedError printed) {}

    /** One question to a plugin over the contract's client. */
    @FunctionalInterface
    private interface Question<A> {

        /**
         * Asks it.
         *
         * @param client The contract's client.
         * @param limits What the answer is held to.
         * @return The answer.
         * @throws CallFailedException When no whole answer came.
         */
        A ask(EcosystemClient client, Limits limits) throws CallFailedException;
    }

    /**
     * Starts a plugin and completes its handshake.
     *
     * @param executable The plugin; its file's name is the ecosystem it must call itself.
     * @param directory A directory of the caller's, in which it makes an owner-only one for this
     *     plugin's socket, so that it never touches a path it did not make.
     * @throws EcosystemException When it does not start, speaks too old a version, or calls itself
     *     another ecosystem.
     */
    public InstalledEcosystem(final Path executable, final Path directory) {
        this(executable, directory, org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Starts a plugin and completes its handshake, its time limits under the given factors.
     *
     * @param executable The plugin; its file's name is the ecosystem it must call itself.
     * @param directory A directory of the caller's, as for {@link #InstalledEcosystem(Path, Path)}.
     * @param limits The factors its time limits follow.
     * @throws EcosystemException As {@link #InstalledEcosystem(Path, Path)}.
     */
    public InstalledEcosystem(
            final Path executable,
            final Path directory,
            final org.fuin.porelo.wire.LimitFactors limits) {
        this(executable, directory, ChosenEnvironment.telemetry(System.getenv()), limits, null);
    }

    /**
     * Starts a plugin and completes its handshake, every call to it traced.
     *
     * @param executable The plugin; its file's name is the ecosystem it must call itself.
     * @param directory A directory of the caller's, as for {@link #InstalledEcosystem(Path, Path)}.
     * @param limits The factors its time limits follow.
     * @param telemetry The telemetry settings it gets; only {@link ChosenEnvironment#TELEMETRY} are
     *     taken.
     * @param tracer Asked at each call, and gives the trace the plugin's spans continue.
     * @throws EcosystemException As {@link #InstalledEcosystem(Path, Path)}.
     */
    public InstalledEcosystem(
            final Path executable,
            final Path directory,
            final org.fuin.porelo.wire.LimitFactors limits,
            final Map<String, String> telemetry,
            final ClientTracer tracer) {
        this(
                executable,
                directory,
                ChosenEnvironment.telemetry(telemetry),
                limits,
                Objects.requireNonNull(tracer, "tracer"));
    }

    /**
     * Starts a plugin for {@link #resolve} alone: with the person's proxy settings, the one thing
     * of the caller's environment it may have, since the vendors are reached through them.
     *
     * @param executable The plugin.
     * @param directory A directory of the caller's, as for {@link #InstalledEcosystem(Path, Path)}.
     * @param proxies The caller's values; only {@link EcosystemProtocol#PROXY_VARIABLES} are taken,
     *     a blank one is left out.
     * @return The started plugin.
     * @throws EcosystemException As {@link #InstalledEcosystem(Path, Path)}.
     */
    public static InstalledEcosystem forResolve(
            final Path executable, final Path directory, final Map<String, String> proxies) {
        return forResolve(
                executable, directory, proxies, org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Starts a plugin for {@link #resolve} alone, as {@link #forResolve(Path, Path, Map)} does, its
     * time limits under the given factors.
     *
     * @param executable The plugin.
     * @param directory A directory of the caller's.
     * @param proxies The caller's values.
     * @param limits The factors its time limits follow.
     * @return The started plugin.
     * @throws EcosystemException As {@link #InstalledEcosystem(Path, Path)}.
     */
    public static InstalledEcosystem forResolve(
            final Path executable,
            final Path directory,
            final Map<String, String> proxies,
            final org.fuin.porelo.wire.LimitFactors limits) {
        return new InstalledEcosystem(
                executable, directory, resolving(proxies, System.getenv()), limits, null);
    }

    /**
     * Starts a plugin for {@link #resolve} alone, as {@link #forResolve(Path, Path, Map)} does,
     * every call to it traced.
     *
     * @param executable The plugin.
     * @param directory A directory of the caller's.
     * @param proxies The caller's values.
     * @param limits The factors its time limits follow.
     * @param telemetry The telemetry settings it gets; only {@link ChosenEnvironment#TELEMETRY} are
     *     taken.
     * @param tracer Asked at each call, and gives the trace the plugin's spans continue.
     * @return The started plugin.
     * @throws EcosystemException As {@link #InstalledEcosystem(Path, Path)}.
     */
    public static InstalledEcosystem forResolve(
            final Path executable,
            final Path directory,
            final Map<String, String> proxies,
            final org.fuin.porelo.wire.LimitFactors limits,
            final Map<String, String> telemetry,
            final ClientTracer tracer) {
        return new InstalledEcosystem(
                executable,
                directory,
                resolving(proxies, telemetry),
                limits,
                Objects.requireNonNull(tracer, "tracer"));
    }

    private static Map<String, String> resolving(
            final Map<String, String> proxies, final Map<String, String> telemetry) {
        final Map<String, String> taken =
                new LinkedHashMap<>(ChosenEnvironment.telemetry(telemetry));
        for (final String name : EcosystemProtocol.PROXY_VARIABLES) {
            final String value = proxies.get(name);
            if (value != null && !value.isBlank()) {
                taken.put(name, value);
            }
        }
        return taken;
    }

    private InstalledEcosystem(
            final Path executable,
            final Path directory,
            final Map<String, String> environment,
            final org.fuin.porelo.wire.LimitFactors limits,
            final @Nullable ClientTracer tracer) {
        this(executable, directory, environment, limits, EcosystemContracts.KNOWN, tracer);
    }

    /** Starts with the contracts held by the caller, including a later minor in contract tests. */
    InstalledEcosystem(
            final Path executable,
            final Path directory,
            final org.fuin.porelo.wire.LimitFactors limits,
            final List<Contract> known) {
        this(executable, directory, Map.of(), limits, known, null);
    }

    private InstalledEcosystem(
            final Path executable,
            final Path directory,
            final Map<String, String> environment,
            final org.fuin.porelo.wire.LimitFactors limits,
            final List<Contract> known,
            final @Nullable ClientTracer tracer) {
        this.tracer = tracer;
        this.limits = limits;
        this.readyLimit = readyLimit(limits);
        this.callLimit = callLimit(limits);
        this.endWait = endWait(limits);
        this.executable = executable;
        this.environment = Map.copyOf(environment);
        this.known = List.copyOf(known);
        this.ecosystem = nameOf(executable);
        try {
            this.own = Files.createTempDirectory(directory, "ecosystem-");
        } catch (IOException ex) {
            throw new EcosystemException(
                    "Cannot make a directory for " + executable + " in " + directory, ex);
        }
        this.socket = own.resolve("p.sock");
        try {
            this.running = start();
        } catch (RuntimeException ex) {
            removeOwn();
            throw ex;
        }
    }

    /**
     * Returns the command that starts a plugin: the one place it is said.
     *
     * @param executable The plugin.
     * @param socket Its socket.
     * @param limits The factors its starter holds, handed on before the mode.
     * @return The command.
     */
    static List<String> command(
            final Path executable,
            final Path socket,
            final org.fuin.porelo.wire.LimitFactors limits) {
        return List.of(
                executable.toString(),
                org.fuin.porelo.wire.LimitFactors.OPTION,
                limits.line(),
                "serve",
                socket.toString());
    }

    /**
     * Returns where this plugin's socket is.
     *
     * @return The path.
     */
    Path socket() {
        return socket;
    }

    /**
     * Returns the ecosystem the plugin serves.
     *
     * @return Its name.
     */
    public String ecosystem() {
        return ecosystem;
    }

    /**
     * Asks what the plugin recognizes of its tool in a directory.
     *
     * @param directory The directory to read.
     * @param home The home whose files hold the person's own settings.
     * @return What it recognized.
     * @throws EcosystemRefused When the directory holds nothing of its tool, or a file it needs
     *     cannot be read.
     * @throws EcosystemException When the plugin failed, lacks the method, or answered something
     *     that is not a detection.
     */
    public Detection detect(final Path directory, final Path home) {
        return asked(
                callLimit,
                (client, bounds) ->
                        client.detect(
                                new DetectRequest(directory.toString(), home.toString()), bounds),
                EcosystemMapper::detection,
                why -> " answered something that is not a detection: " + why);
    }

    /**
     * Asks the plugin to look up what its own {@link #detect} read, within {@link
     * EcosystemProtocol#RESOLVE_CALL_SECONDS} under the {@code services} factor.
     *
     * @param directory The directory it read.
     * @param home The home it read.
     * @param findings The findings its {@link #detect} answered, and no other plugin's.
     * @param tools The tools it answered with them.
     * @return The findings and the tools that replace those.
     * @throws EcosystemRefused When it refuses.
     * @throws EcosystemException When it failed, took longer, or answered something that is not a
     *     resolution.
     */
    public Resolution resolve(
            final Path directory,
            final Path home,
            final List<Finding> findings,
            final List<Tool> tools) {
        return resolve(directory, home, findings, tools, resolveLimit(limits));
    }

    /** As {@link #resolve(Path, Path, List, List)}, within a bound a test can wait out. */
    Resolution resolve(
            final Path directory,
            final Path home,
            final List<Finding> findings,
            final List<Tool> tools,
            final Duration limit) {
        description().requireCall(EcosystemContracts.BUILD_TOOL, "Resolve");
        return asked(
                limit,
                (client, bounds) ->
                        client.resolve(
                                new ResolveRequest(
                                        directory.toString(),
                                        home.toString(),
                                        EcosystemMapper.wireFindings(findings),
                                        EcosystemMapper.wireTools(tools)),
                                bounds),
                EcosystemMapper::resolution,
                why -> " answered something that is not a resolution: " + why);
    }

    /**
     * Asks the credentials the plugin's tool settings hold for repositories and mirrors.
     *
     * @param directory The directory it read.
     * @param home The home it read.
     * @return The offers and what was left out; both empty when the settings hold none.
     * @throws FunctionNotSupported When the plugin's describe does not name {@code
     *     offered-credentials}; nothing is asked of it.
     * @throws EcosystemRefused When it refuses.
     * @throws EcosystemException When it failed or answered something that is not offers.
     */
    public Offers offeredCredentials(final Path directory, final Path home) {
        description().requireCall(EcosystemContracts.BUILD_TOOL, "OfferedCredentials");
        return asked(
                callLimit,
                (client, bounds) ->
                        client.offeredCredentials(
                                new OfferedCredentialsRequest(
                                        directory.toString(), home.toString()),
                                bounds),
                EcosystemMapper::offers,
                why -> " answered something that is not offers: " + why);
    }

    /**
     * Asks the plain secret of one offer, only after the person confirmed that offer. The caller
     * writes it to the vault at once and never shows, logs or passes it on a command line.
     *
     * @param directory The directory it read.
     * @param home The home it read.
     * @param id The offer's {@link Offer#id}.
     * @return The secret alone.
     * @throws FunctionNotSupported When the plugin's describe does not name {@code offered-secret};
     *     nothing is asked of it.
     * @throws OfferGone When the offer is no longer in the settings, is typed, or has no plain
     *     secret.
     * @throws EcosystemRefused When it refuses.
     * @throws EcosystemException When it failed or answered no value; what it said is not quoted.
     */
    public String offeredSecret(final Path directory, final Path home, final String id) {
        description().requireCall(EcosystemContracts.BUILD_TOOL, "OfferedSecret");
        return asked(
                callLimit,
                (client, bounds) ->
                        client.offeredSecret(
                                new OfferedSecretRequest(directory.toString(), home.toString(), id),
                                bounds),
                answer -> {
                    if (answer.value().isBlank()) {
                        throw new IllegalArgumentException("no value");
                    }
                    return answer.value();
                },
                // Never why: what was answered is the secret.
                why -> " answered no secret");
    }

    /**
     * Asks which files the tool's settings need so that it reaches these repositories.
     *
     * @param repositories The repositories a task declares.
     * @param extension What the project keeps for this adapter, sent only when it holds something,
     *     so a call to a plugin built before it reads as it always did.
     * @return The files.
     * @throws EcosystemRefused When it cannot answer.
     * @throws EcosystemException When the plugin failed, lacks the method, or answered a file that
     *     is no plain path inside the home.
     */
    public List<File> configure(final List<Repository> repositories, final Extension extension) {
        final ConfigureRequest request =
                new ConfigureRequest(
                        repositories.stream().map(EcosystemMapper::wire).toList(),
                        extension.isEmpty() ? null : new LinkedHashMap<>(extension.values()));
        return asked(
                callLimit,
                (client, bounds) -> client.configure(request, bounds),
                answer -> answer.files().stream().map(EcosystemMapper::own).toList(),
                why -> " answered files that cannot be placed: " + why);
    }

    /**
     * Asks which files the tool's settings need, for a project that keeps nothing for this adapter.
     *
     * @param repositories The repositories a task declares.
     * @return The files.
     * @throws EcosystemRefused When it cannot answer.
     * @throws EcosystemException As {@link #configure(List, Extension)}.
     */
    public List<File> configure(final List<Repository> repositories) {
        return configure(repositories, Extension.NONE);
    }

    @Override
    public void close() {
        final Process process = running.process();
        running.client().close();
        process.destroy();
        try {
            if (!process.waitFor(endWait.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        removeOwn();
    }

    /** Removes what this client made: its directory, and in it the socket its plugin bound. */
    private void removeOwn() {
        try {
            Files.deleteIfExists(socket);
            Files.deleteIfExists(own);
        } catch (IOException ex) {
            // Left for whoever removes the caller's directory.
        }
    }

    /** Starts the plugin, waits for it to listen, and completes the handshake. */
    private Running start() {
        final Process process;
        try {
            final ProcessBuilder builder =
                    new ProcessBuilder(
                                    BoundedCommand.of(
                                            BoundedCommand.ADAPTER,
                                            command(executable, socket, limits)))
                            .redirectErrorStream(true);
            // Nothing of Porelo's, whose environment may hold a secret. A native executable needs
            // none of it, a non-ASCII path included. A plugin for Resolve gets the proxy settings,
            // and
            // each where the collector is.
            builder.environment().clear();
            builder.environment().putAll(environment);
            process = builder.start();
        } catch (IOException ex) {
            throw new EcosystemException("Cannot start " + executable + ": " + ex.getMessage(), ex);
        }
        // It connects at the describe, inside its limit: a plugin that says it is ready and accepts
        // nobody blocks a connect.
        final HttpClient client =
                AdapterHttp.client(new HttpClient.Settings(socket, readyLimit, null), tracer);
        try {
            final Running started = new Running(process, client, awaitReady(process));
            this.description = checked(executable, described(started), known);
            return started;
        } catch (RuntimeException ex) {
            ended(process);
            client.close();
            try {
                Files.deleteIfExists(socket);
            } catch (IOException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex instanceof EcosystemException refused
                    ? refused
                    : fault(
                            executable + " failed to start: " + ex.getMessage(),
                            "it could not be started");
        }
    }

    /** Asks a started plugin what it is. */
    private AdapterDescription described(final Running started) {
        try {
            return AdapterHttp.describe(
                    started.client(), executable.toString(), AdapterHttp.within(readyLimit));
        } catch (AdapterRefused ex) {
            throw refused(executable, ex);
        } catch (ContractException ex) {
            throw fault(
                    executable + " failed to start: " + ex.error() + " " + ex.parameters(),
                    answeredError(ex));
        } catch (CallFailedException ex) {
            throw broken(started, ex, readyLimit);
        }
    }

    /** Returns the last checked describe of this program. */
    public AdapterDescription description() {
        return java.util.Objects.requireNonNull(description, "described at its start");
    }

    /**
     * Checks what a plugin says it is against the contracts and against its directory's name.
     *
     * @param executable The plugin.
     * @param described What it says it is.
     * @param known The contracts it is held to.
     * @return The checked describe.
     * @throws EcosystemException When it is refused, naming the plugin.
     */
    static AdapterDescription checked(
            final Path executable, final AdapterDescription described, final List<Contract> known) {
        final AdapterDescription held;
        try {
            held = described.checkedFor(EcosystemContracts.BUILD_TOOL.service(), known);
        } catch (AdapterRefused ex) {
            throw refused(executable, ex);
        }
        final String name = nameOf(executable);
        if (!name.equals(held.adapter())) {
            throw fault(
                    executable
                            + " calls itself '"
                            + held.adapter()
                            + "', and its directory is named '"
                            + name
                            + "'",
                    DESCRIBED_WRONGLY);
        }
        return held;
    }

    private static EcosystemException refused(final Path executable, final AdapterRefused refusal) {
        return fault(refusal.getMessage() + " (" + executable + ")", DESCRIBED_WRONGLY);
    }

    /** The name of an adapter: its directory's. */
    static String nameOf(final Path executable) {
        final Path directory = executable.getParent();
        return String.valueOf(
                directory == null ? executable.getFileName() : directory.getFileName());
    }

    /**
     * Makes a failure of what a plugin said: its words made plain, and no cause, which would carry
     * them unmade into whatever prints a stack trace.
     *
     * @param message What went wrong, which may hold them.
     * @param reason Why, which holds none of them but an error's name.
     */
    private static EcosystemException fault(final String message, final String reason) {
        return new EcosystemException(Wire.plain(message, MESSAGE), reason);
    }

    /** Makes a failure whose message says the reason alone. */
    private EcosystemException failed(final String reason) {
        return fault(executable + " failed: " + reason, reason);
    }

    /**
     * Asks one question, starting the plugin again first when its process has ended. After a call
     * without a whole answer the process is ended, so the next question starts it again rather than
     * reading this answer late.
     *
     * @param limit How long the answer may take.
     * @param question The question.
     * @param read Reads the answer, refusing what is none by {@link IllegalArgumentException}.
     * @param wrong Says that the answer is none, given why.
     */
    private <A, T> T asked(
            final Duration limit,
            final Question<A> question,
            final Function<A, T> read,
            final UnaryOperator<String> wrong) {
        if (!running.process().isAlive()) {
            running.client().close();
            running = start();
        }
        final Running asked = running;
        final A answer;
        try {
            answer = question.ask(new EcosystemClient(asked.client()), AdapterHttp.within(limit));
        } catch (ContractException ex) {
            throw heard(ex);
        } catch (CallFailedException ex) {
            final EcosystemException broken = broken(asked, ex, limit);
            throw ex.why() == CallFailedException.Why.UNREADABLE
                    ? fault(executable + wrong.apply(ex.getMessage()), UNREADABLE)
                    : broken;
        }
        try {
            return read.apply(answer);
        } catch (IllegalArgumentException ex) {
            throw fault(executable + wrong.apply(ex.getMessage()), UNREADABLE);
        }
    }

    /** Ends a plugin that gave no whole answer, and says why there is none. */
    private EcosystemException broken(
            final Running asked, final CallFailedException failure, final Duration limit) {
        final String reason =
                switch (failure.why()) {
                    case ANSWER_DEADLINE, WHOLE_DEADLINE -> notWithin(limit);
                    case UNREADABLE, TOO_LARGE, TOO_MANY_ANSWERS -> UNREADABLE;
                    default -> brokenOff(asked);
                };
        ended(asked.process());
        return failed(reason);
    }

    /**
     * Says why a connection broke: a plugin that crashed ends by itself, so it is given a moment to
     * before it is ended, as its own exit code is gone afterwards.
     */
    private String brokenOff(final Running asked) {
        try {
            if (asked.process().waitFor(endWait.toMillis(), TimeUnit.MILLISECONDS)) {
                return endedWith(asked.process(), "", asked.printed().afterItsEnd(endWait));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return "its connection broke before it answered";
    }

    private static String endedWith(
            final Process process, final String when, final @Nullable String error) {
        return "it ended with exit code " + process.exitValue() + when + named(error);
    }

    private static String named(final @Nullable String error) {
        return error == null ? "" : " (" + error + ")";
    }

    private static String notWithin(final Duration limit) {
        return "it did not answer within " + seconds(limit);
    }

    /** Names an error a plugin answered, and the error its message begins with; no other word. */
    private static String answeredError(final ContractException ex) {
        return (ERROR_NAME.matcher(ex.error()).matches()
                        ? "it answered the error " + ex.error()
                        : "it answered an error")
                + named(PrintedError.in(said(ex.parameters(), "message")));
    }

    /** Says what an error a plugin answered stands for. */
    private RuntimeException heard(final ContractException ex) {
        final Map<String, ?> said = ex.parameters();
        return switch (ex.error()) {
            case FunctionNotSupported.ERROR ->
                    new FunctionNotSupported(
                            ecosystem,
                            EcosystemContracts.BUILD_TOOL.service(),
                            Wire.plain(said(said, "function"), MESSAGE));
            case "OfferGone" -> new OfferGone(Wire.plain(said(said, "id"), MESSAGE));
            default -> {
                final EcosystemRefused.Reason reason = EcosystemRefused.Reason.of(ex.error());
                yield reason == null
                        ? failed(answeredError(ex))
                        : new EcosystemRefused(reason, Wire.plain(said(said, "detail"), MESSAGE));
            }
        };
    }

    /** What an error says under a name, "" when it says nothing. */
    private static String said(final Map<String, ?> said, final String name) {
        final Object value = said.get(name);
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * Waits for the ready line the plugin prints once its socket listens; whatever it said instead
     * is in the message.
     *
     * @return What reads on from there.
     */
    private PrintedError awaitReady(final Process process) {
        final InputStream output = process.getInputStream();
        final String said = bounded(process, () -> saidBeforeReady(output), readyLimit);
        if (said != null) {
            throw fault(
                    executable
                            + " exited without becoming ready"
                            + (said.isBlank() ? "" : ", saying: " + said),
                    endedUnready(process, said));
        }
        return PrintedError.of(output);
    }

    /**
     * Reads until a line starts with {@code ready}, by the byte, since a line need not ever end.
     *
     * @return {@code null} once ready; else the first of what it wrote before it ended.
     */
    private static @Nullable String saidBeforeReady(final InputStream output) {
        final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        try {
            int matched = 0;
            int each;
            while ((each = output.read()) != -1) {
                if (matched >= 0 && each == READY[matched]) {
                    matched++;
                    if (matched == READY.length) {
                        return null;
                    }
                } else {
                    matched = each == '\n' ? 0 : -1;
                }
                if (kept.size() < MESSAGE) {
                    kept.write(each);
                }
            }
        } catch (IOException ex) {
            // The plugin ended; what it said is all there is.
        }
        return kept.toString(StandardCharsets.UTF_8);
    }

    /** Says how a plugin ended that never became ready; its output ends just before it does. */
    private String endedUnready(final Process process, final String said) {
        final String when = " before it was ready";
        try {
            if (process.waitFor(endWait.toMillis(), TimeUnit.MILLISECONDS)) {
                return endedWith(process, when, PrintedError.in(said));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        return "it closed its output" + when;
    }

    /** Runs a step that is no call within a limit: a ready line waits without one. */
    private <T> T bounded(final Process process, final Supplier<T> step, final Duration limit) {
        final ExecutorService runner =
                Executors.newSingleThreadExecutor(
                        task -> {
                            final Thread thread = new Thread(task, "porelo-ecosystem-call");
                            thread.setDaemon(true);
                            return thread;
                        });
        try {
            return runner.submit(step::get).get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            process.destroyForcibly();
            throw failed(notWithin(limit));
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw fault(executable + " failed: " + ex.getCause(), "it could not be asked");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new EcosystemException("Interrupted while asking " + executable, ex);
        } finally {
            runner.shutdownNow();
        }
    }

    /** Ends a plugin's process and waits for it, so that it reads as ended at once. */
    private void ended(final Process process) {
        process.destroyForcibly();
        try {
            process.waitFor(endWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
