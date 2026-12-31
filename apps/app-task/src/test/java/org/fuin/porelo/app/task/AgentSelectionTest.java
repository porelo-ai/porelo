package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests {@link AgentSelection} alone, over fake ports and agents that only describe themselves. */
class AgentSelectionTest {

    @TempDir Path dir;

    private final List<String> asked = new ArrayList<>();

    private @Nullable String agentName;

    private @Nullable Repository workedOn;

    private boolean noAgent;

    private Offer offer = Offer.NOBODY;

    private AgentChoice.@Nullable Choice considered;

    private AgentChoice.@Nullable Choice decided;

    private LaunchRequest request() {
        return LaunchRequest.builder()
                .task("t")
                .projectFile(Path.of("porelo.yml"))
                .agentName(agentName)
                .providerName(null)
                .credentialType(null)
                .tokenHours(1)
                .upstream(null)
                .noGate(false)
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .minutes(60)
                .build();
    }

    private AgentSelection selection(final InstalledAgents installed) {
        return new AgentSelection(
                () -> installed,
                new AgentSelection.Ports() {
                    @Override
                    public LaunchRequest request() {
                        return AgentSelectionTest.this.request();
                    }

                    @Override
                    public @Nullable Repository workedOn() {
                        return workedOn;
                    }

                    @Override
                    public Offer offer() {
                        return offer;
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
                        asked.add("consider " + name);
                        return java.util.Objects.requireNonNull(considered);
                    }

                    @Override
                    public AgentChoice.Choice decided(
                            final InstalledAgents agents,
                            final @Nullable String name,
                            final @Nullable Repository repository) {
                        asked.add("decided " + name);
                        return java.util.Objects.requireNonNull(decided);
                    }

                    @Override
                    public AgentChoice.Found found(final InstalledAgent agent) {
                        asked.add("found " + agent.name());
                        return foundOf(agent.name(), null);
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

    private static AgentChoice.Found foundOf(final String agent, final @Nullable String warning) {
        return new AgentChoice.Found(
                agent,
                org.fuin.porelo.agent.api.Finding.SignedIn.CANNOT_SAY,
                false,
                null,
                null,
                null,
                List.of(),
                warning,
                false);
    }

    private static AgentChoice.Choice several() {
        return new AgentChoice.Choice(
                null,
                AgentChoice.AgentRefusal.SEVERAL_AGENTS,
                "Several agents are installed (agent-a, agent-b), so --agent is required",
                AgentChoice.Source.MACHINE,
                List.of(foundOf("agent-a", null), foundOf("agent-b", "agent-b said marker")));
    }

    private Offer choosing(final String answer, final StringWriter err) {
        return new Offer(
                question -> {
                    asked.add("asked person");
                    return answer;
                },
                false,
                false,
                new PrintWriter(err, true));
    }

    @Test
    void severalAgentsAreChosenByAPersonOnceAndTheChoiceStaysForTheStart() {
        considered = several();
        offer = choosing("2", new StringWriter());

        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a", "agent-b")) {
            final AgentSelection selection = selection(installed);

            final InstalledAgent first = selection.select(installed);
            final InstalledAgent second = selection.select(installed);

            assertThat(first).isNotNull();
            assertThat(first.name()).isEqualTo("agent-b");
            assertThat(second).isSameAs(first);
            assertThat(selection.chosenAgent()).isEqualTo("agent-b");
            assertThat(asked).containsExactly("consider null", "asked person");
        }
    }

    @Test
    void severalAgentsWithNobodyToAskRefuseWithTheChoicesOwnDetail() {
        considered = several();

        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a", "agent-b")) {
            assertThatThrownBy(() -> selection(installed).select(installed))
                    .isInstanceOf(AgentException.class)
                    .hasMessage(
                            "Several agents are installed (agent-a, agent-b), so --agent is"
                                    + " required");
        }
    }

    @Test
    void anAgentNamedForTheRepositoryIsTakenWithoutAskingAnyone() {
        workedOn = new Repository("app", null, "", "agent-a", null);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a", "agent-b")) {
            decided =
                    new AgentChoice.Choice(
                            installed.require("agent-a"),
                            null,
                            "agent-a",
                            AgentChoice.Source.REPOSITORY,
                            List.of());
            final AgentSelection selection = selection(installed);

            final InstalledAgent chosen = selection.select(installed);
            final RecordedNotices notices = new RecordedNotices();
            selection.reportAgentChoice(notices);
            selection.reportAgentChoice(notices);

            assertThat(chosen).isNotNull();
            assertThat(chosen.name()).isEqualTo("agent-a");
            assertThat(asked).containsExactly("decided null");
            assertThat(notices.lines)
                    .as("said once")
                    .containsExactly("agent agent-a, named by the project file");
        }
    }

    @Test
    void aStartWithoutAnAgentSelectsNoneAndAsksNobody() {
        noAgent = true;

        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(selection(installed).select(installed)).isNull();
            assertThat(asked).isEmpty();
        }
    }

    @Test
    void theChoiceAPersonMadeIsSaidWithItsWarningsAndNotAsTheMachinesLine() {
        considered = several();
        offer = choosing("1", new StringWriter());
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a", "agent-b")) {
            final AgentSelection selection = selection(installed);
            selection.select(installed);
            final RecordedNotices notices = new RecordedNotices();

            selection.reportAgentChoice(notices);

            assertThat(notices.lines).containsExactly(StartLines.PREFIX + "agent-b said marker");
        }
    }
}
