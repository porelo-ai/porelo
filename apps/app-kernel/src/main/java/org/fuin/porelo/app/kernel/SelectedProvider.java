package org.fuin.porelo.app.kernel;

import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.agent.api.ProviderRoute;
import org.fuin.porelo.app.account.Offer;
import org.jspecify.annotations.Nullable;

/**
 * The provider a task uses, and the route the agent takes to it.
 *
 * <p>Where the two declarations meet. An agent says which dialect it speaks and how it must be
 * pointed somewhere; a provider says where it is and how to address it. Neither states the other's
 * facts, so this is the only place that needs both.
 *
 * @param definition Who serves the models.
 * @param route How the proxy stands in for them for this agent.
 */
public record SelectedProvider(ProviderDefinition definition, ProviderRoute route) {

    /**
     * Chooses the provider for an agent.
     *
     * @param declared Providers found on this machine, by name.
     * @param agent The agent's own definition.
     * @param requested Provider the operator asked for, or {@code null} for the agent's default.
     * @return The selection, or {@code null} when this agent is not brokered at all.
     * @throws AgentException If the name is unknown, or the agent cannot drive it.
     */
    @Nullable
    public static SelectedProvider choose(
            Map<String, ProviderDefinition> declared,
            AgentDefinition agent,
            @Nullable String requested) {
        final Choice choice = consider(declared, agent, requested);
        if (choice.refusal() != null) {
            throw new AgentException(choice.detail());
        }
        return choice.selection();
    }

    /**
     * Returns the declared providers an agent can drive, by name.
     *
     * @param declared Providers found on this machine, by name.
     * @param agent The agent's own definition.
     * @return Their names, sorted; empty when the agent is not brokered.
     */
    public static java.util.List<String> drivable(
            final Map<String, ProviderDefinition> declared, final AgentDefinition agent) {
        if (agent.provider() == null) {
            return java.util.List.of();
        }
        return declared.entrySet().stream()
                .filter(entry -> agent.provider().canDrive(entry.getValue()))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    /**
     * Asks a person which provider to use for an agent that names no default, from those it can
     * drive, where a start would otherwise be refused for want of {@code --provider}.
     *
     * @param declared Providers found on this machine, by name.
     * @param agent The agent's own definition.
     * @param offer Who is asked.
     * @return The provider chosen, or {@code null} when nobody chose one - the refusal stands.
     */
    public static @Nullable String pick(
            final Map<String, ProviderDefinition> declared,
            final AgentDefinition agent,
            final Offer offer) {
        if (offer == Offer.NOBODY) {
            return null;
        }
        return offer.choose(
                "'" + agent.name() + "' names no default provider",
                drivable(declared, agent),
                "porelo task start --provider <name>");
    }

    /** Why an agent cannot be pointed at a provider. */
    public enum Refusal {

        /** The agent names no default and the run chose none, so somebody has to pick one. */
        NO_PROVIDER_CHOSEN,

        /** The provider that was asked for is not declared on this machine. */
        UNKNOWN_PROVIDER,

        /** The provider is declared but does not serve the dialect this agent speaks. */
        WRONG_DIALECT,

        /**
         * The agent speaks {@code native} and lists the providers it knows, and this one is not
         * among them: it would be told the name and nothing else, and fail inside the task.
         */
        UNKNOWN_TO_AGENT
    }

    /**
     * The outcome of choosing, as a value rather than as an exception.
     *
     * <p>Exists so that {@link #choose} and anything answering "could this start" reach the same
     * verdict from the same code. Without it a caller had to read the exception's message to find
     * out which of them happened, which is parsing prose for a decision - the thing this contract
     * forbids everywhere else.
     *
     * @param selection The provider, or {@code null} when there is none to choose or the choice was
     *     refused.
     * @param refusal Why it was refused, or {@code null} when it was not.
     * @param wanted The provider name that was looked for, or {@code null} when none was named.
     * @param detail What to tell a person. Always set.
     */
    public record Choice(
            @Nullable SelectedProvider selection,
            @Nullable Refusal refusal,
            @Nullable String wanted,
            String detail) {}

    /**
     * Works out which provider an agent would use, without throwing.
     *
     * @param declared Providers found on this machine, by name.
     * @param agent The agent's own definition.
     * @param requested Provider the operator asked for, or {@code null} for the agent's default.
     * @return The choice, refused or not.
     */
    public static Choice consider(
            Map<String, ProviderDefinition> declared,
            AgentDefinition agent,
            @Nullable String requested) {

        if (agent.provider() == null) {
            // Not an error: the agent takes its credential directly and there is nothing to stand
            // in for.
            return new Choice(null, null, null, "'" + agent.name() + "' is not brokered");
        }
        final String wanted = requested != null ? requested : agent.provider().defaultProvider();
        if (wanted == null) {
            return new Choice(
                    null,
                    Refusal.NO_PROVIDER_CHOSEN,
                    null,
                    "'"
                            + agent.name()
                            + "' names no default provider, so one has to be chosen"
                            + " with --provider. Declared: "
                            + names(declared));
        }
        final ProviderDefinition provider = declared.get(wanted);
        if (provider == null) {
            return new Choice(
                    null,
                    Refusal.UNKNOWN_PROVIDER,
                    wanted,
                    "No provider '" + wanted + "' is declared. Found: " + names(declared));
        }
        final String dialect = agent.provider().dialectFor(provider);
        if (dialect == null && !agent.provider().knows(provider)) {
            // Refused here rather than inside the task, where the agent would answer that it
            // does not know the provider after everything was made for it.
            return new Choice(
                    null,
                    Refusal.UNKNOWN_TO_AGENT,
                    wanted,
                    "'"
                            + agent.name()
                            + "' does not know the provider '"
                            + wanted
                            + "' - it knows "
                            + String.join(", ", agent.provider().knows())
                            + "; choose one of them with --provider");
        }
        if (dialect == null) {
            // Named rather than attempted: the request would otherwise go out in a wire format the
            // provider does not serve and come back as a confusing model error.
            return new Choice(
                    null,
                    Refusal.WRONG_DIALECT,
                    wanted,
                    "'"
                            + agent.name()
                            + "' speaks '"
                            + agent.provider().dialect()
                            + "', which '"
                            + wanted
                            + "' does not serve - it offers "
                            + provider.dialects().keySet());
        }
        return new Choice(
                new SelectedProvider(
                        provider, ProviderRoute.of(provider, agent.provider(), dialect)),
                null,
                wanted,
                wanted);
    }

    /**
     * Works out which provider an agent would use as {@link #consider(Map, AgentDefinition,
     * String)} does, and says of one whose file is refused that it is, not that none is declared.
     *
     * @param providers Who the machine knows about.
     * @param refused Says of a name why its file is refused, or {@code null} when none is.
     * @param agent The agent's own definition.
     * @param requested Provider the operator asked for, or {@code null} for the agent's default.
     * @return The choice, refused or not.
     */
    public static Choice consider(
            final Map<String, ProviderDefinition> providers,
            final Function<String, @Nullable String> refused,
            final AgentDefinition agent,
            final @Nullable String requested) {
        final Choice choice = consider(providers, agent, requested);
        final String refusal =
                choice.refusal() == Refusal.UNKNOWN_PROVIDER && choice.wanted() != null
                        ? refused.apply(choice.wanted())
                        : null;
        return refusal == null
                ? choice
                : new Choice(null, Refusal.UNKNOWN_PROVIDER, choice.wanted(), refusal);
    }

    /**
     * Returns the vault key a task's credential is stored under.
     *
     * <p>The provider's name, because the credential is the provider's: two agents reaching the
     * same provider must find one entry, not store two copies of the same secret under their own
     * names. The agent's name answers nothing for a provider: an entry stored under it is no
     * provider's credential.
     *
     * @param agentName The agent's own name, the key of a task that brokers no provider.
     * @param providerName The provider serving this task, or {@code null} when it is not brokered.
     * @return Key to look the credential up by.
     */
    public static String credentialKey(String agentName, @Nullable String providerName) {
        return providerName == null ? agentName : providerName;
    }

    private static String names(Map<String, ProviderDefinition> declared) {
        return declared.isEmpty() ? "none" : String.join(", ", declared.keySet());
    }

    /**
     * Returns the provider's name.
     *
     * @return Short name.
     */
    public String name() {
        return definition.name();
    }
}
