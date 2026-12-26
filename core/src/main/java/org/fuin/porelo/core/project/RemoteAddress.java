package org.fuin.porelo.core.project;

import org.jspecify.annotations.Nullable;

/**
 * The address of a repository's remote, as git answers it and as the settings hold it before git
 * expands it by an {@code insteadOf}, which can make a password a path's part.
 *
 * @param address As git answers it, or "" for none.
 * @param configured As the settings hold it, or "" for none.
 */
public record RemoteAddress(String address, String configured) {

    /** Never the addresses, which can hold a password. */
    @Override
    public String toString() {
        return "RemoteAddress";
    }

    /**
     * Returns the address as it may be kept, shown and named by.
     *
     * @return It without its credential, "" for none; {@code null} when a password in either form
     *     cannot be told apart from the rest.
     */
    public @Nullable String plain() {
        final String set = AddressCredential.without(configured);
        final String answered = AddressCredential.without(address);
        if (set == null || answered == null) {
            return null;
        }
        return passwordLeftByExpanding() ? set : answered;
    }

    /** Whether git's expansion ended inside the user part and left the rest of it standing. */
    private boolean passwordLeftByExpanding() {
        return AddressCredential.of(configured) == AddressCredential.SEPARABLE
                && address.endsWith(configured.substring(configured.lastIndexOf('@')));
    }
}
