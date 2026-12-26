package org.fuin.porelo.app.agents;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentProvider;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.kernel.HeldSignIn;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;

/**
 * Which installed agents the vault holds a credential for, in a form a program reads.
 *
 * <p>A host's play stops for an agent's sign-in only where one is missing, so "signed in" follows
 * the rule a start reads by, {@link HeldSignIn}: under a provider the agent can use, its default
 * first, or under its own name when it is not brokered. It carries names and whether something is
 * stored, never a value.
 */
public final class AgentSignIns {

    /** The vault opens with what this account keeps. */
    public static final String OPEN = "open";

    /** The vault is there and nothing this account keeps opens it. */
    public static final String SHUT = "shut";

    /** There is no vault. */
    public static final String NONE = "none";

    /**
     * One installed agent as the report needs it.
     *
     * @param definition What it describes itself as.
     * @param foundBy Its executable, the path {@code agents} prints in its FROM column.
     */
    public record Found(AgentDefinition definition, Path foundBy) {}

    private AgentSignIns() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reports each agent with the vault entry it signs in under and whether the vault holds it.
     *
     * <p>{@code signed_in} is given only while the vault is open: shut, whether anything is stored
     * is unknown, and with no vault the play has a vault to make before any sign-in. {@code
     * credential} is the entry it is signed in under, or its default provider's while it is under
     * none, and left out when that default cannot be used - none named, none declared, or a dialect
     * it does not serve. {@code signed_in} is left out for an agent that can use no provider
     * declared here, since a start is refused whatever the vault holds. A sign-in lacking a setting
     * its provider sends beside the token is not signed in. Each row carries {@code flow} with the
     * declared sign-in spelling, or an empty string when undeclared, so the interface can show its
     * hint before a sign-in starts. Every row also carries what its definition declares, as {@code
     * agents --verbose} prints it: {@code defaultProvider}, {@code commits}, {@code trailer},
     * {@code allowedDomains}, {@code refusedDomains}, {@code resume} and {@code subagents}; {@code
     * found_by} is its executable.
     *
     * @param agents The installed agents, in the order they are listed.
     * @param providers The providers this machine declares.
     * @param vaultExists Whether there is a vault at all.
     * @param readable The vault's entries, or empty when it could not be read.
     * @return The report as plain values: {@code vault} and {@code agents}.
     */
    public static Map<String, Object> report(
            List<Found> agents,
            Map<String, ProviderDefinition> providers,
            boolean vaultExists,
            Optional<Map<String, VaultEntry>> readable) {
        final String vault = !vaultExists ? NONE : readable.isPresent() ? OPEN : SHUT;
        final Map<String, VaultEntry> stored = readable.orElseGet(Map::of);
        final List<Map<String, @Nullable Object>> rows =
                agents.stream()
                        .map(found -> row(found, providers, stored, vault.equals(OPEN)))
                        .toList();
        final Map<String, Object> report = new LinkedHashMap<>();
        report.put("vault", vault);
        report.put("agents", rows);
        return report;
    }

    private static Map<String, @Nullable Object> row(
            Found found,
            Map<String, ProviderDefinition> providers,
            Map<String, VaultEntry> stored,
            boolean open) {
        final AgentDefinition agent = found.definition();
        final Map<String, @Nullable Object> row = new LinkedHashMap<>();
        row.put("name", agent.name());
        row.put("found_by", found.foundBy().toString());
        row.put("flow", agent.loginFlow() == null ? "" : agent.loginFlow().value());
        // What the definition declares, as agents --verbose prints it: given whatever the vault
        // holds or whether the provider can be used. found_by is the executable.
        final AgentProvider provider = agent.provider();
        row.put("defaultProvider", provider == null ? null : provider.defaultProvider());
        final Map<String, Object> commits = new LinkedHashMap<>();
        commits.put("name", agent.gitIdentity().name());
        commits.put("email", agent.gitIdentity().email());
        row.put("commits", commits);
        row.put("trailer", agent.commitTrailerArguments());
        row.put("allowedDomains", agent.allowedDomains());
        row.put("refusedDomains", agent.refusedDomains());
        row.put("resume", agent.supportsResume());
        row.put("subagents", agent.subagents().name());
        final HeldSignIn held =
                HeldSignIn.of(
                        providers, agent, () -> open ? Optional.of(stored) : Optional.empty());
        if (held.choice().refusal() == null) {
            row.put(
                    "credential",
                    SelectedProvider.credentialKey(agent.name(), held.choice().wanted()));
        }
        if (open && held.state() != HeldSignIn.State.NO_PROVIDER) {
            row.put("signed_in", held.state() == HeldSignIn.State.HELD);
        }
        return row;
    }
}
