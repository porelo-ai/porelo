package org.fuin.porelo.core.project;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Finds the adapter instance a repository's address belongs to, as a project file that names no
 * {@code git} or {@code reviews} instance has it found: by the address forms under which the
 * installed adapters' instances host git.
 *
 * <p>A form naming a host ({@code https://forge.example/}) is chosen before one standing for any
 * host ({@code https://<host>/}); two forms of the same standing that cover one address are refused
 * by name, never chosen between. An address no form covers belongs to no instance.
 *
 * <p>A form may stand for any port of one named host ({@code http://127.0.0.1:<port>/}), as a forge
 * on the machine's own loopback is written: it names its host, so it is chosen before a form for
 * any host. It covers no ssh address, which carries no web port, and a form for any host and any
 * port covers nothing, since it would declare every listener anywhere an instance.
 */
public final class AddressInstance {

    /**
     * The address forms under which one adapter's instances host git, as its describe names them.
     *
     * @param adapter The adapter's name.
     * @param gitAddresses Its git address forms, such as {@code https://<host>/}.
     */
    public record Hosting(String adapter, List<String> gitAddresses) {

        /**
         * Constructor that keeps a copy of the forms.
         *
         * @param adapter The adapter's name.
         * @param gitAddresses Its git address forms.
         */
        public Hosting {
            gitAddresses = List.copyOf(gitAddresses);
        }
    }

    /** The part of a git address form that stands for an instance's own host. */
    public static final String ANY_HOST = "<host>";

    /** The part of a git address form, right after its named host, that stands for any port. */
    public static final String ANY_PORT = "<port>";

    private AddressInstance() {
        throw new UnsupportedOperationException("Utility");
    }

    /**
     * What the search found.
     *
     * @param adapter The adapter, or {@code null} when none or two were found.
     * @param address The instance's address, scheme, host and port ending in {@code /}, or {@code
     *     null} when none or two were found.
     * @param path The repository's path below the address, without a leading {@code /}, or {@code
     *     null} when none or two were found.
     * @param candidates The adapters that covered it equally, two or more when it is ambiguous.
     */
    public record Found(
            @Nullable String adapter,
            @Nullable String address,
            @Nullable String path,
            List<String> candidates) {

        /** Copies the list. */
        public Found {
            candidates = List.copyOf(candidates);
        }

        /**
         * Returns whether exactly one instance was found.
         *
         * @return Whether one was.
         */
        public boolean found() {
            return adapter != null;
        }

        /**
         * Returns whether two adapters covered the address equally.
         *
         * @return Whether it is ambiguous.
         */
        public boolean ambiguous() {
            return adapter == null && candidates.size() > 1;
        }
    }

    /**
     * Finds the instance a repository's address belongs to.
     *
     * @param adapters Every adapter's hosting of git, Porelo's built-in git among them or not.
     * @param repository The repository's address: {@code https://...}, {@code ssh://...} or {@code
     *     user@host:path}.
     * @return What was found.
     */
    public static Found of(final List<Hosting> adapters, final String repository) {
        final @Nullable URI uri = normalized(repository);
        if (uri == null || uri.getHost() == null) {
            return new Found(null, null, null, List.of());
        }
        final String host = uri.getHost().toLowerCase(Locale.ROOT);
        final String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        final List<Match> named = new ArrayList<>();
        final List<Match> any = new ArrayList<>();
        for (final Hosting adapter : adapters) {
            for (final String form : adapter.gitAddresses()) {
                final @Nullable Match match = match(adapter.adapter(), form, uri, host, path);
                if (match != null) {
                    (form.contains(ANY_HOST) ? any : named).add(match);
                }
            }
        }
        final List<Match> chosen = named.isEmpty() ? any : named;
        final List<String> candidates =
                chosen.stream().map(Match::adapter).distinct().sorted().toList();
        if (candidates.size() != 1) {
            return new Found(null, null, null, candidates);
        }
        final Match one = chosen.get(0);
        return new Found(one.adapter(), one.address(), one.path(), candidates);
    }

    private record Match(String adapter, String address, String path) {}

    private static @Nullable Match match(
            final String adapter,
            final String form,
            final URI uri,
            final String host,
            final String path) {
        // A form for any host stands for the address's own host, and over the web for its port.
        final String own =
                "ssh".equalsIgnoreCase(uri.getScheme()) || uri.getPort() < 0
                        ? host
                        : host + ":" + uri.getPort();
        final String portFree;
        if (form.contains(ANY_PORT)) {
            if (form.contains(ANY_HOST)
                    || "ssh".equalsIgnoreCase(uri.getScheme())
                    || !portRightAfterHost(form)) {
                return null;
            }
            portFree = form.replace(":" + ANY_PORT, uri.getPort() < 0 ? "" : ":" + uri.getPort());
        } else {
            portFree = form;
        }
        final @Nullable URI formUri = normalized(portFree.replace(ANY_HOST, own));
        if (formUri == null || formUri.getHost() == null) {
            return null;
        }
        final String formScheme = String.valueOf(formUri.getScheme()).toLowerCase(Locale.ROOT);
        final String scheme = String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT);
        // An instance's git is reached over its web address's scheme or over ssh to its host.
        if (!formScheme.equals(scheme) && !"ssh".equals(scheme)) {
            return null;
        }
        if (!formUri.getHost().equalsIgnoreCase(host)) {
            return null;
        }
        if ("ssh".equals(scheme) == "ssh".equals(formScheme)
                && formUri.getPort() != uri.getPort()) {
            return null;
        }
        final String formPath = formUri.getRawPath() == null ? "/" : formUri.getRawPath();
        if (!formPath.endsWith("/") || !path.startsWith(formPath)) {
            return null;
        }
        final String address =
                formScheme + "://" + formUri.getRawAuthority().toLowerCase(Locale.ROOT) + "/";
        final String below = path.substring(1);
        return new Match(adapter, address, below);
    }

    /** Says whether a form holds "<port>" once, right after its host and before its path. */
    private static boolean portRightAfterHost(final String form) {
        final int at = form.indexOf(":" + ANY_PORT);
        final int authority = form.indexOf("://");
        final int path = authority < 0 ? -1 : form.indexOf('/', authority + 3);
        return at > authority
                && form.indexOf(ANY_PORT) == form.lastIndexOf(ANY_PORT)
                && path == at + 1 + ANY_PORT.length();
    }

    private static @Nullable URI normalized(final String address) {
        String text = address.strip();
        if (!text.contains("://")) {
            // user@host:path, as git writes an ssh address.
            final int colon = text.indexOf(':');
            if (colon < 1 || text.indexOf('/') >= 0 && text.indexOf('/') < colon) {
                return null;
            }
            final String authority = text.substring(0, colon);
            final String rest = text.substring(colon + 1);
            text = "ssh://" + authority + (rest.startsWith("/") ? rest : "/" + rest);
        }
        try {
            final URI uri = new URI(text);
            return uri.getRawUserInfo() != null && !"ssh".equalsIgnoreCase(uri.getScheme())
                    ? null
                    : uri;
        } catch (URISyntaxException ex) {
            return null;
        }
    }
}
