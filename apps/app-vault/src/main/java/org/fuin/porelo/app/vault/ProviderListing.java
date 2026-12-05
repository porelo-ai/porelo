package org.fuin.porelo.app.vault;

import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.vault.VaultEntry;

/**
 * What a listing of the vault shows for the model providers' records: each by its id, as the entry
 * a reader knows, with the end and the renewal client as settings.
 */
final class ProviderListing {

    private ProviderListing() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reads each provider record's secret as bound to it, leaving out what a call carries beside
     * the token and what renews it.
     *
     * @param context The machine.
     * @param everything Everything the vault holds.
     * @return The entries by record id, in the registry's order.
     */
    static Map<String, VaultEntry> of(
            final PoreloContext context, final Map<String, VaultEntry> everything) {
        final Map<String, VaultEntry> listed = new LinkedHashMap<>();
        for (final Credential record : context.credentialRegistry().all()) {
            for (final ProviderDefinition provider : context.providers().values()) {
                if (ProviderViews.of(provider, record)) {
                    ProviderViews.lend(record, everything)
                            .ifPresent(
                                    lent ->
                                            listed.put(
                                                    record.id(),
                                                    ProviderViews.view(
                                                            record,
                                                            new ProviderViews.Lent(
                                                                    lent.token(),
                                                                    null,
                                                                    null,
                                                                    Map.of()))));
                    break;
                }
            }
        }
        return listed;
    }
}
