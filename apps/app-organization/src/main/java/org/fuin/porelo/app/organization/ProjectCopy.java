package org.fuin.porelo.app.organization;

import org.jspecify.annotations.Nullable;

/** The copy of a project's file that Porelo judges by on this machine. */
@FunctionalInterface
public interface ProjectCopy {

    /**
     * Takes the project's file anew, judged as at a start; a project never placed here stays so.
     *
     * @param project The project's name.
     * @return Why it was not taken, with the revision that goes on counting, or {@code null}.
     */
    @Nullable String take(String project);
}
