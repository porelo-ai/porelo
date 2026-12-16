package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.OptionalInt;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.file.ProjectReader;

/**
 * The run length of a person's start: its own value wins, and the project file's {@code
 * mcp.minutes} is only the default where the start gives none.
 */
public final class StartMinutes {

    private StartMinutes() {}

    /**
     * Returns the run length a start that gives none takes.
     *
     * @param projectFile The project's file.
     * @return {@code mcp.minutes} where the file names it itself, otherwise {@link
     *     TaskLaunch#DEFAULT_MINUTES}; a file that cannot be read names none.
     */
    public static int defaultFor(final Path projectFile) {
        final OptionalInt named;
        try {
            named = ProjectReader.namedMinutes(projectFile);
        } catch (ProjectException ex) {
            return TaskLaunch.DEFAULT_MINUTES;
        }
        return named.orElse(TaskLaunch.DEFAULT_MINUTES);
    }
}
