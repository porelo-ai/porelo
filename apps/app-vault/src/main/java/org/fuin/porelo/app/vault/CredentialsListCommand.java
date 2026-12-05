package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.util.List;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.CredentialDeclarations;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Spec;

/** Lists what this machine is configured to connect out with. */
@Command(
        name = "list",
        mixinStandardHelpOptions = true,
        description = "Lists the credentials this machine connects out with.")
public class CredentialsListCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        return render(context, spec.commandLine().getOut());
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
