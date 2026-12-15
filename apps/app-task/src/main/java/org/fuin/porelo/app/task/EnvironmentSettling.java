package org.fuin.porelo.app.task;

import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.ProviderRoute;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.app.model.PackagesNeed;
import org.fuin.porelo.vault.PhantomToken;
import org.fuin.porelo.vault.TokenBroker;
import org.jspecify.annotations.Nullable;

/**
 * Starts the package repositories' broker and fills the container's environment: the brokers', the
 * agent's and the values the task was started with.
 *
 * <p>The repository broker's process is recorded for the clean-up as it starts, through the wiring
 * the launch gave its {@code owned} consumer.
 */
final class EnvironmentSettling implements LaunchStep<EnvironmentAsked, EnvironmentSettled> {

    /** What the credential the agent is given comes to, which never leaves this step in a line. */
    record Held(String vaultName, Map<String, String> secrets) {

        @Override
        public String toString() {
            return "Held[" + vaultName + "]";
        }
    }

    /** What the step takes from the launch and from the machine. */
    interface Ports {

        /**
         * Starts the broker of the project's package repositories that carry a credential.
         *
         * @param readBy Which credential reads each of them.
         * @param container The task's container name.
         * @return The broker, or {@code null} when none was asked for.
         */
        CredentialWiring.@Nullable RepositoryPlumbing startRepositories(
                List<PackagesNeed.Resolved> readBy, String container);

        /**
         * Returns the variable the agent's token is given under.
         *
         * @param agent The agent.
         * @return The variable, or {@code null} when it takes none.
         */
        @Nullable String tokenVariable(InstalledAgent agent);

        /**
         * Returns the credential the agent holds with every secret of the vault beside it.
         *
         * @param agent The agent.
         * @return It, or {@code null} when the agent holds none.
         */
        @Nullable Held held(InstalledAgent agent);
    }

    private final AgentSelection agentSelection;

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param agentSelection The launch's agent choice.
     * @param ports What it takes from the launch and from the machine.
     */
    EnvironmentSettling(final AgentSelection agentSelection, final Ports ports) {
        this.agentSelection = agentSelection;
        this.ports = ports;
    }

    /** {@inheritDoc} */
    @Override
    public StepOutcome<EnvironmentSettled> run(
            final EnvironmentAsked input, final StartNotices notices) throws IOException {
        final Map<String, String> environmentCache = input.wired().environmentCache();
        final SelectedProvider serving = input.wired().serving();
        final CredentialWiring.CredentialPlumbing plumbing = input.wired().plumbing();
        // The project's package repositories with a credential: read through a broker of their
        // own, which hands the task no token, only an address.
        final CredentialWiring.RepositoryPlumbing repositories =
                ports.startRepositories(
                        ReviewerStart.repositories(input.parts(), input.readBy()),
                        input.container());
        if (repositories != null) {
            environmentCache.putAll(repositories.environment());
        }
        // The agent's URL endpoint, or any other credential: those are always reached over the
        // URL.
        final boolean needsRelay =
                serving != null && serving.route().endpoint() == ProviderRoute.Endpoint.URL
                        || plumbing != null && plumbing.servesOthers();
        if (plumbing != null) {
            environmentCache.putAll(plumbing.environment());
            // Left reachable. Withholding it stopped every agent that checks the provider is up
            // before it starts, and what it kept in was the phantom token: random, task-scoped,
            // and worth nothing to the provider. The real credential is what must not get out,
            // and it never enters the container at all.
            LaunchStep.say(
                    notices,
                    "provider  "
                            + plumbing.upstreamHost()
                            + " reachable; the credential is not, only a task-scoped token");
        } else {
            environmentCache.putAll(environment(input, notices));
        }

        // The values it was started with, each under its declaration's variable; one declared
        // 'env: none' stays out. Fixed with the container, so a resume cannot change one.
        for (final var parameter : input.project().parameters().declared().values()) {
            final var given = input.values().get(parameter.name());
            if (given != null && parameter.env() != null) {
                environmentCache.put(parameter.env(), given.joined());
            }
        }
        return new StepOutcome.GoOn<>(new EnvironmentSettled(repositories, needsRelay));
    }

    private Map<String, String> environment(
            final EnvironmentAsked input, final StartNotices notices) {
        final InstalledAgent agent = agentSelection.select(input.agents());
        if (agent == null) {
            return Map.of();
        }
        final String variable = ports.tokenVariable(agent);
        if (variable == null) {
            return Map.of();
        }
        final Held held = ports.held(agent);
        if (held == null) {
            // Reported once already, where the proxy would have been started.
            return Map.of();
        }
        final Map<String, String> secrets = new LinkedHashMap<>(held.secrets());
        final TokenBroker broker = new TokenBroker(() -> secrets);
        final PhantomToken token =
                broker.mint(
                        held.vaultName(),
                        input.request().task(),
                        Duration.ofHours(input.request().tokenHours()));

        // The variable's name alone: a prefix is part of a secret.
        notices.notice(Notice.said("token     " + variable));
        return Map.of(variable, token.value());
    }
}
