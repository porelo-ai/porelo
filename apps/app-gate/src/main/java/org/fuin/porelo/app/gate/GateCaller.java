package org.fuin.porelo.app.gate;

/**
 * How the account's event log names where a person's judgment of a push came from, after its
 * detail: nothing at the terminal, the daemon by name.
 */
public final class GateCaller {

    /** At the terminal: the detail stands alone. */
    public static final String TERMINAL = "";

    /** Through the daemon's socket. */
    public static final String DAEMON = ", through the daemon";

    private GateCaller() {}
}
