package org.fuin.porelo.core.project;

import java.util.Arrays;
import java.util.Optional;

/**
 * Whose kernel a project's tasks run on, the {@code project.runtime} of its file: how its agents
 * are held, not what they consume. A property of the project like its {@link SecurityClass}; no
 * task and no repository chooses it.
 */
public enum TaskRuntime {

    /** The machine's own kernel, under podman's own runtime; what a file that names none gets. */
    STANDARD("standard"),

    /** gVisor's kernel, one for each task; only for a project of class offline. */
    GVISOR("gvisor");

    private final String word;

    TaskRuntime(final String word) {
        this.word = word;
    }

    /**
     * Returns the word the project file uses.
     *
     * @return The word.
     */
    public String word() {
        return word;
    }

    /**
     * Finds the runtime a word names.
     *
     * @param word The word, as the project file writes it.
     * @return The runtime, or empty when the word names none.
     */
    public static Optional<TaskRuntime> of(final String word) {
        return Arrays.stream(values()).filter(each -> each.word.equals(word)).findFirst();
    }
}
