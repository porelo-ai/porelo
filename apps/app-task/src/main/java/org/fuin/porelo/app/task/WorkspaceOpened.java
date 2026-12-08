package org.fuin.porelo.app.task;

import org.fuin.porelo.app.model.TaskBase;
import org.jspecify.annotations.Nullable;

/**
 * What opening a start's workspace came to.
 *
 * @param workspace The workspace behind the task's gate, or {@code null} for a task without one.
 * @param startingBranch The branch the task starts from, or {@code null} for none settled.
 */
record WorkspaceOpened(@Nullable TaskWorkspace workspace, @Nullable TaskBase startingBranch) {}
