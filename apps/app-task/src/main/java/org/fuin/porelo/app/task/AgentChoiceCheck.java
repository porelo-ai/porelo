package org.fuin.porelo.app.task;

import java.nio.file.Path;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.core.project.Project;
import org.jspecify.annotations.Nullable;

/**
 * Refuses an agent that cannot hold the task's subagents, effort, model or credential, before a
 * credential is looked at or anything is made. It makes nothing and adds no undo action.
 */
final class AgentChoiceCheck implements LaunchStep<AgentsOpen, NotRefused> {

    /** What the step takes from the launch and from the machine. */
    interface Ports {

        /**
         * Refuses a number of subagents the agent cannot hold the task to.
         *
         * @param agent The agent.
         * @return What refuses it, or {@code null}.
         */
        @Nullable String subagentsRefusal(InstalledAgent agent);

        /**
         * Refuses an effort the agent does not list.
         *
         * @param agent The agent, or {@code null}.
         * @return What refuses it, or {@code null}.
         */
        @Nullable String effortRefusal(@Nullable InstalledAgent agent);

        /**
         * Settles the model with the provider and refuses one the agent has no flag for.
         *
         * @param agent The agent, or {@code null}.
         * @param project The project.
         * @param projectFile The project's file.
         * @param notices Where the progress is said.
         * @return What refuses it, or {@code null}.
         */
        @Nullable String modelRefusal(
                @Nullable InstalledAgent agent,
                Project project,
                Path projectFile,
                StartNotices notices);

        /**
         * Reports a vault copy of the agent's credential that has fallen behind.
         *
         * @param agent The agent, or {@code null}.
         */
        void reportStaleCredential(@Nullable InstalledAgent agent);

        /**
         * Refuses an agent whose credential is not ready.
         *
         * @param agent The agent, or {@code null}.
         * @return The refusal, or {@code null} when the credential is ready.
         */
        StartResult.@Nullable Refused credentialRefusal(@Nullable InstalledAgent agent);
    }

    private final AgentSelection agentSelection;

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param agentSelection The launch's agent choice.
     * @param ports What it takes from the launch and from the machine.
     */
    AgentChoiceCheck(final AgentSelection agentSelection, final Ports ports) {
        this.agentSelection = agentSelection;
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<NotRefused> run(final AgentsOpen input, final StartNotices notices) {
        final RepositorySettled settled = input.settled();
        // First, before a credential is looked at or anything is made: a task its agent cannot
        // hold to its number is not one to prepare.
        final InstalledAgent asked = agentSelection.select(input.agents());
        agentSelection.reportAgentChoice(notices);
        final String subagents = asked == null ? null : ports.subagentsRefusal(asked);
        if (subagents != null) {
            return refused(StartRefusal.WRONG_USE, subagents);
        }
        // An effort the agent does not list would be refused by the agent, or dropped.
        final String effort = ports.effortRefusal(asked);
        if (effort != null) {
            return refused(StartRefusal.WRONG_USE, effort);
        }
        // Settled with the provider and refused before anything is made: a model the agent has
        // no flag for would be dropped on the way in, attended or not, and the agent would
        // answer on its own default without a word.
        final String model =
                ports.modelRefusal(asked, settled.project(), settled.projectFile(), notices);
        if (model != null) {
            return refused(StartRefusal.AGENT_REFUSED, model);
        }
        ports.reportStaleCredential(agentSelection.select(input.agents()));
        final StartResult.Refused credential =
                ports.credentialRefusal(agentSelection.select(input.agents()));
        if (credential != null) {
            return new StepOutcome.Refused<>(credential);
        }
        return new StepOutcome.GoOn<>(new NotRefused());
    }

    private static StepOutcome<NotRefused> refused(final StartRefusal reason, final String detail) {
        return new StepOutcome.Refused<>(
                new StartResult.Refused(reason, java.util.List.of(detail), true));
    }
}
