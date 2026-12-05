package org.fuin.porelo.organization;

import org.jspecify.annotations.Nullable;

/**
 * A host's read-only deploy key on the organization's repository, added and removed with a person's
 * forge token. How the forge is asked is not said here; an installed forge adapter answers.
 *
 * <p>A key is added only read-only, and only a key the repository lists read-only under the host's
 * own title is removed as the host's. A change whose outcome the forge did not say is read again,
 * never sent again blindly.
 */
public interface ForgeReadKeys {

    /**
     * Adds the key unless it is there.
     *
     * @param key The public key, its type and base64.
     * @param title What the forge lists it as.
     * @return Whether it was added: {@code false} when it was there already, read-only.
     * @throws OrganizationQuestions.Refused {@code not-allowed} when the forge refuses the token,
     *     or holds this key with write access; {@code cannot-say} when it cannot be reached or does
     *     not say.
     */
    boolean add(String key, String title);

    /**
     * Removes the key by the id the repository lists, ignoring its comment.
     *
     * @param key The public key, its type and base64.
     * @return Whether it was removed: {@code false} when it was not there.
     * @throws OrganizationQuestions.Refused {@code not-allowed} when the forge refuses the token;
     *     {@code cannot-say} when it cannot be reached or does not say.
     */
    boolean remove(String key);

    /**
     * Removes a host's key when the repository holds it as this host's: under its title and
     * read-only. A key with the same public half under another title, or with write access, is
     * someone's own and is left as it is.
     *
     * @param key The public key, its type and base64.
     * @param title The title the host's key was added under.
     * @return Whether it was removed: {@code false} when the repository holds it no longer.
     * @throws OrganizationQuestions.Refused {@code not-allowed} when the forge refuses the token or
     *     holds the key otherwise than as this host's; {@code cannot-say} when it cannot be reached
     *     or does not say.
     */
    boolean removeHosts(String key, String title);

    /**
     * Returns the repository's latest commit: a word for the person, no state.
     *
     * @return Its id, or {@code null} when none could be read; a commit the forge will not name is
     *     no failure of changing a read key.
     */
    @Nullable String revision();
}
