package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.Optional;
import org.fuin.porelo.app.base.TaskIdentities;
import org.fuin.porelo.app.model.DefaultProject;
import org.fuin.porelo.app.model.ProjectSource;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.jspecify.annotations.Nullable;

/** Reads the project file, or the organization's when it judged one, and the task's name. */
final class ProjectReading implements LaunchStep<Requested, ProjectRead> {

    private final LaunchParts parts;

    /**
     * Creates the step.
     *
     * @param parts The ports it reads.
     */
    ProjectReading(final LaunchParts parts) {
        this.parts = parts;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<ProjectRead> run(final Requested input, final StartNotices notices) {
        LaunchRequest request = input.request();
        final Project project;
        Path projectFile = request.projectFile();
        String verifiedAt = "";
        try {
            Project read = parts.projectFiles().apply(projectFile);
            if (DefaultProject.is(read.name())) {
                final String refused = defaultRefuses(request);
                if (refused != null) {
                    return refusal(StartRefusal.PROJECT_REFUSED, refused);
                }
                if ("prompt".equals(request.clearance()) || "allow".equals(request.clearance())) {
                    request = request.toBuilder().clearance("deny").build();
                }
                say(
                        notices,
                        "project        "
                                + DefaultProject.NAME
                                + " - Porelo's settings: guarded, nothing reachable"
                                + " beyond the agent's provider, blocked connections refused");
            }

            // If the organization has a project of that name, the file its start judged wins - and
            // the one in the directory is not consulted at all, not preferred and not merged.
            final ProjectSource.Found found = parts.organization().apply(read.name());
            if (found.outcome() == ProjectSource.Outcome.ORGANIZATION) {
                projectFile = java.util.Objects.requireNonNull(found.file());
                verifiedAt = found.commit();
                read = parts.projectFiles().apply(projectFile);
                say(notices, "source         " + verifiedAt + " (the organization's, judged)");
            }
            project = read;
        } catch (ProjectException ex) {
            // A bad project file is the user's problem to fix, not a defect: report it as one line,
            // not as a stack trace.
            return refusal(StartRefusal.PROJECT_REFUSED, String.valueOf(ex.getMessage()));
        }

        request = adopted(request, project, parts.taskLookup(), notices);
        final Optional<String> badName =
                parts.newTaskRefusal().apply(project.name(), request.task());
        if (badName.isPresent()) {
            // Before the plan, the dry run and anything written. podman refuses such a name only
            // when the container is created, after the image is built and the policy, resolver and
            // sidecar are on disk - and those stayed behind, named for a task that never was.
            return refusal(StartRefusal.WRONG_USE, badName.get());
        }
        return new StepOutcome.GoOn<>(
                new ProjectRead(request, project, projectFile, verifiedAt, request.task()));
    }

    /**
     * Takes the container a task name gives for the task it is of, saying so as a notice.
     *
     * @param request The request.
     * @param project The project.
     * @param lookup Finds the task a container name belongs to.
     * @param notices Where the notice goes.
     * @return The request, naming the task the container is of when it names one.
     */
    static LaunchRequest adopted(
            final LaunchRequest request,
            final Project project,
            final java.util.function.BiFunction<String, String, TaskIdentities.Result> lookup,
            final StartNotices notices) {
        // Only a name that reads as a container name can be another task's: a plain task name is
        // taken as given, and a dry run asks podman nothing for it.
        if (!org.fuin.porelo.runtime.ContainerName.isPorelo(request.task())) {
            return request;
        }
        final TaskIdentities.Result identity = lookup.apply(request.task(), project.name());
        final String task =
                identity instanceof TaskIdentities.Found found
                        ? found.identity().task()
                        : request.task();
        if (task.equals(request.task())) {
            return request;
        }
        say(
                notices,
                "task      '"
                        + request.task()
                        + "' is the container of task '"
                        + task
                        + "'; starting that");
        return request.withTask(task);
    }

    private static StepOutcome<ProjectRead> refusal(final StartRefusal reason, final String line) {
        return new StepOutcome.Refused<>(
                new StartResult.Refused(reason, java.util.List.of(line), false));
    }

    private static void say(final StartNotices notices, final String line) {
        notices.notice(Notice.said(line));
        notices.flush();
    }

    /**
     * Says what a task in {@code default} may not be given.
     *
     * @return Why the start is refused, or {@code null} when it may go ahead.
     */
    private static @Nullable String defaultRefuses(final LaunchRequest request) {
        final String way =
                "; that is what a project repository is for: write its project.yml and follow it";
        if (!request.credentials().isEmpty()) {
            return "a task in '"
                    + DefaultProject.NAME
                    + "' holds no credential beyond its agent's own"
                    + way;
        }
        if (request.upstream() != null) {
            return "a task in '"
                    + DefaultProject.NAME
                    + "' sends its approved work to its repository's origin and"
                    + " nowhere else"
                    + way;
        }
        return null;
    }
}
