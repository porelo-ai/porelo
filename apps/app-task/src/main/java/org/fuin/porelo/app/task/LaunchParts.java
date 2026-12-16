package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.ProjectSource;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;

/**
 * The ports the start's request check and project read need.
 *
 * @param missingInit What a machine not set up for tasks lacks, empty when it is set up.
 * @param givenFilter The message filter that screens given files.
 * @param projectFiles Reads a project file; refuses with a project exception.
 * @param organization Resolves a project name to the organization's judged file or none.
 * @param taskLookup Finds the task a container name belongs to, by container name and project.
 * @param newTaskRefusal Why a task name cannot name a container of a project, or empty.
 * @param features The machine's feature locks, held for the start's check alone.
 * @param hostForge Whether this machine is a host whose tasks hold a forge token of its forge.
 */
record LaunchParts(
        Supplier<Optional<String>> missingInit,
        Supplier<GivenScreen.Filter> givenFilter,
        Function<Path, Project> projectFiles,
        Function<String, ProjectSource.Found> organization,
        BiFunction<String, String, TaskIdentities.Result> taskLookup,
        BiFunction<String, String, Optional<String>> newTaskRefusal,
        FeatureLocks features,
        BooleanSupplier hostForge) {

    /** Refuses a missing port. */
    LaunchParts {
        Objects.requireNonNull(features, "features");
        Objects.requireNonNull(hostForge, "hostForge");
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
        return of(
                context,
                () -> GivenScreen.installed(context),
                () -> new org.fuin.porelo.app.messaging.HostPerson(context).present());
    }

    /**
     * Returns a machine's ports, with whether it is a host answered by the launch that asks.
     *
     * @param context The machine.
     * @param givenFilter The filter, asked only for a start that screens given files.
     * @param hostForge Whether this machine is a host; throws the host's refusal when that cannot
     *     be read.
     * @return The ports.
     */
    static LaunchParts of(
            final PoreloContext context,
            final Supplier<GivenScreen.Filter> givenFilter,
            final BooleanSupplier hostForge) {
        final TaskIdentities identities = new TaskIdentities(context);
        return new LaunchParts(
                () -> TaskInit.missing(context),
                givenFilter,
                ProjectReader::read,
                name -> ProjectSource.resolve(context, name),
                identities::lookup,
                identities::newTaskRefusal,
                FeatureLocks.system(),
                hostForge);
    }
}
