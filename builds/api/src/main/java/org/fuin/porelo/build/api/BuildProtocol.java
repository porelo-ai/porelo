package org.fuin.porelo.build.api;

import org.fuin.porelo.contracts.adapter.build.Operation;

/**
 * The contract between Porelo and a build reader.
 *
 * <p>Porelo and the readers are packaged, versioned and installed separately, so a machine will one
 * day hold a combination nobody tested. The version is what makes that a clear refusal instead of a
 * misread answer: a reader states which protocol it speaks, and Porelo refuses one it does not
 * know.
 */
public final class BuildProtocol {

    /** Returns the commit a branch points at on the forge. */
    public static final String HEAD = Operation.HEAD.path();

    /** Returns what the build of one commit did. */
    public static final String BUILD = Operation.BUILD.path();

    private BuildProtocol() {
        throw new UnsupportedOperationException("Constants");
    }
}
