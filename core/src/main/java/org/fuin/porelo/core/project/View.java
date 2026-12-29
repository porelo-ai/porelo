package org.fuin.porelo.core.project;

/**
 * A view of its tasks a project asks for: each task has a virtual screen, which only the person's
 * own account reaches.
 *
 * @param browser Whether the task's image holds a browser for that screen.
 */
public record View(boolean browser) {}
