package org.fuin.porelo.agent.api;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.contracts.adapter.agent.AgentClient;
import org.fuin.porelo.contracts.adapter.agent.DefinitionAnswer;
import org.fuin.porelo.contracts.adapter.agent.DefinitionRequest;
import org.fuin.porelo.contracts.adapter.agent.EndedRequest;
import org.fuin.porelo.contracts.adapter.agent.ExtractCredentialAnswer;
import org.fuin.porelo.contracts.adapter.agent.ExtractCredentialRequest;
import org.fuin.porelo.contracts.adapter.agent.FindRequest;
import org.fuin.porelo.contracts.adapter.agent.FormatAnswer;
import org.fuin.porelo.contracts.adapter.agent.FormatLogAnswer;
import org.fuin.porelo.contracts.adapter.agent.FormatLogRequest;
import org.fuin.porelo.contracts.adapter.agent.FormatRequest;
import org.fuin.porelo.contracts.adapter.agent.NotSupported;
import org.fuin.porelo.contracts.adapter.agent.Operation;
import org.fuin.porelo.contracts.adapter.agent.ReadUsageAnswer;
import org.fuin.porelo.contracts.adapter.agent.ReadUsageRequest;
import org.fuin.porelo.contracts.adapter.agent.ToolEventsRequest;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Fault;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.contracts.http.MethodNotFound;
import org.fuin.porelo.wire.AdapterWords;
import org.fuin.porelo.wire.BoundedCommand;
import org.fuin.porelo.wire.ChosenEnvironment;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.fuin.porelo.wire.adapter.ContractFunctions;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * An agent binary installed on this machine.
 *
 * <p>Porelo never links an agent, so everything it knows comes from asking one. The process is
 * started on demand and stopped when the work is done: agents are used a handful of times per task,
 * and a resident process per installed agent would be cost with no matching benefit.
 *
 * <p><strong>The protocol version is checked before anything else.</strong> Porelo and the agents
 * ship as separate packages, so an untested combination is a matter of time; refusing it with a
 * clear message beats reading a field that means something else now.
 */
public class InstalledAgent implements AutoCloseable {

    /** How long to wait for a spawned agent to create its socket. */
    static final long READY_TIMEOUT_SECONDS = 10;

    /** How long a started agent may take to describe itself, or to say what it finds. */
    static final java.time.Duration READY_DEADLINE =
            java.time.Duration.ofSeconds(READY_TIMEOUT_SECONDS);

    /**
     * How long an agent may take for a method whose answer can rightly be slow: {@code
     * ContainerSetup}, which may prepare what the agent needs, and {@code Format}, asked for a
     * batch of lines. As long as a build reader may take for its question.
     */
    static final java.time.Duration SLOW_DEADLINE = java.time.Duration.ofSeconds(120);

    /** How long an agent asked to end has before it is killed. */
    static final java.time.Duration END_GRACE = java.time.Duration.ofSeconds(2);

    /**
     * Returns how long a started agent may take to say it is ready, to describe itself, or to say
     * what it finds.
     *
     * @param limits The factors.
     * @return {@link #READY_DEADLINE} under {@code machines}.
     */
    static java.time.Duration readyDeadline(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(READY_DEADLINE);
    }

    /**
     * Returns how long an agent may take for a method whose answer can rightly be slow.
     *
     * @param limits The factors.
     * @return {@link #SLOW_DEADLINE} under {@code services}.
     */
    static java.time.Duration slowDeadline(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.services(SLOW_DEADLINE);
    }

    /**
     * Returns how long an agent asked to end has before it is killed.
     *
     * @param limits The factors.
     * @return {@link #END_GRACE} under {@code machines}.
     */
    static java.time.Duration endGrace(final org.fuin.porelo.wire.LimitFactors limits) {
        return limits.machines(END_GRACE);
    }

    /**
     * Writes a limit in seconds, as a refusal names it.
     *
     * @param limit The limit.
     * @return Its seconds, with a fraction only when it has one.
     */
    static String seconds(final java.time.Duration limit) {
        return java.math.BigDecimal.valueOf(limit.toMillis(), 3)
                        .stripTrailingZeros()
                        .toPlainString()
                + " seconds";
    }

    private final java.time.Duration readyDeadline;

    private final java.time.Duration slowDeadline;

    private final java.time.Duration endGrace;

    private final Path executable;

    private final Path socket;

    private final Process process;

    /** The error of a call the contract gives to an agent that leaves its function out. */
    private static final String NOT_SUPPORTED = new NotSupported("").error();

    /** The error of a call an agent built against an older minor of the contract does not have. */
    private static final String METHOD_NOT_FOUND = new MethodNotFound("").error();

    private final @Nullable ClientTracer tracer;

    private final java.time.Duration callDeadline;

    private final AgentClient client;

    private final UsageCaller usageCaller;

    private final AgentDefinition definition;

    private final AdapterDescription description;

    /** What the agent wrote after its ready line, the last few thousand characters of it. */
    private final StringBuffer afterReady = new StringBuffer();

    /**
     * Returns a socket path no other lookup uses, in this process or another.
     *
     * <p>Named after the pid alone, two lookups at once shared it: the second adapter found the
     * first one's socket live and exited, the lookup listed no agent, and one finishing deleted the
     * path from under one still starting.
     *
     * @param executable The agent binary.
     * @param socketDirectory Directory the socket is created in.
     * @return The path.
     */
    static Path socketFor(final Path executable, final Path socketDirectory) {
        // The adapter's directory names it; the prefix makes every lookup's socket one that
        // lookupOf reads back and a prune can tell from a task's.
        final Path directory = executable.getParent();
        final String binary =
                directory == null
                        ? String.valueOf(executable.getFileName())
                        : String.valueOf(directory.getFileName());
        return socketDirectory.resolve(
                LOOKUP_PREFIX
                        + binary
                        + "-"
                        + ProcessHandle.current().pid()
                        + "-"
                        + LOOKUPS.incrementAndGet()
                        + ".sock");
    }

    /**
     * What the name of a lookup's socket starts with. It names a socket file in the runtime
     * directory, not an adapter: the prune of leftover sockets reads the process id out of names of
     * this shape, so it is kept apart from where adapters are found.
     */
    static final String LOOKUP_PREFIX = "porelo-agent-";

    /** Counts the lookups of this process, so each has a socket of its own. */
    private static final java.util.concurrent.atomic.AtomicLong LOOKUPS =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * Reads which process a lookup's socket was made for, from the name {@link #socketFor} gives
     * it.
     *
     * @param fileName A file name in a socket directory.
     * @return The pid of the process that made it, or empty when the name is not a lookup's socket.
     */
    public static java.util.OptionalLong lookupOf(final String fileName) {
        final java.util.regex.Matcher name = LOOKUP_SOCKET.matcher(fileName);
        return name.matches()
                ? java.util.OptionalLong.of(Long.parseLong(name.group(1)))
                : java.util.OptionalLong.empty();
    }

    /** What {@link #socketFor} names a socket: the agent binary, the pid, the lookup's count. */
    private static final java.util.regex.Pattern LOOKUP_SOCKET =
            java.util.regex.Pattern.compile(
                    java.util.regex.Pattern.quote(LOOKUP_PREFIX)
                            + "[^/]+-([1-9][0-9]{0,17})-[1-9][0-9]{0,17}\\.sock");

    /**
     * Starts an agent binary and completes its handshake, every time limit at its default.
     *
     * @param executable The agent binary.
     * @param socketDirectory Directory to create the socket in.
     * @throws AgentException If the agent cannot be started, or speaks a protocol this Porelo does
     *     not understand.
     */
    public InstalledAgent(Path executable, Path socketDirectory) {
        this(executable, socketDirectory, org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    /**
     * Starts an agent binary and completes its handshake.
     *
     * @param executable The agent binary.
     * @param socketDirectory Directory to create the socket in.
     * @param limits The factors its time limits follow.
     * @throws AgentException If the agent cannot be started, or speaks a protocol this Porelo does
     *     not understand.
     */
    public InstalledAgent(
            Path executable, Path socketDirectory, org.fuin.porelo.wire.LimitFactors limits) {
        this(executable, socketDirectory, limits, AgentContracts.KNOWN, null);
    }

    /**
     * Starts an agent binary and completes its handshake, every call to it traced.
     *
     * @param executable The agent binary.
     * @param socketDirectory Directory to create the socket in.
     * @param limits The factors its time limits follow.
     * @param tracer Asked at each call, and gives the trace the agent's spans continue.
     * @throws AgentException As without a tracer.
     */
    public InstalledAgent(
            Path executable,
            Path socketDirectory,
            org.fuin.porelo.wire.LimitFactors limits,
            ClientTracer tracer) {
        this(
                executable,
                socketDirectory,
                limits,
                AgentContracts.KNOWN,
                java.util.Objects.requireNonNull(tracer, "tracer"));
    }

    /** Starts with the contracts held by the caller, including a later minor in contract tests. */
    InstalledAgent(
            Path executable,
            Path socketDirectory,
            org.fuin.porelo.wire.LimitFactors limits,
            List<Contract> known) {
        this(executable, socketDirectory, limits, known, null);
    }

    private InstalledAgent(
            Path executable,
            Path socketDirectory,
            org.fuin.porelo.wire.LimitFactors limits,
            List<Contract> known,
            @Nullable ClientTracer tracer) {
        this.tracer = tracer;
        this.callDeadline = limits.call();
        this.readyDeadline = readyDeadline(limits);
        this.slowDeadline = slowDeadline(limits);
        this.endGrace = endGrace(limits);
        this.executable = executable;
        this.socket = socketFor(executable, socketDirectory);
        this.usageCaller =
                new UsageCaller(
                        () -> connected(executable, socket, callDeadline, tracer),
                        executable,
                        this.slowDeadline);

        try {
            Directories.create(socketDirectory);
            Files.deleteIfExists(socket);
            final ProcessBuilder builder =
                    new ProcessBuilder(
                                    BoundedCommand.of(
                                            BoundedCommand.ADAPTER,
                                            command(executable, socket, limits)))
                            .redirectErrorStream(true);
            ChosenEnvironment.handOnTelemetry(builder.environment());
            this.process = builder.start();
        } catch (IOException ex) {
            throw new AgentException("Cannot start " + executable + ": " + ex.getMessage(), ex);
        }

        HttpClient opened = null;
        try {
            awaitReady();
            opened = connected(executable, socket, callDeadline, tracer);
            this.client = new AgentClient(opened);
            final HttpClient describing = opened;
            this.description =
                    described(
                            () ->
                                    AgentCalls.asked(
                                                    executable,
                                                    "Describe",
                                                    readyDeadline,
                                                    () ->
                                                            AdapterHttp.describe(
                                                                    describing,
                                                                    executable.toString(),
                                                                    AdapterHttp.within(
                                                                            readyDeadline)))
                                            .checkedFor(AgentDirectory.SERVICE, known),
                            "describe itself");
            this.definition =
                    described(
                            () -> readDefinition(client, executable, readyDeadline),
                            "give its definition");
            if (!description.adapter().equals(definition.name())) {
                throw new AgentException(
                        executable
                                + " describes adapter "
                                + AdapterWords.shown(description.adapter())
                                + " but its definition names "
                                + AdapterWords.shown(definition.name()));
            }
        } catch (RuntimeException ex) {
            // Everything it left goes, and the failure is the agent's: as a failed call it
            // escaped the list, which threw the whole lookup away and left the agents started
            // before it running.
            process.destroyForcibly();
            if (opened != null) {
                opened.close();
            }
            try {
                Files.deleteIfExists(socket);
            } catch (IOException deleting) {
                // A socket left in the runtime directory is named for this lookup alone.
            }
            // What the program said is its own text: made printable and bounded, and carried by no
            // cause, which would print it unmade in a stack trace. A timeout says nothing of its.
            final String said = AdapterWords.shown(String.valueOf(ex.getMessage()));
            if (ex instanceof AgentException) {
                // A timeout keeps its cause, which carries no word of the program's: a caller tells
                // a refusal that may pass from one that lasts by it.
                throw ex.getCause() instanceof java.util.concurrent.TimeoutException late
                        ? new AgentException(said, late)
                        : new AgentException(said);
            }
            throw new AgentException(executable + " failed to start: " + said);
        }
    }

    /**
     * Returns the command that starts an agent: the one place it is said.
     *
     * @param executable The agent binary.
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
     * Keeps reading what the agent writes after its ready line, on a thread of its own, until it
     * ends.
     *
     * <p>Read rather than closed: closed, an agent that wrote one more line met a broken pipe, and
     * what it wrote is what says why it did not answer. The last few thousand characters are kept
     * for that.
     */
    private void drain(BufferedReader reader) {
        Thread.ofPlatform()
                .daemon()
                .name("porelo-agent-output")
                .start(
                        () -> {
                            try (reader) {
                                final char[] chunk = new char[1024];
                                int read;
                                while ((read = reader.read(chunk)) >= 0) {
                                    synchronized (afterReady) {
                                        afterReady.append(chunk, 0, read);
                                        if (afterReady.length() > 4096) {
                                            afterReady.delete(0, afterReady.length() - 4096);
                                        }
                                    }
                                }
                            } catch (IOException ex) {
                                // The agent ended, or was ended.
                            }
                        });
    }

    private void awaitReady() {

        // Waiting for the line the agent prints rather than polling for the socket file: the file
        // appears before bind() returns, so polling can connect to a socket nobody is listening on.
        final StringBuilder said = new StringBuilder();
        boolean exited = false;

        final BufferedReader reader =
                new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        boolean draining = false;
        try {
            final long deadline = System.nanoTime() + readyDeadline.toNanos();
            // Character by character, only what is there: a whole line was read once anything was
            // ready, and an adapter that printed a word with no line end and hung held every task
            // start for ever.
            final StringBuilder line = new StringBuilder();
            while (System.nanoTime() < deadline) {
                while (reader.ready()) {
                    final int c = reader.read();
                    if (c < 0) {
                        exited = true;
                        break;
                    }
                    if (c != '\n') {
                        if (line.length() < 4096) {
                            line.append((char) c);
                        }
                        continue;
                    }
                    if (line.toString().startsWith("ready ")) {
                        drain(reader);
                        draining = true;
                        return;
                    }
                    // Whatever it said instead is the diagnostic worth reporting.
                    said.append(said.isEmpty() ? "" : "; ").append(line.toString().strip());
                    line.setLength(0);
                }
                if (exited) {
                    break;
                }
                if (!process.isAlive()) {
                    exited = true;
                    break;
                }
                // Sleeping, not spinning. This was 'Thread.onSpinWait()', which burns a core for as
                // long as the agent takes to answer - up to the whole timeout for one that hangs,
                // on every launch and for every agent asked. A millisecond costs nothing against a
                // process that is starting and bounds the waste at a thousand wakeups.
                try {
                    Thread.sleep(1);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    exited = true;
                    break;
                }
            }
        } catch (IOException ex) {
            throw new AgentException("Cannot read from " + executable, ex);
        } finally {
            if (!draining) {
                try {
                    reader.close();
                } catch (IOException ex) {
                    // Closing the pipe of a process being given up on.
                }
            }
        }

        process.destroyForcibly();

        // A binary that died immediately and one that hung are different problems, and saying "did
        // not become ready within 10 seconds" about the first sends an operator looking for a slow
        // agent when they have a crashing one.
        if (exited) {
            throw new AgentException(
                    executable
                            + (BoundedCommand.exhausted(said.toString())
                                    ? " " + BoundedCommand.reached(BoundedCommand.ADAPTER)
                                    : " exited without becoming ready")
                            + (said.isEmpty() ? "" : ", saying: " + said));
        }
        throw new AgentException(
                executable + " did not become ready within " + seconds(readyDeadline),
                new java.util.concurrent.TimeoutException("not ready"));
    }

    /**
     * Runs a step that asks the agent within the deadline a start has, and says what is known of it
     * when the answer did not come.
     */
    private <T> T described(final java.util.function.Supplier<T> step, final String asked) {
        try {
            return step.get();
        } catch (AgentCallFailed ex) {
            if (!(ex.getCause() instanceof java.util.concurrent.TimeoutException late)) {
                throw ex;
            }
            throw new AgentException(
                    executable
                            + " did not "
                            + asked
                            + " within "
                            + seconds(readyDeadline)
                            + diagnosis(process.isAlive(), afterReady.toString()),
                    late);
        }
    }

    /**
     * Says what is known of an agent that did not answer in time: whether it still runs, and what
     * it wrote after it said it was ready - what tells a slow agent from a stuck one from a dead
     * one.
     *
     * @param alive Whether its process still runs.
     * @param said What it wrote since its ready line.
     * @return The words to add to the refusal.
     */
    static String diagnosis(boolean alive, String said) {
        final String last = said.strip();
        return (alive
                        ? " (still running"
                        : BoundedCommand.exhausted(last)
                                ? " (it " + BoundedCommand.reached(BoundedCommand.ADAPTER)
                                : " (it had exited")
                + "; since it was ready it wrote "
                + (last.isEmpty() ? "nothing" : "'" + last.replaceAll("\\p{Cntrl}+", " ") + "'")
                + ")";
    }

    private static HttpClient client(
            final Path socket,
            final java.time.Duration within,
            final @Nullable ClientTracer tracer) {
        return AdapterHttp.client(new HttpClient.Settings(socket, within, null), tracer);
    }

    /** Opens a connection to an agent. */
    private static HttpClient connected(
            final Path executable,
            final Path socket,
            final java.time.Duration within,
            final @Nullable ClientTracer tracer) {
        final HttpClient opened = client(socket, within, tracer);
        try {
            return AgentCalls.asked(executable, "a connection", within, opened::connect);
        } catch (RuntimeException ex) {
            opened.close();
            throw ex;
        }
    }

    /**
     * Makes a call an agent built against an older minor of the contract may not have.
     *
     * @param call The call.
     * @return The answer, or empty when the agent has no such call, so it cannot say: never
     *     "nothing found".
     * @throws AgentCallFailed On any other error: a real failure is not read as an old agent.
     */
    static <T> Optional<T> ifThere(final java.util.function.Supplier<T> call) {
        try {
            return Optional.of(call.get());
        } catch (AgentCallFailed ex) {
            if (METHOD_NOT_FOUND.equals(ex.errorName())) {
                return Optional.empty();
            }
            throw ex;
        }
    }

    private static AgentDefinition readDefinition(
            final AgentClient client, final Path executable, final java.time.Duration deadline) {
        return AgentRecords.definition(
                AgentCalls.asked(
                                executable,
                                "Definition",
                                deadline,
                                () -> definition(client, AdapterHttp.within(deadline)))
                        .definition());
    }

    /** Asks for the definition; one out of shape is refused by the name of the member. */
    private static DefinitionAnswer definition(final AgentClient client, final Limits limits)
            throws CallFailedException {
        final List<Fault> faults = new ArrayList<>();
        try {
            return client.http()
                    .call(
                            Operation.DEFINITION,
                            new DefinitionRequest(),
                            sent -> {
                                final Reading<DefinitionAnswer> read = DefinitionAnswer.read(sent);
                                faults.addAll(read.faults());
                                return read;
                            },
                            limits)
                    .value();
        } catch (CallFailedException ex) {
            if (faults.isEmpty()) {
                throw ex;
            }
            throw AgentRecords.refused(faults);
        }
    }

    /**
     * Refuses a call whose function the describe leaves out before invoking the supplied one; the
     * function is read from the contract.
     */
    static <T extends @Nullable Object> T supported(
            final AdapterDescription description,
            final String call,
            final java.util.function.Supplier<T> asking) {
        description.requireCall(AgentContracts.AGENT, call);
        try {
            return asking.get();
        } catch (AgentCallFailed ex) {
            if (NOT_SUPPORTED.equals(ex.errorName())) {
                throw new FunctionNotSupported(
                        description.adapter(),
                        AgentContracts.AGENT.service(),
                        ContractFunctions.covering(AgentContracts.AGENT, call).getFirst().name());
            }
            throw ex;
        }
    }

    /** Returns the checked services and functions this program described. */
    public AdapterDescription description() {
        return description;
    }

    /**
     * Returns the definition this agent reported.
     *
     * @return The definition.
     */
    public AgentDefinition definition() {
        return definition;
    }

    /**
     * Returns the agent's name.
     *
     * @return Name.
     */
    public String name() {
        return definition.name();
    }

    /**
     * Returns the binary this agent was loaded from.
     *
     * @return Executable path.
     */
    public Path executable() {
        return executable;
    }

    /**
     * Asks the agent to read its credential.
     *
     * @param configDirectory Directory the agent wrote its config into.
     * @return The credential, or empty if it has not been logged in.
     */
    public Optional<Credential> extractCredential(Path configDirectory) {
        return extractCredential(configDirectory, null);
    }

    /**
     * Asks the agent to read its credential for one provider.
     *
     * @param configDirectory Directory the agent wrote its config into.
     * @param provider The provider asked for, sent only when given; or {@code null}.
     * @return The credential, naming its provider where the agent does, or empty if it holds none.
     */
    public Optional<Credential> extractCredential(Path configDirectory, @Nullable String provider) {
        final Optional<Credential> found =
                supported(
                        description,
                        "ExtractCredential",
                        () ->
                                credentialOf(
                                        asked(
                                                "ExtractCredential",
                                                callDeadline,
                                                () ->
                                                        client.extractCredential(
                                                                new ExtractCredentialRequest(
                                                                        configDirectory.toString(),
                                                                        provider),
                                                                AdapterHttp.within(
                                                                        callDeadline)))));
        // A kind the agent's describe leaves out is refused by name, as the agent's own text made
        // plain: the credential is never stored under a kind the agent does not take.
        found.ifPresent(
                credential ->
                        description.requireTakes(
                                AgentContracts.AGENT.service(),
                                AdapterWords.shown(credential.type())));
        return found;
    }

    /** An agent's answer named a provider in a form no provider's name can have. */
    public static final class UnusableProvider extends AgentException {

        private static final long serialVersionUID = 1L;

        UnusableProvider() {
            super("this agent named its credential's provider in a form no name can have");
        }
    }

    /** Never echoed: what an agent sent is printed and returned only once it reads as a name. */
    private static void requireUsable(final String named) {
        if (named.getBytes(StandardCharsets.UTF_8).length > 4096
                || named.chars().anyMatch(Character::isISOControl)) {
            throw new UnusableProvider();
        }
    }

    /**
     * Asks the agent what it finds of itself on this machine, within the limit a start has.
     *
     * <p>Over a connection of its own: a call that outlives its deadline closes the connection it
     * was asked on, and the start that goes on needs the agent's connection.
     *
     * @param configDirectory The directory the definition declares, expanded.
     * @return The findings, in the tool's order; one that cannot say when the agent has no such
     *     method.
     * @throws RuntimeException If it failed some other way, which is not read as an old agent.
     */
    public List<Finding> find(final Path configDirectory) {
        return described(() -> found(configDirectory), "say what it finds");
    }

    private List<Finding> found(final Path configDirectory) {
        final HttpClient own = client(socket, readyDeadline, tracer);
        try {
            final AgentClient finding = new AgentClient(own);
            final FindRequest request = new FindRequest(configDirectory.toString());
            return askedIfThere(
                            "Find",
                            readyDeadline,
                            () -> finding.find(request, AdapterHttp.within(readyDeadline)))
                    .map(AgentRecords::findings)
                    .orElseGet(() -> List.of(Finding.cannotSay()));
        } finally {
            own.close();
        }
    }

    private <T extends @Nullable Object> T asked(
            final String call,
            final java.time.@Nullable Duration within,
            final AgentCalls.Asking<T> asking) {
        return AgentCalls.asked(executable, call, within, asking);
    }

    /** Asks what the describe must name and an agent of an older minor may still not have. */
    private <T> Optional<T> askedIfThere(
            final String call, final java.time.Duration within, final AgentCalls.Asking<T> asking) {
        return supported(description, call, () -> ifThere(() -> asked(call, within, asking)));
    }

    /**
     * Reads an agent's answer to {@code ExtractCredential}.
     *
     * @param answer The answer.
     * @return The credential, or empty.
     * @throws UnusableProvider If it names its provider in a form no name can have.
     */
    static Optional<Credential> credentialOf(final ExtractCredentialAnswer answer) {
        final Optional<Credential> found = AgentRecords.credential(answer);
        found.map(Credential::provider).ifPresent(InstalledAgent::requireUsable);
        return found;
    }

    /**
     * Asks the agent what it needs placed in a container before it starts.
     *
     * @param context What the agent is told about this task.
     * @return Files to write, possibly empty.
     */
    public List<ContainerFile> containerSetup(SetupContext context) {
        if (!description.serves(AgentContracts.AGENT, "ContainerSetup")) {
            // An agent that does not serve it needs no file placed, attended or not.
            return List.of();
        }
        if (!context.credentialType().isEmpty()) {
            // Before its secret is read into a call: a kind the agent's describe does not name is
            // not lent to it.
            description.requireTakes(AgentContracts.AGENT.service(), context.credentialType());
        }
        return supported(
                description,
                "ContainerSetup",
                () ->
                        AgentRecords.files(
                                asked(
                                        "ContainerSetup",
                                        slowDeadline,
                                        () ->
                                                client.containerSetup(
                                                        AgentRecords.request(context),
                                                        AdapterHttp.within(slowDeadline)))));
    }

    /**
     * Asks the agent to build a command line.
     *
     * @param request What to run.
     * @return Command and arguments.
     */
    public List<String> buildCommand(RunRequest request) {

        return asked(
                        "BuildCommand",
                        callDeadline,
                        () ->
                                client.buildCommand(
                                        AgentRecords.request(request),
                                        AdapterHttp.within(callDeadline)))
                .command();
    }

    /**
     * Asks the agent to format a log file.
     *
     * @param source File holding the agent's raw output.
     * @param line Receives each formatted line.
     */
    public void formatLog(Path source, java.util.function.Consumer<String> line) {
        if (!description.serves(AgentContracts.AGENT, "FormatLog")) {
            // An agent that does not format shows its output as it is.
            try {
                java.nio.file.Files.readAllLines(source).forEach(line);
            } catch (java.io.IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
            return;
        }
        supported(
                description,
                "FormatLog",
                () -> {
                    // A stream may rightly be quiet for longer than a call answered once, and it
                    // holds its connection to its end, so it has one of its own.
                    final HttpClient own = client(socket, callDeadline, tracer);
                    try {
                        asked(
                                        "FormatLog",
                                        null,
                                        () ->
                                                Optional.ofNullable(
                                                        new AgentClient(own)
                                                                .formatLog(
                                                                        new FormatLogRequest(
                                                                                source.toString()),
                                                                        AdapterHttp.stream(),
                                                                        each -> {
                                                                            shown(
                                                                                    each.value(),
                                                                                    line);
                                                                            return true;
                                                                        })))
                                .ifPresent(last -> shown(last, line));
                    } finally {
                        own.close();
                    }
                    return null;
                });
    }

    private static void shown(
            final FormatLogAnswer answer, final java.util.function.Consumer<String> line) {
        if (answer.line() != null) {
            line.accept(answer.line());
        }
    }

    /**
     * Asks the agent to format lines of its output in place.
     *
     * @param lines Lines of its raw output.
     * @return Each line as the agent shows it, or {@code null} for a line it hides; the lines as
     *     they are from an agent that does not format them.
     */
    public List<@Nullable String> format(List<String> lines) {
        if (!description.serves(AgentContracts.AGENT, "Format")) {
            return new ArrayList<>(lines);
        }
        final FormatRequest request = new FormatRequest(lines);
        final List<@Nullable String> shown =
                askedIfThere(
                                "Format",
                                slowDeadline,
                                () -> client.format(request, AdapterHttp.within(slowDeadline)))
                        .map(FormatAnswer::lines)
                        .orElseGet(List::of);
        // An agent built before the method shows its lines as they are.
        return shown.size() == lines.size() ? shown : new ArrayList<>(lines);
    }

    /**
     * Asks the agent whether a line of its output is the end of its run.
     *
     * @param line One line of its raw output.
     * @return How the run ended, or {@code null} for a line that is not its end, or for an agent
     *     that does not say.
     */
    public @Nullable AgentEnd ended(String line) {
        // An agent built before the method says nothing about its end, as before.
        final EndedRequest request = new EndedRequest(line);
        return askedIfThere(
                        "Ended",
                        callDeadline,
                        () -> client.ended(request, AdapterHttp.within(callDeadline)))
                .map(AgentRecords::ended)
                .orElse(null);
    }

    /**
     * Asks the agent to read one answer's usage from what Porelo's proxy observed.
     *
     * <p>One call at a time, over a connection of its own: a call that fails or runs late is
     * followed by one over a new connection. Bounded by the agent's call limit; an agent that is
     * slow, fails or answers out of shape is a failure here, which the caller records as usage
     * unknown.
     *
     * @param target The request's path and query.
     * @param request The request body as sent upstream, decoded.
     * @param stream Whether the answer was an event stream.
     * @param events The event blocks in order, or one element holding the whole body.
     * @param status The answer's HTTP status as the provider sent it.
     * @param headers The response headers the definition's usage section names, by lower case name;
     *     no other.
     * @return The usage, or {@code null} when the agent reads no such answer.
     * @throws FunctionNotSupported When the agent's describe leaves {@code read-usage} out.
     * @throws AgentException When the agent does not answer in time, fails or answers out of shape.
     */
    public @Nullable AnswerUsage readUsage(
            String target,
            String request,
            boolean stream,
            List<String> events,
            int status,
            Map<String, String> headers) {
        return supported(
                description,
                "ReadUsage",
                () ->
                        usageCaller.read(
                                new ReadUsageRequest(
                                        target, request, stream, events, status, headers)));
    }

    static @Nullable AnswerUsage readUsage(
            final AgentClient client,
            final Path executable,
            final java.time.Duration deadline,
            final ReadUsageRequest request) {
        final ReadUsageAnswer answer;
        try {
            answer =
                    AgentCalls.asked(
                            executable,
                            "ReadUsage",
                            deadline,
                            () -> client.readUsage(request, AdapterHttp.within(deadline)));
        } catch (AgentCallFailed ex) {
            if (NOT_SUPPORTED.equals(ex.errorName())) {
                throw ex;
            }
            // Without the exception's words: they may hold the answer's bytes.
            throw new AgentException(executable + " did not answer read-usage");
        }
        if (answer.usage() == null) {
            return null;
        }
        try {
            return AgentRecords.usage(answer.usage());
        } catch (IllegalArgumentException ex) {
            throw new AgentException(
                    executable + " answered read-usage out of shape: " + ex.getMessage());
        }
    }

    /**
     * Asks the agent which tool calls lines of its output start or end.
     *
     * @param lines Lines of its raw output, in their order.
     * @return The events, each naming the index of its line; empty when the agent has no such
     *     method, which is "this agent cannot say" and never "no tool ran".
     */
    public Optional<List<ToolEvent>> toolEvents(final List<String> lines) {
        final ToolEventsRequest request = new ToolEventsRequest(lines);
        return askedIfThere(
                        "ToolEvents",
                        callDeadline,
                        () -> client.toolEvents(request, AdapterHttp.within(callDeadline)))
                .map(answer -> AgentRecords.toolEvents(answer, lines.size()));
    }

    @Override
    public void close() {
        usageCaller.close();
        client.http().close();
        process.destroy();
        try {
            if (!process.waitFor(endGrace.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        try {
            Files.deleteIfExists(socket);
        } catch (IOException ex) {
            // The next start unlinks first.
        }
    }
}
