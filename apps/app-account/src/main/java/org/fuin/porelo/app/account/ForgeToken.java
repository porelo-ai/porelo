package org.fuin.porelo.app.account;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Set;
import org.fuin.porelo.organization.access.FetchAccess;

/**
 * A token as git sends it to one forge: with the user name that forge's adapter declares. The
 * header of a request and what is taken out of a text are both made here, so that neither uses
 * another user name than the other.
 *
 * @param user The user name sent with it.
 * @param secret The token, kept and not copied, so that whoever owns it can wipe it; empty for
 *     none.
 */
public record ForgeToken(String user, char[] secret) {

    /** No token: nothing is sent and nothing is taken out. */
    public static final ForgeToken NONE = new ForgeToken("", new char[0]);

    /**
     * Constructor for a token held as a text.
     *
     * @param user The user name sent with it.
     * @param secret The token.
     */
    public ForgeToken(final String user, final String secret) {
        this(user, secret.toCharArray());
    }

    /**
     * Returns the header git sends the token in.
     *
     * @return The whole header line.
     */
    public String header() {
        return "Authorization: Basic " + basic();
    }

    /**
     * Returns every form git or the forge may say the token in.
     *
     * @return The forms, empty for no token.
     */
    public Set<String> forms() {
        return FetchAccess.Lease.formsOf(user, new String(secret));
    }

    /**
     * Returns a text without the token, its Basic form and the header that carries it.
     *
     * @param text What git or the forge said.
     * @param instead What stands in their place.
     * @return The text.
     */
    public String takenOutOf(final String text, final String instead) {
        if (secret.length == 0) {
            return text;
        }
        return text.replace(header(), instead)
                .replace(basic(), instead)
                .replace(new String(secret), instead);
    }

    private String basic() {
        final byte[] bytes = (user + ":" + new String(secret)).getBytes(StandardCharsets.UTF_8);
        try {
            return Base64.getEncoder().encodeToString(bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /** Says whose token it is, never the token. */
    @Override
    public String toString() {
        return "a token sent as " + user;
    }
}
