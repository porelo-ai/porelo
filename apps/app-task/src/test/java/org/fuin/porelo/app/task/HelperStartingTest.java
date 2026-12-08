package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.agent.api.ContainerFile;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectReader;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests {@link HelperStarting} alone, over fake ports. */
class HelperStartingTest {

    private static final Project PROJECT =
            ProjectReader.read(
                    new java.io.StringReader(
                            """
                            project:
                              name: "uc"
                              security_class: "guarded"
                            image:
                              from: "ubuntu:24.04"
                            """),
                    "test");

    private static final Repository APP = new Repository("app", null, "");

    private final List<String> seen = new ArrayList<>();

    private boolean toolSettingsPlaced = true;

    private boolean buildsWatched = true;

    private boolean clearanceStarted = true;

    private HelpersToStart input() {
        return new HelpersToStart(
                PROJECT, APP, null, List.of(), null, null, false, null, null, false);
    }

    private StepOutcome<HelpersStarted> start(final RecordedNotices notices) throws Exception {
        return new HelperStarting(
                        new HelperStarting.Ports() {
                            @Override
                            public boolean placeToolSettings(
                                    final List<ContainerFile> files, final StartNotices said) {
                                seen.add("tools");
                                return toolSettingsPlaced;
                            }

                            @Override
                            public @Nullable List<ContainerFile> placeAgentFiles(
                                    final StartNotices said) {
                                seen.add("agent files");
                                return List.of();
                            }

                            @Override
                            public void started() {
                                seen.add("started");
                            }

                            @Override
                            public boolean startRelay(
                                    final CredentialWiring.CredentialPlumbing plumbing,
                                    final boolean needsRelay) {
                                throw new AssertionError("no plumbing");
                            }

                            @Override
                            public boolean startRepositoryRelay(
                                    final CredentialWiring.RepositoryPlumbing repositories) {
                                throw new AssertionError("no repositories");
                            }

                            @Override
                            public @Nullable Builds hostBuilds(final Project project) {
                                return null;
                            }

                            @Override
                            public boolean startBuilds(
                                    final Project project,
                                    final Repository repository,
                                    final @Nullable Builds hostBuilds) {
                                seen.add("builds");
                                return buildsWatched;
                            }

                            @Override
                            public void certifiersKept(
                                    final TaskCertification.Issued issued,
                                    final Project project,
                                    final Repository repository) {
                                throw new AssertionError("not issued");
                            }

                            @Override
                            public boolean startGate(
                                    final TaskWorkspace workspace,
                                    final TaskCertification.@Nullable Issued issued,
                                    final Project project,
                                    final Repository repository,
                                    final @Nullable Builds hostBuilds,
                                    final boolean watched) {
                                throw new AssertionError("no workspace");
                            }

                            @Override
                            public boolean prepareWorkspace(final TaskWorkspace workspace) {
                                throw new AssertionError("no workspace");
                            }

                            @Override
                            public void startMcp(
                                    final McpWiring.Endpoint mcp, final StartNotices said) {
                                throw new AssertionError("no endpoint");
                            }

                            @Override
                            public boolean placeWorkspaceFiles(
                                    final List<ContainerFile> inWorkspace,
                                    final StartNotices said) {
                                seen.add("workspace files");
                                return true;
                            }

                            @Override
                            public boolean startClearance(final Project project) {
                                seen.add("clearance");
                                return clearanceStarted;
                            }

                            @Override
                            public StartResult setupFailed() {
                                seen.add("set-up failed");
                                return new StartResult.Failed(StartRefusal.SETUP_FAILED, List.of());
                            }
                        })
                .run(input(), notices);
    }

    @Test
    void everyHelperThatComesUpGoesOnInTheOrderOfTheStart() throws Exception {
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<HelpersStarted> outcome = start(notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(seen)
                .containsExactly(
                        "tools",
                        "agent files",
                        "started",
                        "builds",
                        "workspace files",
                        "clearance");
        assertThat(notices.lines).hasSize(1);
        assertThat(notices.lines.get(0)).isBlank();
    }

    @Test
    void aClearanceWatcherThatDidNotComeUpEndsTheStartAsASetUpThatFailed() throws Exception {
        clearanceStarted = false;

        final StepOutcome<HelpersStarted> outcome = start(new RecordedNotices());

        assertThat(outcome).isInstanceOf(StepOutcome.Ended.class);
        final StartResult result = ((StepOutcome.Ended<HelpersStarted>) outcome).result();
        assertThat(result).isInstanceOf(StartResult.Failed.class);
        assertThat(((StartResult.Failed) result).reason()).isEqualTo(StartRefusal.SETUP_FAILED);
        assertThat(seen).last().isEqualTo("set-up failed");
    }

    @Test
    void toolSettingsThatCouldNotBePlacedStartNoHelperAtAll() throws Exception {
        toolSettingsPlaced = false;

        final StepOutcome<HelpersStarted> outcome = start(new RecordedNotices());

        assertThat(outcome).isInstanceOf(StepOutcome.Ended.class);
        assertThat(seen).containsExactly("tools", "set-up failed");
    }
}
