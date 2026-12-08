package org.fuin.porelo.app.task;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * Settles the values the task is started with, its subagents and its forge branch, each said as the
 * start goes on.
 *
 * <p>Nothing outside memory is written, so nothing is undone when a later step refuses.
 */
final class ValuesAndBranchSettling implements LaunchStep<RepositorySettled, ValuesSettled> {

    /** What the step takes from the launch. */
    interface Ports {

        /**
         * Keeps the values the task is started with, which the trailers and the branch are settled
         * from.
         *
         * @param values The values.
         */
        void values(Map<String, Parameters.Given> values);

        /**
         * Fills the trailers the project asks of every commit from the kept values.
         *
         * @param project The project.
         * @param repository The repository the task works on.
         * @return The accepted values by trailer name; none for a task without a gate.
         * @throws ProjectException Naming a trailer whose filled value is no trailer value.
         */
        Map<String, List<String>> trailers(Project project, Repository repository);

        /**
         * Settles how many subagents the task's agent may run, saying it.
         *
         * @param project The project.
         * @param notices Where the number is said and a refusal is printed.
         * @return {@code false} when refused, which is printed.
         */
        boolean subagentsSettled(Project project, StartNotices notices);

        /**
         * Makes the task's branch from the option or the repository's scheme.
         *
         * @param project The project.
         * @param repository The repository the task works on.
         * @return Why it is refused, or {@code null} once the branch is kept.
         */
        @Nullable String branchRefusal(Project project, Repository repository);

        /**
         * Returns the branch made.
         *
         * @return The branch, or {@code null} for none.
         */
        @Nullable String forgeBranch();
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch.
     */
    ValuesAndBranchSettling(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<ValuesSettled> run(
            final RepositorySettled input, final StartNotices notices) {
        final Project project = input.project();
        final Repository repository = input.repository();
        final LaunchRequest request = input.request();
        final Map<String, Parameters.Given> values;
        final Map<String, List<String>> trailers;
        // Settled before anything exists, as the daemon's CanStart settles them: a value nothing
        // allows must never reach a task, and a start that names the wrong one hears it now.
        try {
            values = project.parameters().resolve(request.parameters());
            ports.values(values);
            trailers = ports.trailers(project, repository);
        } catch (ProjectException ex) {
            return refused(String.valueOf(ex.getMessage()));
        }
        values.forEach(
                (name, given) ->
                        say(
                                notices,
                                "value          "
                                        + name
                                        + "="
                                        + String.join(",", given.values())
                                        + " ("
                                        + given.origin()
                                        + ")"));
        if (!ports.subagentsSettled(project, notices)) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(StartRefusal.WRONG_USE, List.of(), false));
        }
        if (!request.noGate() && !request.reads()) {
            // Settled here, before anything exists, and kept with the task: a resume and a later
            // change to the project file leave it as it is.
            final String refused = ports.branchRefusal(project, repository);
            if (refused != null) {
                return refused(refused);
            }
            say(
                    notices,
                    "branch         "
                            + ports.forgeBranch()
                            + (request.branch() == null ? "" : " (named with --branch)"));
        } else {
            final String refused = StartCheck.hostServicesWithoutAGate(project);
            if (refused != null) {
                return refused(
                        (request.allRepositories()
                                        ? "--all-repositories"
                                        : request.readOnly() ? "--read-only" : "--no-gate")
                                + ": "
                                + refused
                                + (request.allRepositories()
                                        ? "; a task that reads them all has none"
                                        : request.readOnly()
                                                ? "; a task that reads its repository has none"
                                                : "; start it with its gate"));
            }
        }
        notices.flush();
        return new StepOutcome.GoOn<>(new ValuesSettled(values, trailers, ports.forgeBranch()));
    }

    private static StepOutcome<ValuesSettled> refused(final String line) {
        return new StepOutcome.Refused<>(
                new StartResult.Refused(StartRefusal.WRONG_USE, List.of(line), true));
    }

    private static void say(final StartNotices notices, final String line) {
        notices.notice(Notice.said(line));
        notices.flush();
    }
}
