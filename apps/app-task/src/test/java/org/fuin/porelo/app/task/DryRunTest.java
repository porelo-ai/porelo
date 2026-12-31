package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests {@link DryRun} alone, over fake ports and agents that only describe themselves. */
class DryRunTest {

    private static final Project PROJECT =
            ProjectReader.read(
                    new StringReader(
                            """
                            project:
                              name: "uc"
                              security_class: "guarded"
                            image:
                              from: "ubuntu:24.04"
                            repositories:
                              app: {}
                            """),
                    "test");

    private static final Repository APP = new Repository("app", null, "");

    @TempDir Path dir;

    private final List<String> seen = new ArrayList<>();

    private boolean dryRun = true;

    private boolean noAgent;

    private @Nullable String repositoryOption;

    private boolean subagentsRefused;

    private boolean effortRefused;

    private boolean modelRefused;

    private SelectedProvider.@Nullable Choice provider;

    private AgentChoice.@Nullable Choice choice;

    private LaunchRequest request() {
        return LaunchRequest.builder()
                .task("t")
                .projectFile(Path.of("porelo.yml"))
                .agentName(null)
                .providerName(null)
                .credentialType(null)
                .tokenHours(1)
                .upstream(null)
                .noGate(false)
                .dryRun(dryRun)
                .clearance("deny")
                .keep(true)
                .minutes(60)
                .repository(repositoryOption)
                .build();
    }

    private AgentSelection selection(final InstalledAgents installed) {
        return new AgentSelection(
                () -> installed,
                new AgentSelection.Ports() {
                    @Override
                    public LaunchRequest request() {
                        return DryRunTest.this.request();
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
                        throw new AssertionError("the dry run considers through its own port");
                    }

                    @Override
                    public AgentChoice.Choice decided(
                            final InstalledAgents agents,
                            final @Nullable String name,
                            final @Nullable Repository repository) {
                        throw new AssertionError("the dry run refuses nothing by exception");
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

    private StepOutcome<NotPreviewed> run(
            final AgentSelection selection, final RecordedNotices notices) {
        return new DryRun(
                        selection,
                        new DryRun.Ports() {
                            @Override
                            public boolean noAgent() {
                                return noAgent;
                            }

                            @Override
                            public AgentChoice.Choice consider(
                                    final InstalledAgents agents,
                                    final @Nullable String agentName,
                                    final Repository repository) {
                                seen.add("consider");
                                return java.util.Objects.requireNonNull(choice);
                            }

                            @Override
                            public SelectedProvider.Choice provider(
                                    final InstalledAgent agent, final @Nullable String name) {
                                seen.add("provider " + name);
                                return java.util.Objects.requireNonNull(provider);
                            }

                            @Override
                            public boolean refusesSubagents(
                                    final InstalledAgent agent, final StartNotices notices) {
                                if (subagentsRefused) {
                                    notices.notice(Notice.warning("subagents marker"));
                                }
                                return subagentsRefused;
                            }

                            @Override
                            public boolean refusesEffort(
                                    final @Nullable InstalledAgent agent,
                                    final StartNotices notices) {
                                return effortRefused;
                            }

                            @Override
                            public boolean refusesModel(
                                    final @Nullable InstalledAgent agent,
                                    final Project project,
                                    final Path projectFile,
                                    final StartNotices notices) {
                                return modelRefused;
                            }

                            @Override
                            public void reportReachable(
                                    final Project project,
                                    final @Nullable InstalledAgent selected,
                                    final @Nullable SelectedProvider serving) {
                                seen.add(
                                        "reachable "
                                                + (selected == null ? "none" : selected.name()));
                            }
                        })
                .run(
                        new RepositorySettled(request(), PROJECT, Path.of("porelo.yml"), APP),
                        notices);
    }

    private static StartResult.Refused refusal(final StepOutcome<NotPreviewed> outcome) {
        assertThat(outcome).isInstanceOf(StepOutcome.Refused.class);
        return ((StepOutcome.Refused<NotPreviewed>) outcome).refusal();
    }

    @Test
    void aStartThatIsNoDryRunGoesOnAndSaysNothing() {
        dryRun = false;
        final RecordedNotices notices = new RecordedNotices();

        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            assertThat(run(selection(installed), notices)).isInstanceOf(StepOutcome.GoOn.class);
        }
        assertThat(notices.lines).isEmpty();
        assertThat(seen).isEmpty();
    }

    @Test
    void aDryRunWithoutAnAgentSaysSoThenTheReachAndEndsPreviewedWithTheProjectNote() {
        noAgent = true;
        provider = null;
        final RecordedNotices notices = new RecordedNotices();

        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StepOutcome<NotPreviewed> outcome = run(selection(installed), notices);

            assertThat(outcome).isInstanceOf(StepOutcome.Ended.class);
            assertThat(((StepOutcome.Ended<NotPreviewed>) outcome).result())
                    .isInstanceOf(StartResult.Previewed.class);
        }
        assertThat(notices.lines)
                .containsExactly(
                        "agent          none, started with --no-agent",
                        "note      this is what every repository of 'uc' gets; name one with"
                                + " --repository to see what it adds");
        assertThat(seen).containsExactly("reachable none");
    }

    @Test
    void aDryRunThatNamesARepositoryLeavesTheProjectNoteOut() {
        noAgent = true;
        repositoryOption = "app";
        final RecordedNotices notices = new RecordedNotices();

        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            run(selection(installed), notices);
        }

        assertThat(notices.lines).containsExactly("agent          none, started with --no-agent");
    }

    @Test
    void severalAgentsAreANoteAndNoRefusalAndTheReachIsReportedWithNone() {
        repositoryOption = "app";
        choice =
                new AgentChoice.Choice(
                        null,
                        AgentChoice.AgentRefusal.SEVERAL_AGENTS,
                        "Several agents are installed (agent-a, agent-b)",
                        AgentChoice.Source.MACHINE,
                        List.of());
        final RecordedNotices notices = new RecordedNotices();

        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a", "agent-b")) {
            final AgentSelection selection = selection(installed);

            final StepOutcome<NotPreviewed> outcome = run(selection, notices);

            assertThat(outcome).isInstanceOf(StepOutcome.Ended.class);
            assertThat(selection.decision()).isSameAs(choice);
        }
        assertThat(notices.lines)
                .containsExactly(
                        "note           name an agent with --agent to include its hosts and"
                                + " refusals");
        assertThat(seen).containsExactly("consider", "reachable none");
    }

    @Test
    void anAgentNamedForTheRepositoryIsSaidWithItsProviderAndItsReach() {
        repositoryOption = "app";
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            choice =
                    new AgentChoice.Choice(
                            installed.require("agent-a"),
                            null,
                            "agent-a",
                            AgentChoice.Source.REPOSITORY,
                            List.of());
            provider = new SelectedProvider.Choice(null, null, null, "");
            final RecordedNotices notices = new RecordedNotices();

            final StepOutcome<NotPreviewed> outcome = run(selection(installed), notices);

            assertThat(outcome).isInstanceOf(StepOutcome.Ended.class);
            assertThat(notices.lines).containsExactly("agent agent-a, named by the project file");
            assertThat(seen).containsExactly("consider", "provider null", "reachable agent-a");
        }
    }

    @Test
    void anAgentThatIsNotInstalledRefusesWithTheChoicesDetailAndSaysNothingMade() {
        choice =
                new AgentChoice.Choice(
                        null,
                        AgentChoice.AgentRefusal.UNKNOWN_AGENT,
                        "No agent named 'x' is installed. Found: none",
                        AgentChoice.Source.OPTION,
                        List.of());

        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            final StartResult.Refused refused =
                    refusal(run(selection(installed), new RecordedNotices()));

            assertThat(refused.reason()).isEqualTo(StartRefusal.AGENT_REFUSED);
            assertThat(refused.detail())
                    .containsExactly("No agent named 'x' is installed. Found: none");
            assertThat(refused.nothingCreated()).isFalse();
        }
        assertThat(seen).containsExactly("consider");
    }

    @Test
    void subagentsTheAgentCannotHoldRefuseWithTheLinesTheCheckSaidAlready() {
        subagentsRefused = true;
        final RecordedNotices notices = new RecordedNotices();
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            choice =
                    new AgentChoice.Choice(
                            installed.require("agent-a"),
                            null,
                            "agent-a",
                            AgentChoice.Source.OPTION,
                            List.of());

            final StartResult.Refused refused = refusal(run(selection(installed), notices));

            assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
            assertThat(refused.detail()).isEmpty();
        }
        assertThat(notices.lines)
                .containsExactly("agent agent-a, named with --agent", "subagents marker");
        assertThat(seen).as("nothing after it is asked").containsExactly("consider");
    }

    @Test
    void anEffortTheAgentDoesNotListRefusesAsWrongUse() {
        effortRefused = true;
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            choice =
                    new AgentChoice.Choice(
                            installed.require("agent-a"),
                            null,
                            "agent-a",
                            AgentChoice.Source.OPTION,
                            List.of());

            final StartResult.Refused refused =
                    refusal(run(selection(installed), new RecordedNotices()));

            assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
            assertThat(refused.detail()).isEmpty();
        }
    }

    @Test
    void aProviderTheRunCannotUseRefusesAsAnAgentMatterWithItsDetail() {
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            choice =
                    new AgentChoice.Choice(
                            installed.require("agent-a"),
                            null,
                            "agent-a",
                            AgentChoice.Source.OPTION,
                            List.of());
            provider =
                    new SelectedProvider.Choice(
                            null,
                            SelectedProvider.Refusal.UNKNOWN_PROVIDER,
                            "nowhere",
                            "provider marker");

            final StartResult.Refused refused =
                    refusal(run(selection(installed), new RecordedNotices()));

            assertThat(refused.reason()).isEqualTo(StartRefusal.AGENT_REFUSED);
            assertThat(refused.detail()).containsExactly("provider marker");
        }
    }

    @Test
    void aModelTheStartRefusesRefusesTheDryRunBeforeTheReachIsReported() {
        modelRefused = true;
        try (InstalledAgents installed = DescribedAgents.installed(dir, "agent-a")) {
            choice =
                    new AgentChoice.Choice(
                            installed.require("agent-a"),
                            null,
                            "agent-a",
                            AgentChoice.Source.OPTION,
                            List.of());
            provider = new SelectedProvider.Choice(null, null, null, "");

            final StartResult.Refused refused =
                    refusal(run(selection(installed), new RecordedNotices()));

            assertThat(refused.reason()).isEqualTo(StartRefusal.AGENT_REFUSED);
            assertThat(refused.detail()).isEmpty();
        }
        assertThat(seen).noneMatch(line -> line.startsWith("reachable"));
    }
}
