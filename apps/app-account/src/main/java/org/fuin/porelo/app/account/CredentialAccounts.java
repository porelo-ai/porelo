package org.fuin.porelo.app.account;

import java.util.List;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;

/** Asks an instance whose account a credential opens, through its adapter or over ssh. */
public final class CredentialAccounts implements CredentialConfirmation.AccountProbe {
    private final AccountContext context;
    private final Supplier<List<ForgeAdapters.Described>> rows;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param rows What the installed adapters describe, read when an instance is asked.
     */
    public CredentialAccounts(
            final AccountContext context, final Supplier<List<ForgeAdapters.Described>> rows) {
        this.context = context;
        this.rows = rows;
    }

    @Override
    public Credential.@Nullable Account ask(
            final Credential credential, final @Nullable VaultEntry value) {
        return account(credential, value, null);
    }

    @Override
    public Credential.@Nullable Account ask(
            final Credential credential, final @Nullable VaultEntry value, final String user) {
        return account(credential, value, user);
    }

    private Credential.@Nullable Account account(
            Credential record, @Nullable VaultEntry value, @Nullable String user) {
        if ("ssh-key".equals(record.kind())) {
            // A proposed vault key is lent from memory before either file is changed.
            // A key at a forge adapter's web address is asked at that instance's ssh host. Porelo's
            // own git names no user once the record is made: declaring would ask a plain host as
            // 'git', a user it may not have, and its refusal would say nothing of the key. A use
            // knows its user, and asks as it.
            if (user == null && "git".equals(record.instance().adapter())) return null;
            final ForgeIdentity.Answer answer =
                    ForgeIdentity.ask(
                            context,
                            asUser(sshAddress(record), user),
                            "credential-account",
                            record,
                            value);
            if (answer == null) return null;
            if (answer.refused())
                throw new CredentialRefusal("KEY_REFUSED", "the host refused the credential");
            final java.util.regex.Matcher login =
                    java.util.regex.Pattern.compile("Hi ([^!]+)!").matcher(answer.said());
            return login.find() ? new Credential.Account(null, login.group(1)) : null;
        }
        if (!"token".equals(record.kind()) || value == null) return null;
        final var description = CredentialAdapters.require(rows.get(), record);
        if (!description.serves("review", "account")) return null;
        try {
            return accountFrom(
                    () ->
                            ReviewAdapter.asking(
                                    context,
                                    record.instance().adapter(),
                                    reader ->
                                            reader.account(
                                                    new ForgeAccess(
                                                            record.instance().address(),
                                                            CredentialSecrets.token(value)))));
        } catch (org.fuin.porelo.build.api.BuildReaderException
                | org.fuin.porelo.build.api.LendingRefused ex) {
            // The reader could not be started: nothing was asked of the instance.
            return null;
        }
    }

    /**
     * Reads the instance's answer to the account question.
     *
     * @param asking The call to the instance.
     * @return The account, or {@code null} when the instance cannot be asked now: it is not
     *     reachable, limits the asking, or its reader cannot be run.
     * @throws CredentialRefusal {@code KEY_REFUSED} when the instance refused the token; it is
     *     never stored as one whose account is merely not confirmed.
     */
    static Credential.@Nullable Account accountFrom(
            Supplier<org.fuin.porelo.build.api.ReviewAccount> asking) {
        try {
            final var found = asking.get();
            return new Credential.Account(found.id(), found.login());
        } catch (org.fuin.porelo.build.api.ForgeReviewRefused ex) {
            if (ex.reason()
                    == org.fuin.porelo.build.api.ForgeReviewRefused.Reason.CREDENTIAL_REFUSED)
                throw new CredentialRefusal("KEY_REFUSED", "the instance refused the token");
            return null;
        } catch (org.fuin.porelo.build.api.BuildReaderException
                | org.fuin.porelo.build.api.LendingRefused ex) {
            return null;
        }
    }

    /** Puts the user a use connects as into an ssh address that names none. */
    private static String asUser(String address, @Nullable String user) {
        return user == null || !address.startsWith("ssh://")
                ? address
                : "ssh://" + user + "@" + address.substring("ssh://".length());
    }

    /** Returns where an ssh key of this record is offered: the instance's ssh host. */
    static String sshAddress(Credential record) {
        final String address = record.instance().address();
        if (address.startsWith("ssh://")) return record.prefix();
        final String authority = java.net.URI.create(address).getHost();
        return "ssh://" + authority + "/";
    }
}
