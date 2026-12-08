package org.fuin.porelo.app.task;

import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;

/**
 * Refuses an agent session with no agent, or an opening its agent cannot take, before the
 * workspace, the image and the container. It makes nothing and adds no undo action.
 */
final class AgentModeCheck implements LaunchStep<AgentsOpen, NotRefused> {

    /** What the step takes from the launch and from the machine. */
    interface Ports {

        /**
         * Offers a shell in place of the agent that is missing, and keeps the person's answer.
         *
         * @param missing What is missing, as the offer says it.
         * @return {@code "shell"} when the person took a shell, else {@code null}.
         */
        @Nullable String takeShellInstead(String missing);

        /**
         * Returns the repository the task works on.
         *
         * @return The repository, or {@code null} before it is settled.
         */
        @Nullable Repository workedOn();

        /**
         * Refuses, saying so, a prompt the agent cannot take as its session's first turn.
         *
         * @param agent The agent, or {@code null}.
         * @param notices Where the refusal is said.
         * @return {@code true} when refused.
         */
        boolean refusesOpening(@Nullable InstalledAgent agent, StartNotices notices);
    }

    private final AgentSelection agentSelection;

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param agentSelection The launch's agent choice.
     * @param ports What it takes from the launch and from the machine.
     */
    AgentModeCheck(final AgentSelection agentSelection, final Ports ports) {
        this.agentSelection = agentSelection;
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<NotRefused> run(final AgentsOpen input, final StartNotices notices) {
        final LaunchRequest request = input.settled().request();
        // A task asked to open the agent's session must have one. Before the workspace, the
        // image and the container: attaching a plain shell instead and recording the mode as
        // AGENT would say a task is something it is not, and the person who asked for an agent
        // finds a bare prompt with nothing explaining why.
        //
        // Only for AGENT. A SHELL task deliberately needs no agent - working inside the
        // container by hand is exactly what it is for.
        if (request.mode() == TaskMode.AGENT
                && agentSelection.select(input.agents()) == null
                && ports.takeShellInstead("no agent to attach") != null) {
            return new StepOutcome.Ended<>(new StartResult.Ended(TaskLaunch.RETRY));
        }
        if (request.mode() == TaskMode.AGENT && agentSelection.select(input.agents()) == null) {
            final String wanted = AgentChoice.wanted(request.agentName(), ports.workedOn()).name();
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(
                            StartRefusal.AGENT_MISSING,
                            java.util.List.of(
                                    "no agent to attach"
                                            + (wanted == null
                                                    ? "; none is installed here"
                                                    : ": no agent called '"
                                                            + wanted
                                                            + "' is installed"),
                                    "nothing was created; run with '--attach shell' for a terminal"
                                            + " without one"),
                            false));
        }
        // An attended task given a prompt hands it to its agent as the session's first turn;
        // one whose agent cannot take it is refused here, before anything is made.
        if (ports.refusesOpening(agentSelection.select(input.agents()), notices)) {
            return new StepOutcome.Refused<>(
                    new StartResult.Refused(StartRefusal.WRONG_USE, java.util.List.of(), true));
        }
        return new StepOutcome.GoOn<>(new NotRefused());
    }
}
