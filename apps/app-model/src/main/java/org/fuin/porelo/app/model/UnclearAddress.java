package org.fuin.porelo.app.model;

import org.fuin.porelo.core.project.ProjectException;

/**
 * An address may hold a password that cannot be told apart from the rest of it, so nothing is kept,
 * shown or named by it. Its message names the git remote to correct and no part of the address.
 */
public final class UnclearAddress extends ProjectException {

    private static final long serialVersionUID = 1L;

    private UnclearAddress(final String message) {
        super(message);
    }

    /**
     * Returns the refusal of a checkout's {@code origin}.
     *
     * @return It.
     */
    public static UnclearAddress ofOrigin() {
        return new UnclearAddress(
                "origin may hold a password that cannot be told apart from the rest of the"
                        + " address; give origin an address without one with 'git remote"
                        + " set-url origin ADDRESS', then run this again");
    }

    /**
     * Returns the refusal of an address a person or a program gave.
     *
     * @return It.
     */
    public static UnclearAddress given() {
        return new UnclearAddress(
                "the repository's address may hold a password that cannot be told apart from the"
                        + " rest of it; correct the git remote it comes from with 'git remote"
                        + " set-url origin ADDRESS' and give the address without a password");
    }

    /**
     * Returns the refusal of a repository {@code default} already keeps with such an address.
     *
     * @param repository Its name in {@code default}.
     * @return It.
     */
    static UnclearAddress kept(final String repository) {
        return new UnclearAddress(
                "'"
                        + DefaultProject.NAME
                        + "' keeps the repository '"
                        + repository
                        + "' with an address that may hold a password that cannot be told apart"
                        + " from the rest of it; take it out with 'porelo project default remove "
                        + repository
                        + "', give origin an address without one with 'git remote set-url origin"
                        + " ADDRESS', then run this again");
    }
}
