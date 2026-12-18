package org.fuin.porelo.build.api;

import org.jspecify.annotations.Nullable;

/**
 * One repository a forge account reaches, as the directory service lists it.
 *
 * @param fullName Its owner and name, as the forge spells them.
 * @param https Its https address.
 * @param ssh Its ssh address; {@code null} where the forge gives none.
 * @param defaultBranch Its default branch; {@code null} where the forge says it is empty.
 * @param isPrivate Whether the forge keeps it private.
 * @param push Whether the token may push to it; {@code null} where the forge did not say.
 */
public record ReachableRepository(
        String fullName,
        String https,
        @Nullable String ssh,
        @Nullable String defaultBranch,
        boolean isPrivate,
        @Nullable Boolean push) {

    /**
     * Refuses a repository without a full name or an https address.
     *
     * @param fullName The full name.
     * @param https The https address.
     * @param ssh The ssh address, or {@code null}.
     * @param defaultBranch The default branch, or {@code null}.
     * @param isPrivate Whether it is private.
     * @param push Whether the token may push, or {@code null}.
     */
    public ReachableRepository {
        Answers.required(fullName, "fullName");
        Answers.required(https, "https");
    }
}
