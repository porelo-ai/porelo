package org.fuin.porelo.core.project.file;

import org.jspecify.annotations.Nullable;

/**
 * One entry under {@code repositories}: a repository the project's work happens in.
 *
 * <p>It names no image, egress or limits: the image is the repository's own file's, and what a task
 * may reach or consume is the project's alone.
 *
 * @param upstream Where approved work goes: its {@code central}, or in a file not yet renamed its
 *     {@code upstream}.
 * @param central The repository at its central forge ({@code central}), where a host takes it from;
 *     an {@code upstream} not yet renamed names none, so that a host places it as before.
 * @param review {@code required} or {@code optional} ({@code review}).
 * @param description For people ({@code description}).
 * @param agent The agent it is worked with ({@code agent}).
 * @param nickname The name its agent goes by ({@code nickname}).
 * @param maturity How far others can build on it ({@code maturity}).
 * @param branch How a task's branch at its forge is named ({@code branch}).
 */
public record RepositoryEntry(
        @Nullable String upstream,
        @Nullable String central,
        @Nullable String review,
        @Nullable String description,
        @Nullable String agent,
        @Nullable String nickname,
        @Nullable String maturity,
        @Nullable BranchScheme branch) {}
