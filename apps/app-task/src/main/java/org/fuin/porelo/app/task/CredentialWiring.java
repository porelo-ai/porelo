package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.PackagesNeed;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.kernel.HeldSignIn;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The host-side processes that stand between a task and a real credential.
 *
 * <p>Split out of {@code TaskRunCommand} after {@link CredentialChoice}, which decides *which*
 * credential a task uses; this starts what serves it. The credential broker and the package
 * repository broker have one property in common: the container talks to them at this host, each at
 * a port of its own, and neither ever hands over what it holds.
 *
 * <p>Each one it starts is recorded, because a task that is stopped and resumed has to bring the
 * same processes back, before its container.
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

    /** The helper that serves the task's package repositories, as it is recorded. */
    static final String REPOSITORY_BROKER = "repository";

    /**
     * Tells whether a recorded helper is one of the task's brokers.
     *
     * @param helper Its name.
     * @return Whether it is the credential broker or that of the package repositories.
     */
    static boolean isBroker(final String helper) {
        return BROKER.equals(helper) || REPOSITORY_BROKER.equals(helper);
    }

    /** The name of the file the repository broker writes the task's token to. */
    static final String REPOSITORY_TOKEN = TaskSecrets.REPOSITORY_FILE;

    /**
     * Decides which of the task's package repositories are read through its broker, before anything
     * is started for it: a task whose broker serves none gets no port for it.
     *
     * <p>A repository whose credential cannot be given - the one its project names is not declared
     * or does not fit, two answer it equally, the vault is locked or holds no secret for it - is
     * said and left out, as another credential of the task is: its build then meets the
     * repository's own refusal. One that no credential reads is reached through the egress and is
     * not the broker's.
     *
     * @param declared The project's tool repositories, each with the credential that reads it.
     * @param out Where a repository that is left out is said.
     * @return Those it serves, each with its credential.
     */
    java.util.List<PackagesNeed.Resolved> servedRepositories(
            final java.util.List<PackagesNeed.Resolved> declared, final PrintWriter out) {
        final java.util.List<PackagesNeed.Resolved> served = new java.util.ArrayList<>();
        for (final PackagesNeed.Resolved each : declared) {
            if (!each.brokered()) {
                continue;
            }
            final org.fuin.porelo.core.credential.Credential credential = each.credential();
            final String missing =
                    each.problem() != null || credential == null
                            ? each.problem()
                            : secretUnavailable(credential);
            if (missing != null) {
                out.println("repository " + each.repository().name() + " none - " + missing);
            } else {
                served.add(each);
            }
        }
        out.flush();
        return java.util.List.copyOf(served);
    }

    /**
     * Starts the task's repository broker for the repositories a credential reads: GET and HEAD
     * under each one's prefix, the credential added on the host. Nothing of the credential enters
     * the task: only the broker's address, with a token that is worth nothing anywhere else.
     *
     * @param served What {@link #servedRepositories} answered, at least one.
     * @param container The container.
     * @param port The port held for it on this host's loopback.
     * @param out Where progress is reported: names and variables, never an address.
     * @param err Where problems are reported.
     * @return Each repository's address.
     * @throws BrokerDown When the broker was started and did not come up within the helpers'
     *     patience; it is ended by its own handle, never left running.
     */
    RepositoryPlumbing startRepositories(
            final java.util.List<PackagesNeed.Resolved> served,
            final String container,
            final int port,
            final PrintWriter out,
            final PrintWriter err) {
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        final java.nio.file.Path tokenFile = state.resolve(REPOSITORY_TOKEN);
        final java.util.List<String> command =
                new java.util.ArrayList<>(
                        java.util.List.of(
                                PoreloBinary.path(),
                                "vault",
                                "repositories",
                                PORT,
                                String.valueOf(port),
                                "--token-file",
                                tokenFile.toString(),
                                "--pid-file",
                                state.resolve(REPOSITORY_BROKER + ".pid").toString()));
        for (final PackagesNeed.Resolved each : served) {
            command.add("--repository");
            command.add(
                    each.repository().name()
                            + "="
                            + java.util.Objects.requireNonNull(each.credential()).id()
                            + "|"
                            + each.repository().url());
        }
        final Process broker;
        try {
            // One an earlier start of the name left would be taken for this broker's.
            java.nio.file.Files.deleteIfExists(tokenFile);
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
        final HelperWait wait = new HelperWait(broker, context.limits());
        final String token = wait.token(tokenFile);
        // Its pid as well as its token: one that never records it is a broker nothing that cleans
        // up by the pid files finds, and the start that went on left it running.
        if (token == null
                || !wait.until(() -> listens(port))
                || !wait.recorded(state.resolve(REPOSITORY_BROKER + ".pid"))) {
            final String failed = wait.failed("porelo: the repository broker did not come up");
            // Ended here, by its own handle: it may never have recorded its pid, and the pid files
            // of the name are every start's.
            org.fuin.porelo.wire.HelperPid.end(
                    broker.toHandle(),
                    context.limits().machines(GateWiring.HELPER_GRACE),
                    context.limits());
            err.println(logEnd(failed, state.resolve(REPOSITORY_BROKER + ".log")));
            err.flush();
            throw new BrokerDown("the repository broker did not come up");
        }
        final java.util.Map<String, String> addresses = new java.util.LinkedHashMap<>();
        final java.util.Map<String, String> environment = new java.util.LinkedHashMap<>();
        for (final PackagesNeed.Resolved each : served) {
            final String name = each.repository().name();
            final String variable = "PORELO_REPOSITORY_" + variableSuffix(name) + "_URL";
            addresses.put(name, TaskWiring.repositoryUrl(port, token, name));
            environment.put(variable, java.util.Objects.requireNonNull(addresses.get(name)));
            // The address holds the token, so it is not said.
            out.println("repository " + name + " as " + variable);
        }
        out.flush();
        return new RepositoryPlumbing(addresses, environment);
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
     * @param addresses Each repository's address with the task's token, by the repository's name.
     * @param environment The same addresses, as {@code PORELO_REPOSITORY_<NAME>_URL}.
     */
    record RepositoryPlumbing(
            java.util.Map<String, String> addresses, java.util.Map<String, String> environment) {

        /** Copies both. */
        RepositoryPlumbing {
            addresses = java.util.Map.copyOf(addresses);
            environment = java.util.Map.copyOf(environment);
        }

        /** The names alone: an address holds the task's token. */
        @Override
        public String toString() {
            return "RepositoryPlumbing" + new java.util.TreeSet<>(addresses.keySet());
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
                java.util.stream.Stream.concat(
                                environment.values().stream(),
                                tokensIn(environment.values()).stream())
                        .filter(value -> value.length() >= HelperLogEnd.SHORTEST)
                        .toList());
    }

    /** One of Porelo's own tokens within a longer text, such as an address. */
    private static final java.util.regex.Pattern TOKEN =
            java.util.regex.Pattern.compile(
                    java.util.regex.Pattern.quote(org.fuin.porelo.vault.PhantomToken.PREFIX)
                            + "[A-Za-z0-9_-]+");

    /**
     * Returns the task's tokens that stand within longer values: a tool prints an address of its
     * own that begins with the one it was given, which masking the whole value does not find.
     *
     * @param values The values, such as those of a task's environment.
     * @return The tokens alone.
     */
    static java.util.List<String> tokensIn(final java.util.Collection<String> values) {
        return values.stream()
                .flatMap(value -> TOKEN.matcher(value).results())
                .map(java.util.regex.MatchResult::group)
                .distinct()
                .toList();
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

    /**
     * Returns where the agent was told to send its requests.
     *
     * <p>An agent that reads it from a file of its own has no variable to take it from, which is
     * why the endpoint is passed to the agent rather than left implicit.
     *
     * @param agent The agent.
     * @param broker The port of the task's broker, or zero when nothing was brokered.
     * @return Endpoint, or empty when nothing was brokered.
     */
    String endpointFor(org.fuin.porelo.agent.api.InstalledAgent agent, int broker) {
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
        return endpointFor(route, addsPath, broker);
    }

    /**
     * Returns the endpoint an agent is told about: the same address its base URL variable holds.
     *
     * @param route The route to the provider.
     * @param addsPath Whether the agent adds the dialect's path itself.
     * @param broker The port of the task's broker, or zero when nothing was brokered.
     * @return Endpoint, or empty when nothing was brokered.
     */
    static String endpointFor(
            final org.fuin.porelo.agent.api.ProviderRoute route,
            final boolean addsPath,
            final int broker) {
        // The dialect's path belongs on the endpoint rather than in the agent: the same provider
        // serves different wire formats under different paths, and only the provider knows which -
        // unless the agent adds it itself.
        return broker == 0 ? "" : endpoint(route, addsPath, broker);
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
     * @param upstreamHost Provider host to withhold from the firewall.
     * @param environment Variables the container needs to use the proxy.
     * @param mcpServers The MCP servers outside of Porelo the task reaches, each with its token.
     */
    public record CredentialPlumbing(
            String upstreamHost,
            java.util.Map<String, String> environment,
            java.util.List<org.fuin.porelo.agent.api.McpServer> mcpServers) {

        /** Constructor for a task that reaches no MCP server outside of Porelo. */
        public CredentialPlumbing(String upstreamHost, java.util.Map<String, String> environment) {
            this(upstreamHost, environment, java.util.List.of());
        }

        /** Without what it holds, as a line must never carry that. */
        @Override
        public String toString() {
            return "CredentialPlumbing[" + upstreamHost + "]";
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
        if (context.credentialRegistry().all().stream()
                .filter(record -> record.id().equals(id))
                .noneMatch(record -> needs.secretOf(record) != null)) {
            return StartCredentials.State.MISSING;
        }
        final ProviderCredentials.Held model = recordedModel(context, name);
        // Another record's end is judged where it is lent.
        return model == null ? StartCredentials.State.PRESENT : stateOf(model);
    }

    /**
     * Finds the model credential a stopped task's broker was started with.
     *
     * @param context The machine.
     * @param name The recorded name of a record's secret.
     * @return The record and its secret, or {@code null} when it is none of a provider's here.
     */
    static ProviderCredentials.@Nullable Held recordedModel(PoreloContext context, String name) {
        final ProviderCredentials models = new ProviderCredentials(context);
        return context.credentialRegistry().all().stream()
                .filter(record -> record.vaultName().equals(name))
                .filter(record -> ProviderCredentials.isModel(context, record))
                .findFirst()
                .flatMap(
                        record ->
                                models.lend(record)
                                        .map(
                                                lent ->
                                                        new ProviderCredentials.Held(
                                                                record,
                                                                ProviderViews.view(record, lent))))
                .orElse(null);
    }

    /** Returns what a start is told of a model credential it looked for. */
    static StartCredentials.State stateOf(ProviderCredentials.@Nullable Held held) {
        if (held == null) {
            return StartCredentials.State.MISSING;
        }
        return HeldSignIn.endedForGood(held.view(), java.time.Instant.now())
                ? StartCredentials.State.ENDED
                : StartCredentials.State.PRESENT;
    }

    /** Says that a model credential ended, and when. */
    static String ended(ProviderCredentials.Held held) {
        final String name = "for '" + held.record().instance().adapter() + "' ended at ";
        return StartCredentialRefusals.isKey(held)
                ? "the key " + name + held.record().expires()
                : "the sign-in " + name + held.record().expires() + " and cannot be renewed";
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
            case ENDED -> "the credential for '" + name + "' ended and cannot be renewed";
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
        return takesCredential(choice, agent)
                ? availability(agent)
                : StartCredentials.State.PRESENT;
    }

    /**
     * Says whether an agent is given a brokered credential for the provider chosen: the provider is
     * reached through a route, and it or the agent names the variable a token goes in.
     *
     * @param choice What the credential is chosen from.
     * @param agent The agent.
     * @return Whether it is.
     */
    static boolean takesCredential(
            final CredentialChoice choice, final org.fuin.porelo.agent.api.InstalledAgent agent) {
        final SelectedProvider selection = choice.provider(agent);
        return selection != null && choice.tokenVariable(agent) != null;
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
        return stateOf(choice.held(agent));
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
            @Nullable McpRoute mcp) {}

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
                    if (!destination.takesKey() || destination.loan() != null) {
                        // A loan's record is checked before the start and at every request; an
                        // entry of the same name is another thing.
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
                own != null ? own.provider() : isProvider(primary) ? primary.name() : null;
        if (primaryProvider != null)
            command.addAll(java.util.List.of("--provider-name", primaryProvider));
        routes.forEach(
                (name, destination) -> {
                    if (isProvider(destination)) {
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
                    if (destination.loan() != null) {
                        command.addAll(
                                java.util.List.of(
                                        TaskLoans.OPTION,
                                        name + "=" + destination.loan().written()));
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

        final HelperWait wait = new HelperWait(broker, context.limits());
        final String token = wait.token(tokenFile);
        // Recorded before its token is published; a broker whose pid is not there is one nothing
        // that cleans up by the pid files finds, and the start that went on left it running.
        if (token == null
                || !wait.until(() -> listens(port))
                || !wait.recorded(state.resolve("vault.pid"))) {
            final String failed = wait.failed("porelo: the credential proxy did not come up");
            // Ended here, by its own handle: it may never have recorded its pid, and then nothing
            // that cleans up by the pid files finds it.
            org.fuin.porelo.wire.HelperPid.end(
                    broker.toHandle(),
                    context.limits().machines(GateWiring.HELPER_GRACE),
                    context.limits());
            err.println(logEnd(failed, state.resolve("vault.log")));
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
                            // Written before the one waited for: one not there never comes.
                            : HelperWait.written(routeTokens.resolve(name + ".token"));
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
                own != null ? own.route().upstreamHost() : where(primary),
                environment,
                java.util.List.copyOf(servers));
    }

    /** Whether a destination is a declared provider, as no loan's is. */
    private boolean isProvider(final Destination destination) {
        return destination.loan() == null && context.providers().containsKey(destination.name());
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
            // Without a base URL the agent uses its own compiled-in endpoint.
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
     * Whether something listens on a port of this host's loopback; its holder never does. Read from
     * the kernel's table: a connection made only to ask is gone before the broker looks up its
     * account, and would be logged as one refused.
     */
    private static boolean listens(final int port) {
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
            // Asked again until the wait ends.
        }
        return false;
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
     * Returns what a task's broker is called where it is not reached.
     *
     * @param credential Whether it has a credential broker; else it has that of its package
     *     repositories alone.
     * @return The name.
     */
    static String called(final boolean credential) {
        return credential ? "credential broker" : "package repository broker";
    }

    /**
     * Asks a running task whether it reaches this host, and so its broker, by the name its
     * environment holds for it. Without it the task would only see its every request fail.
     *
     * @param runner Runs commands in the task.
     * @param container The task.
     * @param broker What the broker is called: the credential broker, or the one of its package
     *     repositories where the task has no other.
     * @return {@code null} when it does, otherwise why it does not or could not be asked.
     */
    static @Nullable String unreached(
            final TaskRunner runner, final String container, final String broker) {
        final String unread = "whether the task reaches its " + broker + " could not be asked: ";
        try {
            final org.fuin.porelo.core.process.CommandResult hosts = runner.hosts(container);
            return hosts.exitCode() == 0
                    ? TaskWorkspace.verify(hosts.standardOutput(), broker)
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
