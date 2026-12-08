package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.TaskIdentities;
import org.fuin.porelo.app.model.ProjectSource;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectReader;

/**
 * The ports the start's request check and project read need.
 *
 * @param missingInit What a machine not set up for tasks lacks, empty when it is set up.
 * @param givenFilter The message filter that screens given files.
 * @param projectFiles Reads a project file; refuses with a project exception.
 * @param organization Resolves a project name to the organization's judged file or none.
 * @param taskLookup Finds the task a container name belongs to, by container name and project.
 * @param newTaskRefusal Why a task name cannot name a container of a project, or empty.
 */
record LaunchParts(
        Supplier<Optional<String>> missingInit,
        Supplier<GivenScreen.Filter> givenFilter,
        Function<Path, Project> projectFiles,
        Function<String, ProjectSource.Found> organization,
        BiFunction<String, String, TaskIdentities.Result> taskLookup,
        BiFunction<String, String, Optional<String>> newTaskRefusal) {

    /** Refuses a missing port. */
    LaunchParts {
        Objects.requireNonNull(missingInit, "missingInit");
        Objects.requireNonNull(givenFilter, "givenFilter");
        Objects.requireNonNull(projectFiles, "projectFiles");
        Objects.requireNonNull(organization, "organization");
        Objects.requireNonNull(taskLookup, "taskLookup");
        Objects.requireNonNull(newTaskRefusal, "newTaskRefusal");
    }

    /**
     * Returns a machine's ports.
     *
     * @param context The machine.
     * @return The ports.
     */
    static LaunchParts of(final PoreloContext context) {
        return of(context, () -> GivenScreen.installed(context));
    }

    /**
     * Returns a machine's ports, screening given files by another filter.
     *
     * @param context The machine.
     * @param givenFilter The filter, asked only for a start that screens given files.
     * @return The ports.
     */
    static LaunchParts of(
            final PoreloContext context, final Supplier<GivenScreen.Filter> givenFilter) {
        final TaskIdentities identities = new TaskIdentities(context);
        return new LaunchParts(
                () -> TaskInit.missing(context),
                givenFilter,
                ProjectReader::read,
                name -> ProjectSource.resolve(context, name),
                identities::lookup,
                identities::newTaskRefusal);
    }
}
