package org.fuin.porelo.runtime.container;

import java.util.List;

/**
 * What a task's terminal shows, read without attaching to it.
 *
 * @param lines Its last lines, the blank screen below them left out.
 * @param live Whether the task has a terminal session to read: {@code false} for work without one,
 *     and then {@code lines} is empty.
 */
public record Screen(List<String> lines, boolean live) {}
