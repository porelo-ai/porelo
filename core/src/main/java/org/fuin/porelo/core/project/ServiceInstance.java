package org.fuin.porelo.core.project;

import java.net.URI;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The adapter instance a project names for one service: where its repositories are fetched and
 * pushed ({@code git}) or their pull requests reviewed ({@code reviews}).
 *
 * @param adapter The adapter's name, as its describe gives it.
 * @param address The instance's address: scheme, host and port, ending in {@code /}.
 * @param credential The id of the credential that answers this service, where a person settled the
 *     choice; {@code null} lets the need choose it.
 * @param comments How this project reads review comments.
 * @param ciPaths The repository paths of CI definitions the project names beyond those its forge's
 *     adapter declares; empty when none. A directory ends in {@code /}, any other entry is a file
 *     name matched in every directory.
 */
public record ServiceInstance(
        String adapter,
        String address,
        @Nullable String credential,
        Comments comments,
        java.util.List<String> ciPaths) {

    /** Copies the list. */
    public ServiceInstance {
        ciPaths = java.util.List.copyOf(ciPaths);
    }

    /** An instance naming no CI path. */
    public ServiceInstance(
            final String adapter,
            final String address,
            final @Nullable String credential,
            final Comments comments) {
        this(adapter, address, credential, comments, java.util.List.of());
    }

    /** How comments from this project's review instance reach its tasks. */
    public enum Comments {
        /** The input path and message filter screen the comments. */
        EXTENDED,
        /** The project explicitly trusts comments from this instance. */
        TRUSTED
    }

    /** An instance screens comments unless its project explicitly trusts them. */
    public ServiceInstance(
            final String adapter, final String address, final @Nullable String credential) {
        this(adapter, address, credential, Comments.EXTENDED);
    }

    /**
     * Returns whether an address is an instance's: {@code https://host[:port]/}, or {@code http://}
     * on this machine's loopback, with no user information, path, query or fragment.
     *
     * @param address The address.
     * @return Whether it is one.
     */
    public static boolean isInstanceAddress(final String address) {
        final URI uri;
        try {
            uri = new URI(address);
        } catch (final java.net.URISyntaxException ex) {
            return false;
        }
        if (uri.getHost() == null
                || uri.getRawUserInfo() != null
                || !"/".equals(uri.getRawPath())
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            return false;
        }
        final String scheme = String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT);
        if ("https".equals(scheme)) {
            return true;
        }
        final String host = uri.getHost().toLowerCase(Locale.ROOT);
        return "http".equals(scheme)
                && ("127.0.0.1".equals(host) || "[::1]".equals(host) || "localhost".equals(host));
    }
}
