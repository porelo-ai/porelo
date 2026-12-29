package org.fuin.porelo.core.project.file;

import org.jspecify.annotations.Nullable;

/**
 * The {@code view} section: that each task has a virtual screen, which the section alone asks for.
 *
 * @param browser Whether the task's image holds a browser for it ({@code browser}), or {@code null}
 *     when the section does not say, which is {@code false}.
 */
public record View(@Nullable Boolean browser) {}
