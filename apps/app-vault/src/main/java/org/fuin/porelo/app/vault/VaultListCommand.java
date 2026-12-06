package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.VaultNames;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.vault.VaultException;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** Lists what the vault holds, without showing any of it. */
@Command(
        name = "list",
        mixinStandardHelpOptions = true,
        description = "Lists the names the vault holds. Never the values.")
public class VaultListCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(
            names = "--json",
            description =
                    "Prints the entries as one JSON array instead of text: name, type, source and"
                            + " end for each, never a value or its length.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        try {
            if (json) {
                return listAsJson(out, err);
            }
            if (!context.vault().exists()) {
                out.println("no vault at " + context.vault().path());
                out.flush();
                return 0;
            }
            final var all = context.vault().read(context.requireOpener());
            final var entries = new LinkedHashMap<>(TaskSecrets.credentialsOnly(all));
            // A provider's sign-in or key is a record, not an entry under the provider's name: it
            // is listed by its id, with its end and renewal client as settings, never what renews
            // it or what a call carries beside the token.
            entries.putAll(ProviderListing.of(context, all));
            if (entries.isEmpty()) {
                out.println("the vault is empty");
            } else {
                entries.forEach(
                        (name, entry) -> {
                            // A secret nothing ends is marked: a leak of it does not decay.
                            out.printf(
                                    "%-20s %-10s %d characters%s%n",
                                    name,
                                    entry.type() == null ? "-" : entry.type(),
                                    entry.value().length(),
                                    CredentialLifetime.endless(
                                                    entry, all.get(VaultNames.GRANT_PREFIX + name))
                                            ? "  no expiry"
                                            : "");
                            // Configuration, so shown whole: a token URL or a client id is not a
                            // secret.
                            entry.settings()
                                    .forEach(
                                            (setting, text) ->
                                                    out.printf(
                                                            "%-20s %s = %s%n", "", setting, text));
                        });
            }
            out.flush();
            return 0;
        } catch (VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
    }

    private org.fuin.porelo.vault.VaultFile.Opener opened(final PrintWriter err) {
        try {
            return context.requireOpener();
        } catch (VaultException ex) {
            err.println("the vault is shut: 'porelo vault unlock' opens it");
            throw ex;
        }
    }

    private int listAsJson(final PrintWriter out, final PrintWriter err) {
        final List<ListingEntry> listed = new ArrayList<>();
        if (!context.vault().exists()) {
            err.println("no vault at " + context.vault().path());
        } else {
            final var held = context.opener();
            if (held.isEmpty()) {
                // A vault only a device's share opens says how it is opened instead.
                context.requirePassphraseSlot();
            }
            final var all = context.vault().read(held.orElseGet(() -> opened(err)));
            final Instant now = Instant.now();
            TaskSecrets.credentialsOnly(all)
                    .forEach((name, entry) -> listed.add(ListingEntry.of(name, entry, now)));
            ProviderListing.of(context, all)
                    .forEach(
                            (name, entry) -> listed.add(ListingEntry.ofProvider(name, entry, now)));
        }
        out.println(ListingEntry.json(listed));
        out.flush();
        return 0;
    }
}
