package org.fuin.porelo.organization;

import java.net.URI;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The forge and organization an organization's address names.
 *
 * <p>Only the three forms a forge hands out for a repository are read, so nothing in a URL can make
 * the forge another host than the one git fetches from.
 *
 * @param url The address, as the settings name it.
 * @param forge The forge, {@code https://<host>}.
 * @param organization The forge's organization owning the repository.
 * @param port The port the URL names, or {@code -1} when it names none.
 */
public record ForgeAddress(String url, URI forge, String organization, int port) {

    /** A host name: dot-separated DNS labels. */
    private static final String HOST =
            "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
                    + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*";

    /** An organization or repository: what the forge directory accepts as a name. */
    private static final String NAME = "[A-Za-z0-9][A-Za-z0-9._-]{0,99}";

    private static final String PATH = "/(?<org>" + NAME + ")/(?:" + NAME + ")";

    private static final String PORT = "(?::(?<port>[0-9]{1,5}))?";

    /** A text's whitespace-free runs, and the whitespace between them. */
    private static final Pattern WORDS = Pattern.compile("\\S+|\\s+");

    /** A scheme a word begins with, kept: it names no secret. */
    private static final Pattern SCHEME = Pattern.compile("[A-Za-z0-9+.-]+://");

    private static final List<Pattern> FORMS =
            List.of(
                    Pattern.compile("https://(?<host>" + HOST + ")" + PORT + PATH + "/?"),
                    Pattern.compile(
                            "git@(?<host>" + HOST + "):(?<org>" + NAME + ")/(?:" + NAME + ")"),
                    Pattern.compile("ssh://git@(?<host>" + HOST + ")" + PORT + PATH + "/?"));

    /**
     * Reads an address.
     *
     * @param url The URL.
     * @return Its forge and organization.
     * @throws IllegalArgumentException When it is none of the forms; the message quotes nothing of
     *     it.
     */
    public static ForgeAddress of(final String url) {
        for (final Pattern form : FORMS) {
            final Matcher matcher = form.matcher(url);
            if (matcher.matches()) {
                final boolean https = url.startsWith("https://");
                final String port =
                        https || url.startsWith("ssh://") ? matcher.group("port") : null;
                // An ssh port is the forge's git over ssh; its web interface is asked on 443.
                return new ForgeAddress(
                        url,
                        URI.create(
                                "https://"
                                        + matcher.group("host")
                                        + (https && port != null ? ":" + port : "")),
                        matcher.group("org"),
                        port == null ? -1 : Integer.parseInt(port));
            }
        }
        // The address is not quoted: whatever it holds, a token in a user part among it, stays
        // out of the message, and the caller says which setting it read.
        throw new IllegalArgumentException(
                "the address is not https://HOST/ORG/REPO, git@HOST:ORG/REPO or"
                        + " ssh://git@HOST/ORG/REPO");
    }

    /**
     * A URL as words may name it: all up to its last {@code @} left out but for its scheme, as
     * {@link #withoutUserinfoIn} leaves it.
     *
     * @param url The URL.
     * @return It, any user information left out.
     */
    public static String withoutUserinfo(final String url) {
        return leftOutOf(url);
    }

    /**
     * Text as it may be printed or kept: in each word holding an {@code @}, everything from the
     * word's start up to and including its last {@code @} is left out, but for a {@code scheme://}
     * the word begins with.
     *
     * <p>Nothing else is parsed, no host and no form of URL: a rule that knew where a user part
     * ends would leak each token holding what it took for an end. It leaves out more than a user
     * part by design - a mail address keeps only its domain, and of two URLs in one word only what
     * follows the last {@code @} is kept.
     *
     * @param text The text.
     * @return It, each user part left out.
     */
    public static String withoutUserinfoIn(final String text) {
        return leftOutOf(text);
    }

    /**
     * The repository the address names, without a trailing {@code .git}.
     *
     * @return Its name.
     */
    public String repository() {
        String path = url;
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        // Every form ends in organization/repository, after a slash or, for scp's, a colon.
        final String name = path.substring(path.lastIndexOf('/') + 1);
        return name.endsWith(".git") ? name.substring(0, name.length() - 4) : name;
    }

    private static String leftOutOf(final String text) {
        final StringBuilder clean = new StringBuilder();
        final Matcher words = WORDS.matcher(text);
        while (words.find()) {
            clean.append(word(words.group()));
        }
        return clean.toString();
    }

    private static String word(final String word) {
        final int at = word.lastIndexOf('@');
        if (at < 0) {
            return word;
        }
        final Matcher scheme = SCHEME.matcher(word);
        final String kept = scheme.lookingAt() ? scheme.group() : "";
        return kept + word.substring(at + 1);
    }
}
