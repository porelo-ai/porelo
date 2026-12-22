package org.fuin.porelo.daemon;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentModels;
import org.fuin.porelo.agent.api.LoginFlow;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.InstallablePackages;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.agents.KnownAgents;
import org.fuin.porelo.app.agents.ModelLists;
import org.fuin.porelo.app.agents.ProviderInventory;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.task.FirstStart;
import org.fuin.porelo.app.vault.AgentLogin;
import org.fuin.porelo.app.vault.AgentSignInRuns;
import org.fuin.porelo.contracts.daemon.agents.AgentSignIn;
import org.fuin.porelo.contracts.daemon.agents.AgentSignInStartAnswer;
import org.fuin.porelo.contracts.daemon.agents.AgentSignInStartRequest;
import org.fuin.porelo.contracts.daemon.agents.AgentSignInWaitAnswer;
import org.fuin.porelo.contracts.daemon.agents.AgentSignInWaitRequest;
import org.fuin.porelo.contracts.daemon.agents.AgentSignInsAnswer;
import org.fuin.porelo.contracts.daemon.agents.AgentSignInsRequest;
import org.fuin.porelo.contracts.daemon.agents.AgentsRoutes;
import org.fuin.porelo.contracts.daemon.agents.AgentsServer;
import org.fuin.porelo.contracts.daemon.agents.EcosystemsAnswer;
import org.fuin.porelo.contracts.daemon.agents.EcosystemsRequest;
import org.fuin.porelo.contracts.daemon.agents.Installable;
import org.fuin.porelo.contracts.daemon.agents.InstallableAnswer;
import org.fuin.porelo.contracts.daemon.agents.InstallableRequest;
import org.fuin.porelo.contracts.daemon.agents.ModelsAnswer;
import org.fuin.porelo.contracts.daemon.agents.ModelsFailed;
import org.fuin.porelo.contracts.daemon.agents.ModelsRequest;
import org.fuin.porelo.contracts.daemon.agents.Operation;
import org.fuin.porelo.contracts.daemon.agents.ProvidersAnswer;
import org.fuin.porelo.contracts.daemon.agents.ProvidersRequest;
import org.fuin.porelo.contracts.daemon.agents.SignInRefused;
import org.fuin.porelo.contracts.daemon.common.AdapterServiceDescribed;
import org.fuin.porelo.contracts.daemon.common.EcosystemsNotListed;
import org.fuin.porelo.contracts.daemon.taskcontrol.Agent;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.GitIdentity;
import org.fuin.porelo.contracts.daemon.taskcontrol.InstallArtifact;
import org.fuin.porelo.contracts.daemon.taskcontrol.ShadowedAgent;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.ecosystem.api.EcosystemException;
import org.fuin.porelo.runtime.container.RuntimeHost;
import org.fuin.porelo.vault.RegistryText;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.AdapterWords;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * The Agents contract: what this machine knows of agents, providers, models and ecosystems.
 *
 * <p>Read-only answers about the machine, but for a sign-in, so an interface never shells out to
 * the CLI to find out what is installed or what is waiting.
 */
final class AgentMethods implements AgentsServer {

    private final PoreloContext context;
    private final KnownAgents known;

    /** One per agent, for the daemon's life: a wait after a sign-in ended hears how it ended. */
    private final AgentSignInRuns signIns;

    /** One per daemon, so a list is kept across calls for its hour. */
    private final ModelLists models;

    /** The first start's own question, so a window sees what a start would make of a checkout. */
    private final FirstStart firstStart;

    private AgentMethods(
            final PoreloContext context, final KnownAgents known, final AgentSignInRuns signIns) {
        this.context = context;
        this.known = known;
        this.signIns = signIns;
        this.models = new ModelLists(context.limits());
        this.firstStart = FirstStartReadings.firstStart(context);
    }

    /**
     * Adds this area's contract.
     *
     * @param contracts Where.
     * @param context The machine.
     * @param known The agents this server knows between its calls.
     * @param signIns The daemon's one sign-in registry.
     */
    static void add(
            final DaemonContracts contracts,
            final PoreloContext context,
            final KnownAgents known,
            final AgentSignInRuns signIns) {
        final AgentMethods methods = new AgentMethods(context, known, signIns);
        contracts.<Operation>add(
                guard -> AgentsRoutes.of(methods, operation -> Allowed.OWNER, guard));
    }

    @Override
    public ProvidersAnswer providers(final Call<ProvidersRequest> call) throws IOException {
        // The same rows 'porelo providers' prints, from the same class.
        return ProvidersAnswer.read(ProviderInventory.list(context).asMap()).orThrow();
    }

    @Override
    public ModelsAnswer models(final Call<ModelsRequest> call) throws IOException {
        return models(context, models, call.request(), call.caller());
    }

    @Override
    public AgentSignInsAnswer agentSignIns(final Call<AgentSignInsRequest> call)
            throws IOException {
        // Read once: each read of a passphrase vault is a key derivation.
        final var stored = ProviderViews.readable(context);
        final var providers = context.providers();
        return new AgentSignInsAnswer(
                known.current().agents().stream()
                        .map(
                                agent ->
                                        new AgentSignIn(
                                                agent.name(),
                                                AgentSignInRuns.state(
                                                                providers,
                                                                agent.definition(),
                                                                stored)
                                                        .name(),
                                                signIns.running(agent.name()).orElse(null)))
                        .toList());
    }

    @Override
    public AgentSignInStartAnswer agentSignInStart(final Call<AgentSignInStartRequest> call)
            throws IOException {
        final AgentSignInStartRequest request = call.request();
        final String agent = request.agent();
        // Asked before the sign-in starts anything: its login builds an image and its window
        // attaches through the runtime's host.
        final Optional<RuntimeHost> host = context.host();
        final String lacking = AgentLogin.lackingRole(context.images(), host);
        if (lacking != null) {
            throw new SignInRefused(agent, AgentLogin.Outcome.FAILED.name(), lacking);
        }
        try {
            final AgentSignInRuns.Started started =
                    signIns.start(
                            agent,
                            Boolean.TRUE.equals(request.force()),
                            Boolean.TRUE.equals(request.remote()));
            return new AgentSignInStartAnswer(
                    started.container(),
                    started.started(),
                    started.container().isEmpty()
                            ? List.of()
                            : host.orElseThrow()
                                    .commandLine(
                                            // A closed terminal ends the watching, not the sign-in.
                                            List.of(
                                                    "attach",
                                                    "--sig-proxy=false",
                                                    started.container())));
        } catch (AgentSignInRuns.Refused ex) {
            throw new SignInRefused(agent, ex.outcome().name(), String.valueOf(ex.getMessage()));
        }
    }

    @Override
    public AgentSignInWaitAnswer agentSignInWait(final Call<AgentSignInWaitRequest> call)
            throws IOException {
        final AgentSignInRuns.Ended ended = signIns.await(call.request().agent());
        return new AgentSignInWaitAnswer(ended.stored(), ended.reason());
    }

    @Override
    public EcosystemsAnswer ecosystems(final Call<EcosystemsRequest> call) throws IOException {
        final String named = call.request().checkout();
        try {
            final Path checkout = named == null ? null : FirstStartReadings.checkout(named);
            return EcosystemsAnswer.read(firstStart.ecosystems(checkout).asMap()).orThrow();
        } catch (FirstStart.Refused ex) {
            throw FirstStartReadings.firstStartRefused(ex);
        } catch (EcosystemException ex) {
            throw new EcosystemsNotListed(RegistryText.printable(String.valueOf(ex.getMessage())));
        }
    }

    @Override
    public InstallableAnswer installable(final Call<InstallableRequest> call) throws IOException {
        // Asked of this machine's own package source, never of a list kept here: every
        // published agent package provides 'porelo-agent' (the test stub does not) and
        // every transport 'porelo-transport', so a package published this morning is
        // offered this morning.
        return new InstallableAnswer(
                new InstallablePackages(context.runner())
                        .list().stream()
                                .map(
                                        one ->
                                                new Installable(
                                                        one.name(),
                                                        one.kind(),
                                                        one.description(),
                                                        one.installed(),
                                                        one.version()))
                                .toList());
    }

    /**
     * Answers {@code Agents} of the TaskControl contract.
     *
     * @param known The agents this server knows between its calls.
     * @return Every agent installed here, what could not be asked, and what is never run.
     */
    static AgentsAnswer agents(final KnownAgents known) {
        // Only an agent whose program is new or changed is started; the rest are answered as they
        // were, with what they found of themselves at the reading before.
        final KnownAgents.Snapshot agents = known.current();
        final List<Agent> found =
                agents.agents().stream()
                        .map(
                                agent ->
                                        found(
                                                        entry(
                                                                agent.name(),
                                                                agent.definition(),
                                                                agent.executable()),
                                                        agent.found())
                                                .services(services(agent.description()))
                                                .build())
                        .toList();
        // Which copy of a shadowed name runs is a rule, and it lives in AgentDirectory with the
        // scan that implements it. Reported separately because a shadowed binary is never started
        // and so has no agent entry to carry a flag. Two ways a binary ends up installed and never
        // run, and one list: an earlier location holds the same FILE NAME, or another binary
        // claimed the same DECLARED NAME first. Different causes, identical consequence, and an
        // interface has one thing to say about both - so they are not split into two fields
        // nobody asked for.
        final List<ShadowedAgent> hidden =
                agents.shadowed().entrySet().stream()
                        .map(
                                pair ->
                                        new ShadowedAgent(
                                                pair.getKey().toString(),
                                                pair.getValue().toString()))
                        .toList();
        // What could not be asked matters as much as what could: an agent that fails to describe
        // itself is installed and unusable, and silence would read as absent.
        final AgentsAnswer answer = new AgentsAnswer(found, Map.copyOf(agents.failures()), hidden);
        // Once this answer is made and before it is sent, so a sign-in since shows by the next
        // call without this one waiting for it.
        known.readAgain();
        return answer;
    }

    /** An adapter's words are a stranger's: each is made printable. */
    private static List<AdapterServiceDescribed> services(final AdapterDescription description) {
        return description.services().stream()
                .map(
                        service ->
                                new AdapterServiceDescribed(
                                        AdapterWords.shown(service.name()),
                                        AdapterWords.shown(service.contract()),
                                        service.version(),
                                        service.minor() > 0 ? (long) service.minor() : null,
                                        shown(service.functions()),
                                        shown(service.credentialKinds())))
                .toList();
    }

    private static List<String> shown(final List<String> words) {
        return words.stream().map(AdapterWords::shown).toList();
    }

    /**
     * Answers {@code Models}: the provider's list, or the selected agent's matching model menu. A
     * fresh ask from a task's socket is answered as one that is not fresh.
     *
     * @param context The machine.
     * @param models The daemon's one keeper of lists.
     * @param request The call's.
     * @param caller Who asks: a task's fresh ask takes what was kept.
     * @return The reply.
     */
    static ModelsAnswer models(
            final PoreloContext context,
            final ModelLists models,
            final ModelsRequest request,
            final Caller caller) {
        return models(
                context.providers(),
                context::readableCredentials,
                models,
                request,
                caller,
                name -> {
                    try (var installed = context.agents()) {
                        return installed.find(name).map(agent -> agent.definition()).orElse(null);
                    }
                });
    }

    /**
     * Answers {@code Models} from the providers and the vault given.
     *
     * @param providers The providers this machine declares, by name.
     * @param credentials What the vault holds, read only when a provider is asked.
     * @param models The daemon's one keeper of lists.
     * @param request The call's.
     * @param caller Who asks: a task's fresh ask takes what was kept.
     * @return The reply.
     */
    static ModelsAnswer models(
            final Map<String, ProviderDefinition> providers,
            final Supplier<Optional<Map<String, VaultEntry>>> credentials,
            final ModelLists models,
            final ModelsRequest request,
            final Caller caller) {
        return models(providers, credentials, models, request, caller, name -> null);
    }

    /** Answers with the installed agent definitions supplied by the caller. */
    static ModelsAnswer models(
            final Map<String, ProviderDefinition> providers,
            final Supplier<Optional<Map<String, VaultEntry>>> credentials,
            final ModelLists models,
            final ModelsRequest request,
            final Caller caller,
            final Function<String, @Nullable AgentDefinition> agents) {
        final String requested = request.agent();
        final AgentModels declared;
        if (requested == null) {
            declared = AgentModels.NONE;
        } else {
            final AgentDefinition agent = agents.apply(requested);
            if (agent == null) {
                throw new InvalidParameter("agent");
            }
            declared = agent.models();
        }
        final String name = request.provider();
        final ProviderDefinition provider = providers.get(name);
        // An agent's menu cannot make an undeclared provider usable.
        if (provider == null) {
            throw modelsFailed(
                    name,
                    "this machine declares no provider '"
                            + RegistryText.printable(name)
                            + "'; 'porelo providers' lists those it does");
        }
        final List<AgentModels.Model> fallback = declared.providers().getOrDefault(name, List.of());
        try {
            // A task's agent takes what was kept: its fresh asks would spend the person's key.
            final boolean fresh =
                    Boolean.TRUE.equals(request.fresh()) && !(caller instanceof Caller.Task);
            final ModelLists.Listing listing = models.list(provider, credentials, fresh);
            return "none".equals(listing.from()) && !fallback.isEmpty()
                    ? agentModels(fallback)
                    : answer(listing);
        } catch (ModelLists.Failed ex) {
            if (!fallback.isEmpty()) {
                return agentModels(fallback);
            }
            throw modelsFailed(name, String.valueOf(ex.getMessage()));
        }
    }

    private static ModelsAnswer agentModels(List<AgentModels.Model> models) {
        // Static menus belong to an agent, never the provider's cache or minute limit.
        return answer(
                new ModelLists.Listing(
                        models.stream()
                                .map(model -> new ModelLists.Model(model.id(), model.name(), null))
                                .toList(),
                        "agent",
                        Instant.now()));
    }

    private static ModelsAnswer answer(final ModelLists.Listing listing) {
        return ModelsAnswer.read(listing.asMap()).orThrow();
    }

    private static ModelsFailed modelsFailed(final String provider, final String message) {
        return new ModelsFailed(RegistryText.printable(provider), message);
    }

    /**
     * Adds what an agent found of itself to its entry.
     *
     * @param entry The agent's entry.
     * @param finds What it found.
     * @return The entry.
     */
    static Agent.Builder found(final Agent.Builder entry, final AgentChoice.Found finds) {
        final String provider = finds.provider();
        return entry.found(finds.state().name())
                .foundProvider(provider == null ? "" : provider)
                .foundPaths(finds.paths())
                .foundVia(finds.throughVault() ? "vault" : null);
    }

    /**
     * Begins one agent as {@code Agents} answers it: all its definition says.
     *
     * @param name The name the binary calls itself by.
     * @param definition What it declares.
     * @param executable Where it was found.
     * @return The entry, without its services and what it found.
     */
    static Agent.Builder entry(
            final String name, final AgentDefinition definition, final Path executable) {
        final List<String> login = definition.loginArguments();
        final LoginFlow flow = definition.loginFlow();
        final String version = definition.version();
        final String documentation = definition.loginDocumentation();
        return Agent.builder()
                .name(name)
                .label(definition.label())
                .binary(definition.binary())
                .version(version == null ? "" : version)
                .from(executable.toString())
                // Declared in the manifest: Porelo must not guess a verb, because hardcoding one
                // agent's would be wrong for the rest. Empty when the agent declares no login at
                // all, which is most of them: a credential that is an API key has nothing to log
                // in to.
                .loginArguments(login == null ? List.of() : login)
                .canLogIn(login != null)
                // The whole command, not the verb for a client to spell out: a client that
                // composes it is right until the day the verb moves, and then it is wrong
                // everywhere at once.
                .loginCommand(login == null ? List.of() : List.of("porelo", "vault", "login", name))
                // Absent when the definition names none, so a client never reads a guess.
                .loginFlow(flow == null ? null : flow.value())
                .loginDocumentation(documentation == null ? "" : documentation)
                .allowedDomains(definition.allowedDomains())
                // Asked for and deliberately not given: absent from the allowed list alone means
                // nobody mentioned it, this means somebody decided.
                .refusedDomains(definition.refusedDomains())
                .artifacts(definition.artifacts().stream().map(AgentMethods::artifact).toList())
                // What an agent's commits are signed with, which a pre-push guard decides on.
                .commitsAs(
                        new GitIdentity(
                                definition.gitIdentity().name(), definition.gitIdentity().email()))
                // What Start's effort takes for it, in the definition's order; empty: none.
                .efforts(definition.effort().values())
                // The flag a model is passed with; absent: it takes none, and Start refuses one.
                .modelFlag(definition.headless().modelFlag());
    }

    /**
     * Returns one download of an agent's image as {@code Agents} answers it.
     *
     * @param artifact The download.
     * @return It.
     */
    static InstallArtifact artifact(final org.fuin.porelo.agent.api.InstallArtifact artifact) {
        final String sha256 = artifact.sha256();
        final String reason = artifact.reason();
        return new InstallArtifact(
                artifact.url(),
                sha256 == null ? "" : sha256,
                artifact.target(),
                artifact.unverified(),
                reason == null ? "" : reason,
                artifact.owner().word());
    }
}
