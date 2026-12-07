package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.core.credential.Credential;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Signs a person in at a forge instance and stores the token it grants as a credential, so no token
 * is made in the forge's page and pasted.
 *
 * <p>The adapter of the instance says how it grants a token; this shows the person the code or
 * address, asks the instance whose the token is, and stores it confirmed. The token is never
 * printed, and the last line names the credential, the login and whether the account is confirmed.
 */
@Command(
        name = "sign-in",
        mixinStandardHelpOptions = true,
        description =
                "Signs in at a forge instance in a browser and stores the token it grants as a"
                        + " credential of yours.")
public class CredentialsSignInCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    private static final int USAGE = 64;

    @Option(
            names = "--instance",
            paramLabel = "<adapter@address>",
            required = true,
            description =
                    "The instance to sign in at: its adapter and address, such as"
                            + " forge@https://forge.example/. An adapter that serves no sign-in is"
                            + " refused by name; its tokens are made in the forge's page and stored"
                            + " with 'porelo credentials declare'.")
    private String instance;

    @Option(
            names = "--id",
            paramLabel = "<id>",
            description =
                    "The credential's own name, [a-z][a-z0-9-]{0,62}. The same id again replaces"
                            + " its credential. Absent: <login>-<host>, numbered where it would"
                            + " repeat.")
    private @Nullable String id;

    @Option(
            names = "--account",
            paramLabel = "<login>",
            description =
                    "The login the sign-in must be made as. A different account is refused and"
                            + " nothing is stored.")
    private @Nullable String account;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.real();

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        if (id != null && !id.matches("[a-z][a-z0-9-]{0,62}")) {
            err.println("porelo: --id is [a-z][a-z0-9-]{0,62}");
            err.flush();
            return USAGE;
        }
        try {
            final Credential signedIn =
                    new CredentialSignIn(context).run(instance, id, account, out, err);
            out.println(
                    "signed in  "
                            + signedIn.id()
                            + "  "
                            + (signedIn.account() == null ? "-" : signedIn.account().login())
                            + "  "
                            + CredentialLine.confirmation(signedIn));
            out.flush();
            return 0;
        } catch (final CredentialSignIn.Stop stop) {
            err.println("porelo: " + stop.getMessage());
            err.flush();
            return stop.code();
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            return 130;
        }
    }
}
