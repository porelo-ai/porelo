package org.fuin.porelo.app.task;

import org.jspecify.annotations.Nullable;

/**
 * Work another task of the project landed in the same repository, for a new task to start on.
 *
 * @param task The task whose landed work it is.
 * @param branch The branch it landed on, or {@code null} when it landed on one.
 * @param commit The full commit expected there, or {@code null} for whatever is there.
 */
public record LandedBase(String task, @Nullable String branch, @Nullable String commit) {}
