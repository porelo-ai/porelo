package org.fuin.porelo.build.api;

import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * The contract between Porelo and a build reader.
 *
 * <p>Porelo and the readers are packaged, versioned and installed separately, so a machine will one
 * day hold a combination nobody tested. The version is what makes that a clear refusal instead of a
 * misread answer: a reader states which protocol it speaks, and Porelo refuses one it does not
 * know.
 */
public final class BuildProtocol {

    /** Varlink interface both sides implement. */
    public static final String INTERFACE = ForgeContracts.BUILD.varlinkInterface();

    /**
     * Version of this contract.
     *
     * <p>Raised when a change would make an older Porelo misread a newer reader, or the reverse.
     * Adding an optional field does not qualify; renaming or removing one does.
     */
    public static final int VERSION = ForgeContracts.BUILD.version();

    /** Returns the commit a branch points at on the forge. */
    public static final String HEAD = ForgeContracts.BUILD.wireName("Head");

    /** Returns what the build of one commit did. */
    public static final String BUILD = ForgeContracts.BUILD.wireName("Build");

    /** The error of a call needing a function the adapter does not serve. */
    public static final String NOT_SUPPORTED = INTERFACE + "." + FunctionNotSupported.ERROR;

    private BuildProtocol() {
        throw new UnsupportedOperationException("Constants");
    }

    /**
     * Returns a refusal's fully qualified error name.
     *
     * @param reason One of {@link BuildRefused.Reason}.
     * @return The name on the wire.
     */
    static String error(final BuildRefused.Reason reason) {
        return INTERFACE + "." + reason.wire();
    }
}
