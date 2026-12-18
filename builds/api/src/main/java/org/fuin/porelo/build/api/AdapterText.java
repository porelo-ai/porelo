package org.fuin.porelo.build.api;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The shapes and bounds of text a forge adapter answers, and how such text is shown in a message.
 *
 * <p>An adapter is a separate executable: what it answers is held to profile 2's shapes before
 * Porelo uses it, and shown only scrubbed of the token lent to it and bounded.
 */
public final class AdapterText {

    /** The most characters an id the contract carries has, such as a thread's. */
    static final int MOST_ID = 64;

    /** The most characters a page's cursor has. */
    static final int MOST_CURSOR = 256;

    /** The most characters a field {@code NotInProfile} names has. */
    static final int MOST_FIELD = 128;

    /** The most characters a repository's full name or address has. */
    static final int MOST_ADDRESS = 1024;

    /** The most characters a branch name has. */
    static final int MOST_BRANCH = 255;

    private static final String HOST = "https://[A-Za-z0-9.-]{1,253}(?::[0-9]{1,5})?";

    /** One path segment of profile 2's shape, with its leading slash. */
    static final String SEGMENT = "/(?!\\.{1,2}(?:/|$))[A-Za-z0-9._~-]{1,100}";

    private static final Pattern REPOSITORY = Pattern.compile(HOST + "(?:" + SEGMENT + "){2,8}");

    // A repository's 2 to 8 segments and the pull request's 1 to 3, the last all digits.
    private static final Pattern PULL_REQUEST =
            Pattern.compile(HOST + "(?:" + SEGMENT + "){2,10}/[0-9]{1,100}");

    private static final Pattern LOOPBACK =
            Pattern.compile("http://(127\\.0\\.0\\.1|\\[::1\\]|localhost):([1-9][0-9]{0,4})/?");

    private static final Pattern LOOPBACK_PULL_REQUEST =
            Pattern.compile("(?:" + SEGMENT + "){2,10}/[0-9]{1,100}");

    private AdapterText() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Tells whether a text is a forge repository's https address as profile 2 shapes it.
     *
     * @param text The text.
     * @return {@code true} for {@code https://<host>[:<port>]/} and 2 to 8 segments.
     */
    static boolean isRepository(final String text) {
        return REPOSITORY.matcher(text).matches();
    }

    /**
     * Tells whether a text is a pull request's https address as profile 2 shapes it.
     *
     * @param text The text.
     * @return {@code true} for a repository's address and 1 to 3 segments, the last all digits.
     */
    static boolean isPullRequest(final String text) {
        return PULL_REQUEST.matcher(text).matches();
    }

    /**
     * Tells whether a text passes the rules a post's document passes: UTF-8 of at most {@link
     * ReviewProtocol#MOST_PAGE_BYTES} bytes. A pull request's body and a closing comment pass them
     * too.
     *
     * @param text The text.
     * @return {@code true} when it can be written as UTF-8 within the bound.
     */
    static boolean isWritable(final String text) {
        final java.nio.charset.CharsetEncoder encoder =
                java.nio.charset.StandardCharsets.UTF_8
                        .newEncoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
        try {
            return encoder.encode(java.nio.CharBuffer.wrap(text)).remaining()
                    <= ReviewProtocol.MOST_PAGE_BYTES;
        } catch (java.nio.charset.CharacterCodingException ex) {
            return false;
        }
    }

    /**
     * Returns the host an address names, in lower case: an {@code https://} or {@code ssh://}
     * address, or git's short form {@code [user@]host:path}.
     *
     * @param address The address.
     * @return The host, or {@code null} when the address names none.
     */
    static @Nullable String host(final String address) {
        if (address.contains("://")) {
            try {
                final String host = new java.net.URI(address).getHost();
                return host == null || host.isEmpty()
                        ? null
                        : host.toLowerCase(java.util.Locale.ROOT);
            } catch (java.net.URISyntaxException ex) {
                return null;
            }
        }
        final int colon = address.indexOf(':');
        if (colon <= 0 || address.indexOf('/') >= 0 && address.indexOf('/') < colon) {
            return null;
        }
        final String host = address.substring(address.lastIndexOf('@', colon) + 1, colon);
        return host.matches("[A-Za-z0-9.-]{1,253}")
                ? host.toLowerCase(java.util.Locale.ROOT)
                : null;
    }

    /**
     * Tells whether a repository's address lies on the host of a forge's address.
     *
     * @param api The forge's address, as a credential names it.
     * @param upstream The repository's address.
     * @return {@code true} when both name a host and it is the same, and, when either is plain
     *     http, the upstream lies under the api's loopback origin, its scheme and port the same.
     */
    static boolean sameHost(final String api, final String upstream) {
        final String forge = host(api);
        if (forge == null || !forge.equals(host(upstream))) {
            return false;
        }
        if (!upstream.regionMatches(true, 0, "http:", 0, "http:".length())
                && !api.regionMatches(true, 0, "http:", 0, "http:".length())) {
            return true;
        }
        // Plain http on either side: the very origin, scheme and port as well as host.
        final @Nullable String origin = loopbackOrigin(api);
        return origin != null && upstream.startsWith(origin + "/");
    }

    /**
     * Returns the origin an {@code api} names when it is plain http on this machine's loopback.
     *
     * @param api The instance's address as lent.
     * @return {@code http://<host>:<port>} with the host as written, or {@code null} when {@code
     *     api} is no loopback http address with a port.
     */
    static @Nullable String loopbackOrigin(final String api) {
        final java.util.regex.Matcher matcher = LOOPBACK.matcher(api);
        if (!matcher.matches() || Integer.parseInt(matcher.group(2)) > 65535) {
            return null;
        }
        return "http://" + matcher.group(1) + ":" + matcher.group(2);
    }

    /**
     * Tells whether a text is a pull request's address as profile 2 shapes it, in the instance the
     * call was lent: https as {@link #isPullRequest(String)} says, or, when {@code api} itself is
     * http on the loopback with a port, http at exactly that scheme, host and port. An https {@code
     * api} never accepts an http address, and an address with userinfo or a query is refused either
     * way.
     *
     * @param text The text.
     * @param api The instance's address as lent.
     * @return Whether the text is a pull request's address there.
     */
    static boolean isPullRequest(final String text, final String api) {
        final @Nullable String origin = loopbackOrigin(api);
        if (origin == null) {
            return isPullRequest(text);
        }
        return text.startsWith(origin + "/")
                && LOOPBACK_PULL_REQUEST.matcher(text.substring(origin.length())).matches();
    }

    /**
     * Tells whether a text is a branch name git accepts, as {@code git check-ref-format --branch}
     * does.
     *
     * @param text The text.
     * @return {@code true} for a branch name of at most {@link #MOST_BRANCH} characters.
     */
    static boolean isBranch(final String text) {
        if (text.isEmpty()
                || text.length() > MOST_BRANCH
                || text.equals("@")
                || text.startsWith("-")
                || text.startsWith("/")
                || text.endsWith("/")
                || text.endsWith(".")
                || text.contains("..")
                || text.contains("//")
                || text.contains("@{")) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c <= ' ' || c == 0x7f || "~^:?*[\\".indexOf(c) >= 0) {
                return false;
            }
        }
        for (final String component : text.split("/", -1)) {
            if (component.startsWith(".") || component.endsWith(".lock")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Tells whether a text is within a bound and free of control characters.
     *
     * @param text The text.
     * @param most The most characters it may have.
     * @return {@code true} when it is not blank, at most {@code most} long and has no control
     *     character.
     */
    static boolean isPlain(final String text, final int most) {
        return !text.isBlank() && text.length() <= most && !hasControl(text);
    }

    /**
     * Returns an adapter's text as a message may show it: the lent token replaced by {@code
     * [token]}, every control character by a space, and at most {@link
     * org.fuin.porelo.wire.AdapterWords#MOST} characters.
     *
     * @param text The adapter's text.
     * @param token The token lent for the call; {@code null} or empty when none was.
     * @return The text to show.
     */
    public static String shown(final @Nullable Object text, final @Nullable String token) {
        return org.fuin.porelo.wire.AdapterWords.shown(scrubbed(String.valueOf(text), token));
    }

    /**
     * Returns a text with the lent token replaced by {@code [token]}.
     *
     * @param text The text.
     * @param token The token lent for the call; {@code null} or empty when none was.
     * @return The text without the token.
     */
    static String scrubbed(final String text, final @Nullable String token) {
        return token == null || token.isEmpty() ? text : text.replace(token, "[token]");
    }

    private static boolean hasControl(final String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isISOControl(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }
}
