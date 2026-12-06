package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.vault.VaultException;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** Lists what the vault holds and what lies outside it, as sections, never a value. */
@Command(
        name = "list",
        mixinStandardHelpOptions = true,
        description = "Lists what the vault holds and what lies outside it. Never the values.")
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
            // A shut vault is not read, which a script that asks the vault for its entries must
            // learn from the exit code: the listing says so for a person and shows the records.
            return CredentialListing.print(context, CredentialListing.Command.VAULT_LIST, out, err)
                    ? 70
                    : 0;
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
            final var join =
                    CredentialListing.read(context, Optional.of(held.orElseGet(() -> opened(err))));
            listed.addAll(
                    join.vaultEntries(
                            ProviderListing.of(context, join.everything()), Instant.now()));
        }
        out.println(ListingEntry.json(listed));
        out.flush();
        return 0;
    }
}
