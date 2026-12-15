package org.fuin.porelo.app.mailbox;

import java.nio.file.Path;
import java.nio.file.attribute.UserPrincipal;

/**
 * Makes a mailbox delivered into by another account in a test, from the mailbox's own package, so
 * the constructor that names the account stays out of reach of other packages.
 */
public final class MailboxSeams {

    private MailboxSeams() {}

    /**
     * Makes a mailbox as an account its files do not belong to sees it.
     *
     * @param root Root of the mailbox.
     * @param account The account that delivers into it.
     * @return The mailbox.
     */
    public static Mailbox seenBy(final Path root, final UserPrincipal account) {
        return new Mailbox(root, account);
    }
}
