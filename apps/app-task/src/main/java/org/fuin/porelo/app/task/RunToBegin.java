package org.fuin.porelo.app.task;

import java.nio.file.Path;
import org.fuin.porelo.app.model.RunPlace;
import org.jspecify.annotations.Nullable;

/**
 * What beginning a task's run at its place reads.
 *
 * @param place The place the run begins at, or {@code null} for a task with none.
 * @param commit The commit the start named, or {@code null} when it named none.
 * @param state The task's state directory, where its run records the head it pinned.
 */
record RunToBegin(@Nullable RunPlace place, @Nullable String commit, Path state) {}
