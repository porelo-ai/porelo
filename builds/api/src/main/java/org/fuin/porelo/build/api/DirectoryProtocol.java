package org.fuin.porelo.build.api;

import org.fuin.porelo.contracts.adapter.directory.Operation;

/**
 * The directory contract between Porelo and a forge adapter, served beside {@link BuildProtocol} on
 * the adapter's one socket: reads about a forge instance's accounts, keys, organizations and
 * repositories, changing nothing.
 */
public final class DirectoryProtocol {

    /** Returns a person's public profile. */
    public static final String PROFILE = Operation.PROFILE.path();

    /** Returns a person's public SSH keys of one kind. */
    public static final String KEYS = Operation.KEYS.path();

    /** Returns how a person stands in an organization. */
    public static final String MEMBERSHIP = Operation.MEMBERSHIP.path();

    /** Returns how far a token reaches in an organization. */
    public static final String REACH = Operation.REACH.path();

    /** Returns one page of an organization's repositories. */
    public static final String REPOSITORIES = Operation.REPOSITORIES.path();

    /** Returns whether an installation token sees a repository. */
    public static final String INSTALLATION = Operation.INSTALLATION.path();

    /** Returns the newest commit of a repository's default branch. */
    public static final String REVISION = Operation.REVISION.path();

    /** Returns one page of the repositories the token's account reaches. */
    public static final String REACHABLE = Operation.REACHABLE.path();

    /** The SSH host keys the forge publishes. */
    public static final String HOST_KEYS = Operation.HOST_KEYS.path();

    private DirectoryProtocol() {
        throw new UnsupportedOperationException("Constants");
    }
}
