package org.fuin.porelo.app.task;

import java.util.List;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.base.SelectedProvider;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * Says what a dry run would start, and ends the start with {@link StartResult.Previewed}; a start
 * that is no dry run goes on.
 */
final class DryRun implements LaunchStep<RepositorySettled, NotPreviewed> {

    /** What the step takes from the launch and from the machine. */
    interface Ports {

        /**
         * Says whether the start's parts have no agent.
         *
         * @return {@code true} when none is wanted.
         */
        boolean noAgent();

        /**
         * Considers the agents installed, as {@link AgentChoice#considerAgent} does.
         *
         * @param agents What is installed.
         * @param agentName The agent named, or {@code null}.
         * @param repository The repository.
         * @return The choice, refused or not.
         */
        AgentChoice.Choice consider(
                InstalledAgents agents, @Nullable String agentName, Repository repository);

        /**
         * Considers the provider an agent runs against.
         *
         * @param agent The agent.
         * @param name The provider named, or the one the agent was found signed in to; may be
         *     {@code null}.
         * @return The choice, refused or not.
         */
        SelectedProvider.Choice provider(InstalledAgent agent, @Nullable String name);

        /**
         * Refuses a number of subagents the agent cannot hold the task to, saying so.
         *
         * @param agent The agent.
         * @param notices Where the refusal is said.
         * @return {@code true} when refused.
         */
        boolean refusesSubagents(InstalledAgent agent, StartNotices notices);

        /**
         * Refuses an effort the agent does not list, or one with no agent, saying so.
         *
         * @param agent The agent, or {@code null}.
         * @param notices Where the refusal is said.
         * @return {@code true} when refused.
         */
        boolean refusesEffort(@Nullable InstalledAgent agent, StartNotices notices);

        /**
         * Settles the model and refuses one the start cannot take, saying so.
         *
         * @param agent The agent, or {@code null}.
         * @param project The project.
         * @param projectFile The project's file.
         * @param notices Where the progress and the refusal are said.
         * @return {@code true} when refused.
         */
        boolean refusesModel(
                @Nullable InstalledAgent agent,
                Project project,
                java.nio.file.Path projectFile,
                StartNotices notices);

        /**
         * Reports what the task would reach.
         *
         * @param project The project.
         * @param selected The agent, or {@code null}.
         * @param serving The provider it runs against, or {@code null}.
         */
        void reportReachable(
                Project project,
                @Nullable InstalledAgent selected,
                @Nullable SelectedProvider serving);
    }

    private final AgentSelection agentSelection;

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param agentSelection The launch's agent choice, which keeps what the dry run decides.
     * @param ports What it takes from the launch and from the machine.
     */
    DryRun(final AgentSelection agentSelection, final Ports ports) {
        this.agentSelection = agentSelection;
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<NotPreviewed> run(
            final RepositorySettled input, final StartNotices notices) {
        final LaunchRequest request = input.request();
        if (!request.dryRun()) {
            return new StepOutcome.GoOn<>(new NotPreviewed());
        }
        final Project project = input.project();
        final Repository repository = input.repository();
        try (InstalledAgents agents = agentSelection.agents()) {
            final AgentChoice.Choice choice =
                    ports.noAgent()
                            // None is asked for, so none is looked for.
                            ? new AgentChoice.Choice(
                                    null, null, "", AgentChoice.Source.OPTION, List.of())
                            : ports.consider(agents, request.agentName(), repository);
            if (ports.noAgent()) {
                say(notices, "agent          none, started with --no-agent");
            }
            // The provider it was found signed in to is the one its model is settled for.
            agentSelection.decided(choice);
            AgentSelection.sayFoundWarnings(choice, notices);
            agentSelection.sayChoice(choice, notices);
            if (choice.refusal() == AgentChoice.AgentRefusal.SEVERAL_AGENTS) {
                say(
                        notices,
                        "note           name an agent with --agent to include its hosts and refusals");
            } else if (choice.refusal() != null) {
                return refused(StartRefusal.AGENT_REFUSED, choice.detail());
            }
            final InstalledAgent selected = choice.agent();
            if (selected != null && ports.refusesSubagents(selected, notices)) {
                return said(StartRefusal.WRONG_USE);
            }
            // As the start refuses it; where several agents are installed none is chosen yet.
            if ((selected != null || choice.refusal() == null)
                    && ports.refusesEffort(selected, notices)) {
                return said(StartRefusal.WRONG_USE);
            }
            SelectedProvider serving = null;
            if (selected != null) {
                // Refused as the start refuses it, in one line and 2: a provider the run
                // cannot use is the caller's to fix, not a defect to report.
                final SelectedProvider.Choice provider =
                        ports.provider(
                                selected,
                                request.providerName() != null
                                        ? request.providerName()
                                        : choice.provider());
                if (provider.refusal() != null) {
                    return refused(StartRefusal.AGENT_REFUSED, provider.detail());
                }
                serving = provider.selection();
            }
            // As the start refuses it, so a dry run promises no start that would not come.
            if (ports.refusesModel(selected, project, input.projectFile(), notices)) {
                return said(StartRefusal.AGENT_REFUSED);
            }
            ports.reportReachable(project, selected, serving);
        } catch (AgentException ex) {
            return refused(StartRefusal.AGENT_REFUSED, String.valueOf(ex.getMessage()));
        }
        if ((request.repository() == null || request.repository().isBlank())
                && !project.repositories().isEmpty()) {
            // Said, because otherwise a project-level plan reads as a task's. A repository adds
            // to this, so what a task actually reaches is this or more - never less.
            say(
                    notices,
                    "note      this is what every repository of '"
                            + project.name()
                            + "' gets; name one with --repository to see what it adds");
        }
        notices.flush();
        return new StepOutcome.Ended<>(new StartResult.Previewed());
    }

    private static StepOutcome<NotPreviewed> refused(
            final StartRefusal reason, final String detail) {
        return new StepOutcome.Refused<>(new StartResult.Refused(reason, List.of(detail), false));
    }

    /** A refusal whose lines were said already as notices. */
    private static StepOutcome<NotPreviewed> said(final StartRefusal reason) {
        return new StepOutcome.Refused<>(new StartResult.Refused(reason, List.of(), false));
    }

    private static void say(final StartNotices notices, final String line) {
        notices.notice(Notice.said(line));
        notices.flush();
    }
}
