package org.fuin.porelo.app.kernel;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;

/**
 * Which of the providers an agent can use the vault holds a credential for: one rule for a start,
 * the sign-in state and the agent list, so none of them says what another denies.
 *
 * @param state What the vault answers.
 * @param choice The provider whose credential it holds, its default first, then by name; without
 *     one, what a start that names no provider is answered.
 * @param others The providers whose credentials it holds where its default's is not among them, by
 *     name: of several, the agent's own findings say which a start takes.
 */
public record HeldSignIn(State state, SelectedProvider.Choice choice, List<String> others) {

    /** What the vault answers for an agent. */
    public enum State {

        /** It holds a credential a start takes. */
        HELD,

        /** It is readable and holds none. */
        NOT_HELD,

        /** It is shut, so it cannot say. */
        SHUT,

        /** The agent can use no provider declared here, whatever the vault holds. */
        NO_PROVIDER
    }

    /**
     * Looks for the credential a start of an agent takes when it names no provider.
     *
     * @param providers The providers this machine declares.
     * @param agent The agent.
     * @param stored The vault's entries, empty while it is shut; asked only where they decide.
     * @return What the vault answers.
     */
    public static HeldSignIn of(
            final Map<String, ProviderDefinition> providers,
            final AgentDefinition agent,
            final Supplier<Optional<Map<String, VaultEntry>>> stored) {
        final SelectedProvider.Choice byDefault = SelectedProvider.consider(providers, agent, null);
        final List<SelectedProvider.Choice> usable = new ArrayList<>();
        usable.add(byDefault);
        SelectedProvider.drivable(providers, agent)
                .forEach(name -> usable.add(SelectedProvider.consider(providers, agent, name)));
        usable.removeIf(choice -> choice.refusal() != null);
        if (usable.isEmpty()) {
            return new HeldSignIn(State.NO_PROVIDER, byDefault, List.of());
        }
        final Optional<Map<String, VaultEntry>> held = stored.get();
        if (held.isEmpty()) {
            return new HeldSignIn(State.SHUT, byDefault, List.of());
        }
        usable.removeIf(choice -> !holds(held.get(), agent.name(), choice));
        if (usable.isEmpty()) {
            return new HeldSignIn(State.NOT_HELD, byDefault, List.of());
        }
        final SelectedProvider.Choice first = usable.getFirst();
        return new HeldSignIn(
                State.HELD,
                first,
                Objects.equals(first.wanted(), byDefault.wanted())
                        ? List.of()
                        : usable.stream()
                                .map(SelectedProvider.Choice::wanted)
                                .filter(Objects::nonNull)
                                .toList());
    }

    /**
     * Says whether the vault holds the credential a start of an agent on a provider looks for.
     *
     * @param stored The vault's entries.
     * @param agentName The agent's own name.
     * @param choice The provider the start would use, not refused.
     * @return Whether it holds one the start takes.
     */
    public static boolean holds(
            final Map<String, VaultEntry> stored,
            final String agentName,
            final SelectedProvider.Choice choice) {
        final @Nullable VaultEntry entry =
                stored.get(SelectedProvider.credentialKey(agentName, choice.wanted()));
        final SelectedProvider selection = choice.selection();
        // As a start judges it: a kind the provider's route cannot carry, and a sign-in lacking
        // what its provider sends beside the token, are refused there, so they are none here. The
        // same holds for one that ended and that nothing renews.
        return entry != null
                && !endedForGood(entry, Instant.now())
                && (selection == null || selection.route().unbrokerableReason(entry.type()) == null)
                && CredentialHeaders.lacking(
                                entry,
                                selection == null
                                        ? Map.of()
                                        : selection.definition().credentialHeaders())
                        == null;
    }

    /**
     * Says whether a stored credential has passed its recorded end and the broker cannot renew it:
     * it renews one that names both where and as which client.
     *
     * @param entry The credential as an entry reads.
     * @param now The time.
     * @return Whether only a new one helps; {@code false} without an end that can be read.
     */
    public static boolean endedForGood(final VaultEntry entry, final Instant now) {
        final String end = entry.settings().get(CredentialSecrets.EXPIRES_AT);
        if (end == null
                || entry.settings().containsKey(Credential.TOKEN_URL)
                        && entry.settings().containsKey(Credential.CLIENT_ID)) {
            return false;
        }
        try {
            return !Instant.parse(end).isAfter(now);
        } catch (DateTimeParseException ex) {
            // A plain entry's settings are a person's own words.
            return false;
        }
    }
}
