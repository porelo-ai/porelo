package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.ContainerFile;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.testing.FakeCommandRunner;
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

    private boolean relayStarted = true;

    private boolean repositoryRelayStarted = true;

    private boolean gateStarted = true;

    private boolean workspacePrepared = true;

    private boolean startsFromBranch;

    private boolean withWorkspace;

    private boolean withPlumbing;

    private boolean withRepositories;

    private boolean withMcp;

    private TaskCertification.@Nullable Issued issued;

    private TaskCertification.@Nullable Issued gateIssued;

    private HelpersToStart input() {
        final Path dir = Path.of("run");
        return new HelpersToStart(
                PROJECT,
                APP,
                withWorkspace
                        ? TaskWorkspace.gated(
                                new GitGate(
                                        new FakeCommandRunner(),
                                        dir.resolve("mirror.git"),
                                        GateMode.GATEKEEPING,
                                        null),
                                "127.0.0.1")
                        : null,
                List.of(),
                withPlumbing
                        ? new CredentialWiring.CredentialPlumbing(
                                dir.resolve("vault.sock"), "api.example", Map.of(), false, false)
                        : null,
                withRepositories
                        ? new CredentialWiring.RepositoryPlumbing(
                                dir.resolve("repo.sock"), Map.of())
                        : null,
                withPlumbing,
                issued,
                withMcp
                        ? new McpWiring.Endpoint(
                                "porelo-uc-t",
                                dir.resolve("mcp"),
                                dir.resolve("mcp.sock"),
                                dir.resolve("daemon.sock"),
                                "t0k3n")
                        : null,
                startsFromBranch);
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
                                seen.add("relay");
                                return relayStarted;
                            }

                            @Override
                            public boolean startRepositoryRelay(
                                    final CredentialWiring.RepositoryPlumbing repositories) {
                                seen.add("repository relay");
                                return repositoryRelayStarted;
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
                                seen.add("certifiers kept");
                            }

                            @Override
                            public boolean startGate(
                                    final TaskWorkspace workspace,
                                    final TaskCertification.@Nullable Issued issued,
                                    final Project project,
                                    final Repository repository,
                                    final @Nullable Builds hostBuilds,
                                    final boolean watched) {
                                seen.add("gate");
                                gateIssued = issued;
                                return gateStarted;
                            }

                            @Override
                            public boolean prepareWorkspace(final TaskWorkspace workspace) {
                                seen.add("prepare");
                                return workspacePrepared;
                            }

                            @Override
                            public void startMcp(
                                    final McpWiring.Endpoint mcp, final StartNotices said) {
                                seen.add("mcp");
                                said.notice(Notice.said("mcp       " + mcp.socket()));
                            }

                            @Override
                            public boolean placeWorkspaceFiles(
                                    final List<ContainerFile> inWorkspace,
                                    final StartNotices said) {
                                seen.add("workspace files");
                                said.notice(Notice.said("files"));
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
        assertThat(notices.lines).hasSize(2);
        assertThat(notices.lines.get(1)).isBlank();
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

    @Test
    void aRelayThatDidNotComeUpEndsTheStartBeforeAnyLaterHelper() throws Exception {
        withPlumbing = true;
        relayStarted = false;

        final StepOutcome<HelpersStarted> outcome = start(new RecordedNotices());

        assertThat(outcome).isInstanceOf(StepOutcome.Ended.class);
        assertThat(seen)
                .containsExactly("tools", "agent files", "started", "relay", "set-up failed");
    }

    @Test
    void aRepositoryRelayThatDidNotComeUpEndsTheStartBeforeTheBuildsWatch() throws Exception {
        withRepositories = true;
        repositoryRelayStarted = false;

        final StepOutcome<HelpersStarted> outcome = start(new RecordedNotices());

        assertThat(outcome).isInstanceOf(StepOutcome.Ended.class);
        assertThat(seen)
                .containsExactly(
                        "tools", "agent files", "started", "repository relay", "set-up failed");
    }

    @Test
    void aGateThatDidNotComeUpEndsTheStartBeforeTheWorkspaceIsPrepared() throws Exception {
        withWorkspace = true;
        gateStarted = false;

        final StepOutcome<HelpersStarted> outcome = start(new RecordedNotices());

        assertThat(outcome).isInstanceOf(StepOutcome.Ended.class);
        assertThat(seen)
                .containsExactly(
                        "tools", "agent files", "started", "builds", "gate", "set-up failed");
    }

    @Test
    void aWorkspaceThatCouldNotBePreparedGoesOnForAStartNotFromABranch() throws Exception {
        withWorkspace = true;
        workspacePrepared = false;

        final StepOutcome<HelpersStarted> outcome = start(new RecordedNotices());

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(seen)
                .containsExactly(
                        "tools",
                        "agent files",
                        "started",
                        "builds",
                        "gate",
                        "prepare",
                        "workspace files",
                        "clearance");
    }

    @Test
    void aWorkspaceThatCouldNotBePreparedEndsAStartFromABranch() throws Exception {
        withWorkspace = true;
        workspacePrepared = false;
        startsFromBranch = true;

        final StepOutcome<HelpersStarted> outcome = start(new RecordedNotices());

        assertThat(outcome).isInstanceOf(StepOutcome.Ended.class);
        assertThat(seen)
                .containsExactly(
                        "tools",
                        "agent files",
                        "started",
                        "builds",
                        "gate",
                        "prepare",
                        "set-up failed");
    }

    @Test
    void aCertifiedTaskWithoutAWorkspaceHasItsCertifiersKeptAndNoGate() throws Exception {
        issued = IssuedFixture.issued();

        start(new RecordedNotices());

        assertThat(seen)
                .containsExactly(
                        "tools",
                        "agent files",
                        "started",
                        "builds",
                        "certifiers kept",
                        "workspace files",
                        "clearance");
    }

    @Test
    void aWholeStartRunsEveryHelperInOrderAndSaysTheMcpLineBeforeTheWorkspacesFiles()
            throws Exception {
        withWorkspace = true;
        withPlumbing = true;
        withRepositories = true;
        withMcp = true;
        issued = IssuedFixture.issued();
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<HelpersStarted> outcome = start(notices);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(seen)
                .containsExactly(
                        "tools",
                        "agent files",
                        "started",
                        "relay",
                        "repository relay",
                        "builds",
                        "gate",
                        "prepare",
                        "mcp",
                        "workspace files",
                        "clearance");
        assertThat(gateIssued).as("the gate is given the certificate").isSameAs(issued);
        assertThat(notices.lines).hasSize(3);
        assertThat(notices.lines.get(0)).startsWith("mcp       ");
        assertThat(notices.lines.get(1)).isEqualTo("files");
        assertThat(notices.lines.get(2)).isBlank();
    }
}
