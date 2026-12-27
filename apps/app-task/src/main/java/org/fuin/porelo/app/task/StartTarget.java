package org.fuin.porelo.app.task;

import java.nio.file.Path;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.OnlineStart;
import org.fuin.porelo.app.model.WorkTarget;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/** Says before a start where its approved work would go, as the start itself settles it. */
public final class StartTarget {

    private StartTarget() {}

    /**
     * Returns where the approved work of a start would go.
     *
     * @param context The machine.
     * @param request The start's choices.
     * @return The target, or {@code null} for a start that hands no work on, or whose project or
     *     repository is not settled.
     */
    public static @Nullable WorkTarget of(
            final PoreloContext context, final StartCheckRequest request) {
        final Path file = request.projectFile();
        if (file == null
                || !request.needsRepository()
                || request.readOnly()
                || request.allRepositories()) {
            return null;
        }
        if (request.checkout() != null) {
            return new WorkTarget(WorkTarget.Kind.SOURCES, "", "");
        }
        final String named = request.repository();
        if (named == null || named.isBlank()) {
            return null;
        }
        if (request.online()) {
            try {
                return OnlineStart.of(context, context.projectReader().read(file).name(), named)
                        .asked(
                                (viewed, name) ->
                                        of(
                                                viewed,
                                                request.toBuilder()
                                                        .repository(name)
                                                        .online(false)
                                                        .build()));
            } catch (final ProjectException ex) {
                return null;
            }
        }
        final Project project;
        final Repository repository;
        final String task;
        try {
            project = context.projectReader().read(file);
            repository = GateSupport.repository(project, named);
            final String given = request.taskName();
            task =
                    given == null || given.isBlank()
                            ? TaskNames.fromRepository(context, project.name(), repository.name())
                            : new TaskIdentities(context).taskOf(given, project.name());
        } catch (final ProjectException ex) {
            return null;
        }
        final WorkTarget target;
        if (new TaskIdentities(context).lookup(task, project.name())
                instanceof TaskIdentities.Found found) {
            // A task that is there keeps the target its own start settled, on the entry it chose.
            final WorkTarget kept =
                    DefaultProject.is(project.name())
                            ? WorkTarget.recorded(context, found.identity().container())
                            : null;
            target = kept != null ? kept : WorkTarget.ofWaiting(context, project, repository, task);
        } else {
            target = WorkTarget.ofEntry(context, project, repository, "");
        }
        return target == null
                        || target.kind() == WorkTarget.Kind.SOURCES
                        || !target.branch().isEmpty()
                ? target
                : new WorkTarget(
                        target.kind(),
                        target.address(),
                        branch(context, project, repository, task, request),
                        target.securityClass());
    }

    /** The branch the start would settle, or "" when it would be refused or a forge says it. */
    private static String branch(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String task,
            final StartCheckRequest request) {
        if (request.goesOnIn() != null) {
            return "";
        }
        try {
            final String settled =
                    TaskBranch.settle(
                                    context,
                                    project,
                                    repository,
                                    task,
                                    project.parameters().resolve(request.parameters()),
                                    request.branch(),
                                    request.from(),
                                    request.fromLanded() != null)
                            .name();
            return settled == null ? "" : settled;
        } catch (final ProjectException ex) {
            return "";
        }
    }
}
