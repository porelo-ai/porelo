package org.fuin.porelo.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;

/**
 * Writes a test vault the way a person's {@code vault put} leaves it: what is named after a
 * declared model provider becomes that provider's credential record, found by its kind, and
 * anything else stays a plain entry.
 */
public final class ProviderRecords {

    private ProviderRecords() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Writes the vault with these entries.
     *
     * @param context The machine, whose providers say which names are a provider's.
     * @param entries What the vault is to hold.
     * @param passphrase What opens the vault.
     */
    public static void write(
            final PoreloContext context,
            final Map<String, VaultEntry> entries,
            final char[] passphrase) {
        final Map<String, VaultEntry> plain = new LinkedHashMap<>();
        final Map<String, VaultEntry> records = new LinkedHashMap<>();
        for (final Map.Entry<String, VaultEntry> entry : entries.entrySet()) {
            final ProviderDefinition provider = context.providers().get(entry.getKey());
            if (provider != null
                    && ProviderCredentials.takes(
                            entry.getValue().type(), entry.getValue().value())) {
                records.put(entry.getKey(), entry.getValue());
            } else {
                plain.put(entry.getKey(), entry.getValue());
            }
        }
        java.nio.file.Path parent = context.vault().path().getParent();
        try {
            java.nio.file.Files.createDirectories(parent);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        context.vault().write(plain, passphrase.clone());
        for (final Map.Entry<String, VaultEntry> entry : records.entrySet()) {
            final VaultEntry value = entry.getValue();
            try {
                new ProviderCredentials(context)
                        .store(
                                context.providers().get(entry.getKey()),
                                ProviderCredentials.Signed.of(
                                        value.type() == null
                                                ? ProviderCredentials.API_KEY
                                                : value.type(),
                                        value.value(),
                                        null,
                                        null,
                                        Map.of(),
                                        null),
                                VaultFile.Opener.passphrase(passphrase.clone()));
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
    }
}
