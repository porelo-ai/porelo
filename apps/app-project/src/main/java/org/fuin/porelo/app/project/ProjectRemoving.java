package org.fuin.porelo.app.project;

import java.io.IOException;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.LeftDeployKeys;

/** Removes a local project and then forgets its captured deploy-key records. */
public final class ProjectRemoving {
    /** The local project and the operator's preview and force choices. */
    public record Request(String name, boolean dryRun, boolean force) {}

    /** The removal and the deploy keys to remove at their forge. */
    public record Result(ProjectDeletion.Result deletion, List<LeftDeployKeys.Key> keys) {
        /** Takes an immutable copy of the forgotten keys. */
        public Result {
            keys = List.copyOf(keys);
        }
    }

    /** Built-in and organization projects cannot be removed locally. */
    public static final class NotAllowed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private NotAllowed(String message) {
            super(message);
        }
    }

    /** Whether a project is an organization's, read from the files that say so. */
    @FunctionalInterface
    interface Organizations {

        /**
         * Returns whether the organization holds the project.
         *
         * @param name The project.
         * @return Whether it is the organization's.
         * @throws IOException When a file that is there does not read.
         */
        boolean holds(String name) throws IOException;
    }

    private final Organizations organization;
    private final Function<String, Supplier<List<LeftDeployKeys.Key>>> prepareKeys;
    private final Function<Request, ProjectDeletion.Result> delete;

    /** Uses the machine's project ownership, removal and deploy-key records. */
    public ProjectRemoving(PoreloContext context) {
        this(
                name -> OrganizationProjects.of(context).organizations(name),
                name -> {
                    try {
                        final var project = GateSupport.byName(context, name);
                        return () -> LeftDeployKeys.forget(context, project);
                    } catch (RuntimeException ex) {
                        // A project whose file cannot be read has no keys this machine can name.
                        return List::of;
                    }
                },
                request ->
                        new ProjectDeletion(context)
                                .delete(request.name(), request.dryRun(), request.force()));
    }

    ProjectRemoving(
            Organizations organization,
            Function<String, Supplier<List<LeftDeployKeys.Key>>> prepareKeys,
            Function<Request, ProjectDeletion.Result> delete) {
        this.organization = organization;
        this.prepareKeys = prepareKeys;
        this.delete = delete;
    }

    /**
     * Refuses protected projects and forgets keys only after a completed deletion.
     *
     * @param request The removal.
     * @return What was removed, and the keys to remove at their forge.
     * @throws IOException When the organization's files do not read.
     */
    public Result remove(Request request) throws IOException {
        if (DefaultProject.is(request.name()) || organization.holds(request.name())) {
            throw new NotAllowed(
                    DefaultProject.is(request.name())
                            ? "'" + request.name() + "' is always there and is never removed"
                            : request.name() + " is the organization's, and goes with it");
        }
        final Supplier<List<LeftDeployKeys.Key>> keys = prepareKeys.apply(request.name());
        final ProjectDeletion.Result deleted = delete.apply(request);
        return new Result(
                deleted,
                deleted.outcome() == ProjectDeletion.Outcome.DELETED ? keys.get() : List.of());
    }
}
