package org.fuin.porelo.app.vault;

import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.base.PoreloContext;
import org.jspecify.annotations.Nullable;

/**
 * The way a person signs in for Porelo to a provider on this machine: the one place that chooses
 * the command, for a refused import and for a start, its check and {@code porelo setup} alike.
 *
 * @param provider The provider, or the agent's own name where it is not brokered.
 * @param command The command's arguments after {@code porelo}, or empty when no installed agent
 *     signs in to it.
 */
public record ProviderSignIn(String provider, List<String> command) {

    /** Keeps the command unchangeable. */
    public ProviderSignIn {
        Objects.requireNonNull(provider, "provider");
        command = List.copyOf(command);
    }

    /**
     * Chooses the way, opening the installed agents only where another one has to be looked at.
     *
     * @param context The machine.
     * @param provider The provider, or {@code null} for an agent that is not brokered.
     * @param agent The agent that needs or holds the credential.
     * @return The way.
     */
    public static ProviderSignIn of(
            final PoreloContext context,
            final @Nullable ProviderDefinition provider,
            final AgentDefinition agent) {
        return of(
                provider,
                agent,
                () -> {
                    try (InstalledAgents agents = context.agents()) {
                        return definitions(agents);
                    }
                },
                definition -> AgentLogin.signsInHere(context, definition));
    }

    /**
     * Chooses the way among agents that are open already.
     *
     * @param context The machine.
     * @param agents The installed agents.
     * @param provider The provider, or {@code null} for an agent that is not brokered.
     * @param agent The agent that needs or holds the credential.
     * @return The way.
     */
    public static ProviderSignIn of(
            final PoreloContext context,
            final InstalledAgents agents,
            final @Nullable ProviderDefinition provider,
            final AgentDefinition agent) {
        return of(
                provider,
                agent,
                () -> definitions(agents),
                definition -> AgentLogin.signsInHere(context, definition));
    }

    /**
     * Chooses the way for an agent known by its name alone, which need not be installed.
     *
     * @param context The machine.
     * @param provider The provider.
     * @param agent The name of the agent that needs the credential.
     * @return The way.
     */
    public static ProviderSignIn of(
            final PoreloContext context, final ProviderDefinition provider, final String agent) {
        try (InstalledAgents agents = context.agents()) {
            return of(
                    provider,
                    agents.find(agent).map(InstalledAgent::definition).orElse(null),
                    () -> definitions(agents),
                    definition -> AgentLogin.signsInHere(context, definition));
        }
    }

    /**
     * Chooses the way: the provider's grant where it has one, else the agent's own sign-in, else
     * that of the first installed agent whose default provider it is.
     *
     * @param provider The provider, or {@code null} for an agent that is not brokered.
     * @param agent The agent that needs or holds the credential, or {@code null} for one that is
     *     not installed, which is only asked with a provider.
     * @param installed The installed agents, asked only where another one matters.
     * @param signsInHere Whether {@code vault login} can sign an agent in from here.
     * @return The way.
     */
    static ProviderSignIn of(
            final @Nullable ProviderDefinition provider,
            final @Nullable AgentDefinition agent,
            final Supplier<List<AgentDefinition>> installed,
            final Predicate<AgentDefinition> signsInHere) {
        if (provider != null && !provider.grant().isEmpty()) {
            return new ProviderSignIn(
                    provider.name(), authorizing(provider.name(), agent, installed.get()));
        }
        final String name =
                provider == null
                        ? Objects.requireNonNull(agent, "an agent or a provider").name()
                        : provider.name();
        if (agent != null && servesByDefault(agent, name) && signsInHere.test(agent)) {
            return new ProviderSignIn(name, List.of("vault", "login", agent.name()));
        }
        if (provider == null) {
            return new ProviderSignIn(name, List.of());
        }
        return new ProviderSignIn(
                name,
                installed.get().stream()
                        .filter(
                                other ->
                                        other.provider() != null
                                                && name.equals(other.provider().defaultProvider()))
                        .filter(signsInHere)
                        .findFirst()
                        .map(other -> List.of("vault", "login", other.name()))
                        .orElse(List.of()));
    }

    /** Whether an agent's own login stores what this provider needs: it signs in to its default. */
    private static boolean servesByDefault(final AgentDefinition agent, final String provider) {
        return agent.provider() == null
                || agent.provider().defaultProvider() == null
                || provider.equals(agent.provider().defaultProvider());
    }

    /**
     * The grant's command, naming an agent only where several grant it and one has to be chosen.
     */
    private static List<String> authorizing(
            final String provider,
            final @Nullable AgentDefinition agent,
            final List<AgentDefinition> installed) {
        final List<String> granting =
                installed.stream()
                        .filter(other -> other.grantFor(provider) != null)
                        .map(AgentDefinition::name)
                        .toList();
        if (granting.isEmpty()) {
            return List.of();
        }
        if (granting.size() == 1) {
            return List.of("vault", "authorize", provider);
        }
        return List.of(
                "vault",
                "authorize",
                provider,
                "--agent",
                agent != null && granting.contains(agent.name())
                        ? agent.name()
                        : granting.getFirst());
    }

    private static List<AgentDefinition> definitions(final InstalledAgents agents) {
        return agents.all().stream().map(InstalledAgent::definition).toList();
    }

    /**
     * Says the way.
     *
     * @return A clause without a capital or a full stop.
     */
    public String say() {
        return command.isEmpty()
                ? "no installed agent signs in to '" + provider + "'"
                : "sign in for Porelo with 'porelo " + String.join(" ", command) + "'";
    }
}
