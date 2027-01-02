package org.fuin.porelo.runtime.container;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * How the agent of a task's session ended, as the session's own script wrote it down inside the
 * container, where the agent could have written it too.
 *
 * @param code Its exit code, 128 and the signal's number for one a signal ended.
 * @param at When it ended, cut to its second where the image's {@code date} knows no fraction, or
 *     {@code null} when that does not read.
 */
public record AgentExit(int code, @Nullable Instant at) {}
