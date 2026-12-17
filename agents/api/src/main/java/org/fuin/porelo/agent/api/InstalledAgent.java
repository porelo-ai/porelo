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
import org.fuin.porelo.wire.AdapterWords;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkClient;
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

    private static final String METHOD_NOT_FOUND = "org.varlink.service.MethodNotFound";

    private final VarlinkClient client;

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
        this(executable, socketDirectory, limits, AgentContracts.KNOWN);
    }

    /** Starts with the contracts held by the caller, including a later minor in contract tests. */
    InstalledAgent(
            Path executable,
            Path socketDirectory,
            org.fuin.porelo.wire.LimitFactors limits,
            List<ServiceContract> known) {
        this.readyDeadline = readyDeadline(limits);
        this.slowDeadline = slowDeadline(limits);
        this.endGrace = endGrace(limits);
        this.executable = executable;
        this.socket = socketFor(executable, socketDirectory);
        this.usageCaller =
                new UsageCaller(
                        () -> new VarlinkClient(socket, limits), executable, this.slowDeadline);

        try {
            Directories.create(socketDirectory);
            Files.deleteIfExists(socket);
            this.process =
                    new ProcessBuilder(command(executable, socket, limits))
                            .redirectErrorStream(true)
                            .start();
        } catch (IOException ex) {
            throw new AgentException("Cannot start " + executable, ex);
        }

        VarlinkClient opened = null;
        try {
            awaitReady();
            opened = new VarlinkClient(socket, limits);
            this.client = opened;
            this.description =
                    described(
                            () ->
                                    checkedDescription(
                                            executable,
                                            client.call(
                                                    AdapterProtocol.DESCRIBE,
                                                    Map.of(),
                                                    readyDeadline),
                                            known),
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
            // Everything it left goes, and the failure is the agent's: as a VarlinkException it
            // escaped the list, which threw the whole lookup away and left the agents started
            // before it running.
            process.destroyForcibly();
            if (opened != null) {
                try {
                    opened.close();
                } catch (IOException closing) {
                    // Closing a connection to a process just ended.
                }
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
                throw ex.getCause()
                                instanceof org.fuin.porelo.wire.varlink.VarlinkTimeoutException late
                        ? new AgentException(said, late)
                        : ex.getCause() instanceof java.util.concurrent.TimeoutException late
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
                            + " exited without becoming ready"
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
        } catch (org.fuin.porelo.wire.varlink.VarlinkTimeoutException ex) {
            throw new AgentException(
                    executable
                            + " did not "
                            + asked
                            + " within "
                            + seconds(readyDeadline)
                            + diagnosis(process.isAlive(), afterReady.toString()),
                    ex);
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
        return (alive ? " (still running" : " (it had exited")
                + "; since it was ready it wrote "
                + (last.isEmpty() ? "nothing" : "'" + last.replaceAll("\\p{Cntrl}+", " ") + "'")
                + ")";
    }

    /** What an agent answered to a method it may not have. */
    public sealed interface Answer {

        /**
         * It answered.
         *
         * @param reply The reply's parameters.
         */
        record Answered(Map<String, Object> reply) implements Answer {}

        /**
         * It has no such method, so it cannot say. Never "nothing found".
         *
         * @param method The method asked.
         */
        record CannotSay(String method) implements Answer {}
    }

    /**
     * Calls a method an agent built against an older contract may lack.
     *
     * @param client The connection to the agent.
     * @param method The method.
     * @param parameters Its parameters.
     * @return The answer, or {@link Answer.CannotSay} when the agent has no such method.
     * @throws org.fuin.porelo.wire.varlink.VarlinkException On any other error: a real failure is
     *     not read as an old agent.
     */
    static Answer optional(
            final VarlinkClient client, final String method, final Map<String, Object> parameters) {
        try {
            // Within the deadline the client was connected with.
            return new Answer.Answered(client.call(method, parameters));
        } catch (org.fuin.porelo.wire.varlink.VarlinkException ex) {
            if (METHOD_NOT_FOUND.equals(ex.getErrorName())) {
                return new Answer.CannotSay(method);
            }
            throw ex;
        }
    }

    /**
     * Calls a method an agent built against an older contract may lack, within a deadline.
     *
     * @param client The connection to the agent.
     * @param method The method.
     * @param parameters Its parameters.
     * @param deadline How long the answer may take.
     * @return The answer, or {@link Answer.CannotSay} when the agent has no such method.
     * @throws org.fuin.porelo.wire.varlink.VarlinkTimeoutException When no answer came in time.
     */
    static Answer optional(
            final VarlinkClient client,
            final String method,
            final Map<String, Object> parameters,
            final java.time.Duration deadline) {
        try {
            return new Answer.Answered(client.call(method, parameters, deadline));
        } catch (org.fuin.porelo.wire.varlink.VarlinkException ex) {
            if (METHOD_NOT_FOUND.equals(ex.getErrorName())) {
                return new Answer.CannotSay(method);
            }
            throw ex;
        }
    }

    /**
     * Calls a method this agent may lack.
     *
     * @param method The method.
     * @param parameters Its parameters.
     * @return The answer, or {@link Answer.CannotSay} when the agent has no such method.
     */
    public Answer optional(final String method, final Map<String, Object> parameters) {
        final String prefix = AgentProtocol.INTERFACE + ".";
        final String name = method.startsWith(prefix) ? method.substring(prefix.length()) : "";
        if (AgentContracts.AGENT.covering(name).isEmpty()) {
            throw new AgentException("Unknown agent method " + method);
        }
        return supported(description, name, () -> optional(client, method, parameters));
    }

    private static AgentDefinition readDefinition(
            VarlinkClient client, Path executable, java.time.Duration deadline) {
        final Map<String, Object> answer =
                client.call(AgentContracts.AGENT.wireName("Definition"), Map.of(), deadline);
        if (!(answer.get("definition") instanceof Map<?, ?> definition)) {
            throw new AgentException(executable + " returned no definition");
        }
        return AgentDefinitionJson.read(definition);
    }

    /** Checks a program's common description before any service call. */
    static org.fuin.porelo.wire.adapter.AdapterDescription checkedDescription(
            Path executable, Map<String, Object> answer) {
        return checkedDescription(executable, answer, AgentContracts.KNOWN);
    }

    /** Checks against the contracts the caller holds. */
    static AdapterDescription checkedDescription(
            Path executable, Map<String, Object> answer, List<ServiceContract> known) {
        return org.fuin.porelo.wire.adapter.AdapterDescription.parse(answer, executable.toString())
                .checkedFor(AgentDirectory.SERVICE, known);
    }

    /**
     * Refuses a call of a method whose function the describe leaves out before invoking the
     * supplied call; the function is read from the contract's table.
     */
    static <T> T supported(
            org.fuin.porelo.wire.adapter.AdapterDescription description,
            String method,
            java.util.function.Supplier<T> call) {
        description.requireCall(AgentContracts.AGENT, method);
        try {
            return call.get();
        } catch (org.fuin.porelo.wire.varlink.VarlinkException ex) {
            if (AgentProtocol.NOT_SUPPORTED.equals(ex.getErrorName())) {
                throw new FunctionNotSupported(
                        description.adapter(),
                        AgentContracts.AGENT.name(),
                        AgentContracts.AGENT.covering(method).getFirst().name());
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
                                        client.call(
                                                AgentContracts.AGENT.wireName("ExtractCredential"),
                                                extractParameters(configDirectory, provider))));
        // A kind the agent's describe leaves out is refused by name, as the agent's own text made
        // plain: the credential is never stored under a kind the agent does not take.
        found.ifPresent(
                credential ->
                        description.requireTakes(
                                AgentContracts.AGENT.name(),
                                AdapterWords.shown(credential.type())));
        return found;
    }

    /**
     * Returns what is asked of an agent for its credential.
     *
     * @param configDirectory Directory the agent wrote its config into.
     * @param provider The provider asked for, or {@code null}.
     * @return The parameters.
     */
    static Map<String, Object> extractParameters(Path configDirectory, @Nullable String provider) {
        return provider == null
                ? Map.of("configDirectory", configDirectory.toString())
                : Map.of("configDirectory", configDirectory.toString(), "provider", provider);
    }

    /** An agent's answer named a provider in a form no provider's name can have. */
    public static final class UnusableProvider extends AgentException {

        private static final long serialVersionUID = 1L;

        UnusableProvider() {
            super("this agent named its credential's provider in a form no name can have");
        }
    }

    /** Never echoed: what an agent sent is printed and returned only once it reads as a name. */
    private static String usable(final String named) {
        if (named.getBytes(StandardCharsets.UTF_8).length > 4096
                || named.chars().anyMatch(Character::isISOControl)) {
            throw new UnusableProvider();
        }
        return named;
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
        return supported(
                description,
                "Find",
                () ->
                        described(
                                () -> {
                                    try (VarlinkClient own =
                                            new VarlinkClient(socket, readyDeadline)) {
                                        return switch (optional(
                                                own,
                                                AgentContracts.AGENT.wireName("Find"),
                                                Map.of(
                                                        "configDirectory",
                                                        configDirectory.toString()),
                                                readyDeadline)) {
                                            case Answer.Answered answered ->
                                                    findings(answered.reply());
                                            case Answer.CannotSay cannotSay ->
                                                    List.of(Finding.cannotSay());
                                        };
                                    } catch (IOException closing) {
                                        throw new AgentException(
                                                executable + " could not be asked what it finds");
                                    }
                                },
                                "say what it finds"));
    }

    /**
     * Reads an agent's answer to {@code Find}.
     *
     * @param answer The answer.
     * @return The findings it holds that are usable, in its order.
     */
    static List<Finding> findings(final Map<String, Object> answer) {
        if (!(answer.get("findings") instanceof List<?> raw)) {
            return List.of();
        }
        final List<Finding> kept = new java.util.ArrayList<>();
        for (final Object entry : raw) {
            final Finding finding = entry == null ? null : Finding.read(entry);
            if (finding != null) {
                kept.add(finding);
            }
        }
        return List.copyOf(kept);
    }

    /**
     * Reads an agent's answer to {@code ExtractCredential}.
     *
     * @param answer The answer.
     * @return The credential, or empty.
     */
    static Optional<Credential> credentialOf(Map<String, Object> answer) {
        if (!Boolean.TRUE.equals(answer.get("found"))) {
            return Optional.empty();
        }
        return Optional.of(
                new Credential(
                        String.valueOf(answer.get("type")),
                        String.valueOf(answer.get("secret")),
                        attributes(answer.get("attributes")),
                        answer.get("provider") instanceof String named ? usable(named) : null));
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
            description.requireTakes(AgentContracts.AGENT.name(), context.credentialType());
        }
        return supported(
                description, "ContainerSetup", () -> containerSetup(client, context, slowDeadline));
    }

    /**
     * Asks an agent what it needs placed in a container before it starts, within {@link
     * #SLOW_DEADLINE}.
     *
     * @param client The connection to the agent.
     * @param context What the agent is told about this task.
     * @return Files to write, possibly empty.
     */
    static List<ContainerFile> containerSetup(
            final VarlinkClient client, final SetupContext context) {
        return containerSetup(client, context, SLOW_DEADLINE);
    }

    /**
     * Asks an agent what it needs placed in a container before it starts, within a deadline.
     *
     * @param client The connection to the agent.
     * @param context What the agent is told about this task.
     * @param deadline How long the answer may take.
     * @return Files to write, possibly empty.
     * @throws org.fuin.porelo.wire.varlink.VarlinkTimeoutException When no answer came in time,
     *     which fails the start rather than holding it.
     */
    static List<ContainerFile> containerSetup(
            final VarlinkClient client,
            final SetupContext context,
            final java.time.Duration deadline) {

        final Map<String, Object> answer =
                client.call(
                        AgentContracts.AGENT.wireName("ContainerSetup"),
                        context.parameters(),
                        deadline);

        final List<ContainerFile> files = new java.util.ArrayList<>();
        if (answer.get("files") instanceof List<?> list) {
            for (final Object element : list) {
                if (element instanceof Map<?, ?> entry) {
                    files.add(
                            new ContainerFile(
                                    String.valueOf(entry.get("path")),
                                    String.valueOf(entry.get("content")),
                                    Boolean.TRUE.equals(entry.get("ownerOnly"))));
                }
            }
        }
        return List.copyOf(files);
    }

    /**
     * Asks the agent to build a command line.
     *
     * @param request What to run.
     * @return Command and arguments.
     */
    public List<String> buildCommand(RunRequest request) {

        final Object command =
                client.call(AgentContracts.AGENT.wireName("BuildCommand"), parameters(request))
                        .get("command");
        if (!(command instanceof List<?> list)) {
            throw new AgentException(name() + " returned no command");
        }
        final List<String> result = new ArrayList<>();
        list.forEach(item -> result.add(String.valueOf(item)));
        return List.copyOf(result);
    }

    /**
     * Returns a request as the parameters of a {@code BuildCommand} call.
     *
     * @param request What to run.
     * @return Parameters, an absent value left out.
     */
    static Map<String, Object> parameters(RunRequest request) {
        final Map<String, Object> parameters = new java.util.LinkedHashMap<>();
        parameters.put("prompt", request.prompt());
        if (request.model() != null) {
            parameters.put("model", request.model());
        }
        if (request.maxTurns() != null) {
            parameters.put("maxTurns", request.maxTurns());
        }
        if (request.resumeSession() != null) {
            parameters.put("resumeSession", request.resumeSession());
        }
        parameters.put("verbose", Boolean.valueOf(request.verbose()));
        parameters.put("machineReadable", Boolean.valueOf(request.machineReadable()));
        // Always sent, 0 too, so an adapter acts on the task's number and never on a default.
        parameters.put("subagents", Integer.valueOf(request.subagents()));
        return parameters;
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
                    client.callMore(
                            AgentContracts.AGENT.wireName("FormatLog"),
                            Map.of("source", source.toString()),
                            reply -> {
                                if (reply.get("line") instanceof String text) {
                                    line.accept(text);
                                }
                                return true;
                            });
                    return null;
                });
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
        return supported(description, "Format", () -> format(client, lines, slowDeadline));
    }

    static List<@Nullable String> format(final VarlinkClient client, final List<String> lines) {
        return format(client, lines, SLOW_DEADLINE);
    }

    static List<@Nullable String> format(
            final VarlinkClient client,
            final List<String> lines,
            final java.time.Duration deadline) {
        // An agent built before the method shows its lines as they are.
        if (optional(
                                client,
                                AgentContracts.AGENT.wireName("Format"),
                                Map.of("lines", lines),
                                deadline)
                        instanceof Answer.Answered(Map<String, Object> reply)
                && reply.get("lines") instanceof List<?> shown
                && shown.size() == lines.size()) {
            final List<@Nullable String> result = new ArrayList<>();
            shown.forEach(line -> result.add(line instanceof String text ? text : null));
            return result;
        }
        return new ArrayList<>(lines);
    }

    /**
     * Asks the agent whether a line of its output is the end of its run.
     *
     * @param line One line of its raw output.
     * @return How the run ended, or {@code null} for a line that is not its end, or for an agent
     *     that does not say.
     */
    public @Nullable AgentEnd ended(String line) {
        return supported(description, "Ended", () -> ended(client, line));
    }

    static @Nullable AgentEnd ended(final VarlinkClient client, final String line) {
        // An agent built before the method says nothing about its end, as before.
        return optional(client, AgentContracts.AGENT.wireName("Ended"), Map.of("line", line))
                                instanceof Answer.Answered(Map<String, Object> reply)
                        && reply.get("ended") instanceof Map<?, ?> ended
                ? AgentEnd.of(ended)
                : null;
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
                () -> usageCaller.read(target, request, stream, events, status, headers));
    }

    static @Nullable AnswerUsage readUsage(
            final VarlinkClient client,
            final Path executable,
            final java.time.Duration deadline,
            final String target,
            final String request,
            final boolean stream,
            final List<String> events,
            final int status,
            final Map<String, String> headers) {
        final Map<String, Object> reply;
        try {
            reply =
                    client.call(
                            AgentContracts.AGENT.wireName("ReadUsage"),
                            Map.of(
                                    "target",
                                    target,
                                    "request",
                                    request,
                                    "stream",
                                    Boolean.valueOf(stream),
                                    "events",
                                    events,
                                    "status",
                                    Long.valueOf(status),
                                    "headers",
                                    headers),
                            deadline);
        } catch (org.fuin.porelo.wire.varlink.VarlinkException ex) {
            if (AgentProtocol.NOT_SUPPORTED.equals(ex.getErrorName())) {
                throw ex;
            }
            // Without the exception's words: they may hold the answer's bytes.
            throw new AgentException(executable + " did not answer read-usage");
        }
        if (reply.get("usage") == null) {
            return null;
        }
        if (!(reply.get("usage") instanceof Map<?, ?> said)) {
            throw new AgentException(executable + " answered read-usage out of shape");
        }
        try {
            return AnswerUsage.fromMap(said);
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
        return supported(description, "ToolEvents", () -> toolEvents(client, lines));
    }

    static Optional<List<ToolEvent>> toolEvents(
            final VarlinkClient client, final List<String> lines) {
        if (!(optional(client, AgentContracts.AGENT.wireName("ToolEvents"), Map.of("lines", lines))
                instanceof Answer.Answered(Map<String, Object> reply))) {
            return Optional.empty();
        }
        final List<ToolEvent> events = new ArrayList<>();
        if (reply.get("events") instanceof List<?> raw) {
            for (final Object entry : raw) {
                final ToolEvent event = entry instanceof Map<?, ?> map ? ToolEvent.of(map) : null;
                if (event != null && event.line() < lines.size()) {
                    events.add(event);
                }
            }
        }
        return Optional.of(List.copyOf(events));
    }

    private static Map<String, String> attributes(@Nullable Object value) {
        if (!(value instanceof Map<?, ?> source)) {
            return Map.of();
        }
        final Map<String, String> result = new java.util.LinkedHashMap<>();
        source.forEach((key, item) -> result.put(String.valueOf(key), String.valueOf(item)));
        return Map.copyOf(result);
    }

    @Override
    public void close() {
        usageCaller.close();
        try {
            client.close();
        } catch (IOException ex) {
            // Shutting down.
        }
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
