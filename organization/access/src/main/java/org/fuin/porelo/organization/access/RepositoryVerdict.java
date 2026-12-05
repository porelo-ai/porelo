package org.fuin.porelo.organization.access;

import org.jspecify.annotations.Nullable;

/**
 * What the signatures and history of a file in a repository prove.
 *
 * @param state {@link #TAKEN}, {@link #UNSIGNED}, {@link #ABSENT} or {@link #REWRITTEN}.
 * @param commit The commit taken or refused, or {@code null} for absent or rewritten history.
 * @param signer The refused signer's fingerprint, or "" when there is no verified signature or no
 *     refusal of a signature.
 */
public record RepositoryVerdict(String state, @Nullable String commit, String signer) {

    /** A verdict's state. */
    public static final String TAKEN = "taken";

    /** A verdict's state. */
    public static final String UNSIGNED = "unsigned";

    /** A verdict's state. */
    public static final String ABSENT = "absent";

    /** A verdict's state. */
    public static final String REWRITTEN = "rewritten";
}
