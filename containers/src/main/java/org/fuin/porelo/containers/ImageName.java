package org.fuin.porelo.containers;

import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The name of an image at a registry, in its one full form, so that two ways to write one image
 * compare equal and two images never do.
 *
 * @param registry The registry's host, with its port where one is named.
 * @param path The repository's path at the registry.
 * @param tag The tag, or {@code null} for a name with a digest and no tag.
 * @param digest The digest, {@code sha256:} and 64 digits, or {@code null}.
 */
public record ImageName(
        String registry, String path, @Nullable String tag, @Nullable String digest) {

    private static final String DOCKER = "docker.io";

    private static final String LIBRARY = "library/";

    private static final int LONGEST = 255;

    private static final Pattern HOST =
            Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:[0-9]{1,5})?");

    private static final Pattern PATH =
            Pattern.compile(
                    "[a-z0-9]+((\\.|_|__|-+)[a-z0-9]+)*(/[a-z0-9]+((\\.|_|__|-+)[a-z0-9]+)*)*");

    private static final Pattern TAG = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}");

    private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-f]{64}");

    private static final Pattern BARE_ID = Pattern.compile("sha256:.*|[0-9a-f]{64}(:.*)?");

    /**
     * Reads a name: {@code postgres:16} is {@code docker.io/library/postgres:16}, and one with
     * neither tag nor digest means {@code latest}.
     *
     * @param reference The name as written.
     * @return Its one full form.
     * @throws IllegalArgumentException For an image's id, another transport, or anything else that
     *     is no name at a registry.
     */
    public static ImageName parse(final String reference) {
        if (reference.length() > LONGEST) {
            throw new IllegalArgumentException("the image's name is too long");
        }
        if (BARE_ID.matcher(reference).matches()) {
            throw new IllegalArgumentException("an image is named, never given by its id");
        }
        final int at = reference.indexOf('@');
        final String digest = at < 0 ? null : reference.substring(at + 1);
        String name = at < 0 ? reference : reference.substring(0, at);
        String tag = null;
        final int colon = name.lastIndexOf(':');
        if (colon > name.lastIndexOf('/')) {
            tag = name.substring(colon + 1);
            name = name.substring(0, colon);
        } else if (digest == null) {
            tag = "latest";
        }
        String registry = DOCKER;
        final int slash = name.indexOf('/');
        if (slash > 0 && isHost(name.substring(0, slash))) {
            registry = name.substring(0, slash).toLowerCase(Locale.ROOT);
            name = name.substring(slash + 1);
        }
        if ("index.docker.io".equals(registry)) {
            registry = DOCKER;
        }
        if (DOCKER.equals(registry) && name.indexOf('/') < 0) {
            name = LIBRARY + name;
        }
        if (!HOST.matcher(registry).matches()
                || !PATH.matcher(name).matches()
                || tag != null && !TAG.matcher(tag).matches()
                || digest != null && !DIGEST.matcher(digest).matches()) {
            throw new IllegalArgumentException("'" + reference + "' is no image's name");
        }
        return new ImageName(registry, name, tag, digest);
    }

    private static boolean isHost(final String first) {
        return first.indexOf('.') >= 0 || first.indexOf(':') >= 0 || "localhost".equals(first);
    }

    /**
     * Returns the full form, by which images are compared.
     *
     * @return Registry, path, and tag and digest where there are any.
     */
    public String normalized() {
        return registry + "/" + path + ending();
    }

    /**
     * Returns the short form Docker's tools show and compare with.
     *
     * @return The name without what Docker leaves out, and without its digest.
     */
    public String familiar() {
        return repository() + (tag == null ? "" : ":" + tag);
    }

    /**
     * Returns the short form of the repository alone.
     *
     * @return The name without tag and digest.
     */
    String repository() {
        if (!DOCKER.equals(registry)) {
            return registry + "/" + path;
        }
        return path.startsWith(LIBRARY) ? path.substring(LIBRARY.length()) : path;
    }

    /**
     * Tells whether another name is of the same repository.
     *
     * @param other The other name.
     * @return {@code true} for the same registry and path.
     */
    boolean sameRepository(final ImageName other) {
        return registry.equals(other.registry) && path.equals(other.path);
    }

    private String ending() {
        return (tag == null ? "" : ":" + tag) + (digest == null ? "" : "@" + digest);
    }
}
