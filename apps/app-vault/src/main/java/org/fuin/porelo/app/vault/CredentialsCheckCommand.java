package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.TerminalQuestions;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.app.model.VaultGitCredentials;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Says which credential a destination would use and, for git, whether the destination accepts it.
 *
 * <p>It said only what would be used, and a key the forge refused was found at the next start,
 * folded into the gate's failure (found on 2026-10-13). For git it now reads the destination as a
 * start does, so a person can check first.
 */
@Command(
        name = "check",
        mixinStandardHelpOptions = true,
        description =
                "Says which credential a URL would use and, for git, reads it with that credential.")
public class CredentialsCheckCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(index = "0", paramLabel = "<url>", description = "Where something would connect.")
    private String url;

    @Option(
            names = "--no-connect",
            description = "Only says which credential would be used, and does not connect.")
    private boolean noConnect;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(final PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        final CredentialDeclarations.Check check = new NeedCredentials(context).checkGit(url);
        if (check.outcome() == CredentialDeclarations.Outcome.READY
                || check.outcome() == CredentialDeclarations.Outcome.NOT_NEEDED) {
            out.println(
                    check.outcome().name().toLowerCase(java.util.Locale.ROOT)
                            + "      "
                            + check.detail());
            out.flush();
            return read(out, err);
        }
        err.println(
                check.outcome().name().toLowerCase(java.util.Locale.ROOT)
                        + "      "
                        + check.detail());
        final java.util.List<String> store =
                store(
                        check,
                        Offer.atTerminal()
                                ? new Offer(TerminalQuestions.asker(), false, false, err)
                                : Offer.NOBODY);
        if (store != null) {
            // The command's own code, on this terminal; then the declaration is checked again,
            // never assumed.
            final java.util.List<String> command =
                    new java.util.ArrayList<>(java.util.List.of(PoreloBinary.path()));
            command.addAll(store);
            context.exec().applyAsInt(command);
            final CredentialDeclarations.Check again = new NeedCredentials(context).checkGit(url);
            if (again.outcome() == CredentialDeclarations.Outcome.READY) {
                out.println("ready      " + again.detail());
                out.flush();
                return read(out, err);
            }
        }
        if (!check.storeCommand().isEmpty()) {
            err.println("           " + check.storeCommand());
        }
        err.flush();
        return 70;
    }

    /** Public for the tests that use it, which live in another package. */
    public static java.util.@org.jspecify.annotations.Nullable List<String> store(
            final CredentialDeclarations.Check check, final Offer offer) {
        final var credential = check.credential();
        return credential == null
                        || credential.source()
                                != org.fuin.porelo.core.credential.Credential.Source.VAULT
                        || (check.outcome() != CredentialDeclarations.Outcome.MISSING_VALUE
                                && check.outcome() != CredentialDeclarations.Outcome.EXPIRED)
                        || check.storeCommand().isEmpty()
                ? null
                : store(credential, offer);
    }

    /**
     * Reads a git destination with the credential it would be given, as the gate does.
     *
     * @param out Where a read is said.
     * @param err Where why not is said.
     * @return 0 when it was read or there is nothing to read, 70 when it could not be.
     */
    private int read(final PrintWriter out, final PrintWriter err) {
        if (noConnect || !UpstreamProbe.remote(url)) {
            return 0;
        }
        final UpstreamProbe.Answer answer =
                UpstreamProbe.probe(context, new VaultGitCredentials(context, "check"), url);
        if (answer == null) {
            out.println("read       " + url);
            out.flush();
            return 0;
        }
        err.println(
                answer.cause().name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ')
                        + "  "
                        + answer.detail());
        if (!answer.fix().isEmpty()) {
            err.println("           " + answer.fix());
        }
        err.flush();
        return 70;
    }

    /**
     * Asks how to store a missing secret, as 'porelo credentials declare' stores it: an ssh key
     * from a path the person gives, a token or another value typed into that command without echo.
     *
     * @param credential The record whose secret is missing.
     * @param offer Who is asked.
     * @return The arguments of 'porelo credentials declare', or {@code null} when nobody chose to
     *     store it.
     */
    public static java.util.@org.jspecify.annotations.Nullable List<String> store(
            final org.fuin.porelo.core.credential.Credential credential, final Offer offer) {
        if (offer == Offer.NOBODY) {
            return null;
        }
        final String id = credential.id();
        if ("ssh-key".equals(credential.kind())) {
            final String path =
                    offer.text(
                            "'" + id + "' has no key in the vault",
                            "Path of the private key to store:",
                            CredentialDeclarations.storeCommandFor(credential, "<path>"));
            return path == null
                    ? null
                    : CredentialDeclarations.storeArgumentsFor(credential, path)
                            .subList(
                                    1,
                                    CredentialDeclarations.storeArgumentsFor(credential, path)
                                            .size());
        }
        if (!offer.confirm(
                "'" + id + "' has no value in the vault",
                "Store it now, as 'porelo credentials declare' does?",
                "",
                false)) {
            return null;
        }
        final java.util.List<String> all = CredentialDeclarations.storeArgumentsFor(credential);
        return all.subList(1, all.size());
    }
}
