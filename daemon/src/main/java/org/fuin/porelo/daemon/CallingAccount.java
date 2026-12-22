package org.fuin.porelo.daemon;

/** Names the account behind a call on the person's socket. */
final class CallingAccount {

    private CallingAccount() {}

    /** Who calls: the account the daemon runs as, which is the only one its socket lets in. */
    static String account() {
        return System.getProperty("user.name", "");
    }
}
