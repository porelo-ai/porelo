package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.time.Instant;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.vault.VaultException;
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
        return render(context, spec.commandLine().getOut(), spec.commandLine().getErr());
    }

    /**
     * Renders the listing: the text, or with {@code --json} the records as one JSON array in the
     * registry's order.
     *
     * @param context The machine.
     * @param out Where to write.
     * @param err Where a failure, or a shut vault with {@code --json}, is said.
     * @return Exit code.
     */
    Integer render(final PoreloContext context, final PrintWriter out, final PrintWriter err) {
        try {
            if (json) {
                return renderJson(context, out, err);
            }
            CredentialListing.print(context, CredentialListing.Command.CREDENTIALS_LIST, out, err);
            return 0;
        } catch (VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
    }

    private Integer renderJson(
            final PoreloContext context, final PrintWriter out, final PrintWriter err) {
        final var opener = context.opener();
        final var join = CredentialListing.read(context, opener);
        // A shut vault cannot say whether it holds a secret, so nothing is said of it.
        if (!opener.isPresent()
                && join.records().stream()
                        .anyMatch(record -> record.source() == Credential.Source.VAULT)) {
            err.println(
                    "the vault is shut: 'porelo vault unlock' opens it, and then says whether it holds each secret");
            err.flush();
        }
        out.println(ListingEntry.json(join.recordEntries(Instant.now())));
        out.flush();
        return 0;
    }
}
