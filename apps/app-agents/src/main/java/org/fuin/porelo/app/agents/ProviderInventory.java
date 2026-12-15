package org.fuin.porelo.app.agents;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.vault.VaultEntry;

/**
 * The model providers this machine declares, and what the vault holds for each.
 *
 * <p>The CLI prints it and the daemon serializes it, so "which name does a credential go under, and
 * is one there" is answered in one place. It carries no secret: names, kinds and whether something
 * is stored, never a value.
 */
public final class ProviderInventory {

    /**
     * What was found.
     *
     * @param providers One row per declared provider.
     * @param readable Whether the vault could be read. When it could not, whether anything is
     *     stored is unknown rather than false.
     */
    public record Listing(List<Map<String, Object>> providers, boolean readable) {

        /**
         * @return The listing as plain values, for a caller that has to put it on a wire.
         */
        public Map<String, Object> asMap() {
            return Map.of("providers", providers, "readable", readable);
        }
    }

    private ProviderInventory() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Lists every declared provider with what the vault holds for it.
     *
     * @param context Where the providers and the vault come from.
     * @return The listing.
     */
    public static Listing list(PoreloContext context) {
        final java.util.Optional<Map<String, VaultEntry>> readable =
                ProviderViews.readable(context);
        final Map<String, VaultEntry> stored = readable.orElseGet(Map::of);
        return new Listing(
                context.providers().values().stream()
                        .map(provider -> row(provider, stored))
                        .toList(),
                readable.isPresent());
    }

    /**
     * Returns one provider as an interface reads it.
     *
     * @param provider The provider.
     * @param stored What the vault holds, by name.
     * @return The row, carrying no credential value.
     */
    public static Map<String, Object> row(
            ProviderDefinition provider, Map<String, VaultEntry> stored) {
        final String key = SelectedProvider.credentialKey(provider.name(), provider.name());
        final VaultEntry entry = stored.get(key);
        final Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", provider.name());
        row.put("label", provider.label());
        row.put("upstream", provider.upstream());
        row.put("dialects", List.copyOf(provider.dialects().keySet()));
        row.put("authenticated", entry != null);
        row.put("credentialType", entry == null || entry.type() == null ? "" : entry.type());
        row.put("credentialName", key);
        row.put("storeCommand", "porelo vault put " + provider.name());
        return row;
    }
}
