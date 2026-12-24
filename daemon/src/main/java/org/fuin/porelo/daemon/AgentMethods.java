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
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.InstallablePackages;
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
import org.fuin.porelo.contracts.daemon.common.EcosystemsNotListed;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.ecosystem.api.EcosystemException;
import org.fuin.porelo.runtime.container.RuntimeHost;
import org.fuin.porelo.vault.RegistryText;
import org.fuin.porelo.vault.VaultEntry;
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
        this.models =
                new ModelLists(
                        context.limits(), org.fuin.porelo.core.process.RunningTelemetry.observer());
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
}
