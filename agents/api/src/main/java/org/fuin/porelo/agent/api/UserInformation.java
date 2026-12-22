package org.fuin.porelo.agent.api;

/**
 * Finds user information in an address: a user name, with or without a password, before the host.
 *
 * <p>An address is kept and shown as plain text, so nothing secret may stand in it, and a token is
 * often written as the user name alone.
 */
public final class UserInformation {

    private static final String AUTHORITY = "://";

    private UserInformation() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Tells whether an address holds user information: anything before an {@code @} in its
     * authority, the part after {@code ://}.
     *
     * <p>Reads the text and parses nothing, so it answers for an address that is no URL too. The
     * authority ends at the first {@code /}, {@code ?} or {@code #}: an {@code @} behind one of
     * these is part of a path, a query or a fragment, is no user information, and is left as it is.
     *
     * @param address The address.
     * @return Whether it does.
     */
    public static boolean in(String address) {
        final int start = address.indexOf(AUTHORITY);
        if (start < 0) {
            return false;
        }
        for (int at = start + AUTHORITY.length(); at < address.length(); at++) {
            switch (address.charAt(at)) {
                case '@' -> {
                    return true;
                }
                case '/', '?', '#' -> {
                    return false;
                }
                default -> {
                    // Still in the authority.
                }
            }
        }
        return false;
    }
}
