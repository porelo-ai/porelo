package org.fuin.porelo.build.api;

import java.util.List;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * What a forge adapter implements beside {@link BuildReader} to serve the administration service: a
 * repository's deploy keys and a repository created, written with the forge token.
 *
 * <p>A reader that also implements this is served by {@link BuildMain#run} on the same socket over
 * {@link AdminProtocol#INTERFACE} when its {@link BuildReader#describe()} names the administration
 * service. Every function is optional: one the describe leaves out keeps its default, which answers
 * {@link FunctionNotSupported}, and the server answers a call to it without calling. Every write is
 * sent once; one sent with no answer saying whether it was made throws {@link ForgeAdminRefused}
 * with {@link ForgeAdminRefused.Reason#WRITE_OUTCOME_UNKNOWN}. Each method throws {@link
 * ForgeAdminRefused} when the forge would not answer; anything else it throws is answered as the
 * interface's {@code Failed}, so its message never holds the token or a key.
 */
public interface AdminWriter {

    /**
     * Returns a repository's deploy keys, every page read; function {@code deploy-keys}.
     *
     * @param access The forge's API and the token lent for this call.
     * @param repository The repository's address.
     * @return Its deploy keys.
     * @throws ForgeAdminRefused When the forge would not answer; never {@link
     *     ForgeAdminRefused.Reason#WRITE_OUTCOME_UNKNOWN}, since it writes nothing: the server
     *     answers that as {@code Failed}.
     */
    default List<DeployKey> deployKeys(final ForgeAccess access, final String repository) {
        throw new FunctionNotSupported("deploy-keys");
    }

    /**
     * Adds a deploy key, or answers the same key already there; function {@code deploy-keys}.
     *
     * @param access The forge's API and the token lent for this call.
     * @param repository The repository's address.
     * @param title The key's title.
     * @param key The public key.
     * @param readOnly Whether it may only read.
     * @return Its id, and whether this call added it.
     * @throws ForgeAdminRefused When the forge would not add it, or {@link
     *     ForgeAdminRefused.Reason#WRITE_OUTCOME_UNKNOWN} when it was sent and no answer says
     *     whether it was added.
     */
    default DeployKeyAdded addDeployKey(
            final ForgeAccess access,
            final String repository,
            final String title,
            final String key,
            final boolean readOnly) {
        throw new FunctionNotSupported("deploy-keys");
    }

    /**
     * Removes a deploy key by id; one already gone is done. Function {@code deploy-keys}.
     *
     * @param access The forge's API and the token lent for this call.
     * @param repository The repository's address.
     * @param id The key's id, as {@link #deployKeys} gives it.
     * @throws ForgeAdminRefused When the forge would not remove it, or {@link
     *     ForgeAdminRefused.Reason#WRITE_OUTCOME_UNKNOWN} when it was sent and no answer says
     *     whether it was removed.
     */
    default void removeDeployKey(
            final ForgeAccess access, final String repository, final String id) {
        throw new FunctionNotSupported("deploy-keys");
    }

    /**
     * Creates a repository in an organization, or answers the one already there; function {@code
     * repository-create}.
     *
     * @param access The forge's API and the token lent for this call.
     * @param organization The organization's name.
     * @param name The repository's name.
     * @param isPrivate Whether only those it is shared with may see it.
     * @return Its https address, and whether this call created it.
     * @throws ForgeAdminRefused When the forge would not create it, or {@link
     *     ForgeAdminRefused.Reason#WRITE_OUTCOME_UNKNOWN} when it was sent and no answer says
     *     whether it was created.
     */
    default RepositoryCreated createRepository(
            final ForgeAccess access,
            final String organization,
            final String name,
            final boolean isPrivate) {
        throw new FunctionNotSupported("repository-create");
    }
}
