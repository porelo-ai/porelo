package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests {@link PurchaseCheck} alone, over fake ports and an agent that only describes itself. */
class PurchaseCheckTest {

    private static final Destination FORGE_A =
            new Destination(
                    "forge-a", "Forge A", "https://forge-a.example", "Authorization", "", null);

    @TempDir Path dir;

    private final List<String> seen = new ArrayList<>();

    private final Map<String, String> notBought = new java.util.HashMap<>();

    private @Nullable String agentCredential;

    private boolean ungranted;

    private StepOutcome<NotRefused> run(
            final InstalledAgents installed,
            final TaskMode mode,
            final Map<String, Destination> extras,
            final RecordedNotices notices) {
        final LaunchRequest request = AgentSideFixture.request(mode, Map.of(), false);
        final AgentsOpen open =
                new AgentsOpen(
                        AgentSideFixture.settled(request, AgentSideFixture.project("")), installed);
        return new PurchaseCheck(
                        AgentSideFixture.selection(installed, request, false),
                        new PurchaseCheck.Ports() {
                            @Override
                            public @Nullable String credentialName(final InstalledAgent agent) {
                                return agentCredential;
                            }

                            @Override
                            public @Nullable String purchaseRefused(final String name) {
                                seen.add("buy " + name);
                                return notBought.get(name);
                            }

                            @Override
                            public boolean ungranted(final String name) {
                                return ungranted;
                            }

                            @Override
                            public void askForGrant(
                                    final String name,
                                    final String container,
                                    final String projectName) {
                                seen.add("grant " + name + " " + container + " " + projectName);
                            }
                        })
                .run(new PurchasesAsked(open, new DestinationsSettled(extras), "c1"), notices);
    }

    @Test
    void whatCanBeBoughtOrNeedsNoPurchaseGoesOnSayingNothing() {
        agentCredential = "provider-a";
        final RecordedNotices notices = new RecordedNotices();
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(run(installed, TaskMode.AGENT, Map.of("forge", FORGE_A), notices))
                    .isEqualTo(new StepOutcome.GoOn<>(new NotRefused()));
        }
        assertThat(notices.lines).isEmpty();
        assertThat(seen).containsExactly("buy forge", "buy provider-a");
    }

    @Test
    void aTokenAnAgentTaskCannotBuyRefusesAndSaysNothingWasMade() {
        notBought.put("forge", "the server is not reachable");
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused =
                    AgentSideFixture.refusal(
                            run(
                                    installed,
                                    TaskMode.AGENT,
                                    Map.of("forge", FORGE_A),
                                    new RecordedNotices()));

            assertThat(refused.reason()).isEqualTo(StartRefusal.CREDENTIAL_REFUSED);
            assertThat(refused.detail())
                    .containsExactly(
                            "credential 'forge': the server is not reachable",
                            "nothing was created; a task that cannot buy its token would fail on"
                                    + " its first request");
            assertThat(refused.nothingCreated()).isFalse();
        }
    }

    @Test
    void aTokenAShellTaskCannotBuyIsAWarningAndTheStartGoesOn() {
        notBought.put("forge", "the server is not reachable");
        final RecordedNotices notices = new RecordedNotices();
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(run(installed, TaskMode.SHELL, Map.of("forge", FORGE_A), notices))
                    .isInstanceOf(StepOutcome.GoOn.class);
        }
        assertThat(notices.lines)
                .containsExactly(
                        StartLines.PREFIX
                                + "credential 'forge': the server is not reachable - the task"
                                + " starts, and requests that need it will fail until the"
                                + " authorization server sells a token");
    }

    @Test
    void theAgentsOwnCredentialIsTriedToo() {
        agentCredential = "provider-a";
        notBought.put("provider-a", "nobody has granted it yet");
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused =
                    AgentSideFixture.refusal(
                            run(installed, TaskMode.AGENT, Map.of(), new RecordedNotices()));

            assertThat(refused.detail().get(0))
                    .isEqualTo("credential 'provider-a': nobody has granted it yet");
        }
    }

    @Test
    void aCredentialNobodyHasGrantedIsAskedOfAPersonBeforeTheRefusal() {
        notBought.put("forge", "nobody has granted it yet");
        ungranted = true;
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            run(installed, TaskMode.AGENT, Map.of("forge", FORGE_A), new RecordedNotices());
        }
        assertThat(seen).containsExactly("buy forge", "grant forge c1 uc");
    }
}
