package org.fuin.porelo.core.project;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * What an address may hold of a credential, for a caller that keeps, prints or names something by
 * an address somebody else wrote.
 *
 * <p>The rule is closed: what is surely without a password is {@link #NONE} or {@link #SSH_USER},
 * what surely ends before the host is {@link #SEPARABLE}, and all else is {@link #UNCLEAR}. An at
 * sign in a URL's path is unclear too, since {@code https://token/part@host/x.git} reads the same.
 */
public enum AddressCredential {

    /** No user part and no at sign, or a path on this machine, which may hold any. */
    NONE,

    /** A user ssh reads as a plain name, as {@code git@host:path} has it, and nothing else. */
    SSH_USER,

    /** A user, a password or a token, all of it before the address's last at sign. */
    SEPARABLE,

    /** A password may stand anywhere in it: nothing of it may be kept or said. */
    UNCLEAR;

    /** A path on this machine; two leading slashes may be a URL that lost its scheme. */
    private static final Pattern LOCAL = Pattern.compile("(?:(?i:file)://)?/(?!/)|\\.\\.?/");

    /**
     * A path from where a command runs: git reads what has a slash and no colon before it as one,
     * so an at sign behind the slash ends no user part. Two leading slashes and a spelled at sign
     * or colon stay out, as they may be what is left of a URL.
     */
    private static final Pattern RELATIVE =
            Pattern.compile("(?!//)(?!(?s:.*)%(?i:40|3a))[^@:/]*/[^:]*");

    private static final Pattern SCHEME = Pattern.compile("[A-Za-z][A-Za-z0-9+.-]*://");

    private static final Pattern SSH_SCHEME = Pattern.compile("(?i:ssh|git\\+ssh|ssh\\+git)://");

    /**
     * A host and an optional port; a colon with anything else after it may be a password's. A
     * {@code %} may spell that colon, so it stands only before an IPv6 address's zone, as {@link
     * AddressForm} takes one.
     */
    private static final Pattern HOST_PORT =
            Pattern.compile(
                    "(?:\\[(?=[^\\]%]*:[^\\]%]*:)[0-9A-Fa-f:.]+"
                            + "(?:%(?:25|(?![0-9A-Fa-f]{2}))[A-Za-z0-9._~-]+)?\\]"
                            + "|[^:%\\[\\]]*)(?::[0-9]*)?");

    /** No colon, and no {@code %} that would spell one. */
    private static final Pattern PLAIN_USER = Pattern.compile("(?!-)[^\\s\\p{Cntrl}:@%/?#\\[\\]]+");

    /**
     * Says what an address may hold of a credential.
     *
     * @param address The address, as git answers it or a person typed it.
     * @return What it may hold.
     */
    public static AddressCredential of(final String address) {
        if (LOCAL.matcher(address).lookingAt() || RELATIVE.matcher(address).matches()) {
            return NONE;
        }
        final var scheme = SCHEME.matcher(address);
        return scheme.lookingAt()
                ? url(address.substring(scheme.end()), SSH_SCHEME.matcher(address).lookingAt())
                : scp(address);
    }

    /**
     * Returns an address as it may be kept, shown and named by: without the user, password or token
     * that can be told apart in it.
     *
     * @param address The address, as git answers it or a person typed it.
     * @return It, stripped, a plain ssh user kept; {@code null} for an {@link #UNCLEAR} one, of
     *     which nothing may be kept or said.
     */
    public static @Nullable String without(final String address) {
        final String stripped = address.strip();
        return of(stripped) == UNCLEAR ? null : AddressForm.withoutUserinfo(stripped);
    }

    /**
     * Says whether an address may be repeated as it was written.
     *
     * @param address The address.
     * @return {@code false} when it holds a credential or may hold one.
     */
    public static boolean mayBeSaid(final String address) {
        final AddressCredential held = of(address);
        return held == NONE || held == SSH_USER;
    }

    private static AddressCredential url(final String rest, final boolean ssh) {
        final int at = rest.lastIndexOf('@');
        final int end = authorityEnd(rest);
        if (at > end || spellsAt(rest, at)) {
            return UNCLEAR;
        }
        if (!HOST_PORT.matcher(rest.substring(at + 1, end)).matches()) {
            return UNCLEAR;
        }
        return at < 0 ? NONE : user(rest.substring(0, at), ssh);
    }

    /** {@code user@host:path}, which git splits at its first colon; one at sign, before it. */
    private static AddressCredential scp(final String address) {
        final int at = address.lastIndexOf('@');
        if (spellsAt(address, at)) {
            return UNCLEAR;
        }
        if (at < 0) {
            return NONE;
        }
        final boolean apart =
                address.indexOf('@') == at
                        && at < address.indexOf(':')
                        && authorityEnd(address) > address.indexOf(':');
        return apart ? user(address.substring(0, at), true) : UNCLEAR;
    }

    private static AddressCredential user(final String user, final boolean ssh) {
        return ssh && PLAIN_USER.matcher(user).matches() ? SSH_USER : SEPARABLE;
    }

    /** Where the first slash, question mark or number sign stands, else the end. */
    private static int authorityEnd(final String rest) {
        int end = 0;
        while (end < rest.length() && "/?#".indexOf(rest.charAt(end)) < 0) {
            end++;
        }
        return end;
    }

    /** Whether an at sign is spelled {@code %40} after the last written one. */
    private static boolean spellsAt(final String rest, final int at) {
        return rest.indexOf("%40", at + 1) >= 0;
    }
}
