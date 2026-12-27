package org.fuin.porelo.daemon;

import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.ApprovalBranch;
import org.fuin.porelo.contracts.daemon.common.WorkPullRequest;
import org.fuin.porelo.contracts.daemon.common.WorkTarget;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/** Says in the contract's words where approved work goes. */
final class WorkTargets {

    private WorkTargets() {}

    /**
     * Returns where a waiting push goes once approved.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param push The push's name.
     * @return The target, or {@code null} when it goes nowhere.
     */
    static @Nullable WorkTarget ofWaiting(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final String push) {
        final org.fuin.porelo.app.model.WorkTarget target =
                org.fuin.porelo.app.model.WorkTarget.ofWaiting(context, project, repository, push);
        if (target == null) {
            return null;
        }
        String branch = "";
        if (target.kind() != org.fuin.porelo.app.model.WorkTarget.Kind.SOURCES) {
            try {
                branch = ApprovalBranch.of(context, project, repository, push, null);
            } catch (final ProjectException ex) {
                // Approve would ask for one, or refuse it.
                branch = "";
            }
        }
        return of(target, branch);
    }

    /**
     * Returns a start's target.
     *
     * @param target The target, or {@code null}.
     * @return It in the contract's words, or {@code null}.
     */
    static @Nullable WorkTarget of(final org.fuin.porelo.app.model.@Nullable WorkTarget target) {
        return target == null ? null : of(target, target.branch());
    }

    private static WorkTarget of(
            final org.fuin.porelo.app.model.WorkTarget target, final String branch) {
        final WorkTarget.Builder answer =
                WorkTarget.builder()
                        .kind(target.kind().name())
                        .address(target.address())
                        .branch(branch);
        final org.fuin.porelo.app.model.WorkTarget.PullRequest at = target.pullRequest();
        if (at != null) {
            answer.pullRequest(
                    WorkPullRequest.builder()
                            .url(at.url())
                            .owner(at.owner())
                            .branch(at.branch())
                            .build());
        }
        return answer.build();
    }
}
