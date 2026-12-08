package org.fuin.porelo.app.task;

import org.fuin.porelo.agent.api.InstalledAgent;
import org.jspecify.annotations.Nullable;

/**
 * What enrolling a start's task came to.
 *
 * @param selected The agent the start works with, or {@code null} when it has none.
 */
record Enrolled(@Nullable InstalledAgent selected) {}
