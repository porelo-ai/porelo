package org.fuin.porelo.app.task;

import java.util.List;
import java.util.regex.Pattern;
import org.fuin.porelo.core.project.ProjectException;
import org.jspecify.annotations.Nullable;

/** Reads {@code --source} and {@code --checkout} as {@code porelo task start} takes them. */
final class CheckoutOptions {

    /** A URL whose host ends in a colon and digits alone: a port, or a password's first part. */
    private static final Pattern PORT = Pattern.compile("[^/]*://[^/@]*:[0-9]*/.*");

    /** An at sign with a dot or a colon before the next slash: what follows reads as a host. */
    private static final Pattern HOST_AFTER_AT = Pattern.compile("@[^/@]*[.:][^/@]*/");

    private CheckoutOptions() {}

    /**
     * Reads the repositories of a new checkout.
     *
     * <p>The directory stands after the last {@code =}. The branch stands after the path's {@code
     * .git@}, else after the first {@code @} of the path: the user an address may name stands
     * before its path. A branch or a path that holds one of these signs itself is named in the
     * window.
     *
     * @param values Each as {@code ADDRESS[@BRANCH][=DIRECTORY]}.
     * @return Them, in their order.
     * @throws ProjectException For one that leaves a part empty.
     */
    static List<ChosenSource> sources(final List<String> values) {
        return values.stream().map(CheckoutOptions::source).toList();
    }

    private static ChosenSource source(final String value) {
        final int equals = value.lastIndexOf('=');
        final String directory = equals < 0 ? null : value.substring(equals + 1);
        final String rest = equals < 0 ? value : value.substring(0, equals);
        // A branch may hold a slash, so the address ends where its path's ".git" does, if it does.
        final int path = Math.max(pathOf(rest), 0);
        final int git = rest.indexOf(".git@", path);
        if (git < 0 && mayHoldPassword(rest, directory)) {
            throw new ProjectException(
                    "a --source address may hold a password: what stands behind its at sign reads"
                            + " as a host; end the address with .git, or name the branch in the"
                            + " window");
        }
        final int at = git >= 0 ? git + 4 : rest.indexOf('@', path);
        final String address = at < 0 ? rest : rest.substring(0, at);
        final String branch = at < 0 ? null : rest.substring(at + 1);
        if (address.isEmpty()
                || address.startsWith("-")
                || branch != null && branch.isEmpty()
                || directory != null && directory.isEmpty()) {
            throw new ProjectException(
                    "--source takes <address>[@<branch>][=<directory>], and no part of it empty");
        }
        return new ChosenSource(address, branch, directory);
    }

    /**
     * Whether {@code https://bob:12/rest@host/path} may be meant, whose user and password would
     * else be read as a host with its port, and the host as a branch or a directory.
     */
    private static boolean mayHoldPassword(final String rest, final @Nullable String directory) {
        return PORT.matcher(rest).matches()
                && (HOST_AFTER_AT.matcher(rest).find()
                        || directory != null && HOST_AFTER_AT.matcher(directory).find());
    }

    /** Where an address's path begins, behind the host that may name a user. */
    private static int pathOf(final String address) {
        final int scheme = address.indexOf("://");
        if (scheme >= 0) {
            final int slash = address.indexOf('/', scheme + 3);
            return slash < 0 ? address.length() : slash;
        }
        // git@host:path, else a project's repository or a path on this machine.
        return address.indexOf(':');
    }

    /**
     * Reads where the checkout goes.
     *
     * @param value {@code [FOLDER/]NAME}, or {@code null}.
     * @param standing The directory a relative folder is seen from.
     * @return It, or {@code null} when none was given.
     */
    static @Nullable NewCheckout checkout(
            final @Nullable String value, final java.nio.file.Path standing) {
        if (value == null) {
            return null;
        }
        final int slash = value.lastIndexOf('/');
        if (slash < 0) {
            return new NewCheckout(null, value);
        }
        final String folder = slash == 0 ? "/" : value.substring(0, slash);
        try {
            return new NewCheckout(
                    standing.resolve(folder).toAbsolutePath().normalize().toString(),
                    value.substring(slash + 1));
        } catch (final java.nio.file.InvalidPathException ex) {
            throw new ProjectException("--checkout names no folder of this machine");
        }
    }
}
