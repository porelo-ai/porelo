package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.CredentialDeclarations;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** Lists what this machine is configured to connect out with. */
@Command(
        name = "list",
        mixinStandardHelpOptions = true,
        description = "Lists the credentials this machine connects out with.")
public class CredentialsListCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(
            names = "--json",
            description =
                    "Prints the records as one JSON array instead of text: name, type, source and"
                            + " end for each, never a value or its length.")
    private boolean json;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        return json
                ? renderJson(context, spec.commandLine().getOut(), spec.commandLine().getErr())
                : render(context, spec.commandLine().getOut());
    }

    /**
     * Renders the records as one JSON array, in the registry's order.
     *
     * @param context The machine.
     * @param out Where the array goes.
     * @param err Where the shut vault is said.
     * @return Exit code.
     */
    Integer renderJson(final PoreloContext context, final PrintWriter out, final PrintWriter err) {
        final List<org.fuin.porelo.core.credential.Credential> records =
                context.credentialRegistry().all();
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        final boolean read = context.opener().isPresent();
        final Instant now = Instant.now();
        final List<ListingEntry> listed = new ArrayList<>();
        boolean unknown = false;
        for (final org.fuin.porelo.core.credential.Credential record : records) {
            final boolean inVault =
                    record.source() == org.fuin.porelo.core.credential.Credential.Source.VAULT;
            // A shut vault cannot say whether it holds a secret, so nothing is said of it.
            unknown |= inVault && !read;
            listed.add(
                    ListingEntry.of(
                            record, inVault && read && !declarations.holdsValue(record), now));
        }
        if (unknown) {
            err.println(
                    "the vault is shut: 'porelo vault unlock' opens it, and then says whether it holds each secret");
            err.flush();
        }
        out.println(ListingEntry.json(listed));
        out.flush();
        return 0;
    }

    /**
     * Renders the listing.
     *
     * @param context The machine.
     * @param out Where to write.
     * @return Exit code.
     */
    Integer render(final PoreloContext context, final PrintWriter out) {
        final List<org.fuin.porelo.core.credential.Credential> records =
                context.credentialRegistry().all();
        if (records.isEmpty()) {
            out.println(
                    "Nothing is declared. A use finds its credential only through a record;"
                            + " 'porelo credentials declare' stores one.");
            out.flush();
            return 0;
        }
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        for (final org.fuin.porelo.core.credential.Credential record : records) {
            out.println(
                    record.id()
                            + "  "
                            + CredentialLine.of(record)
                            + "  "
                            + CredentialLine.confirmation(record)
                            + "  "
                            + record.holder().kind().toLowerCase(java.util.Locale.ROOT)
                            + (record.holder().identity() == null
                                    ? ""
                                    : ":" + record.holder().identity())
                            + "  "
                            + record.source().name().toLowerCase(java.util.Locale.ROOT)
                            + (declarations.holdsValue(record)
                                    ? ""
                                    : "  (its value is not there)"));
            if (!record.protectedHere()) {
                // Said every time, because it is the difference between a secret this machine can
                // shut away and one it merely knows where to find.
                out.println("    this machine does not protect it");
            }
        }
        out.flush();
        return 0;
    }
}
