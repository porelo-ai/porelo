package org.fuin.porelo.app.task;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;

/** What the tests of the agent-side checks share: a project, a request and an agent choice. */
final class AgentSideFixture {

    static final Path FILE = Path.of("porelo.yml");

    static final Repository APP = new Repository("app", null, "");

    private AgentSideFixture() {}

    static Project project(final String credentials) {
        return ProjectReader.read(
                new StringReader(
                        """
                        project:
                          name: "uc"
                          security_class: "guarded"
                        image:
                          from: "ubuntu:24.04"
                        repositories:
                          app: {}
                        """
                                + credentials),
                "test");
    }

    static LaunchRequest request(
            final TaskMode mode,
            final Map<String, String> credentials,
            final boolean allRepositories) {
        return LaunchRequest.builder()
                .task("t")
                .projectFile(FILE)
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(1)
                .upstream(null)
                .noGate(false)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .minutes(60)
                .mode(mode)
                .credentials(credentials)
                .allRepositories(allRepositories)
                .build();
    }

    static RepositorySettled settled(final LaunchRequest request, final Project project) {
        return new RepositorySettled(request, project, FILE, APP);
    }

    /**
     * Makes the choice of a start whose only installed agent is {@code agent-a}, or of one that
     * wants no agent.
     */
    static AgentSelection selection(
            final InstalledAgents installed, final LaunchRequest request, final boolean noAgent) {
        return new AgentSelection(
                () -> installed,
                new AgentSelection.Ports() {
                    @Override
                    public LaunchRequest request() {
                        return request;
                    }

                    @Override
                    public @Nullable Repository workedOn() {
                        return APP;
                    }

                    @Override
                    public Offer offer() {
                        return Offer.NOBODY;
                    }

                    @Override
                    public boolean noAgent() {
                        return noAgent;
                    }

                    @Override
                    public AgentChoice.Choice consider(
                            final InstalledAgents agents,
                            final @Nullable String name,
                            final @Nullable Repository repository) {
                        return new AgentChoice.Choice(
                                agents.require("agent-a"),
                                null,
                                "agent-a",
                                AgentChoice.Source.MACHINE,
                                List.of());
                    }

                    @Override
                    public AgentChoice.Choice decided(
                            final InstalledAgents agents,
                            final @Nullable String name,
                            final @Nullable Repository repository) {
                        throw new AssertionError("no agent is named");
                    }

                    @Override
                    public AgentChoice.Found found(final InstalledAgent agent) {
                        throw new AssertionError("nothing asks what an agent finds");
                    }

                    @Override
                    public Path home() {
                        return Path.of("/home/someone");
                    }

                    @Override
                    public java.util.List<String> signIn(
                            final AgentDefinition definition,
                            final @Nullable SelectedProvider provider) {
                        return java.util.List.of();
                    }

                    @Override
                    public @Nullable SelectedProvider provider(final InstalledAgent agent) {
                        return null;
                    }
                });
    }

    static StartResult.Refused refusal(final StepOutcome<?> outcome) {
        if (outcome instanceof StepOutcome.Refused<?> refused) {
            return refused.refusal();
        }
        throw new AssertionError("expected a refusal, got " + outcome);
    }
}
