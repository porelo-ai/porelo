package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.CredentialHeaders;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;

/**
 * Which credential a task will use, and what to tell the operator about it.
 *
 * <p>Split out of {@code TaskRunCommand} with {@link EgressReport} and {@link AgentStaging}. The
 * three questions here - which provider, which vault key, which variable - are asked from several
 * places in a run and answered from the same three inputs, and the warnings beside them are the
 * ones an operator needs before a task fails on authentication rather than after.
 *
 * <p>The provider is resolved once and remembered: choosing it consults the installed providers and
 * the agent's own definition, and asking twice could answer differently if either changed under a
 * running task.
 */
public final class CredentialChoice {

    /** Used when neither the flag nor the stored entry says which kind this is. */
    private static final String DEFAULT_CREDENTIAL_TYPE = "api-key";

    private final PoreloContext context;

    private final @Nullable String providerName;

    private final @Nullable String requestedType;

    private final @Nullable String agentName;

    private boolean providerResolved;

    private @Nullable SelectedProvider provider;

    /**
     * Constructor with what the operator asked for.
     *
     * @param context Where the providers and the vault come from.
     * @param providerName Value of {@code --provider}, or {@code null}.
     * @param requestedType Value of {@code --credential-type}, or {@code null}.
     * @param agentName Value of {@code --agent}, or {@code null}.
     */
    public CredentialChoice(
            PoreloContext context,
            @Nullable String providerName,
            @Nullable String requestedType,
            @Nullable String agentName) {
        this.context = context;
        this.providerName = providerName;
        this.requestedType = requestedType;
        this.agentName = agentName;
    }

    /**
     * Returns the name this task's credential is stored under.
     *
     * <p><strong>The provider's name, not the agent's.</strong> A credential belongs to whoever
     * issued it: pointing a second agent at a provider the first already uses meant storing the
     * same key twice, under two agent names, with neither saying which provider it was for. An
     * entry under the agent's name answers nothing.
     *
     * @param agent The agent.
     * @return The record's secret name, or {@code null} when no record answers: an entry under the
     *     provider's name is never lent in its place.
     */
    @Nullable
    public String credentialName(org.fuin.porelo.agent.api.InstalledAgent agent) {
        final ProviderCredentials.Held held = held(agent);
        return held == null ? null : held.record().vaultName();
    }

    /**
     * Returns the name a refusal calls this task's credential by: the provider's, not the agent's.
     * It names what is missing and is never looked up.
     *
     * @param agent The agent.
     * @return The name.
     */
    public String credentialLabel(org.fuin.porelo.agent.api.InstalledAgent agent) {
        final SelectedProvider selection = provider(agent);
        return SelectedProvider.credentialKey(
                agent.name(), selection == null ? null : selection.name());
    }

    /**
     * Finds the record a call of this task needs, by what it states: the provider at its upstream,
     * the person, and the kind the start named (else the only kind there is).
     *
     * <p>Asked afresh each time: a sign-in made while a start waits is found by the next question.
     *
     * @param agent The agent.
     * @return The record and its secret, or {@code null} when none answers, the vault is shut, or
     *     two kinds answer and none was named; {@link #refusal} then says which.
     */
    public ProviderCredentials.@Nullable Held held(org.fuin.porelo.agent.api.InstalledAgent agent) {
        final SelectedProvider selection = provider(agent);
        unsaid = null;
        if (selection == null) {
            return null;
        }
        try {
            return new ProviderCredentials(context)
                    .held(selection.definition(), requestedType, agentPreference(agent))
                    .orElse(null);
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            unsaid = ex.getMessage();
            return null;
        }
    }

    /** What the last {@link #held} refused with, or {@code null}. */
    private @Nullable String unsaid;

    /**
     * Returns why the last question of {@link #held} was refused rather than unanswered.
     *
     * @return The refusal's words, which name both kinds, or {@code null}.
     */
    @Nullable
    public String refusal() {
        return unsaid;
    }

    /**
     * The kinds the agent prefers when a start names none, first first. An agent states no
     * preference yet, so two kinds of one provider are refused until the start names one.
     */
    private static java.util.List<String> agentPreference(
            org.fuin.porelo.agent.api.InstalledAgent agent) {
        return java.util.List.of();
    }

    /**
     * Who is offered a remedy where a note would name a command: nobody, unless a terminal is
     * there.
     */
    private Offer offer = Offer.NOBODY;

    /**
     * Offers what a note would name, through the given helper.
     *
     * @param offer The helper.
     * @return This choice.
     */
    public CredentialChoice offering(final Offer offer) {
        this.offer = offer;
        return this;
    }

    /**
     * Returns the variable this task's credential belongs in.
     *
     * <p>The agent's own answer if it gives one, otherwise the provider's. Most agents no longer
     * give one: which variable a provider's key goes in is that provider's fact, and an agent that
     * restated it could disagree with the agent beside it.
     *
     * @param agent The agent.
     * @return Variable name, or {@code null} when neither names one.
     */
    @org.jspecify.annotations.Nullable
    public String tokenVariable(org.fuin.porelo.agent.api.InstalledAgent agent) {
        final String type = credentialType(agent);
        final SelectedProvider selection = provider(agent);
        return selection == null
                ? agent.definition().tokenVariable(type)
                : agent.definition().tokenVariable(type, selection.definition());
    }

    /**
     * Returns the provider this task uses, resolving it the first time it is asked for.
     *
     * @param agent The agent, or {@code null}.
     * @return The selection, or {@code null} when nothing is brokered.
     */
    @org.jspecify.annotations.Nullable
    public SelectedProvider provider(
            org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable InstalledAgent agent) {
        if (!providerResolved) {
            providerResolved = true;
            // An agent that names no default asks which, from the providers it can drive, where it
            // would refuse.
            final String asked =
                    agent == null
                                    || providerName != null
                                    || offer == Offer.NOBODY
                                    || agent.definition().provider() == null
                                    || agent.definition().provider().defaultProvider() != null
                            ? null
                            : SelectedProvider.pick(context.providers(), agent.definition(), offer);
            if (agent == null) {
                provider = null;
            } else {
                final org.fuin.porelo.agent.api.ProviderDirectory.Found declared =
                        context.declaredProviders();
                final SelectedProvider.Choice choice =
                        SelectedProvider.consider(
                                declared.providers(),
                                declared::refusal,
                                agent.definition(),
                                asked != null ? asked : providerName);
                if (choice.refusal() != null) {
                    throw new org.fuin.porelo.agent.api.AgentException(choice.detail());
                }
                provider = choice.selection();
            }
        }
        return provider;
    }

    /**
     * Reports a vault copy that has fallen behind, without stopping anything.
     *
     * @param agent The selected agent, or {@code null}.
     * @param out Where to report.
     */
    public void reportStaleCredential(
            org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable InstalledAgent agent,
            PrintWriter out) {
        if (agent == null || agent.definition().configDirectory() == null) {
            return;
        }
        try {
            // Compared under the provider the answer names: a store holding several may answer
            // another one than this agent's default.
            final org.fuin.porelo.agent.api.Credential held =
                    agent.extractCredential(
                                    VaultImportCommand.expand(
                                            agent.definition().configDirectory(),
                                            context.paths().xdg().home()))
                            .orElse(null);
            final SelectedProvider selection = provider(agent);
            final org.fuin.porelo.agent.api.ProviderDefinition answered =
                    held != null && held.provider() != null
                            ? context.providers().get(held.provider())
                            : selection == null ? null : selection.definition();
            final VaultEntry stored =
                    answered == null || held == null
                            ? null
                            : new ProviderCredentials(context)
                                    .held(answered, held.type(), java.util.List.of())
                                    .map(ProviderCredentials.Held::view)
                                    .orElse(null);
            if (staleCredential(stored, held)) {
                if (offer != Offer.NOBODY
                        && offer.confirm(
                                "the vault's copy of the credential is older than the one '"
                                        + agent.name()
                                        + "' holds here",
                                "Refresh it now, as 'porelo vault import "
                                        + agent.name()
                                        + "' does?",
                                "",
                                false)
                        && context.exec()
                                        .applyAsInt(
                                                java.util.List.of(
                                                        PoreloBinary.path(),
                                                        "vault",
                                                        "import",
                                                        agent.name()))
                                == 0) {
                    out.println("credential refreshed from '" + agent.name() + "'");
                    return;
                }
                out.println(
                        "credential the vault's copy is older than the one '"
                                + agent.name()
                                + "' holds here; 'porelo vault import "
                                + agent.name()
                                + "' refreshes it");
            }
        } catch (RuntimeException ex) {
            // A freshness check must never be the reason a task does not run.
            return;
        }
    }

    /** A credential refusal and the next action, chosen from the same vault snapshot. */
    public record Refusal(String reason, String remedy) {}

    /**
     * Says why this task cannot authenticate, before anything is built.
     *
     * @param agent The selected agent, or {@code null}.
     * @return The refusal and remedy, or {@code null} when there is nothing in the way.
     */
    @org.jspecify.annotations.Nullable
    public Refusal unbrokerable(
            org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable InstalledAgent agent) {
        final SelectedProvider selection = provider(agent);
        if (agent == null || selection == null) {
            return null;
        }
        final ProviderCredentials.Held held = held(agent);
        final VaultEntry entry = held == null ? null : held.view();
        if (held == null && unsaid != null) {
            return new Refusal(unsaid, "name the kind with --credential-type <kind>");
        }
        if (entry == null && requestedType == null) {
            return null;
        }
        final String type = credentialType(agent);
        final String reason = selection.route().unbrokerableReason(type);
        final String lacking =
                entry == null
                        ? null
                        : CredentialHeaders.lacking(
                                entry, selection.definition().credentialHeaders());
        if (reason == null && lacking != null) {
            // The broker would refuse to start without it; said here, before a container is made
            // for nothing.
            return refusal(
                    "the credential stored for '"
                            + agent.name()
                            + "' holds no usable '"
                            + lacking
                            + "', which '"
                            + selection.name()
                            + "' needs on every request; sign in again with 'porelo vault login'.");
        }
        return reason == null
                ? null
                : refusal(
                        "the '"
                                + type
                                + (requestedType != null
                                        ? "' credential asked for '"
                                        : "' credential stored for '")
                                + agent.name()
                                + "' cannot be used. "
                                + reason
                                + ".");
    }

    private Refusal refusal(String reason) {
        return new Refusal(
                reason,
                "store a usable one, then run again;"
                        + (requestedType != null
                                ? " --credential-type selects the kind for one run"
                                : " --credential-type overrides the stored kind for one run"));
    }

    /**
     * Returns which credential kind this task uses: the kind of the record that answers it, which
     * the start's {@code --credential-type} named or the only one there is; an API key when no
     * record answers yet.
     *
     * @param agent The agent.
     * @return The kind.
     */
    public String credentialType(org.fuin.porelo.agent.api.InstalledAgent agent) {
        if (requestedType != null) {
            return requestedType;
        }
        final ProviderCredentials.Held held = held(agent);
        return held == null ? DEFAULT_CREDENTIAL_TYPE : held.record().kind();
    }

    /**
     * Says whether the vault's copy of an API key has fallen behind the agent's own.
     *
     * <p>Only when both are keys: a sign-in is never copied, so there is no import to offer for
     * one, and an operator who stored a different kind on purpose has not gone stale.
     *
     * @param stored What the vault holds, or {@code null}.
     * @param host What the agent holds on this machine, or {@code null}.
     * @return {@code true} when the vault should be refreshed.
     */
    public static boolean staleCredential(
            org.fuin.porelo.vault.@org.jspecify.annotations.Nullable VaultEntry stored,
            org.fuin.porelo.agent.api.@org.jspecify.annotations.Nullable Credential host) {
        return stored != null
                && host != null
                && ProviderCredentials.API_KEY.equals(stored.type())
                && ProviderCredentials.API_KEY.equals(host.type())
                && !stored.value().equals(host.secret());
    }
}
