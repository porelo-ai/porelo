package org.fuin.porelo.app.project;

import org.jspecify.annotations.Nullable;

/**
 * A repository the person's credential reaches, judged fit to be shown and to start from.
 *
 * @param instance The instance's address.
 * @param adapter The adapter that read it.
 * @param fullName Owner and name.
 * @param https Its https address.
 * @param ssh Its ssh address, or {@code null} where the forge gives none.
 * @param defaultBranch Its default branch, or {@code null} where the forge says it is empty.
 * @param isPrivate Whether it is private.
 * @param push Whether the credential may push there, or {@code null} where the forge did not say.
 */
public record ForgeRepository(
        String instance,
        String adapter,
        String fullName,
        String https,
        @Nullable String ssh,
        @Nullable String defaultBranch,
        boolean isPrivate,
        @Nullable Boolean push) {}
