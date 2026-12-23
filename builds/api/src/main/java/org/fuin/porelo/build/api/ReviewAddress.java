package org.fuin.porelo.build.api;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The one rule for the origin of an address a review reads, pins and answers: a repository or pull
 * request is at {@code https://<host>[:<port>]}, or at plain http only on this machine's own forge,
 * {@code http://127.0.0.1:<port>}.
 *
 * <p>The http exception takes the literal {@code 127.0.0.1} with a port from 1 to 65535 written
 * without a leading zero, then a path or nothing: {@code localhost}, {@code [::1]}, an address
 * without a port, with a user, a query or a fragment are refused as any address that is not https
 * is. Every check in the review path asks this class, and the review profile's schema carries
 * {@link #LOOPBACK_ORIGIN} as it stands. A fork, a listing of pull requests and a push keep their
 * own rules.
 */
public final class ReviewAddress {

    /** A port from 1 to 65535, written without a leading zero. */
    private static final String PORT =
            "(?:[1-9][0-9]{0,3}|[1-5][0-9]{4}|6[0-4][0-9]{3}|65[0-4][0-9]{2}|655[0-2][0-9]"
                    + "|6553[0-5])";

    /** The one plain http origin a review address may have, as a regular expression. */
    public static final String LOOPBACK_ORIGIN = "http://127\\.0\\.0\\.1:" + PORT;

    private static final String SECURE = "https://";

    private static final Pattern LOOPBACK =
            Pattern.compile("(" + LOOPBACK_ORIGIN + ")(?:/[^?#\\s]*)?");

    private static final Pattern LOOPBACK_REPOSITORY =
            Pattern.compile(LOOPBACK_ORIGIN + "(?:" + AdapterText.SEGMENT + "){2,8}");

    private static final Pattern LOOPBACK_PULL_REQUEST =
            Pattern.compile(LOOPBACK_ORIGIN + "(?:" + AdapterText.SEGMENT + "){2,10}/[0-9]{1,100}");

    /** A web address without a user, a query or a fragment, and the path it names. */
    private static final Pattern PATH =
            Pattern.compile(
                    "(?i:https?)://[A-Za-z0-9.:\\[\\]-]+((?:" + AdapterText.SEGMENT + ")+)");

    private ReviewAddress() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the origin of a review address.
     *
     * @param address The address.
     * @return {@code https://<authority>} for an address in the https scheme, {@code
     *     http://127.0.0.1:<port>} for one on this machine's forge, and {@code null} for any other.
     */
    public static @Nullable String origin(final String address) {
        final Matcher loopback = LOOPBACK.matcher(address);
        if (loopback.matches()) {
            return loopback.group(1);
        }
        if (!address.startsWith(SECURE)) {
            return null;
        }
        int end = address.length();
        for (final char stop : new char[] {'/', '?', '#'}) {
            final int at = address.indexOf(stop, SECURE.length());
            if (at >= 0 && at < end) {
                end = at;
            }
        }
        return address.substring(0, end);
    }

    /**
     * Tells whether an address is on this machine's forge, the one plain http origin a review
     * address may have.
     *
     * @param address The address.
     * @return {@code true} for {@code http://127.0.0.1:<port>} followed by a path or nothing.
     */
    public static boolean isLoopback(final String address) {
        return LOOPBACK.matcher(address).matches();
    }

    /**
     * Tells whether a place's name is in the https or the http scheme, in any case, and so names a
     * pull request rather than a gate push; whether it is one is for {@link #origin(String)} to
     * say.
     *
     * @param name The place's name.
     * @return {@code true} when it starts with {@code https:} or {@code http:}.
     */
    public static boolean isWeb(final String name) {
        return isSecure(name) || name.regionMatches(true, 0, "http:", 0, "http:".length());
    }

    /**
     * Tells whether a name is in the https scheme, in any case; whether it is a review address is
     * for {@link #origin(String)} to say.
     *
     * @param name The name, such as a repository's upstream.
     * @return {@code true} when it starts with {@code https:}.
     */
    public static boolean isSecure(final String name) {
        return name.regionMatches(true, 0, SECURE, 0, "https:".length());
    }

    /**
     * Tells whether a text is a repository's address as review profile 2 shapes it.
     *
     * @param text The text.
     * @return {@code true} for {@code https://<host>[:<port>]} or {@code http://127.0.0.1:<port>}
     *     and 2 to 8 segments.
     */
    public static boolean isRepository(final String text) {
        return AdapterText.isRepository(text) || LOOPBACK_REPOSITORY.matcher(text).matches();
    }

    /**
     * Tells whether a text is a pull request's address as review profile 2 shapes it.
     *
     * @param text The text.
     * @return {@code true} for a repository's address and 1 to 3 segments, the last all digits.
     */
    public static boolean isPullRequest(final String text) {
        return AdapterText.isPullRequest(text) || LOOPBACK_PULL_REQUEST.matcher(text).matches();
    }

    /**
     * Tells whether a token may be lent for a call to an instance: the forge's own public API, an
     * https instance, or this machine's forge; nothing else.
     *
     * @param api The instance's address as lent.
     * @return {@code true} for {@code ""} and for an address {@link #origin(String)} takes.
     */
    public static boolean isLendable(final String api) {
        return api.isEmpty() || origin(api) != null;
    }

    /**
     * Tells whether an address lies at the origin of the instance a call was lent for: its scheme,
     * host and port; on this machine's forge exactly as written, at https the host in any case and
     * no port the same as 443.
     *
     * @param address The address asked or answered.
     * @param api The instance's address as lent.
     * @return Whether the address is there; {@code false} when either has no origin.
     */
    public static boolean isAt(final String address, final String api) {
        final @Nullable String origin = origin(address);
        final @Nullable String instance = origin(api);
        if (origin == null || instance == null) {
            return false;
        }
        if (isLoopback(origin) || isLoopback(instance)) {
            return origin.equals(instance);
        }
        return host(origin).equalsIgnoreCase(host(instance)) && port(origin) == port(instance);
    }

    /**
     * Tells whether an address an adapter answered for a pull request lies below the repository
     * asked: at its origin as {@link #isAt(String, String)} reads one, its path the repository's
     * and more, in any letter case. How the forge writes the rest is the adapter's to know; no part
     * of the path is empty, {@code .}, {@code ..} or percent-encoded, so none leads out of the
     * repository.
     *
     * @param address The address answered.
     * @param repository The repository's own web address.
     * @param token The token lent for the call.
     * @return Whether it does; {@code false} for one with a user, a query or a fragment, and for
     *     one that holds the token.
     */
    public static boolean isPullRequestOf(
            final String address, final String repository, final String token) {
        final Matcher answered = PATH.matcher(address);
        final Matcher asked = PATH.matcher(repository);
        return !address.contains(token)
                && answered.matches()
                && asked.matches()
                && isAt(address.toLowerCase(Locale.ROOT), repository.toLowerCase(Locale.ROOT))
                && answered.group(1)
                        .toLowerCase(Locale.ROOT)
                        .startsWith(asked.group(1).toLowerCase(Locale.ROOT) + "/");
    }

    /** The host and port of an https origin, without a user part. */
    private static String hostAndPort(final String origin) {
        final String authority = origin.substring(SECURE.length());
        return authority.substring(authority.lastIndexOf('@') + 1);
    }

    /** The host of an https origin, without its port. */
    private static String host(final String origin) {
        final String hostAndPort = hostAndPort(origin);
        final int colon = hostAndPort.lastIndexOf(':');
        return colon < 0 || colon < hostAndPort.lastIndexOf(']')
                ? hostAndPort
                : hostAndPort.substring(0, colon);
    }

    /** The port of an https origin: the one it names, else 443; -1 for one that is no number. */
    private static int port(final String origin) {
        final String hostAndPort = hostAndPort(origin);
        final int colon = hostAndPort.lastIndexOf(':');
        if (colon < 0 || colon < hostAndPort.lastIndexOf(']')) {
            return 443;
        }
        final String port = hostAndPort.substring(colon + 1);
        return port.matches("[0-9]{1,5}") ? Integer.parseInt(port) : -1;
    }
}
