package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloBinary;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.app.kernel.VaultNames;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.app.model.PackagesNeed;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.shield.TaskEntry;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The host-side processes that stand between a task and a real credential.
 *
 * <p>Split out of {@code TaskRunCommand} after {@link CredentialChoice}, which decides *which*
 * credential a task uses; this starts what serves it. The broker, the relay and the signing agent
 * are three processes with one property in common: the container talks to them, and none of them
 * ever hands over what it holds.
 *
 * <p>Each one it starts is recorded, because a task that is stopped and resumed has to bring the
 * same processes back in the same order: the broker before the container, and the relay, which
 * binds inside it, once it runs.
 */
public final class CredentialWiring {

    /** Records a helper so a resumed task can start it again. */
    @FunctionalInterface
    public interface Recorder {

        /**
         * Records one helper.
         *
         * @param name Helper name, which is also its pid and log file name.
         * @param command What to run.
         * @param environment What it needs in its environment.
         * @param phase Whether it must be up before the container or needs the running one.
         */
        void record(
                String name,
                java.util.List<String> command,
                java.util.Map<String, String> environment,
                String phase);
    }

    private final PoreloContext context;

    private final CredentialChoice choice;

    private final Recorder recorder;

    private final String task;

    private final int tokenHours;

    private final @Nullable String upstream;

    /**
     * Constructor with what the run decided.
     *
     * @param context Where the paths and the vault come from.
     * @param choice Which credential this task uses.
     * @param recorder Where each started helper is recorded.
     * @param task Task name, which the token is minted for.
     * @param tokenHours How long that token lasts.
     * @param upstream Value of {@code --upstream}, or {@code null}.
     */
    CredentialWiring(
            PoreloContext context,
            CredentialChoice choice,
            Recorder recorder,
            String task,
            int tokenHours,
            @Nullable String upstream) {
        this(context, choice, recorder, task, tokenHours, upstream, ProcessBuilder::start);
    }

    /** As the other constructor, with what starts each helper. */
    CredentialWiring(
            PoreloContext context,
            CredentialChoice choice,
            Recorder recorder,
            String task,
            int tokenHours,
            @Nullable String upstream,
            HelperStarts.Starter starter) {
        this.starter = starter;
        this.context = context;
        this.choice = choice;
        this.recorder = recorder;
        this.task = task;
        this.tokenHours = tokenHours;
        this.upstream = upstream;
    }

    /**
     * Starts each helper and keeps its handle: a start that fails before it holds a container of
     * its own ends them by these, never by the pid files every start of the name writes in one
     * directory.
     */
    private final HelperStarts.Starter starter;

    /** A broker that was started and did not come up: the start fails with 70, never goes on. */
    static final class BrokerDown extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor with what was said.
         *
         * @param message What did not come up.
         */
        BrokerDown(final String message) {
            super(message);
        }
    }

    /**
     * Wraps a command so it runs in the run's network namespace, asked right before; a test's runs
     * where it is.
     */
    java.util.function.BiFunction<
                    TaskEntry, java.util.List<String>, java.util.Optional<java.util.List<String>>>
            namespace = TaskEntry::inNetwork;

    private void record(
            String name,
            java.util.List<String> command,
            java.util.Map<String, String> environment,
            String phase) {
        recorder.record(name, command, environment, phase);
    }

    /** The task's credential broker, as it is recorded. */
    static final String BROKER = "vault";

    /** The broker's option, and the gate's, that names the port it listens on. */
    static final String PORT = "--port";

    /**
     * Starts the relay that binds {@link TaskWiring#VAULT_SOCKET} inside the task, for an agent
     * that takes a socket: a file mounted from the host is one the account could have replaced.
     *
     * @param runner Runs containers.
     * @param container Container name.
     * @param socket Broker socket to forward to.
     * @param out Where progress is reported.
     * @param err Where failures are reported.
     * @return Whether the relay came up and recorded its pid; one that did not is stopped again.
     */
    boolean startRelay(
            TaskRunner runner,
            String container,
            java.nio.file.Path socket,
            PrintWriter out,
            PrintWriter err) {
        return relay(runner, container, socket, 0, TaskWiring.VAULT_SOCKET, "relay", out, err);
    }

    /** The helper that serves the task's package repositories, as it is recorded. */
    static final String REPOSITORY_BROKER = "repository";

    /** The relay that gives the repository broker its port in the task's namespace. */
    static final String REPOSITORY_RELAY = "repository-relay";

    /**
     * Starts the task's repository broker for the repositories a credential reads: GET and HEAD
     * under each one's prefix, the credential added on the host. Nothing credential-shaped enters
     * the task, not even a token; the task is known by the socket.
     *
     * <p>A repository whose credential cannot be given - the one its project names is not declared
     * or does not fit, two answer it equally, the vault is locked or holds no secret for it - is
     * said and left out, as another credential of the task is: its build then meets the
     * repository's own refusal. One that no credential reads is reached through the egress and is
     * not the broker's.
     *
     * @param declared The project's tool repositories, each with the credential that reads it.
     * @param container The container.
     * @param out Where progress is reported.
     * @param err Where problems are reported.
     * @return The broker's socket and each repository's address for the environment, or {@code
     *     null} when no credential reads any, or none could be served.
     * @throws BrokerDown When the broker was started and did not come up within the helpers'
     *     patience; it is ended by its own handle, never left running.
     */
    @Nullable RepositoryPlumbing startRepositories(
            java.util.List<PackagesNeed.Resolved> declared,
            String container,
            PrintWriter out,
            PrintWriter err) {
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        final java.nio.file.Path socket = state.resolve("repository.sock");
        final java.util.List<String> command =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                PoreloBinary.path(),
                                "vault",
                                "repositories",
                                "--socket",
                                socket.toString(),
                                "--pid-file",
                                state.resolve(REPOSITORY_BROKER + ".pid").toString()));
        final java.util.Map<String, String> environment = new java.util.LinkedHashMap<>();
        for (final PackagesNeed.Resolved each : declared) {
            if (!each.brokered()) {
                continue;
            }
            final org.fuin.porelo.core.project.ToolRepository repository = each.repository();
            final org.fuin.porelo.core.credential.Credential credential = each.credential();
            final String missing =
                    each.problem() != null || credential == null
                            ? each.problem()
                            : secretUnavailable(credential);
            if (missing != null) {
                out.println("repository " + repository.name() + " none - " + missing);
                continue;
            }
            command.add("--repository");
            command.add(
                    repository.name()
                            + "="
                            + java.util.Objects.requireNonNull(credential).id()
                            + "|"
                            + repository.url());
            environment.put(
                    "PORELO_REPOSITORY_" + variableSuffix(repository.name()) + "_URL",
                    TaskWiring.repositoryUrl(repository.name()));
        }
        if (environment.isEmpty()) {
            out.flush();
            return null;
        }
        final Process broker;
        try {
            broker =
                    starter.start(
                            HelperStarts.traced(
                                    REPOSITORY_BROKER,
                                    new ProcessBuilder(
                                                    org.fuin.porelo.core.process.HelperScope
                                                            .command(
                                                                    container,
                                                                    REPOSITORY_BROKER,
                                                                    command))
                                            .redirectErrorStream(true)
                                            .redirectOutput(
                                                    RunLog.into(
                                                            state.resolve(
                                                                    REPOSITORY_BROKER + ".log")))));
            record(REPOSITORY_BROKER, command, java.util.Map.of(), TaskHelpers.BEFORE);
        } catch (java.io.IOException ex) {
            // Asked for and not there: the start went on, and the task's builds met the
            // repository's own refusal.
            err.println("porelo: could not start the repository broker: " + ex.getMessage());
            err.flush();
            throw new BrokerDown("could not start the repository broker");
        }
        // From its start, as the credential broker's patience runs from its own.
        final long deadline =
                org.fuin.porelo.wire.HelperPid.deadline(
                        context.limits().machines(GateWiring.HELPER_PATIENCE));
        // Its pid as well as its socket: one that never records it is a broker nothing that cleans
        // up by the pid files finds, and the start that went on left it running.
        if (!awaitSocket(socket, deadline, context.limits().polling(LOOK))
                || org.fuin.porelo.wire.HelperPid.await(
                                state.resolve(REPOSITORY_BROKER + ".pid"),
                                deadline,
                                context.limits())
                        .isEmpty()) {
            // Ended here, by its own handle: it may never have recorded its pid, and the pid files
            // of the name are every start's.
            org.fuin.porelo.wire.HelperPid.end(
                    broker.toHandle(),
                    context.limits().machines(GateWiring.HELPER_GRACE),
                    context.limits());
            err.println(
                    logEnd(
                            "porelo: the repository broker did not come up",
                            state.resolve(REPOSITORY_BROKER + ".log")));
            err.flush();
            throw new BrokerDown("the repository broker did not come up");
        }
        environment.forEach(
                (variable, url) -> out.println("repository " + url + " as " + variable));
        out.flush();
        return new RepositoryPlumbing(socket, java.util.Map.copyOf(environment));
    }

    /**
     * Says why a credential's secret cannot be read, or {@code null} when it can, without telling a
     * locked vault from one that holds none.
     */
    private @Nullable String secretUnavailable(
            final org.fuin.porelo.core.credential.Credential credential) {
        if (credential.source() == org.fuin.porelo.core.credential.Credential.Source.VAULT
                && context.vault().exists()
                && context.opener().isEmpty()) {
            return reason(StartCredentials.State.VAULT_LOCKED, credential.id());
        }
        final String secret = new NeedCredentials(context).value(credential, null);
        if (secret == null) {
            return "the credential '"
                    + credential.id()
                    + "' holds no secret the vault, a variable or a file can give";
        }
        // One that the broker would refuse takes only its own repository out, never the others.
        final String unfit = PackagesNeed.unfitSecret(credential, secret);
        return unfit == null ? null : "the credential '" + credential.id() + "' " + unfit;
    }

    /**
     * What the repository broker gives a task.
     *
     * @param socket The broker's socket on the host, which its relay dials.
     * @param environment Each repository's address, as {@code PORELO_REPOSITORY_<NAME>_URL}.
     */
    record RepositoryPlumbing(
            java.nio.file.Path socket, java.util.Map<String, String> environment) {}

    /**
     * Starts the relay that gives the repository broker its port in the task's namespace.
     *
     * @param runner Runs containers.
     * @param container Container name.
     * @param socket The repository broker's socket.
     * @param out Where progress is reported.
     * @param err Where failures are reported.
     * @return Whether the relay came up and recorded its pid; one that did not is stopped again.
     */
    boolean startRepositoryRelay(
            TaskRunner runner,
            String container,
            java.nio.file.Path socket,
            PrintWriter out,
            PrintWriter err) {
        return relay(
                runner,
                container,
                socket,
                TaskWiring.REPOSITORY_PORT,
                null,
                REPOSITORY_RELAY,
                out,
                err);
    }

    /**
     * Starts a relay that gives a broker something to dial inside the task's own namespace.
     *
     * <p>Only the listening end moves: the broker keeps the host's resolver, the host's egress and
     * the credential. Binding the broker itself in the namespace was tried and fails - it reads the
     * host's {@code /etc/resolv.conf} and then cannot resolve anything at all.
     *
     * @param port The port it listens on in the task's namespace, or zero for none.
     * @param inTask The socket it binds inside the task, or {@code null} for none.
     * @return Whether the relay came up and recorded its pid; one that did not is stopped again.
     */
    private boolean relay(
            TaskRunner runner,
            String container,
            java.nio.file.Path socket,
            int port,
            @Nullable String inTask,
            String helper,
            PrintWriter out,
            PrintWriter err) {

        final org.fuin.porelo.runtime.container.TaskProcesses processes =
                context.processes().orElse(null);
        if (processes == null) {
            // Refused before anything is asked or started: a runtime that tells no process of its
            // tasks gives no namespace to listen in.
            err.println(
                    "porelo: no relay was started, since "
                            + org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal(
                                    "a relay into the task"));
            err.flush();
            return false;
        }
        java.util.Optional<TaskEntry> process;
        try {
            process = TaskEntry.current(context.containers(), processes, container);
        } catch (final org.fuin.porelo.runtime.RuntimeUnreachable ex) {
            process = java.util.Optional.empty();
        }
        if (process.isEmpty()) {
            err.println(
                    "porelo: the container reports no process, so nothing can listen in it and"
                            + " the task has no way to its broker");
            err.flush();
            return false;
        }
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        final java.util.List<String> relay =
                new java.util.ArrayList<>(java.util.List.of(PoreloBinary.path(), "vault", "relay"));
        relay.addAll(process.get().option(TaskEntry.PID_STARTED));
        if (port > 0) {
            relay.addAll(java.util.List.of("--listen", String.valueOf(port)));
            // It waits once it joined, until the run it entered is confirmed.
            relay.addAll(process.get().option(TaskEntry.PID));
        }
        if (inTask != null) {
            // Through the container's root, so the socket lies in the task's own filesystem and
            // the relay still reaches the broker's socket on the host.
            relay.addAll(process.get().option(TaskEntry.BIND_IN));
            relay.addAll(java.util.List.of("--at", inTask));
        }
        relay.addAll(
                java.util.List.of(
                        "--socket",
                        socket.toString(),
                        "--pid-file",
                        state.resolve(helper + ".pid").toString()));
        try {
            // Entered only once the run is confirmed right before the start.
            final java.util.Optional<java.util.List<String>> entered =
                    namespace.apply(process.get(), relay);
            if (entered.isEmpty()) {
                err.println(
                        "porelo: the container's process is no longer the task's; no endpoint relay"
                                + " was started");
                err.flush();
                return false;
            }
            final java.util.List<String> command = entered.get();
            final ProcessBuilder builder =
                    new ProcessBuilder(
                                    org.fuin.porelo.core.process.HelperScope.command(
                                            container, helper, command))
                            .redirectErrorStream(true)
                            .redirectOutput(RunLog.into(state.resolve(helper + ".log")));
            final java.util.function.BooleanSupplier joined =
                    org.fuin.porelo.shield.JoinGate.inLog(state.resolve(helper + ".log"));
            final Process started = starter.start(builder);
            // Released only once the run it entered is confirmed, after it joined: one that is not
            // was ended before it listened, and nothing names it for a resume.
            final java.util.Optional<org.fuin.porelo.shield.JoinGate.Refused> refused =
                    org.fuin.porelo.shield.JoinGate.release(
                            process.get(),
                            started,
                            joined,
                            context.limits().machines(GateWiring.HELPER_PATIENCE),
                            context.limits());
            if (refused.isPresent()) {
                final String said =
                        HelperStarts.forget(state.resolve(helper + ".pid"), refused.get());
                err.println(
                        logEnd(
                                "porelo: the endpoint relay was not released, since " + said,
                                state.resolve(helper + ".log")));
                err.flush();
                return false;
            }
            record(helper, command, java.util.Map.of(), TaskHelpers.AFTER);
            // Without its pid nothing that cleans up finds it, and the task has no endpoint.
            if (org.fuin.porelo.wire.HelperPid.await(
                            state.resolve(helper + ".pid"),
                            org.fuin.porelo.wire.HelperPid.deadline(
                                    context.limits().machines(GateWiring.HELPER_PATIENCE)),
                            context.limits())
                    .isEmpty()) {
                // Signalled is not yet gone: the start answers once it no longer runs, killed
                // when it did not go when asked.
                org.fuin.porelo.wire.HelperPid.end(
                        started.toHandle(),
                        context.limits().machines(GateWiring.HELPER_GRACE),
                        context.limits());
                err.println(
                        logEnd(
                                "porelo: the endpoint relay did not come up",
                                state.resolve(helper + ".log")));
                err.flush();
                return false;
            }
            if (port > 0) {
                out.println("endpoint  http://127.0.0.1:" + port + " in the task's namespace");
            }
            if (inTask != null) {
                out.println("socket    " + inTask + " in the task");
            }
            out.flush();
            return true;
        } catch (java.io.IOException ex) {
            err.println("porelo: could not start the endpoint relay: " + ex.getMessage());
            err.flush();
            return false;
        }
    }

    /** A message with the last lines of the log a helper of this start began anew. */
    private String logEnd(final String what, final java.nio.file.Path log) {
        return HelperLogEnd.afterCredentials(
                what, log, 0, vaultValues(context), java.util.List.of());
    }

    /**
     * Returns a message with the last lines of what a command in the task wrote, which was given
     * the task's environment and spoke to a remote.
     *
     * @param context The machine.
     * @param what What failed.
     * @param log The command's log, begun anew for it.
     * @param environment What the command was given.
     * @return The message, of one line or more.
     */
    static String commandLogEnd(
            final PoreloContext context,
            final String what,
            final java.nio.file.Path log,
            final java.util.Map<String, String> environment) {
        return HelperLogEnd.afterCredentials(
                what,
                log,
                0,
                vaultValues(context),
                // A switch such as 1 is no token, and masked it would take every such digit along.
                environment.values().stream()
                        .filter(value -> value.length() >= HelperLogEnd.SHORTEST)
                        .toList());
    }

    /**
     * Returns every value of the vault, for a helper's lines to be masked with.
     *
     * @param context The machine.
     * @return The values, none without a vault, or empty when it is shut or cannot be read.
     */
    static java.util.Optional<java.util.List<String>> vaultValues(final PoreloContext context) {
        final org.fuin.porelo.vault.VaultFile vault = context.vault();
        if (!vault.exists()) {
            return java.util.Optional.of(java.util.List.of());
        }
        try {
            // Nothing is moved in the vault by a start that fails.
            return context.openerWithoutMoving()
                    .map(
                            opener ->
                                    vault.read(opener).values().stream()
                                            .map(org.fuin.porelo.vault.VaultEntry::value)
                                            .toList());
        } catch (final org.fuin.porelo.vault.VaultException ex) {
            return java.util.Optional.empty();
        }
    }

    /**
     * Returns the vault's values for the lines of a helper that is given no credential: with a shut
     * vault there are none, and its lines are masked by shape alone.
     *
     * @param context The machine.
     * @return The values.
     */
    static java.util.List<String> openVaultValues(final PoreloContext context) {
        return vaultValues(context).orElse(java.util.List.of());
    }

    /** How often a start looks for a helper's socket or token file. */
    static final java.time.Duration LOOK = java.time.Duration.ofMillis(100);

    /** How long a start waits for the credential proxy's token file. */
    static final java.time.Duration TOKEN_PATIENCE = java.time.Duration.ofSeconds(20);

    private static boolean awaitSocket(
            java.nio.file.Path socket, long deadline, java.time.Duration look) {
        while (System.nanoTime() - deadline < 0) {
            if (java.nio.file.Files.exists(socket)) {
                return true;
            }
            try {
                Thread.sleep(look);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /**
     * Returns where the agent was told to send its requests.
     *
     * <p>A socket agent already has the path in a variable, and repeating it here costs nothing. An
     * agent that can only address a URL has no variable to read it from, which is the whole reason
     * the endpoint is passed to the agent rather than left implicit.
     *
     * @param agent The agent.
     * @param broker The port of the task's broker, or zero when nothing was brokered.
     * @param environment What the container was given.
     * @return Endpoint, or empty when nothing was brokered.
     */
    String endpointFor(
            org.fuin.porelo.agent.api.InstalledAgent agent,
            int broker,
            java.util.Map<String, String> environment) {
        final SelectedProvider selection = choice.provider(agent);
        if (selection == null) {
            return "";
        }
        final org.fuin.porelo.agent.api.ProviderRoute route = selection.route();
        final org.fuin.porelo.agent.api.AgentProvider declared = agent.definition().provider();
        final boolean addsPath =
                route.baseUrlEnvironment() != null
                        ? route.addsPath()
                        : declared != null && declared.addsPath();
        return endpointFor(route, addsPath, broker, environment);
    }

    /**
     * Returns the endpoint an agent is told about: the same address its base URL variable holds.
     *
     * @param route The route to the provider.
     * @param addsPath Whether the agent adds the dialect's path itself.
     * @param broker The port of the task's broker, or zero when nothing was brokered.
     * @param environment What the container was given.
     * @return Endpoint, or empty when nothing was brokered.
     */
    static String endpointFor(
            final org.fuin.porelo.agent.api.ProviderRoute route,
            final boolean addsPath,
            final int broker,
            final java.util.Map<String, String> environment) {
        if (route.endpoint() == org.fuin.porelo.agent.api.ProviderRoute.Endpoint.URL) {
            // The dialect's path belongs on the endpoint rather than in the agent: the same
            // provider serves different wire formats under different paths, and only the provider
            // knows which - unless the agent adds it itself.
            return broker == 0 ? "" : endpoint(route, addsPath, broker);
        }
        final String variable = route.socketEnvironment();
        return variable == null ? "" : environment.getOrDefault(variable, "");
    }

    /** The address of a broker with the path of the dialect, unless the agent adds it itself. */
    private static String endpoint(
            final org.fuin.porelo.agent.api.ProviderRoute route,
            final boolean addsPath,
            final int broker) {
        final String url = TaskWiring.brokerUrl(broker);
        return addsPath ? url : route.endpointFor(url);
    }

    /**
     * What the credential proxy set up for this task.
     *
     * @param socket Host path of the broker's socket, which the task's relay binds as {@link
     *     TaskWiring#VAULT_SOCKET} inside the task, or {@code null} for an agent that takes a URL.
     * @param upstreamHost Provider host to withhold from the firewall.
     * @param environment Variables the container needs to use the proxy.
     * @param mcpServers The MCP servers outside of Porelo the task reaches, each with its token.
     */
    public record CredentialPlumbing(
            java.nio.file.@Nullable Path socket,
            String upstreamHost,
            java.util.Map<String, String> environment,
            java.util.List<org.fuin.porelo.agent.api.McpServer> mcpServers) {

        /** Constructor for a task that reaches no MCP server outside of Porelo. */
        public CredentialPlumbing(
                java.nio.file.@Nullable Path socket,
                String upstreamHost,
                java.util.Map<String, String> environment) {
            this(socket, upstreamHost, environment, java.util.List.of());
        }

        /** Without what it holds, as a line must never carry that. */
        @Override
        public String toString() {
            return "CredentialPlumbing[" + socket + ", " + upstreamHost + "]";
        }
    }

    /** Returns whether the vault holds the credential, without conflating locked and missing. */
    static StartCredentials.State credentialUnavailable(
            java.util.Optional<java.util.Map<String, org.fuin.porelo.vault.VaultEntry>> stored,
            String name) {
        if (stored.isEmpty()) {
            return StartCredentials.State.VAULT_LOCKED;
        }
        return stored.get().containsKey(name)
                ? StartCredentials.State.PRESENT
                : StartCredentials.State.MISSING;
    }

    /**
     * Returns whether the vault holds what a name stands for: an entry, or for a name that is a
     * record's secret, the record's secret as bound to its present fields.
     */
    static StartCredentials.State credentialUnavailable(PoreloContext context, String name) {
        if (!name.startsWith(VaultNames.CREDENTIAL_PREFIX)
                && context.declaredProviders().isProvider(name)) {
            // A task started before a provider's credential was a record names the provider: an
            // entry under that name is never lent, so the task is started again.
            return context.readableCredentials().isEmpty()
                    ? StartCredentials.State.VAULT_LOCKED
                    : StartCredentials.State.MISSING;
        }
        if (!name.startsWith(VaultNames.CREDENTIAL_PREFIX)) {
            return credentialUnavailable(context.readableCredentials(), name);
        }
        if (context.readableCredentials().isEmpty()) {
            return StartCredentials.State.VAULT_LOCKED;
        }
        final String id = name.substring(VaultNames.CREDENTIAL_PREFIX.length());
        final NeedCredentials needs = new NeedCredentials(context);
        return context.credentialRegistry().all().stream()
                        .filter(record -> record.id().equals(id))
                        .anyMatch(record -> needs.secretOf(record) != null)
                ? StartCredentials.State.PRESENT
                : StartCredentials.State.MISSING;
    }

    /** Renders a credential state for a person at a terminal. */
    static @Nullable String reason(
            StartCredentials.State state, String name, @Nullable String unsaid) {
        // Two kinds answered and none was named: both are said, not a credential called missing.
        return state == StartCredentials.State.MISSING && unsaid != null
                ? unsaid + "; name the kind with --credential-type <kind>"
                : reason(state, name);
    }

    /** Says why a credential is not usable, or {@code null} when it is. */
    static @Nullable String reason(StartCredentials.State state, String name) {
        return switch (state) {
            case PRESENT -> null;
            case MISSING -> "the vault holds no credential for '" + name + "'";
            case VAULT_LOCKED ->
                    "the vault is locked, so this task cannot authenticate;"
                            + " 'porelo vault unlock' and start it again";
        };
    }

    /**
     * Says why a run that asked for the agent could not authenticate, or {@code null} when it
     * could.
     *
     * <p>For the two modes that asked for the agent itself, and this is what lets the launcher
     * refuse before anything is created. An <em>unattended</em> task that cannot authenticate is
     * certain to be wasted, and the person who finds the wreckage is not the one who started it. An
     * <em>agent</em> task is the same waste with somebody watching it happen: they asked for the
     * agent's session and would get an agent that fails on its first request, after an image and a
     * container were built for it.
     *
     * <p><strong>A shell task keeps the warning</strong>, because working inside the container by
     * hand is exactly what it is for and the agent's credential may not matter to it at all. That
     * reasoning once covered both interactive modes and was wrong for one of them: it argues about
     * somebody opening a terminal, and says nothing about somebody who asked for the agent.
     *
     * <p>An agent that takes no brokered credential answers {@code PRESENT}: there is nothing that
     * could be missing, and refusing it would stop a task that was never going to authenticate
     * anyway.
     *
     * @param agent The agent, or {@code null} when none is installed.
     * @return The credential's availability, with locked distinct from missing.
     */
    StartCredentials.State unavailableFor(
            org.fuin.porelo.agent.api.@Nullable InstalledAgent agent) {
        if (agent == null) {
            return StartCredentials.State.PRESENT;
        }
        final SelectedProvider selection = choice.provider(agent);
        final org.fuin.porelo.agent.api.ProviderRoute route =
                selection == null ? null : selection.route();
        if (route == null || choice.tokenVariable(agent) == null) {
            return StartCredentials.State.PRESENT;
        }
        return availability(agent);
    }

    /**
     * Says whether the credential this task's call needs can be had: a record of its provider that
     * answers it, or for an agent that brokers no provider, the entry of the agent's name.
     *
     * @param agent The agent.
     * @return The state, with a shut vault distinct from a missing credential.
     */
    StartCredentials.State availability(org.fuin.porelo.agent.api.InstalledAgent agent) {
        final var stored = context.readableCredentials();
        if (stored.isEmpty()) {
            return StartCredentials.State.VAULT_LOCKED;
        }
        if (choice.provider(agent) == null) {
            return credentialUnavailable(stored, agent.name());
        }
        return choice.held(agent) != null
                ? StartCredentials.State.PRESENT
                : StartCredentials.State.MISSING;
    }

    /**
     * What a task's credential broker serves: the agent's own credential, and every other one.
     *
     * @param agent The agent, or {@code null} when the task has none.
     * @param own The agent's own route, or {@code null} without one.
     * @param served Every other credential, by vault entry name, each with its destination.
     * @param mcp The route to the task's porelo-mcp, or {@code null} for a task without one.
     */
    record Brokered(
            org.fuin.porelo.agent.api.@Nullable InstalledAgent agent,
            @Nullable AgentRoute own,
            java.util.Map<String, Destination> served,
            @Nullable McpRoute mcp) {

        /** Whether the agent reaches its provider through a socket inside the task. */
        boolean bySocket() {
            return own != null && own.route().socketEnvironment() != null;
        }
    }

    /**
     * Decides what is brokered for a task, before anything is started for it: a task for which
     * nothing is gets no port for a broker.
     *
     * @param agent The agent, or {@code null} when the task has none.
     * @param extras Other credentials, by vault entry name, each with the destination it is for.
     * @param mcp The route to the task's porelo-mcp, or {@code null} for a task without one.
     * @param out Where a credential that cannot be given is said.
     * @param err Where problems are reported.
     * @return It, or {@code null} when nothing is.
     */
    @Nullable Brokered brokered(
            org.fuin.porelo.agent.api.@Nullable InstalledAgent agent,
            java.util.Map<String, Destination> extras,
            @Nullable McpRoute mcp,
            PrintWriter out,
            PrintWriter err) {
        final AgentRoute own = agent == null ? null : agentRoute(agent, out, err);
        final java.util.Map<String, Destination> served = new java.util.LinkedHashMap<>();
        extras.forEach(
                (name, destination) -> {
                    if (!destination.takesKey()) {
                        served.put(name, destination);
                        return;
                    }
                    final String missing =
                            reason(credentialUnavailable(context.namedCredentials(), name), name);
                    if (missing != null) {
                        out.println("credential " + name + " none - " + missing);
                    } else {
                        served.put(name, destination);
                    }
                });
        if (mcp != null) {
            // Its key is the task's own, not a stored credential, so the vault is not asked here;
            // the broker reads it from the entry it is told.
            served.put(mcp.destination().name(), mcp.destination());
        }
        out.flush();
        return own == null && served.isEmpty()
                ? null
                : new Brokered(agent, own, java.util.Collections.unmodifiableMap(served), mcp);
    }

    /**
     * Starts the task's credential broker on the port held for it: for the agent's own credential,
     * and for every other credential the project and the run name, one route each, picked by the
     * token.
     *
     * <p><strong>Each credential reaches the container as a token worthless anywhere else</strong>:
     * the agent's in the variable its definition names, as before, and every other one as {@code
     * PORELO_TOKEN_<NAME>} beside {@code PORELO_URL_<NAME>}, the broker's address as the task sees
     * this host. No stored value enters the container.
     *
     * @param brokered What it serves.
     * @param container The container.
     * @param port The port held for it on this host's loopback.
     * @param out Where progress is reported.
     * @param err Where problems are reported.
     * @return What the container is given.
     * @throws BrokerDown When it did not come up; it is not left running.
     */
    CredentialPlumbing startVault(
            Brokered brokered, String container, int port, PrintWriter out, PrintWriter err) {

        final org.fuin.porelo.agent.api.InstalledAgent agent = brokered.agent();
        final AgentRoute own = brokered.own();
        final java.util.Map<String, Destination> served = brokered.served();
        final McpRoute mcp = brokered.mcp();
        final String url = TaskWiring.brokerUrl(port);
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        final java.nio.file.Path socket = brokered.bySocket() ? state.resolve("vault.sock") : null;
        final java.nio.file.Path tokenFile = state.resolve("vault.token");
        final java.nio.file.Path routeTokens = state.resolve("routes");

        // The agent's own credential is the broker's first route; without one, the first other
        // credential is.
        final String primaryName =
                own != null ? own.credential() : served.keySet().iterator().next();
        final Destination primary =
                own != null
                        ? own.destination()
                        : java.util.Objects.requireNonNull(served.get(primaryName), primaryName);
        final java.util.Map<String, Destination> routes = new java.util.LinkedHashMap<>(served);
        routes.remove(primaryName);

        // On this host's loopback alone, which pasta maps into the task: the broker keeps the
        // host's resolver, its egress and the credential, and nothing of it is in the task.
        final java.util.List<String> command =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                PoreloBinary.path(), "vault", "serve", PORT, String.valueOf(port)));
        if (socket != null) {
            command.addAll(java.util.List.of("--socket", socket.toString()));
        }
        command.addAll(
                java.util.List.of(
                        "--credential", primaryName,
                        "--task", task,
                        "--container", container,
                        "--upstream", primary.upstream(),
                        "--auth-header", primary.authHeader(),
                        "--auth-prefix", primary.authPrefix(),
                        "--token-file", tokenFile.toString(),
                        "--pid-file", state.resolve("vault.pid").toString(),
                        "--hours", String.valueOf(tokenHours)));
        command.addAll(
                java.util.List.of(
                        "--usage-file", context.paths().tasks().usageRecord(container).toString()));
        if (agent != null) command.addAll(java.util.List.of("--agent", agent.name()));
        final String primaryProvider =
                own != null
                        ? own.provider()
                        : context.providers().containsKey(primary.name()) ? primary.name() : null;
        if (primaryProvider != null)
            command.addAll(java.util.List.of("--provider-name", primaryProvider));
        routes.forEach(
                (name, destination) -> {
                    if (context.providers().containsKey(destination.name())) {
                        command.addAll(
                                java.util.List.of("--provider", name + "=" + destination.name()));
                    }
                });
        // A service that takes its key in the URL: the broker puts it there, and in no header.
        if (primary.authQuery() != null) {
            command.add("--auth-query");
            command.add(primary.authQuery());
        }
        // Named here and filled by the broker from the stored credential, so no value is on a
        // command line.
        if (own != null) {
            own.credentialHeaders()
                    .forEach(
                            (header, setting) -> {
                                command.add("--credential-header");
                                command.add(header + "=" + setting);
                            });
        }
        if (mcp != null) {
            command.addAll(mcp.arguments());
        }
        served.forEach(
                (name, destination) -> {
                    if (destination.mcp()) {
                        command.addAll(java.util.List.of(MCP_SERVER, name));
                    }
                });
        if (command.contains(MCP_SERVER)) {
            command.addAll(
                    java.util.List.of("--mcp-journal", mcpJournal(context, container).toString()));
        }
        if (!routes.isEmpty()) {
            command.add("--route-tokens");
            command.add(routeTokens.toString());
            routes.forEach(
                    (name, destination) -> {
                        command.add("--route");
                        command.add(
                                name
                                        + "="
                                        + destination.upstream()
                                        + "|"
                                        + destination.authHeader()
                                        + "|"
                                        + destination.authPrefix()
                                        + "|"
                                        + (destination.authQuery() == null
                                                ? ""
                                                : destination.authQuery()));
                    });
        }

        final Process broker;
        try {
            java.nio.file.Files.deleteIfExists(tokenFile);
            if (!routes.isEmpty()) {
                Directories.create(routeTokens);
                java.nio.file.Files.setPosixFilePermissions(
                        routeTokens,
                        java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            }
            broker =
                    starter.start(
                            HelperStarts.traced(
                                    "vault",
                                    new ProcessBuilder(
                                                    org.fuin.porelo.core.process.HelperScope
                                                            .command(container, "vault", command))
                                            .redirectErrorStream(true)
                                            .redirectOutput(
                                                    RunLog.into(state.resolve("vault.log")))));
            record("vault", command, java.util.Map.of(), TaskHelpers.BEFORE);
        } catch (java.io.IOException ex) {
            // Asked for and not there: taken for "nothing brokered", the start went on with an
            // agent that cannot authenticate and answered 0.
            err.println("porelo: could not start the credential proxy: " + ex.getMessage());
            err.flush();
            throw new BrokerDown("could not start the credential proxy");
        }

        // From its start, as the gate's and the relay's patience runs from theirs.
        final long recorded =
                org.fuin.porelo.wire.HelperPid.deadline(
                        context.limits().machines(GateWiring.HELPER_PATIENCE));
        final String token = awaitToken(socket, tokenFile, context.limits());
        final boolean listens = token != null && listens(port, recorded, context.limits());
        // Recorded before its token is published; a broker whose pid is not there is one nothing
        // that cleans up by the pid files finds, and the start that went on left it running.
        if (token == null
                || !listens
                || org.fuin.porelo.wire.HelperPid.await(
                                state.resolve("vault.pid"), recorded, context.limits())
                        .isEmpty()) {
            // Ended here, by its own handle: it may never have recorded its pid, and then nothing
            // that cleans up by the pid files finds it.
            org.fuin.porelo.wire.HelperPid.end(
                    broker.toHandle(),
                    context.limits().machines(GateWiring.HELPER_GRACE),
                    context.limits());
            err.println(
                    logEnd(
                            "porelo: the credential proxy did not come up",
                            state.resolve("vault.log")));
            err.flush();
            throw new BrokerDown("the credential proxy did not come up");
        }

        final java.util.Map<String, String> environment = new java.util.LinkedHashMap<>();
        final java.util.List<org.fuin.porelo.agent.api.McpServer> servers =
                new java.util.ArrayList<>();
        if (own != null) {
            environment.putAll(
                    agentEnvironment(
                            agent == null ? null : agent.definition(),
                            own.variable(),
                            token,
                            own.route(),
                            port));
            out.println(
                    "vault     "
                            + TaskWiring.LOOPBACK
                            + ":"
                            + port
                            + " -> "
                            + own.route().upstream());
            // The variable's name alone: a prefix is part of a secret.
            out.println("token     " + own.variable());
        }
        boolean logSaid = false;
        for (final java.util.Map.Entry<String, Destination> credential : served.entrySet()) {
            final String name = credential.getKey();
            final String minted =
                    name.equals(primaryName) && own == null
                            ? token
                            : awaitToken(
                                    null, routeTokens.resolve(name + ".token"), context.limits());
            if (minted == null) {
                final String missing = "porelo: the credential proxy wrote no token for " + name;
                // One proxy wrote one log: its lines are said with the first of them.
                err.println(logSaid ? missing : logEnd(missing, state.resolve("vault.log")));
                logSaid = true;
                err.flush();
                continue;
            }
            final String suffix = variableSuffix(name);
            environment.put("PORELO_TOKEN_" + suffix, minted);
            environment.put("PORELO_URL_" + suffix, url);
            if (credential.getValue().mcp()) {
                servers.add(new org.fuin.porelo.agent.api.McpServer(name, url, minted));
            }
            out.println(
                    (credential.getValue().mcp() ? "mcp server " : "credential ")
                            + name
                            + " -> "
                            + where(credential.getValue())
                            + " as PORELO_TOKEN_"
                            + suffix
                            + ", PORELO_URL_"
                            + suffix);
        }
        out.flush();
        return new CredentialPlumbing(
                socket,
                own != null ? own.route().upstreamHost() : where(primary),
                environment,
                java.util.List.copyOf(servers));
    }

    /**
     * Returns the journal of what a task's MCP servers outside of Porelo listed and were asked: in
     * the durable record, so a task brought back after a reboot is still compared with its last
     * list.
     *
     * @param context The paths.
     * @param container The task.
     * @return The file, which need not exist.
     */
    static java.nio.file.Path mcpJournal(final PoreloContext context, final String container) {
        return context.paths()
                .tasks()
                .taskRecord(container)
                .resolve(org.fuin.porelo.supervisor.McpJournal.FILE);
    }

    /**
     * Returns the MCP servers outside of Porelo a recorded broker serves.
     *
     * @param helpers The helpers a start recorded.
     * @return Their names, in the project file's order.
     */
    static java.util.List<String> recordedMcpServers(final TaskHelpers helpers) {
        final java.util.List<String> names = new java.util.ArrayList<>();
        for (final TaskHelpers.Helper helper : helpers.helpers()) {
            if ("vault".equals(helper.name())) {
                final java.util.List<String> command = helper.command();
                for (int at = 0; at + 1 < command.size(); at++) {
                    if (MCP_SERVER.equals(command.get(at))) {
                        names.add(command.get(at + 1));
                    }
                }
            }
        }
        return names;
    }

    /** The broker's option that names an MCP server outside of Porelo. */
    private static final String MCP_SERVER = "--mcp-server";

    /**
     * Returns the variables a task's container is given for its agent's brokered credential.
     *
     * @param agent The agent's definition, or {@code null}.
     * @param variable Variable the phantom token goes in.
     * @param token The phantom token.
     * @param route The resolved route to the provider.
     * @param broker The port of the task's broker.
     * @return Variables for the container.
     */
    static java.util.Map<String, String> agentEnvironment(
            final org.fuin.porelo.agent.api.@Nullable AgentDefinition agent,
            final String variable,
            final String token,
            final org.fuin.porelo.agent.api.ProviderRoute route,
            final int broker) {
        final java.util.Map<String, String> environment = new java.util.LinkedHashMap<>();
        environment.put(variable, token);
        if (route.socketEnvironment() != null) {
            environment.put(route.socketEnvironment(), TaskWiring.VAULT_SOCKET);
        }
        final org.fuin.porelo.agent.api.AgentProvider provider =
                agent == null ? null : agent.provider();
        final String baseUrlEnvironment =
                route.baseUrlEnvironment() != null
                        ? route.baseUrlEnvironment()
                        : provider == null ? null : provider.baseUrlEnvironment();
        final boolean addsPath =
                route.baseUrlEnvironment() != null
                        ? route.addsPath()
                        : provider != null && provider.addsPath();
        if (baseUrlEnvironment != null) {
            // Both, always. The socket variable only picks the transport; without a base URL the
            // agent uses its own compiled-in endpoint and never touches the socket at all.
            environment.put(baseUrlEnvironment, endpoint(route, addsPath, broker));
        }
        return java.util.Map.copyOf(environment);
    }

    /**
     * Returns the part of a variable's name a credential gives: upper case, {@code -} as {@code _}.
     *
     * @param name The credential's name.
     * @return The suffix.
     */
    /**
     * The route to a task's porelo-mcp: a destination whose key is no credential a person stored,
     * but the task's own vault entry, which the broker reads itself.
     *
     * @param destination Where the gateway sends the route's requests, {@code unix:<socket>}.
     * @param keyEntry The task's own vault entry holding the key.
     */
    record McpRoute(Destination destination, String keyEntry) {

        /**
         * Returns what the broker is told beside the route: which entry holds its key, never the
         * key.
         *
         * @return The arguments.
         */
        java.util.List<String> arguments() {
            return java.util.List.of("--task-key", destination.name() + "=" + keyEntry);
        }
    }

    /**
     * Returns where a destination is, for a line: its host, or the socket of a {@code unix:} one,
     * which has no host.
     *
     * @param destination The destination.
     * @return The host or the socket.
     */
    static String where(Destination destination) {
        return destination.upstream().startsWith("unix:")
                ? destination.upstream()
                : destination.host();
    }

    static String variableSuffix(String name) {
        return org.fuin.porelo.core.project.CredentialName.variable(name);
    }

    /** The agent's own credential, where it goes and which variable carries its token. */
    private record AgentRoute(
            String provider,
            String credential,
            String variable,
            org.fuin.porelo.agent.api.ProviderRoute route,
            Destination destination,
            java.util.Map<String, String> credentialHeaders) {}

    private @Nullable AgentRoute agentRoute(
            org.fuin.porelo.agent.api.InstalledAgent agent, PrintWriter out, PrintWriter err) {
        final SelectedProvider selection = choice.provider(agent);
        final org.fuin.porelo.agent.api.ProviderRoute route =
                selection == null ? null : selection.route();
        final String type = choice.credentialType(agent);
        final String variable = choice.tokenVariable(agent);
        if (route == null || variable == null) {
            // Nothing to proxy through. Not an error - an agent may take no credential at all - but
            // if it takes one and cannot be redirected, say so rather than issue a token that
            // cannot work.
            if (variable != null) {
                err.println(
                        "porelo: '"
                                + agent.name()
                                + "' declares no proxy route, so its"
                                + " credential cannot be brokered; it will not authenticate");
                err.flush();
            } else if (route != null && selection != null) {
                // Said, not skipped: a provider chosen and nothing brokered for it started a task
                // that failed on its first request with "no API key" (measured with Copilot,
                // 2026-10-01).
                err.println(
                        "porelo: neither '"
                                + agent.name()
                                + "' nor the provider '"
                                + selection.name()
                                + "' names"
                                + " the variable a task's token goes in, so nothing is brokered for it; it will not"
                                + " authenticate. Add 'token_env' to the provider's definition.");
                err.flush();
            }
            return null;
        }
        // Asked once: the record found here is the one the route is made for.
        final ProviderCredentials.Held held = choice.held(agent);
        final String unsaid = choice.refusal();
        final StartCredentials.State state =
                held != null
                        ? StartCredentials.State.PRESENT
                        : context.readableCredentials().isEmpty()
                                ? StartCredentials.State.VAULT_LOCKED
                                : StartCredentials.State.MISSING;
        final String unavailable =
                reason(state, selection == null ? agent.name() : selection.name(), unsaid);
        if (unavailable != null || held == null) {
            out.println("token     none - " + unavailable);
            return null;
        }
        final String query = route.authQueryFor(type);
        return new AgentRoute(
                java.util.Objects.requireNonNull(selection, "a route has a provider").name(),
                held.record().vaultName(),
                variable,
                route,
                new Destination(
                        "agent-provider",
                        "the agent's provider",
                        route.upstream(),
                        route.authHeaderFor(type),
                        route.authPrefixFor(type),
                        query),
                java.util.Objects.requireNonNull(selection, "a route has a provider")
                        .definition()
                        .credentialHeaders());
    }

    /**
     * Waits for the proxy to be listening and to have written its token.
     *
     * <p>Both, not either: the socket exists a moment before the token file does, and starting the
     * container with an empty token produces an authentication failure that looks like a bad
     * credential.
     *
     * @param socket Socket the proxy binds.
     * @param tokenFile File the proxy writes its token to.
     * @param limits The account's time factors.
     * @return The token, or {@code null} if it did not appear in time.
     */
    private static @Nullable String awaitToken(
            java.nio.file.@org.jspecify.annotations.Nullable Path socket,
            java.nio.file.Path tokenFile,
            org.fuin.porelo.wire.LimitFactors limits) {
        final long deadline = System.nanoTime() + limits.services(TOKEN_PATIENCE).toNanos();
        final java.time.Duration look = limits.polling(LOOK);
        while (System.nanoTime() < deadline) {
            try {
                // A proxy that bound a port leaves no socket file to wait for; the token file is
                // written after it is listening either way, so that is the signal that works for
                // both.
                if ((socket == null || java.nio.file.Files.exists(socket))
                        && java.nio.file.Files.exists(tokenFile)) {
                    final String token = java.nio.file.Files.readString(tokenFile).strip();
                    if (!token.isEmpty()) {
                        return token;
                    }
                }
                Thread.sleep(look);
            } catch (java.io.IOException ex) {
                return null;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    /**
     * Waits until something listens on a port of this host's loopback; its holder never does. Read
     * from the kernel's table: a connection made only to ask is gone before the broker looks up its
     * account, which it then logs as another account's.
     */
    private static boolean listens(
            final int port, final long deadline, final org.fuin.porelo.wire.LimitFactors limits) {
        final java.time.Duration look = limits.polling(LOOK);
        while (true) {
            try {
                for (final String table : java.util.List.of("/proc/net/tcp", "/proc/net/tcp6")) {
                    final java.nio.file.Path sockets = java.nio.file.Path.of(table);
                    // A host without IPv6 has no second one.
                    if (java.nio.file.Files.exists(sockets)
                            && NetworkServices.listensOnHost(
                                    java.nio.file.Files.readString(sockets), port)) {
                        return true;
                    }
                }
            } catch (java.io.IOException ex) {
                // Asked again until the deadline.
            }
            if (System.nanoTime() - deadline >= 0) {
                return false;
            }
            try {
                Thread.sleep(look);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /**
     * Says that a broker ended since it came up, or {@code null} while it runs: an image's build
     * may take minutes, and a task made then would have nothing to authenticate through.
     *
     * @param context The machine.
     * @param container The task.
     * @return The message with the end of its log.
     */
    static @Nullable String ended(final PoreloContext context, final String container) {
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        return TaskLifecycle.alive(state.resolve(BROKER + ".pid"))
                ? null
                : HelperLogEnd.afterCredentials(
                        "the credential proxy ended before the task started",
                        state.resolve(BROKER + ".log"),
                        0,
                        vaultValues(context),
                        java.util.List.of());
    }

    /**
     * Asks a running task whether it reaches this host, and so its broker, by the name its
     * environment holds for it. Without it the agent would only see its every request fail.
     *
     * @param runner Runs commands in the task.
     * @param container The task.
     * @return {@code null} when it does, otherwise why it does not or could not be asked.
     */
    static @Nullable String unreached(final TaskRunner runner, final String container) {
        final String unread = "whether the task reaches its credential broker could not be asked: ";
        try {
            final org.fuin.porelo.core.process.CommandResult hosts = runner.hosts(container);
            return hosts.exitCode() == 0
                    ? TaskWorkspace.verify(hosts.standardOutput(), "credential broker")
                    : unread
                            + "its /etc/hosts could not be read (exit code "
                            + hosts.exitCode()
                            + ")";
        } catch (org.fuin.porelo.core.process.CommandException ex) {
            return unread + ex.getMessage();
        }
    }

    /** Whether this account has a vault at all, open or shut; it is not opened. */
    static boolean hasVault(final PoreloContext context) {
        return context.vault().exists();
    }
}
