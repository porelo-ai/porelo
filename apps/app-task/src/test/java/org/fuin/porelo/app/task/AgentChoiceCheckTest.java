package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests {@link AgentChoiceCheck} alone, over fake ports and an agent that only describes itself.
 */
class AgentChoiceCheckTest {

    @TempDir Path dir;

    private final List<String> seen = new ArrayList<>();

    private @Nullable String subagents;

    private @Nullable String effort;

    private @Nullable String model;

    private StartResult.@Nullable Refused credential;

    private final LaunchRequest request = AgentSideFixture.request(TaskMode.AGENT, Map.of(), false);

    private StepOutcome<NotRefused> run(
            final InstalledAgents installed, final boolean noAgent, final RecordedNotices notices) {
        return new AgentChoiceCheck(
                        AgentSideFixture.selection(installed, request, noAgent),
                        new AgentChoiceCheck.Ports() {
                            @Override
                            public @Nullable String subagentsRefusal(final InstalledAgent agent) {
                                seen.add("subagents " + agent.name());
                                return subagents;
                            }

                            @Override
                            public @Nullable String effortRefusal(
                                    final @Nullable InstalledAgent agent) {
                                seen.add("effort " + (agent == null ? "none" : agent.name()));
                                return effort;
                            }

                            @Override
                            public @Nullable String modelRefusal(
                                    final @Nullable InstalledAgent agent,
                                    final Project project,
                                    final Path projectFile,
                                    final StartNotices notices) {
                                seen.add("model");
                                return model;
                            }

                            @Override
                            public void reportStaleCredential(
                                    final @Nullable InstalledAgent agent) {
                                seen.add("stale");
                            }

                            @Override
                            public StartResult.@Nullable Refused credentialRefusal(
                                    final @Nullable InstalledAgent agent) {
                                seen.add("credential");
                                return credential;
                            }
                        })
                .run(
                        new AgentsOpen(
                                AgentSideFixture.settled(request, AgentSideFixture.project("")),
                                installed),
                        notices);
    }

    @Test
    void anAgentThatCanHoldTheTaskGoesOnAfterTheStaleCredentialAndTheCredentialAreLookedAt() {
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(run(installed, false, new RecordedNotices()))
                    .isEqualTo(new StepOutcome.GoOn<>(new NotRefused()));
        }
        assertThat(seen)
                .containsExactly(
                        "subagents agent-a", "effort agent-a", "model", "stale", "credential");
    }

    @Test
    void subagentsTheAgentCannotHoldRefuseAsWrongUseBeforeAnythingElseIsAsked() {
        subagents = "agent-a takes no subagents";
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused =
                    AgentSideFixture.refusal(run(installed, false, new RecordedNotices()));

            assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
            assertThat(refused.detail()).containsExactly("agent-a takes no subagents");
            assertThat(refused.nothingCreated()).isTrue();
        }
        assertThat(seen).containsExactly("subagents agent-a");
    }

    @Test
    void anEffortTheAgentDoesNotListRefusesAsWrongUse() {
        effort = "effort 'x' is not listed";
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused =
                    AgentSideFixture.refusal(run(installed, false, new RecordedNotices()));

            assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
            assertThat(refused.detail()).containsExactly("effort 'x' is not listed");
            assertThat(refused.nothingCreated()).isTrue();
        }
        assertThat(seen).containsExactly("subagents agent-a", "effort agent-a");
    }

    @Test
    void aModelTheAgentHasNoFlagForRefusesAsAgentRefusedBeforeTheCredentialIsLookedAt() {
        model = "no flag for the model";
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused =
                    AgentSideFixture.refusal(run(installed, false, new RecordedNotices()));

            assertThat(refused.reason()).isEqualTo(StartRefusal.AGENT_REFUSED);
            assertThat(refused.detail()).containsExactly("no flag for the model");
            assertThat(refused.nothingCreated()).isTrue();
        }
        assertThat(seen).doesNotContain("stale", "credential");
    }

    @Test
    void aCredentialThatIsNotReadyIsTheRefusalAsItIsAfterTheStaleOneWasReported() {
        credential =
                new StartResult.Refused(
                        StartRefusal.CREDENTIAL_REFUSED, List.of("agent-a has no key"), true);
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(AgentSideFixture.refusal(run(installed, false, new RecordedNotices())))
                    .isSameAs(credential);
        }
        assertThat(seen).endsWith("stale", "credential");
    }

    @Test
    void aStartWithoutAnAgentAsksNoSubagentsAndTheEffortAndCredentialOfNone() {
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(run(installed, true, new RecordedNotices()))
                    .isEqualTo(new StepOutcome.GoOn<>(new NotRefused()));
        }
        assertThat(seen).containsExactly("effort none", "model", "stale", "credential");
    }
}
