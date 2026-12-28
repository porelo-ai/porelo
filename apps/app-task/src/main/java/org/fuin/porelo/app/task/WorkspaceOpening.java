package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.gate.LandedBaseRefused;
import org.jspecify.annotations.Nullable;

/**
 * Opens the task's workspace behind its gate, certifies it can be signed, and settles and reads the
 * branch it starts from.
 *
 * <p>Of what it makes, the base kept for this task alone is taken back when a later step refuses:
 * the repository's mirror it brings up is kept and shared by every task of that repository, and an
 * earlier task's state at the gate is forgotten only to make room for this one.
 */
final class WorkspaceOpening implements LaunchStep<WorkspaceToOpen, WorkspaceOpened> {

    /** What the step takes from the launch. */
    interface Ports {

        /** Says the workspace is opened now; only a gated start has one. */
        void opening();

        /**
         * Says why the task's branch is another task's already.
         *
         * @param project The project.
         * @return Why it is refused, or {@code null}.
         */
        @Nullable String branchHeld(Project project);

        /**
         * Returns the task's branch at the forge.
         *
         * @return The branch, or {@code null} for a task without a gate.
         */
        @Nullable String forgeBranch();

        /**
         * Keeps the branch a start found another task's, for what asks after a refusal.
         *
         * @param taken The task, the branch and why.
         */
        void branchTaken(TaskLaunch.BranchTaken taken);

        /**
         * Opens the workspace and keeps it, with what it found about the task's name and branch.
         *
         * @param project The project.
         * @param gated Whether the task has a gate at all.
         * @return The workspace, or {@code null} when running without a gate or when it did not
         *     open.
         */
        @Nullable TaskWorkspace open(Project project, boolean gated);

        /**
         * Tells whether this host starts a task and needs its agent to certify it: not for a start
         * that drew a key a person certified ahead, which certifies the task itself.
         *
         * @return Whether the host's person is present and the start drew no certified key.
         */
        boolean hostPresent();

        /**
         * Returns who may certify a task of the project.
         *
         * @param project The project.
         * @return The certifiers.
         */
        List<String> certifiers(Project project);

        /**
         * Tells whether the task can be certified by one of the certifiers.
         *
         * @param project The project.
         * @param certifiers Who may certify.
         * @return Whether a certificate can be had.
         */
        boolean canCertify(Project project, List<String> certifiers);

        /**
         * Tells whether the start goes on without a certificate, saying what it must.
         *
         * @param notices Where it says it.
         * @return Whether it goes on.
         */
        boolean startsUncertified(StartNotices notices);

        /**
         * Returns why the last opening refused the start for earlier work of the task's name.
         *
         * @return Why, or {@code null}.
         */
        @Nullable String earlierRefusal();

        /**
         * Asks whether to start under the next free name, keeping a yes for the caller.
         *
         * @param earlier What the refusal says.
         * @return Whether to start again under that name.
         */
        boolean startsInstead(String earlier);

        /**
         * Brings the mirror up to the checkout.
         *
         * @param workspace The workspace.
         * @param checkout The checkout.
         * @param branch The branch.
         * @return What the checkout is ahead of or behind, or empty when nothing.
         */
        String followedCheckout(TaskWorkspace workspace, Path checkout, String branch);

        /**
         * Settles the branch the task starts from, keeping it for what reads it later.
         *
         * @param workspace The workspace.
         * @param project The project.
         * @param base What the person asked to start from, or {@code null}.
         * @return The branch, or {@code null} for none.
         * @throws ProjectException When what was asked cannot be started from.
         * @throws LandedBaseRefused When the landed work asked for cannot be.
         */
        @Nullable TaskBase startingBranch(
                TaskWorkspace workspace, Project project, @Nullable TaskBase base);

        /**
         * Reads the tree the agent gets for secrets, saying what it finds.
         *
         * @param workspace The workspace.
         * @param settled The project.
         * @param repository The repository's name.
         * @param base What the task starts from.
         * @return {@code false} when the start must end here.
         */
        boolean secretsClean(
                TaskWorkspace workspace, Project settled, String repository, TaskBase base);

        /**
         * Checks the repositories the checkout is made of, keeping them for what reads them later.
         *
         * @param workspace The workspace.
         * @param project The project.
         * @param repository The repository.
         * @param base The branch the task starts from.
         * @return What was found.
         */
        SourceStart.Found sources(
                TaskWorkspace workspace, Project project, Repository repository, TaskBase base);
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch.
     */
    WorkspaceOpening(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<WorkspaceOpened> run(
            final WorkspaceToOpen input, final StartNotices notices) {
        final Project project = input.project();
        final Repository repository = input.repository();
        final boolean gated = input.gated();
        if (gated) {
            ports.opening();
            final String branchHeld = ports.branchHeld(project);
            if (branchHeld != null) {
                ports.branchTaken(
                        new TaskLaunch.BranchTaken(
                                input.request().task(),
                                java.util.Objects.requireNonNull(ports.forgeBranch()),
                                branchHeld));
                return refused(StartRefusal.BRANCH_TAKEN, branchHeld);
            }
        }
        final TaskWorkspace workspace = ports.open(project, gated);
        // Refused here, as the start would refuse it after its broker holds the credential: only
        // an actual workspace needs a certificate, and it is known from this line on.
        if (workspace != null && ports.hostPresent()) {
            final List<String> certifiers = ports.certifiers(project);
            if (!ports.canCertify(project, certifiers) && !ports.startsUncertified(notices)) {
                throw new TaskCertification.Refused(
                        TaskCertifying.noCertificate(
                                project.name(),
                                input.request().task(),
                                System.getProperty("user.name", ""),
                                certifiers,
                                repository.name()));
            }
        }
        final String earlier = ports.earlierRefusal();
        if (earlier != null && ports.startsInstead(earlier)) {
            return new StepOutcome.Ended<>(new StartResult.Ended(TaskLaunch.RETRY));
        }
        if (earlier != null) {
            return refused(StartRefusal.EARLIER_WORK, earlier);
        }
        if (workspace == null && gated && input.request().goesOnIn() != null) {
            // In every mode: without its gate it would not work on the pull request it names.
            return refused(
                    StartRefusal.GATE_NOT_OPEN,
                    "the gate did not open, so the task cannot go on in the pull request: fix what"
                            + " is said above");
        }
        if (workspace == null && gated && input.request().online()) {
            // Without its gate nothing passes its work on, as beside --no-gate.
            return refused(
                    StartRefusal.GATE_NOT_OPEN,
                    "the gate did not open, so nothing would pass the online task's work on: fix"
                            + " what is said above");
        }
        final ProjectException previewRefusal = input.previewRefusal();
        if (workspace == null && previewRefusal != null) {
            return refused(
                    StartRefusal.SETTINGS_REFUSED,
                    String.valueOf(previewRefusal.getMessage()),
                    TaskImageNaming.MIRROR_IMAGE_AGE_DETAIL);
        }
        TaskBase startingBranch = null;
        if (workspace != null) {
            // A project with no upstream: its mirror was cloned from the checkout once and the
            // refresh follows nothing, so a start from the checkout brings it up here, before the
            // branch is settled and scanned.
            final TaskBase fromCheckout = input.request().base();
            final Path checkout = fromCheckout == null ? null : fromCheckout.checkout();
            if (fromCheckout != null
                    && checkout != null
                    && "CHECKOUT".equals(fromCheckout.source())
                    && !fromCheckout.kept()) {
                final String behind =
                        ports.followedCheckout(workspace, checkout, fromCheckout.branch());
                if (!behind.isEmpty()) {
                    TaskLaunch.warn(notices, StartLines.PREFIX + behind);
                }
            }
            try {
                startingBranch = ports.startingBranch(workspace, project, input.request().base());
                if (startingBranch != null) {
                    LaunchStep.say(
                            notices,
                            "starts from    "
                                    + startingBranch.branch()
                                    + " ("
                                    + startingBranch.phrase()
                                    + ")");
                }
            } catch (LandedBaseRefused ex) {
                return refused(
                        ex.moved() ? StartRefusal.LANDED_MOVED : StartRefusal.WRONG_USE,
                        String.valueOf(ex.getMessage()));
            } catch (GateException.PullRequestMoved ex) {
                return refused(StartRefusal.PULL_REQUEST_MOVED, String.valueOf(ex.getMessage()));
            } catch (GateException ex) {
                if (input.request().goesOnIn() == null) {
                    throw ex;
                }
                return refused(StartRefusal.GATE_NOT_OPEN, String.valueOf(ex.getMessage()));
            } catch (ProjectException ex) {
                return refused(StartRefusal.WRONG_USE, String.valueOf(ex.getMessage()));
            }
            if (startingBranch != null) {
                final SourceStart.Found found =
                        ports.sources(workspace, project, repository, startingBranch);
                found.warnings()
                        .forEach(line -> TaskLaunch.warn(notices, StartLines.PREFIX + line));
                if (!SourceChecks.ready(found.checks())) {
                    return refused(
                            StartRefusal.SOURCES_REFUSED, SourceLines.refused(found.checks()));
                }
                SourceLines.ready(found.checks()).forEach(line -> LaunchStep.say(notices, line));
                SourceLines.unchecked(found.checks())
                        .forEach(line -> TaskLaunch.warn(notices, StartLines.PREFIX + line));
            }
            // The tree the agent gets, read here before it can: a resume does not come this way,
            // its tree is in the agent's hands already. The check says what it found.
            if (startingBranch != null
                    && !ports.secretsClean(
                            workspace, input.settled(), repository.name(), startingBranch)) {
                return new StepOutcome.Refused<>(
                        new StartResult.Refused(StartRefusal.SECRETS_FOUND, List.of(), false));
            }
        }
        return new StepOutcome.GoOn<>(new WorkspaceOpened(workspace, startingBranch));
    }

    private static StepOutcome<WorkspaceOpened> refused(
            final StartRefusal reason, final String... detail) {
        return new StepOutcome.Refused<>(new StartResult.Refused(reason, List.of(detail), true));
    }
}
