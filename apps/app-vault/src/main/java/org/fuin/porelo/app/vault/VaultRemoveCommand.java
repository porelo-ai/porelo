package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.ForgeFactsView;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.kernel.Offer;
import org.fuin.porelo.app.kernel.VaultNames;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.supervisor.Grants;
import org.fuin.porelo.supervisor.TokenPurchase;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Removes one credential from the vault.
 *
 * <p>An entry a person granted an authorization for takes the grant with it, and the service is
 * told first (RFC 7009): a refresh token deleted here and still honoured there is a grant nobody
 * can see any more.
 */
@Command(
        name = "remove",
        mixinStandardHelpOptions = true,
        description = "Removes a credential from the vault.")
public class VaultRemoveCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(index = "0", paramLabel = "<name>", description = "Name of the entry to remove.")
    private String name;

    @Option(
            names = "--without-revoking",
            description =
                    "Remove a granted authorization here although the service could not be told - or, for a"
                            + " token that does not expire, cannot be: it then works there until revoked there.")
    private boolean withoutRevoking;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        if (!context.vault().exists()) {
            err.println("porelo: no vault at " + context.vault().path());
            err.flush();
            return 69;
        }
        if (name.startsWith(VaultNames.CREDENTIAL_PREFIX)) {
            return removeRecordSecret(out, err);
        }
        if (name.startsWith(VaultNames.HOST_IDENTITY_PREFIX)) {
            // Removed by hand, its keys would stay registered at the central forge unnamed.
            err.println(
                    "porelo: '"
                            + name
                            + "' is a host's identity, which Porelo keeps for that host; its keys"
                            + " are still registered at the central forge");
            err.flush();
            return 64;
        }
        if (TaskSecrets.reserved(name) && !name.startsWith(TaskSecrets.TRANSPORT_PREFIX)) {
            // A task's own token: removing it by hand would break that task's return after a
            // reboot.
            err.println(
                    "porelo: '"
                            + name
                            + "' belongs to a task, not to you - removing the task removes it");
            err.flush();
            return 64;
        }

        final org.fuin.porelo.agent.api.ProviderDirectory.Found providers =
                context.declaredProviders();
        final String refusal = providers.refusal(name);
        if (refusal != null) {
            // Its records are found, and a grant ended at its service, by the provider's file.
            err.println("porelo: " + refusal + "; nothing was removed");
            err.flush();
            return 64;
        }
        // Read once: a file refused while the service is told must not leave the records behind.
        final org.fuin.porelo.agent.api.ProviderDefinition declared =
                providers.providers().get(name);

        final VaultEntry grant;
        final org.fuin.porelo.vault.VaultFile.Opener opener;
        final java.util.List<CredentialChange.Granted> granted;
        try {
            opener = context.requireOpener();
            granted =
                    declared == null
                            ? java.util.List.of()
                            : CredentialChange.granted(
                                    context, declared, context.credentials().get(name), opener);
            // Through the one view of grants: the credentials hide them, so a grant looked up there
            // was never found, and every removal deleted it here without telling the service.
            grant = context.readableGrants().map(grants -> grants.get(name)).orElse(null);
        } catch (VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
        if (!granted.isEmpty()) {
            // A provider's grant is its records: each is ended at the service as a grant entry is.
            for (final CredentialChange.Granted each : granted) {
                final int ended =
                        each.refreshToken() == null
                                ? neverEnding(out, err)
                                : revoking(each.refreshToken(), out, err);
                if (ended != 0) {
                    return ended;
                }
            }
        } else if (grant != null && CredentialLifetime.HELD.equals(grant.type())) {
            final int ended = neverEnding(out, err);
            if (ended != 0) {
                return ended;
            }
        } else if (CredentialChange.ownSignIn(grant, context.credentials().get(name))) {
            // What renews an agent's own sign-in. The service has no revocation Porelo knows of;
            // the person ends the session there by signing out. Forgotten here with the token it
            // renews.
            out.println(
                    "forgotten what renewed this sign-in; signing out at the service ends the session there too");
            out.flush();
        } else if (grant != null) {
            final int ended = revoking(grant.value(), out, err);
            if (ended != 0) {
                return ended;
            }
        }

        final int unregistered = unregister(out, err);
        if (unregistered != 0) {
            return unregistered;
        }

        final boolean[] removed = {false};
        try {
            if (declared != null) {
                // A provider's credentials are its records, a key and a subscription side by side;
                // naming the provider forgets them all, with the secrets they bind.
                removed[0] = new ProviderCredentials(context).forget(declared, opener) > 0;
            }
        } catch (java.io.IOException | VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
        try {
            context.vault()
                    .update(
                            opener,
                            entries -> {
                                removed[0] |= CredentialChange.removeFrom(entries, name);
                                return entries;
                            });
        } catch (VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }

        if (!removed[0]) {
            // Not an error: removing something that is not there leaves the wanted state.
            out.println("nothing named '" + name + "' was in the vault");
            out.flush();
            return 0;
        }
        out.println("removed   " + name);
        out.flush();
        return 0;
    }

    /**
     * Ends a token that never expires: the service revokes it only for the application's owner,
     * which this machine is not. Forgetting it here leaves it working there, so that is done only
     * when the person says they know.
     *
     * @param out Where what was done is said.
     * @param err Where a refusal goes.
     * @return 0 to go on removing, otherwise the exit code.
     */
    private int neverEnding(final PrintWriter out, final PrintWriter err) {
        final String where =
                revokedWhere(context.credentials().get(name), ForgeFactsView.shown(context));
        if (!withoutRevoking
                && withoutRevokingAfterAll(
                        name,
                        where,
                        Offer.atTerminal()
                                ? new Offer(Offer.Asker.terminal(), false, false, err)
                                : Offer.NOBODY)) {
            withoutRevoking = true;
        }
        if (!withoutRevoking) {
            err.println(
                    "porelo: '"
                            + name
                            + "' holds a token that does not expire, and nothing here can revoke it:"
                            + " only the application's owner can. Revoke it "
                            + where
                            + ", then run 'porelo vault remove "
                            + name
                            + " --without-revoking'");
            err.flush();
            return 1;
        }
        out.println(
                "not revoked at the service: the token works there until it is revoked " + where);
        out.flush();
        return 0;
    }

    /**
     * Tells the service a grant is finished with, and keeps the entry when it cannot be told.
     *
     * @param refreshToken The grant's refresh token.
     * @param out Where what was done is said.
     * @param err Where a refusal goes.
     * @return 0 to go on removing, otherwise the exit code.
     */
    private int revoking(final String refreshToken, final PrintWriter out, final PrintWriter err) {
        final String refused = revoke(context, context.credentials().get(name), refreshToken);
        if (refused == null) {
            out.println("revoked   " + name + " at the service");
        } else if (withoutRevoking) {
            out.println("not revoked at the service: " + refused);
        } else {
            // Kept rather than deleted: deleting it would leave a grant alive there that nobody
            // here can revoke.
            err.println("porelo: " + refused);
            err.println(
                    "porelo: '"
                            + name
                            + "' is kept; revoke the grant at the service and run"
                            + " 'porelo vault remove "
                            + name
                            + " --without-revoking'");
            err.flush();
            return 1;
        }
        out.flush();
        return 0;
    }

    /**
     * Removes the secret a credential record bound, once the record is forgotten; while it exists
     * the secret stays, since the record could not be used without it.
     */
    private int removeRecordSecret(final PrintWriter out, final PrintWriter err) {
        try {
            // Asked here at the terminal, as every removal asks: the change itself asks nobody.
            context.requireOpener();
            new CredentialChange(context, java.util.List::of).remove(name);
        } catch (CredentialChange.Refused ex) {
            return switch (ex.reason()) {
                case RECORDED -> {
                    err.println(
                            "porelo: '"
                                    + name
                                    + "' is the secret of the credential '"
                                    + name.substring(VaultNames.CREDENTIAL_PREFIX.length())
                                    + "'; forget that first with 'porelo credentials forget "
                                    + name.substring(VaultNames.CREDENTIAL_PREFIX.length())
                                    + "'");
                    err.flush();
                    yield 64;
                }
                case NO_SUCH_CREDENTIAL -> {
                    // Not an error: removing something that is not there leaves the wanted state.
                    out.println("nothing named '" + name + "' was in the vault");
                    out.flush();
                    yield 0;
                }
                default -> {
                    err.println("porelo: " + ex.reason() + " " + name);
                    err.flush();
                    yield 70;
                }
            };
        } catch (VaultException | org.fuin.porelo.core.credential.CredentialException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
        out.println("removed   " + name);
        out.flush();
        return 0;
    }

    /**
     * Deletes the client Porelo registered for the entry at the service, after the grant is revoked
     * (RFC 7592). A registration the service cannot be told about keeps the entry, as a grant does,
     * unless the person said to go on without.
     *
     * @param out Where what was done is said.
     * @param err Where a refusal goes.
     * @return 0 to go on removing, otherwise the exit code.
     */
    private int unregister(final PrintWriter out, final PrintWriter err) {
        final VaultEntry registration;
        try {
            registration = ServiceRegistration.kept(context, name);
        } catch (VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
        if (registration == null) {
            return 0;
        }
        final String refused =
                ServiceRegistration.delete(
                        registration, VaultAuthorizing.http(context), context.limits());
        if (refused == null) {
            out.println("deleted   the client registered for " + name + " at the service");
        } else if (withoutRevoking) {
            out.println("not deleted at the service: " + refused);
        } else {
            err.println("porelo: " + refused);
            err.println(
                    "porelo: '"
                            + name
                            + "' is kept; delete the client registration at the service and run"
                            + " 'porelo vault remove "
                            + name
                            + " --without-revoking'");
            err.flush();
            return 1;
        }
        out.flush();
        return 0;
    }

    /**
     * Says where a person revokes a token this machine cannot: as the installed adapter of the
     * token's service declares, else in the service's own settings.
     *
     * @param entry The entry naming the service, or {@code null}.
     * @param facts What the installed adapters declare.
     * @return Where, as a phrase.
     */
    public static String revokedWhere(@Nullable VaultEntry entry, ForgeFactsView facts) {
        final String url = entry == null ? null : entry.settings().get("token_url");
        final String host = url == null ? null : ForgeFactsView.hostOf(url);
        if (host != null) {
            final String client =
                    entry == null ? "" : entry.settings().getOrDefault("client_id", "");
            final Optional<String> declared = facts.revocation(host, client);
            if (declared.isPresent()) {
                // The instance too: a person with several can tell which one this is.
                return declared.get() + ", at " + host;
            }
        }
        return "in the service's own settings for authorized applications"
                + (host == null ? "" : ", at " + host);
    }

    /**
     * Tells the service a grant is finished with.
     *
     * @param context Whose authorities the call trusts.
     * @param entry The entry naming the service, or {@code null} if it is gone.
     * @param refreshToken The grant's refresh token.
     * @return {@code null} when the service revoked it, else why it could not be told.
     */
    public static @Nullable String revoke(
            PoreloContext context, @Nullable VaultEntry entry, String refreshToken) {
        if (entry == null || !Grants.isGrant(entry.type())) {
            return "the entry that names the service is gone, so it cannot be told";
        }
        try {
            Grants.revoke(
                    Grants.service(entry.type(), entry.value(), entry.settings()),
                    org.fuin.porelo.core.net.TrustedCertificates.builder(
                                    org.fuin.porelo.core.net.TrustedCertificates.file(
                                            context.paths().xdg()))
                            .connectTimeout(
                                    context.limits().services(java.time.Duration.ofSeconds(30)))
                            .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                            .build(),
                    refreshToken,
                    context.limits());
            return null;
        } catch (TokenPurchase.Refused | IllegalArgumentException ex) {
            return ex.getMessage();
        }
    }

    /**
     * Asks whether to forget a token here that only the service can revoke, no by default: it goes
     * on working there.
     *
     * @param name The vault entry.
     * @param where Where it is revoked.
     * @param offer Who is asked.
     * @return Whether to forget it without revoking it.
     */
    public static boolean withoutRevokingAfterAll(
            final String name, final String where, final Offer offer) {
        return offer != Offer.NOBODY
                && offer.confirm(
                        "'" + name + "' holds a token that nothing here can revoke",
                        "Forget it here all the same?",
                        "the token, which works there until it is revoked " + where,
                        true);
    }
}
