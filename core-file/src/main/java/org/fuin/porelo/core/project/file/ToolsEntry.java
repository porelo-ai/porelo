package org.fuin.porelo.core.project.file;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One service under {@code tools}, as it is written: what of it the project's tasks may be granted.
 *
 * @param tools The tools by their exact names.
 * @param patterns Regular expressions for tools, each for the whole name.
 * @param access The class of tools released whatever their name, {@code read} or {@code write}.
 * @param resources The resources.
 * @param prompts The prompts.
 * @param sampling Whether the service may ask a task's model.
 */
public record ToolsEntry(
        @Nullable List<String> tools,
        @Nullable List<String> patterns,
        @Nullable String access,
        @Nullable Names resources,
        @Nullable Names prompts,
        @Nullable Boolean sampling) {

    /** Copies the lists. */
    public ToolsEntry {
        tools = tools == null ? null : List.copyOf(tools);
        patterns = patterns == null ? null : List.copyOf(patterns);
    }

    /**
     * The resources or the prompts of a service.
     *
     * @param names The exact names.
     * @param patterns Regular expressions, each for the whole name.
     */
    public record Names(@Nullable List<String> names, @Nullable List<String> patterns) {

        /** Copies the lists. */
        public Names {
            names = names == null ? null : List.copyOf(names);
            patterns = patterns == null ? null : List.copyOf(patterns);
        }
    }
}
