package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.shield.EgressSetException;

/** Settles what the project lets the task reach, each with where it came from. */
final class ProjectEgressSettling implements LaunchStep<RepositorySettled, EgressSettled> {

    /** What the step takes from the launch. */
    interface Ports {

        /**
         * Resolves what the project lets the task reach, with where each came from.
         *
         * @param project The project.
         * @return Where each comes from, by name.
         * @throws EgressSetException When a set the project names does not exist.
         */
        Map<String, String> projectEgress(Project project);
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch.
     */
    ProjectEgressSettling(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<EgressSettled> run(
            final RepositorySettled input, final StartNotices notices) {
        // Resolved here rather than at the point of use: a set name that does not exist is a
        // mistake in the project file, and the place to report one of those is beside the other
        // project-file errors - before an image is built, and where --dry-run can still see it.
        try {
            return new StepOutcome.GoOn<>(new EgressSettled(ports.projectEgress(input.project())));
        } catch (EgressSetException ex) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(
                            StartRefusal.PROJECT_REFUSED,
                            List.of(String.valueOf(ex.getMessage())),
                            false));
        }
    }
}
