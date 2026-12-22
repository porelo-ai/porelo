package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.app.organization.ProjectHosts;
import org.fuin.porelo.contracts.daemon.common.Project;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsAnswer;

/** Builds the row of each project this machine knows, as every call that lists them answers it. */
final class ProjectRows {

    private ProjectRows() {}

    /**
     * Answers the call {@code Projects} of the TaskControl contract.
     *
     * @param context The machine.
     * @return Every project's row.
     */
    static ProjectsAnswer projects(final PoreloContext context) {
        return new ProjectsAnswer(rows(context));
    }

    /** Every project's row, the placements read once for them all. */
    static List<Project> rows(final PoreloContext context) {
        final ProjectHosts hosts = ProjectHosts.read(context);
        return new ProjectInventory(ProjectInventory.Parts.of(context))
                .projects().stream().map(summary -> row(context, summary, hosts)).toList();
    }

    /**
     * Returns a project's row. Its file's path is the one thing a client cannot work out: over a
     * forwarded socket there is no filesystem on this side to look in.
     *
     * @param context The machine.
     * @param summary The project.
     * @param hosts Which host carries which project.
     * @return The row; the host is left out where this machine cannot say, never "" for unknown.
     */
    static Project row(
            final PoreloContext context, final ProjectSummary summary, final ProjectHosts hosts) {
        return Project.read(summary.asMap(context.projectReader())).orThrow().toBuilder()
                .host(hosts.of(summary.name()))
                .build();
    }
}
