package org.fuin.porelo.app.identity;

import java.time.Duration;
import java.util.Map;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.KeePassXcPrograms;

/**
 * One making of an entry with its two attachments: the master password asked once, given to each
 * {@code keepassxc-cli}, and gone when it ends.
 */
interface KeePassXcSession {

    /** Makes the key when it is asked for, which is not before a session can hand it over. */
    @FunctionalInterface
    interface NewKey {

        /** Returns the private key's bytes, which the session clears. */
        byte[] bytes() throws IdentityChange.Refused;
    }

    /** The step that did not get a password: not typed in time, or its input ended. */
    String TYPED = "typed";

    /** The step that adds the entry. */
    String ADD = "add";

    /** The step that takes the key. */
    String KEY = "key";

    /** The step that takes the agent settings; 0 means that all is there. */
    String SETTINGS = "settings";

    /** What {@code keepassxc-cli} said on removing an entry whose attachment was refused. */
    String REMOVED = "rm";

    /** The value of {@link #REMOVED} for an entry that could not be removed. */
    String STAYS = "stays";

    /**
     * Runs it.
     *
     * @param context The machine.
     * @param programs KeePassXC's programs, looked at already.
     * @param key The key to make.
     * @param database The database.
     * @param entry The new entry's path.
     * @param typing How long the person has for the password.
     * @return How each step ended that ran, by its name; empty when nothing could run.
     * @throws IdentityChange.Refused If the key's note cannot be kept.
     */
    Map<String, String> run(
            AccountContext context,
            KeePassXcPrograms programs,
            NewKey key,
            String database,
            String entry,
            Duration typing)
            throws IdentityChange.Refused;
}
