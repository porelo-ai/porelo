package org.fuin.porelo.app;

import java.io.PrintWriter;
import java.util.concurrent.Callable;
import org.fuin.porelo.supervisor.CodeGrant;
import org.fuin.porelo.supervisor.DeviceGrant;
import org.fuin.porelo.supervisor.TokenPurchase;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Lets a person grant an authorization once, in any browser, for every later task of this account.
 *
 * <p><strong>The device code flow</strong> (decided on 2026-09-29): this shows a link and a code,
 * the person decides wherever they are, and the refresh token that comes back is kept in this
 * account's vault, hidden, with who granted it and when. No task ever holds it: the broker spends
 * it on the host.
 *
 * <p><strong>The redirect flow</strong>, for a service that offers no device code: this shows a
 * link, and the browser's answer comes back to a port on this machine's loopback. A person
 * elsewhere forwards that port through the ssh connection they already hold; the command says
 * which.
 */
@Command(
        name = "authorize",
        mixinStandardHelpOptions = true,
        description =
                "Grants an authorization once, in any browser, for this account's later tasks.")
public class VaultAuthorizeCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            paramLabel = "<name>",
            description =
                    "The vault entry of kind '"
                            + DeviceGrant.KIND
                            + "' or '"
                            + CodeGrant.KIND
                            + "' that names the service.")
    private String name;

    @Option(
            names = "--agent",
            paramLabel = "<agent>",
            description =
                    "When several installed agents sign in to the provider, whose app is granted.")
    private @org.jspecify.annotations.Nullable String agentName;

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
        final int made = madeFromTheProvider(out, err);
        if (made != 0) {
            return made;
        }
        final VaultAuthorizing.Flow grant;
        try {
            final String completed =
                    ServiceRegistration.complete(context, name, VaultAuthorizing.http(context));
            if (!completed.isEmpty()) {
                out.println("service   " + completed);
                out.flush();
            }
            grant = VaultAuthorizing.flowFor(context, name);
        } catch (IllegalArgumentException | VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 2;
        } catch (TokenPurchase.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 1;
        }
        try {
            final VaultAuthorizing.Shown started = grant.start();
            out.println("open      " + started.link());
            if (!started.code().isEmpty()) {
                out.println("code      " + started.userCode());
            }
            if (started.port() > 0) {
                // The answer comes back to this machine's loopback; from elsewhere, the port has to
                // follow.
                out.println(
                        "from elsewhere, forward the answer's port first:  ssh -L "
                                + started.port()
                                + ":127.0.0.1:"
                                + started.port()
                                + " <this machine>");
            }
            out.println(
                    "waiting   up to "
                            + started.expiresIn().toMinutes()
                            + " minutes for a decision");
            out.flush();
            final DeviceGrant.Outcome outcome = grant.await();
            switch (outcome.state()) {
                case "granted" -> {
                    final VaultAuthorizing.Kept kept =
                            VaultAuthorizing.of(context).keepGranted(name, outcome);
                    if (!kept.kept()) {
                        err.println("porelo: " + kept.detail());
                        err.flush();
                        return 1;
                    }
                    out.println(
                            "granted   "
                                    + name
                                    + ", kept in this account's vault for its later tasks"
                                    + (kept.detail().isEmpty() ? "" : "; " + kept.detail()));
                    final VaultEntry entry = context.credentials().get(name);
                    VaultEntryUse.report(
                            context, name, entry == null ? null : entry.type(), out, err);
                    out.flush();
                    return 0;
                }
                case "refused" -> {
                    err.println("porelo: the authorization was refused");
                    err.flush();
                    return 1;
                }
                default -> {
                    err.println("porelo: nobody decided in time; run it again when you can");
                    err.flush();
                    return 1;
                }
            }
        } catch (TokenPurchase.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 1;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return 130;
        } catch (VaultException ex) {
            err.println("porelo: the grant was given, and could not be kept: " + ex.getMessage());
            err.flush();
            return 70;
        }
    }

    /**
     * Makes the entry for a provider nothing is stored for yet, from the provider's grant and the
     * client id of the agent that signs in, so a person types none of it. An entry that is there is
     * used as it is.
     *
     * @param out Where the entry made is said.
     * @param err Where a refusal goes.
     * @return 0 when there is an entry to authorize, or when this is not a provider's name;
     *     otherwise an exit code.
     */
    private int madeFromTheProvider(final PrintWriter out, final PrintWriter err) {
        final org.fuin.porelo.agent.api.ProviderDefinition provider = context.providers().get(name);
        if (provider == null || provider.grant().isEmpty() || !context.vault().exists()) {
            return 0;
        }
        final java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> opener =
                context.openerAsking(false, err);
        if (opener.isEmpty() || context.vault().read(opener.get()).containsKey(name)) {
            return 0;
        }
        final java.util.List<org.fuin.porelo.agent.api.AgentDefinition> agents =
                new java.util.ArrayList<>();
        try (var installed = context.agents()) {
            for (final String agent : installed.names()) {
                installed.find(agent).ifPresent(found -> agents.add(found.definition()));
            }
        }
        final GrantEntry.Choice choice =
                GrantEntry.choose(
                        provider,
                        agents,
                        agentName,
                        Offer.atTerminal()
                                ? new Offer(Offer.Asker.terminal(), false, false, err)
                                : Offer.NOBODY);
        if (choice.refusal() != null && provider.grant().isEmpty() && Offer.atTerminal()) {
            // A provider reached with a key has nothing to authorize: the key is asked by 'porelo
            // vault put' itself.
            err.println("porelo: " + choice.refusal());
            if (new Offer(Offer.Asker.terminal(), false, false, err)
                    .confirm(
                            "'" + provider.name() + "' is reached with a key",
                            "Store it now, as 'porelo vault put " + provider.name() + "' does?",
                            "",
                            false)) {
                err.flush();
                return context.exec()
                        .applyAsInt(
                                java.util.List.of(
                                        PoreloBinary.path(), "vault", "put", provider.name()));
            }
            err.flush();
            return 2;
        }
        if (choice.refusal() != null) {
            err.println("porelo: " + choice.refusal());
            err.flush();
            return 2;
        }
        final VaultEntry entry = java.util.Objects.requireNonNull(choice.entry());
        VaultAuthorizing.declare(context, opener.get(), name, entry);
        out.println(
                "entry     "
                        + name
                        + " ("
                        + entry.type()
                        + "), with the app "
                        + choice.agent()
                        + " signs in with: "
                        + entry.settings().get("client_id")
                        + (entry.settings().containsKey("client_owner")
                                ? ", " + entry.settings().get("client_owner")
                                : ""));
        out.flush();
        return 0;
    }
}
