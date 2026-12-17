package org.fuin.porelo.build.api;

import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * The administration contract between Porelo and a forge adapter, served beside {@link
 * BuildProtocol#INTERFACE} on the adapter's one socket: a repository's deploy keys and a repository
 * created, written with the forge token.
 */
public final class AdminProtocol {

    /** Varlink interface both sides implement. */
    public static final String INTERFACE = ForgeContracts.ADMIN.varlinkInterface();

    /**
     * Version of this contract; raised when a change would make an older Porelo misread a newer
     * adapter, or the reverse.
     */
    public static final int VERSION = ForgeContracts.ADMIN.version();

    /** Returns a repository's deploy keys. */
    public static final String DEPLOY_KEYS = ForgeContracts.ADMIN.wireName("DeployKeys");

    /** Adds a deploy key, or answers the same key already there. */
    public static final String ADD_DEPLOY_KEY = ForgeContracts.ADMIN.wireName("AddDeployKey");

    /** Removes a deploy key by id. */
    public static final String REMOVE_DEPLOY_KEY = ForgeContracts.ADMIN.wireName("RemoveDeployKey");

    /** Creates a repository in an organization, or answers the one already there. */
    public static final String CREATE_REPOSITORY =
            ForgeContracts.ADMIN.wireName("CreateRepository");

    /** The error of a call needing a function the adapter does not serve. */
    public static final String NOT_SUPPORTED = INTERFACE + "." + FunctionNotSupported.ERROR;

    private AdminProtocol() {
        throw new UnsupportedOperationException("Constants");
    }

    /**
     * Returns a refusal's fully qualified error name.
     *
     * @param reason One of {@link ForgeAdminRefused.Reason}.
     * @return The name on the wire.
     */
    static String error(final ForgeAdminRefused.Reason reason) {
        return INTERFACE + "." + reason.wire();
    }
}
