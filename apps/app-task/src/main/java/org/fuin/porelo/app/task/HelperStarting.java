package org.fuin.porelo.app.task;

import java.io.IOException;
import java.util.List;
import org.fuin.porelo.agent.api.ContainerFile;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * Places the tool settings and the agent's files, and starts every helper the task needs: its
 * relays, its builds watch, its gate, its MCP endpoint and its clearance watcher.
 *
 * <p>A helper that did not come up says why where it failed, and the start then ends as one whose
 * set-up failed: the end is said and what was made is cleaned up before the step answers. Each
 * helper process it starts is handed to the launch's clean-up by the port that starts it.
 */
final class HelperStarting implements LaunchStep<HelpersToStart, HelpersStarted> {

    /** What the step takes from the launch. */
    interface Ports {

        /**
         * Places the tool settings the project's build tools need.
         *
         * @param files The files.
         * @param notices Where progress and problems are said.
         * @return {@code false} when they could not be placed.
         */
        boolean placeToolSettings(List<ContainerFile> files, StartNotices notices);

        /**
         * Places the agent's files that do not wait for the workspace.
         *
         * @param notices Where progress and problems are said.
         * @return The files that wait for the workspace, or {@code null} when the task must not
         *     start.
         */
        @Nullable List<ContainerFile> placeAgentFiles(StartNotices notices);

        /** Says the helpers are started now. */
        void started();

        /**
         * Starts the relay of a task's credentials.
         *
         * @param plumbing The credential plumbing.
         * @param needsRelay Whether the credentials need it.
         * @return Whether it came up.
         */
        boolean startRelay(CredentialWiring.CredentialPlumbing plumbing, boolean needsRelay);

        /**
         * Starts the relay of a task's tool repositories.
         *
         * @param repositories The repository plumbing.
         * @return Whether it came up.
         */
        boolean startRepositoryRelay(CredentialWiring.RepositoryPlumbing repositories);

        /**
         * Returns the builds the host runs for the project.
         *
         * @param project The project.
         * @return The builds, or {@code null} for none.
         * @throws IOException When the host's builds cannot be read.
         */
        @Nullable Builds hostBuilds(Project project) throws IOException;

        /**
         * Starts the builds watch, keeping its process for the clean-up.
         *
         * @param project The project.
         * @param repository The repository.
         * @param hostBuilds The builds the host runs.
         * @return Whether the watch came up.
         */
        boolean startBuilds(Project project, Repository repository, @Nullable Builds hostBuilds);

        /**
         * Writes a certified task's certifiers where a resume finds them, for a task whose gate
         * does not read them.
         *
         * @param issued The certificate the task was issued.
         * @param project The project.
         * @param repository The repository.
         * @throws IOException When they cannot be written.
         */
        void certifiersKept(TaskCertification.Issued issued, Project project, Repository repository)
                throws IOException;

        /**
         * Starts the task's gate.
         *
         * @param workspace The workspace behind it.
         * @param issued The certificate the task was issued, or {@code null}.
         * @param project The project.
         * @param repository The repository.
         * @param hostBuilds The builds the host runs.
         * @param buildsWatched Whether the builds watch came up.
         * @return Whether the gate came up.
         * @throws IOException When the certifiers cannot be written.
         */
        boolean startGate(
                TaskWorkspace workspace,
                TaskCertification.@Nullable Issued issued,
                Project project,
                Repository repository,
                @Nullable Builds hostBuilds,
                boolean buildsWatched)
                throws IOException;

        /**
         * Prepares the workspace the agent works in.
         *
         * @param workspace The workspace.
         * @return Whether it was prepared.
         */
        boolean prepareWorkspace(TaskWorkspace workspace);

        /**
         * Starts the task's MCP endpoint and records it as a helper.
         *
         * @param mcp The endpoint.
         * @param notices Where its line is said.
         */
        void startMcp(McpWiring.Endpoint mcp, StartNotices notices);

        /**
         * Places the agent's files in the workspace.
         *
         * @param inWorkspace What {@link #placeAgentFiles} left for it.
         * @param notices Where progress and problems are said.
         * @return {@code false} when the task must not start.
         */
        boolean placeWorkspaceFiles(List<ContainerFile> inWorkspace, StartNotices notices);

        /**
         * Starts the watcher that asks about blocked connections.
         *
         * @param project The project.
         * @return Whether it came up.
         */
        boolean startClearance(Project project);

        /**
         * Says the start ended as one whose set-up failed and cleans up what it made.
         *
         * @return How it ended.
         */
        StartResult setupFailed();
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch.
     */
    HelperStarting(final Ports ports) {
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<HelpersStarted> run(final HelpersToStart input, final StartNotices notices)
            throws IOException {
        final Project project = input.project();
        final Repository repository = input.repository();
        final TaskWorkspace workspace = input.workspace();
        final TaskCertification.Issued issued = input.issued();
        final CredentialWiring.CredentialPlumbing plumbing = input.plumbing();
        final CredentialWiring.RepositoryPlumbing repositories = input.repositories();
        final McpWiring.Endpoint mcp = input.mcp();
        // Beside the agent's files, and only in a container made now: one that comes back keeps
        // what it holds.
        if (!ports.placeToolSettings(input.toolFiles(), notices)) {
            return failed();
        }
        // Before anything else is started for it: a setup that fails then leaves no relay or gate
        // behind, only the container and its broker, which stopping it ends.
        final List<ContainerFile> inWorkspace = ports.placeAgentFiles(notices);
        if (inWorkspace == null) {
            return failed();
        }
        ports.started();
        // A helper that did not come up fails the start: answered with 0, the task ran with no
        // endpoint or no gate, and nothing said so but a line in its log. A socket agent's socket,
        // too, is the relay's, bound inside the task once it runs: a file mounted from the host is
        // one the account could have replaced.
        if (plumbing != null
                && (input.needsRelay() || plumbing.socketInTask())
                && !ports.startRelay(plumbing, input.needsRelay())) {
            return failed();
        }
        if (repositories != null && !ports.startRepositoryRelay(repositories)) {
            return failed();
        }
        // Before the gate, which is told whether it started: a watch that did not left the gate
        // expecting a build report that never came, and the agent waited for it.
        final Builds hostBuilds = ports.hostBuilds(project);
        final boolean buildsWatched = ports.startBuilds(project, repository, hostBuilds);
        if (workspace == null && issued != null) {
            // No gate reads it, but a listing says the task is certified and a renewal finds it.
            ports.certifiersKept(issued, project, repository);
        }
        if (workspace != null) {
            if (!ports.startGate(
                    workspace, issued, project, repository, hostBuilds, buildsWatched)) {
                return failed();
            }
            if (!ports.prepareWorkspace(workspace) && input.startsFromBranch()) {
                return failed();
            }
        }
        if (mcp != null) {
            // Where the gate starts, and as it does; the task counts as started with it only once
            // it said 'ready'.
            ports.startMcp(mcp, notices);
        }
        if (!ports.placeWorkspaceFiles(inWorkspace, notices)) {
            return failed();
        }
        notices.notice(Notice.blank());
        // A watcher that did not come up fails the start as any helper does: only warned about,
        // the task ran with nobody to ask about a blocked connection.
        if (!ports.startClearance(project)) {
            return failed();
        }
        return new StepOutcome.GoOn<>(new HelpersStarted());
    }

    private StepOutcome<HelpersStarted> failed() {
        return new StepOutcome.Ended<>(ports.setupFailed());
    }
}
