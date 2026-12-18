package org.fuin.porelo.build.api;

import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * The directory contract between Porelo and a forge adapter, served beside {@link
 * BuildProtocol#INTERFACE} on the adapter's one socket: reads about a forge instance's accounts,
 * keys, organizations and repositories, changing nothing.
 */
public final class DirectoryProtocol {

    /** Varlink interface both sides implement. */
    public static final String INTERFACE = ForgeContracts.DIRECTORY.varlinkInterface();

    /**
     * Version of this contract; raised when a change would make an older Porelo misread a newer
     * adapter, or the reverse.
     */
    public static final int VERSION = ForgeContracts.DIRECTORY.version();

    /** Returns a person's public profile. */
    public static final String PROFILE = ForgeContracts.DIRECTORY.wireName("Profile");

    /** Returns a person's public SSH keys of one kind. */
    public static final String KEYS = ForgeContracts.DIRECTORY.wireName("Keys");

    /** Returns how a person stands in an organization. */
    public static final String MEMBERSHIP = ForgeContracts.DIRECTORY.wireName("Membership");

    /** Returns how far a token reaches in an organization. */
    public static final String REACH = ForgeContracts.DIRECTORY.wireName("Reach");

    /** Returns one page of an organization's repositories. */
    public static final String REPOSITORIES = ForgeContracts.DIRECTORY.wireName("Repositories");

    /** Returns whether an installation token sees a repository. */
    public static final String INSTALLATION = ForgeContracts.DIRECTORY.wireName("Installation");

    /** Returns the newest commit of a repository's default branch. */
    public static final String REVISION = ForgeContracts.DIRECTORY.wireName("Revision");

    /** Returns one page of the repositories the token's account reaches. */
    public static final String REACHABLE = ForgeContracts.DIRECTORY.wireName("Reachable");

    /** The error of a call needing a function the adapter does not serve. */
    public static final String NOT_SUPPORTED = INTERFACE + "." + FunctionNotSupported.ERROR;

    private DirectoryProtocol() {
        throw new UnsupportedOperationException("Constants");
    }

    /**
     * Returns a refusal's fully qualified error name.
     *
     * @param reason One of {@link ForgeDirectoryRefused.Reason}.
     * @return The name on the wire.
     */
    static String error(final ForgeDirectoryRefused.Reason reason) {
        return INTERFACE + "." + reason.wire();
    }
}
