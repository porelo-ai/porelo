package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests {@link AgentModeCheck} alone, over fake ports and an agent that only describes itself. */
class AgentModeCheckTest {

    @TempDir Path dir;

    private final List<String> seen = new ArrayList<>();

    private @Nullable String shell;

    private boolean opening;

    private StepOutcome<NotRefused> run(
            final InstalledAgents installed, final TaskMode mode, final boolean noAgent) {
        final LaunchRequest request = AgentSideFixture.request(mode, Map.of(), false);
        return new AgentModeCheck(
                        AgentSideFixture.selection(installed, request, noAgent),
                        new AgentModeCheck.Ports() {
                            @Override
                            public @Nullable String takeShellInstead(final String missing) {
                                seen.add("shell " + missing);
                                return shell;
                            }

                            @Override
                            public @Nullable Repository workedOn() {
                                return AgentSideFixture.APP;
                            }

                            @Override
                            public boolean refusesOpening(
                                    final @Nullable InstalledAgent agent,
                                    final StartNotices notices) {
                                seen.add("opening " + (agent == null ? "none" : agent.name()));
                                return opening;
                            }
                        })
                .run(
                        new AgentsOpen(
                                AgentSideFixture.settled(request, AgentSideFixture.project("")),
                                installed),
                        new RecordedNotices());
    }

    @Test
    void anAgentTaskWithAnAgentGoesOnAfterTheOpeningWasChecked() {
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(run(installed, TaskMode.AGENT, false))
                    .isEqualTo(new StepOutcome.GoOn<>(new NotRefused()));
        }
        assertThat(seen).containsExactly("opening agent-a");
    }

    @Test
    void aShellTaskNeedsNoAgentAndOffersNoShell() {
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(run(installed, TaskMode.SHELL, true)).isInstanceOf(StepOutcome.GoOn.class);
        }
        assertThat(seen).containsExactly("opening none");
    }

    @Test
    void anAgentTaskWithNoAgentThatTakesTheShellEndsWithTheRetryCode() {
        shell = "shell";
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(run(installed, TaskMode.AGENT, true))
                    .isEqualTo(new StepOutcome.Ended<>(new StartResult.Ended(TaskLaunch.RETRY)));
        }
        assertThat(seen).containsExactly("shell no agent to attach");
    }

    @Test
    void anAgentTaskWithNoAgentAndNoShellRefusesAndSaysHowToGetATerminal() {
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused =
                    AgentSideFixture.refusal(run(installed, TaskMode.AGENT, true));

            assertThat(refused.reason()).isEqualTo(StartRefusal.AGENT_MISSING);
            assertThat(refused.detail())
                    .containsExactly(
                            "no agent to attach; none is installed here",
                            "nothing was created; run with '--attach shell' for a terminal"
                                    + " without one");
            assertThat(refused.nothingCreated()).isFalse();
        }
    }

    @Test
    void anOpeningTheAgentCannotTakeRefusesAsWrongUseWithTheLinesItSaidAlready() {
        opening = true;
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused =
                    AgentSideFixture.refusal(run(installed, TaskMode.AGENT, false));

            assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
            assertThat(refused.detail()).isEmpty();
            assertThat(refused.nothingCreated()).isTrue();
        }
    }
}
