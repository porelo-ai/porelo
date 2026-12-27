package org.fuin.porelo.app.identity;

/** The person's terminal, on which the master password of a database is typed. */
interface KeePassXcTerminal {

    /**
     * Refuses, before anything runs, a terminal nobody could answer on.
     *
     * @throws IdentityChange.Refused 64 {@code no-terminal} or {@code terminal-not-yours}.
     */
    void usable() throws IdentityChange.Refused;

    /**
     * Writes to the person, not into the command's answer.
     *
     * @param words What is written, line end included.
     */
    void say(String words);

    /**
     * The refusal of a call nobody can type the master password for.
     *
     * @param why What is wrong with the terminal.
     * @return The refusal, 64 {@code no-terminal}.
     */
    static IdentityChange.Refused none(final String why) {
        return new IdentityChange.Refused(
                64,
                "no-terminal",
                "keepassxc-cli asks for the database's master password on a terminal, and "
                        + why
                        + "; use --key with a key your SSH agent serves, or run this in a terminal,"
                        + " with neither redirected");
    }
}
