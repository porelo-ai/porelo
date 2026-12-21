package org.fuin.porelo.build.api;

/** A token withheld, with the words and exit code the caller reports. */
public final class LendingRefused extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int exitCode;

    /**
     * Constructor.
     *
     * @param message Why the token is withheld, without the token itself.
     * @param exitCode 77 for an address refused, 75 during removal, or 69 when the hold cannot be
     *     checked.
     */
    public LendingRefused(final String message, final int exitCode) {
        super(message);
        if (exitCode != 77 && exitCode != 75 && exitCode != 69) {
            throw new IllegalArgumentException("a lending refusal's exit code is 77, 75 or 69");
        }
        this.exitCode = exitCode;
    }

    /**
     * Returns the exit code the caller reports.
     *
     * @return The exit code.
     */
    public int exitCode() {
        return exitCode;
    }
}
