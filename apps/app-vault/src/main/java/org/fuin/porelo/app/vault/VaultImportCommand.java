package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.account.TerminalQuestions;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Copies a credential an agent already holds on this host into the vault.
 *
 * <p>An agent that has been logged in keeps its credential in a file of its own. Retyping it into
 * the vault is work that invites a typo, and the commonest typo is storing the guide's placeholder.
 */
@Command(
        name = "import",
        mixinStandardHelpOptions = true,
        description = "Copies a credential the agent already holds on this host into the vault.")
public class VaultImportCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            arity = "0..1",
            paramLabel = "<agent>",
            description = "Agent to import from. Default: the only one installed.")
    private @Nullable String agentName;

    @Option(
            names = "--provider",
            paramLabel = "<name>",
            description =
                    "The provider whose sign-in to import, from an agent that holds several."
                            + " Stored under that name. Default: the one the agent answers.")
    private @Nullable String provider;

    @Option(
            names = "--config-dir",
            paramLabel = "<dir>",
            description =
                    "Where the agent keeps its credentials. Default: what the agent declares.")
    private @Nullable String configDirectory;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    /**
     * Expands a leading tilde, which a declared path is written with.
     *
     * @param path Path as declared.
     * @return Absolute path.
     */
    public static Path expand(String path) {
        if (!path.startsWith("~")) {
            return Path.of(path);
        }
        // '~' alone, '~/' and '~/x' all have to work: the old form leaned on Path.of ignoring a
        // leading slash in its second argument, and taking substring(2) of "~" would throw.
        if (org.fuin.porelo.core.config.RealAccount.refused()) {
            throw org.fuin.porelo.core.config.RealAccount.refusal("the real home, for " + path);
        }
        return expand(path, org.fuin.porelo.core.config.XdgPaths.home(System::getenv));
    }

    /**
     * Expands a leading tilde against a home.
     *
     * @param path Path as declared, starting with a tilde.
     * @param home The home it means.
     * @return Absolute path.
     */
    static Path expand(final String path, final Path home) {
        final String rest = path.substring(1).replaceFirst("^/+", "");
        return rest.isEmpty() ? home : home.resolve(rest);
    }

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        // How the vault is opened is the only thing that differs from the daemon's import: here
        // there is a terminal to ask at, so a vault that nothing already opens is a prompt rather
        // than a refusal. What already opens it - a cached passphrase, or a device's share - is
        // used first, so somebody at the machine is not asked for something they do not need.
        final CredentialImport.Result result =
                CredentialImport.run(
                        context,
                        agentName,
                        configDirectory,
                        provider,
                        () -> context.openerAsking(true, err));

        // No login offered for one provider: a login stores under the agent's default, which is
        // not what was asked for.
        if (result.outcome() == CredentialImport.Outcome.NOTHING_TO_IMPORT
                && provider == null
                && agentName != null
                && Offer.atTerminal()
                && AgentLogin.signsInHere(context, agentName)) {
            err.println("porelo: " + result.detail());
            err.flush();
            return loginInstead(
                            agentName,
                            new Offer(TerminalQuestions.asker(), false, false, err),
                            context)
                    ? 0
                    : 69;
        }
        if (result.outcome() != CredentialImport.Outcome.IMPORTED) {
            err.println("porelo: " + result.detail());
            err.flush();
            return result.outcome() == CredentialImport.Outcome.FAILED ? 70 : 69;
        }

        // The value is never echoed: what is useful is that it arrived and which kind it is.
        out.println(
                "imported  "
                        + result.name()
                        + " ("
                        + result.type()
                        + ", "
                        + result.length()
                        + " characters) from "
                        + result.source());
        VaultEntryUse.report(context, result.name(), result.type(), out, err);
        out.flush();
        // An import is a copy: nothing renews it, which only the agent's own sign-in does.
        final String notRenewed =
                ProviderCredentials.notRenewed(
                        result.type(),
                        agentName != null && AgentLogin.signsInHere(context, agentName)
                                ? agentName
                                : null);
        if (!notRenewed.isEmpty()) {
            err.println("porelo: " + notRenewed);
            err.flush();
        }
        if (!result.detail().isEmpty()) {
            err.println("porelo: " + result.detail());
            err.flush();
        }
        return 0;
    }

    /**
     * Offers the agent's own login where there is nothing of it to import, run as {@code porelo
     * vault login} itself on this terminal.
     *
     * @param agent The agent.
     * @param offer Who is asked.
     * @param context The machine.
     * @return Whether the login ran and stored its credential.
     */
    static boolean loginInstead(
            final String agent, final Offer offer, final PoreloContext context) {
        final int[] exit = {-1};
        return offer.resolve(
                new Offer.Remedy(
                        "nothing of '" + agent + "' to import on this machine",
                        "Log in with it now, as 'porelo vault login " + agent + "' does?",
                        "porelo vault login " + agent,
                        "",
                        false,
                        () -> {
                            exit[0] =
                                    context.exec()
                                            .applyAsInt(
                                                    java.util.List.of(
                                                            PoreloBinary.path(),
                                                            "vault",
                                                            "login",
                                                            agent));
                            return exit[0] == 0;
                        },
                        () -> exit[0] == 0));
    }
}
