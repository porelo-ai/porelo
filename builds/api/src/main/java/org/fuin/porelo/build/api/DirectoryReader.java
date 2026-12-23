package org.fuin.porelo.build.api;

import java.util.List;
import java.util.Locale;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * What a forge adapter implements beside {@link BuildReader} to serve the directory service: reads
 * about a forge instance's accounts, keys, organizations and repositories, changing nothing.
 *
 * <p>A reader that also implements this is served by {@link BuildMain#run} on the same socket over
 * {@link DirectoryProtocol} when its {@link BuildReader#describe()} names the directory service.
 * Every function is optional: one the describe leaves out keeps its default, which answers {@link
 * FunctionNotSupported}, and the server answers a call to it without calling. Each method throws
 * {@link ForgeDirectoryRefused} when the forge would not answer; anything else it throws is
 * answered as the interface's {@code Failed}, so its message never holds the token.
 */
public interface DirectoryReader {

    /**
     * Returns a person's public profile; function {@code profile}. With a token it asks the forge's
     * API with it; without one it reads what the instance shows without a token, and where it
     * cannot it throws {@link ForgeDirectoryRefused.Reason#CREDENTIAL_REFUSED}.
     *
     * @param access The instance's address and the token lent for this call, if any.
     * @param login The person's login.
     * @return Their profile; a part the forge does not show is {@code null}.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    default PersonProfile profile(final OptionalAccess access, final String login) {
        throw new FunctionNotSupported("profile");
    }

    /**
     * Returns a person's public Ed25519 keys of one kind; function {@code keys}. With a token it
     * asks the forge's API with it; without one it reads what the instance shows without a token,
     * and where it cannot it throws {@link ForgeDirectoryRefused.Reason#CREDENTIAL_REFUSED}. A
     * forge that lists no signing keys answers {@link KeyKind#SIGNING} with {@link
     * FunctionNotSupported} naming {@code keys:signing}.
     *
     * @param access The instance's address and the token lent for this call, if any.
     * @param login The person's login.
     * @param kind Which keys.
     * @return Each key as {@code ssh-ed25519 <base64>}.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    default List<String> keys(final OptionalAccess access, final String login, final KeyKind kind) {
        throw new FunctionNotSupported("keys");
    }

    /**
     * Returns how a person stands in an organization; function {@code membership}.
     *
     * @param access The forge's API and the token lent for this call.
     * @param organization The organization's name.
     * @param login The person's login; {@code null} for the account the token stands for.
     * @return Their role.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    default Role membership(
            final ForgeAccess access, final String organization, final @Nullable String login) {
        throw new FunctionNotSupported("membership");
    }

    /**
     * Returns how far the token reaches for each thing a move asks of it, changing nothing;
     * function {@code reach}.
     *
     * @param access The forge's API and the token lent for this call.
     * @param organization The organization's name.
     * @param repository The repository's name in it.
     * @return One entry per {@link TokenReach.Need}, in its order.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    default List<TokenReach> reach(
            final ForgeAccess access, final String organization, final String repository) {
        throw new FunctionNotSupported("reach");
    }

    /**
     * Returns one page of an organization's repositories; function {@code repositories}.
     *
     * @param access The forge's API and the token lent for this call.
     * @param organization The organization's name.
     * @param cursor Where the page starts, as the previous page said; {@code null} for the first.
     * @return The page.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    default RepositoryPage repositories(
            final ForgeAccess access, final String organization, final @Nullable String cursor) {
        throw new FunctionNotSupported("repositories");
    }

    /**
     * Returns whether an installation token sees at least one repository; function {@code
     * installation}.
     *
     * @param access The forge's API and the installation token lent for this call.
     * @return Whether it sees one.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    default boolean installation(final ForgeAccess access) {
        throw new FunctionNotSupported("installation");
    }

    /**
     * Returns the newest commit of a repository's default branch; function {@code revision}.
     *
     * @param access The forge's API and the token lent for this call.
     * @param repository The repository's https or ssh address.
     * @return A full commit id; {@code null} for an empty repository.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    default @Nullable String revision(final ForgeAccess access, final String repository) {
        throw new FunctionNotSupported("revision");
    }

    /**
     * Returns one page of the repositories the token's account reaches; function {@code reachable}.
     * The search is applied to each page the forge answered, so a page may hold none and still name
     * the next one.
     *
     * @param access The forge's API and the token lent for this call.
     * @param search What a full name must hold, case ignored; {@code null} for every repository.
     * @param cursor Where the page starts, as the previous page said; {@code null} for the first.
     * @return The page.
     * @throws ForgeDirectoryRefused When the forge would not answer.
     */
    default ReachablePage reachable(
            final ForgeAccess access,
            final @Nullable String search,
            final @Nullable String cursor) {
        throw new FunctionNotSupported("reachable");
    }

    /**
     * Returns the SSH host keys the forge publishes for the host its repositories are reached at;
     * function {@code host-keys}. It takes no token, since a forge publishes them openly.
     *
     * @param api The instance's address.
     * @return Each as {@code <type> <base64>}; empty when the forge publishes none.
     * @throws ForgeDirectoryRefused When the keys could not be read.
     */
    default List<String> hostKeys(final String api) {
        throw new FunctionNotSupported("host-keys");
    }

    /** Which of a person's public keys {@link #keys} reads. */
    enum KeyKind {
        /** The keys the person signs in with. */
        AUTHENTICATION,
        /** The keys the forge lists for commit signing. */
        SIGNING;

        /**
         * Returns the kind's name on the wire.
         *
         * @return Lower case.
         */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** How a person stands in an organization. */
    enum Role {
        /** An owner of it. */
        OWNER,
        /** A member who is no owner. */
        MEMBER,
        /** Not a member. */
        NONE;

        /**
         * Returns the role's name on the wire.
         *
         * @return Lower case.
         */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}
