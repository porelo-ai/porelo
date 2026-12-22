package org.fuin.porelo.build.api;

import org.fuin.porelo.contracts.adapter.admin.Operation;

/**
 * The administration contract between Porelo and a forge adapter, served beside {@link
 * BuildProtocol} on the adapter's one socket: a repository's deploy keys and a repository created,
 * written with the forge token.
 */
public final class AdminProtocol {

    /** Returns a repository's deploy keys. */
    public static final String DEPLOY_KEYS = Operation.DEPLOY_KEYS.path();

    /** Adds a deploy key, or answers the same key already there. */
    public static final String ADD_DEPLOY_KEY = Operation.ADD_DEPLOY_KEY.path();

    /** Removes a deploy key by id. */
    public static final String REMOVE_DEPLOY_KEY = Operation.REMOVE_DEPLOY_KEY.path();

    /** Creates a repository in an organization, or answers the one already there. */
    public static final String CREATE_REPOSITORY = Operation.CREATE_REPOSITORY.path();

    private AdminProtocol() {
        throw new UnsupportedOperationException("Constants");
    }
}
