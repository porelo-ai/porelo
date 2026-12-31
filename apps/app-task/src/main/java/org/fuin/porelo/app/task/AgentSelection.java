package org.fuin.porelo.app.task;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;

/**
 * Chooses the agent a start works with and says what it found of the agents installed.
 *
 * <p>One is built per launch and serves all of it: the steps before a container exists and the
 * steps that need the agent ask it, so what the agents were asked once, and which one a person
 * chose when several are installed, is kept here for the whole start.
 */
final class AgentSelection {

    /** What the choice takes from the launch and from the machine. */
    interface Ports {

        /**
         * Returns the request as it stands.
         *
         * @return The request.
         */
        LaunchRequest request();

        /**
         * Returns the repository the task works on.
         *
         * @return The repository, or {@code null} before it is settled.
         */
        @Nullable Repository workedOn();

        /**
         * Returns who is asked to choose when several agents are installed.
         *
         * @return The offer.
         */
        Offer offer();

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
         * @param repository The repository, or {@code null}.
         * @return The choice, refused or not.
         */
        AgentChoice.Choice consider(
                InstalledAgents agents,
                @Nullable String agentName,
                @Nullable Repository repository);

        /**
         * Picks the agent, as {@link AgentChoice#decided} does.
         *
         * @param agents What is installed.
         * @param agentName The agent named, or {@code null}.
         * @param repository The repository, or {@code null}.
         * @return The choice, never a refused one.
         * @throws AgentException When it was refused.
         */
        AgentChoice.Choice decided(
                InstalledAgents agents,
                @Nullable String agentName,
                @Nullable Repository repository);

        /**
         * Asks one agent what it finds of itself.
         *
         * @param agent The agent.
         * @return What it found.
         */
        AgentChoice.Found found(InstalledAgent agent);

        /**
         * Returns the account's home, which a line shortens a path by.
         *
         * @return The home.
         */
        Path home();

        /**
         * Returns the way to sign in for Porelo to what an agent runs against.
         *
         * @param definition The agent's definition.
         * @param provider The provider, or {@code null} when it has none.
         * @return The command's arguments after {@code porelo}, or empty when there is none here.
         */
        List<String> signIn(AgentDefinition definition, @Nullable SelectedProvider provider);

        /**
         * Returns the provider an agent runs against.
         *
         * @param agent The agent.
         * @return The provider, or {@code null} when it has none.
         */
        @Nullable SelectedProvider provider(InstalledAgent agent);
    }

    private final Supplier<InstalledAgents> installedAgents;

    private final Ports ports;

    /** Whether the choice was said already. */
    private boolean choiceReported;

    /** The choice this start made; agents are asked what they find once per start. */
    private AgentChoice.@Nullable Choice decision;

    /** What an agent found that a named choice never asked, asked once when an import may help. */
    private final Map<String, AgentChoice.Found> foundLater = new HashMap<>();

    /** The agent a person chose when several were installed and none was named. */
    private final String[] chosenAgent = new String[1];

    /**
     * Creates the choice.
     *
     * @param installedAgents Opens the installed agents.
     * @param ports What it takes from the launch and from the machine.
     */
    AgentSelection(final Supplier<InstalledAgents> installedAgents, final Ports ports) {
        this.installedAgents = installedAgents;
        this.ports = ports;
    }

    /**
     * Opens the installed agents; the caller closes them.
     *
     * @return The agents.
     */
    InstalledAgents agents() {
        return installedAgents.get();
    }

    /**
     * Returns the choice this start made.
     *
     * @return The choice, or {@code null} before one was made.
     */
    AgentChoice.@Nullable Choice decision() {
        return decision;
    }

    /**
     * Keeps a choice made by a dry run, which considers the agents itself and refuses nothing.
     *
     * @param choice The choice.
     */
    void decided(final AgentChoice.Choice choice) {
        this.decision = choice;
    }

    /**
     * Returns the agent a person chose when several were installed.
     *
     * @return The name, or {@code null} when none was asked.
     */
    @Nullable String chosenAgent() {
        return chosenAgent[0];
    }

    /**
     * Returns the agent a start works with.
     *
     * @param agents What is installed.
     * @return The agent, or {@code null} when none is installed or the start has none.
     * @throws AgentException When none was named and none could be chosen.
     */
    @Nullable InstalledAgent select(final InstalledAgents agents) {
        // A start without an agent selects none, so nothing after builds, places, buys or brokers
        // one: every later step already takes no agent as a task with none.
        if (ports.noAgent()) {
            return null;
        }
        if (chosenAgent[0] != null) {
            return agents.require(chosenAgent[0]);
        }
        final @Nullable String agentName = ports.request().agentName();
        final @Nullable Repository workedOn = ports.workedOn();
        if (AgentChoice.wanted(agentName, workedOn).name() != null) {
            if (decision == null) {
                decision = ports.decided(agents, agentName, workedOn);
            }
            return agentOf(agents, decision);
        }
        // Asked once per start: this is called at every step, and each asks every agent.
        if (decision == null) {
            decision = ports.consider(agents, null, workedOn);
        }
        if (decision.refusal() == null) {
            return agentOf(agents, decision);
        }
        // A person is asked to choose only when neither --agent, the repository nor what was found
        // named one.
        final String named =
                decision.refusal() != AgentChoice.AgentRefusal.SEVERAL_AGENTS
                                || ports.offer() == Offer.NOBODY
                        ? null
                        : agentName(
                                decision.found().stream().map(AgentChoice.Found::agent).toList(),
                                null,
                                ports.offer(),
                                chosenAgent);
        if (named == null) {
            throw new AgentException(decision.detail());
        }
        return agents.require(named);
    }

    /**
     * Returns the chosen agent from the agents in hand: a step may hold another lookup's, each with
     * its own processes.
     */
    private static @Nullable InstalledAgent agentOf(
            final InstalledAgents agents, final AgentChoice.Choice choice) {
        return choice.agent() == null ? null : agents.require(choice.agent().name());
    }

    /**
     * Says what the agents found and which was chosen, once.
     *
     * @param notices Where it is said.
     */
    void reportAgentChoice(final StartNotices notices) {
        if (choiceReported || decision == null) {
            return;
        }
        sayFoundWarnings(decision, notices);
        if (chosenAgent[0] == null) {
            sayChoice(decision, notices);
        } else {
            final String picked = decision.picked(chosenAgent[0]);
            if (picked != null) {
                notices.notice(Notice.said(picked));
                notices.flush();
            }
        }
        choiceReported = true;
    }

    /**
     * Says the line of a choice, if it has one.
     *
     * @param choice The choice.
     * @param notices Where it is said.
     */
    void sayChoice(final AgentChoice.Choice choice, final StartNotices notices) {
        final String line = choice.line(ports.home());
        if (line != null) {
            notices.notice(Notice.said(line));
            notices.flush();
        }
    }

    /**
     * Warns of what an agent could not say of itself.
     *
     * @param choice The choice.
     * @param notices Where it is said.
     */
    static void sayFoundWarnings(final AgentChoice.Choice choice, final StartNotices notices) {
        for (final AgentChoice.Found found : choice.found()) {
            if (found.warning() != null) {
                TaskLaunch.warn(notices, StartLines.PREFIX + found.warning());
            }
        }
    }

    /**
     * Returns what an agent found of itself: as the choice asked it, else asked once.
     *
     * @param agent The agent.
     * @return What it found.
     */
    AgentChoice.Found foundBy(final InstalledAgent agent) {
        final AgentChoice.Found decided = decision == null ? null : decision.foundBy(agent.name());
        return decided != null
                ? decided
                : foundLater.computeIfAbsent(agent.name(), name -> ports.found(agent));
    }

    /**
     * The sign-in and the import that would give this agent its credential, the sign-in said first.
     *
     * @param agent The agent, or {@code null}.
     * @return The ways.
     */
    AgentChoice.SignInWays signInWays(final @Nullable InstalledAgent agent) {
        if (agent == null) {
            return AgentChoice.SignInWays.of("", List.of(), List.of());
        }
        final SelectedProvider selection = ports.provider(agent);
        final var declared = agent.definition().provider();
        return AgentChoice.SignInWays.of(
                agent.name(),
                ports.signIn(agent.definition(), selection),
                AgentChoice.importCommand(
                        foundBy(agent),
                        selection == null ? null : selection.name(),
                        declared == null ? null : declared.defaultProvider()));
    }

    /**
     * Returns the agent a start works with: the one named, else the one a person chooses when
     * several are installed, asked once and kept for the rest of the start.
     *
     * @param installed The installed agents' names.
     * @param named The one named, or {@code null}.
     * @param offer Who is asked.
     * @param chosen Where the choice is kept for this start.
     * @return The name, or {@code null} to leave it to the agent choice, which takes the only one
     *     or refuses.
     */
    static @Nullable String agentName(
            final List<String> installed,
            final @Nullable String named,
            final Offer offer,
            final @Nullable String[] chosen) {
        if (named != null) {
            return named;
        }
        if (chosen[0] == null && installed.size() > 1) {
            chosen[0] =
                    offer.choose(
                            "several agents are installed (" + String.join(", ", installed) + ")",
                            installed,
                            "porelo task start --agent <name>");
        }
        return chosen[0];
    }
}
