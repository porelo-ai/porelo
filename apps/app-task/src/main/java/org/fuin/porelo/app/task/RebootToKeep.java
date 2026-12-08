package org.fuin.porelo.app.task;

import org.jspecify.annotations.Nullable;

/**
 * What keeping a task for a reboot reads.
 *
 * @param mcpToken The key of the task's MCP endpoint, or {@code null} for a task without one.
 */
record RebootToKeep(@Nullable String mcpToken) {}
