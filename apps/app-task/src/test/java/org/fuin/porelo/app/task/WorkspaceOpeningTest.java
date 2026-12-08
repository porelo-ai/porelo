package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.ProjectReader;
import org.fuin.porelo.core.project.Repository;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Tests {@link WorkspaceOpening} alone, over a hand-built input and fake ports. */
class WorkspaceOpeningTest {

    private static final Project PROJECT =
            ProjectReader.read(
                    new StringReader(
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

    private @Nullable String branchHeld;

    private @Nullable String earlier;

    private boolean startInstead;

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
                .dryRun(false)
                .clearance("deny")
                .keep(true)
                .minutes(60)
                .parameters(Map.of())
                .build();
    }

    private StepOutcome<WorkspaceOpened> open(
            final boolean gated,
            final @Nullable ProjectException previewRefusal,
            final RecordedNotices notices) {
        return new WorkspaceOpening(
                        new WorkspaceOpening.Ports() {
                            @Override
                            public void opening() {
                                seen.add("opening");
                            }

                            @Override
                            public @Nullable String branchHeld(final Project project) {
                                return branchHeld;
                            }

                            @Override
                            public @Nullable String forgeBranch() {
                                return "task/t";
                            }

                            @Override
                            public void branchTaken(final TaskLaunch.BranchTaken taken) {
                                seen.add("taken " + taken.task() + " " + taken.branch());
                            }

                            @Override
                            public @Nullable TaskWorkspace open(
                                    final Project project, final boolean wanted) {
                                seen.add("open " + wanted);
                                return null;
                            }

                            @Override
                            public boolean hostPresent() {
                                return false;
                            }

                            @Override
                            public List<String> certifiers(final Project project) {
                                return List.of();
                            }

                            @Override
                            public boolean canCertify(
                                    final Project project, final List<String> certifiers) {
                                return true;
                            }

                            @Override
                            public boolean startsUncertified(final StartNotices notices) {
                                return false;
                            }

                            @Override
                            public @Nullable String earlierRefusal() {
                                return earlier;
                            }

                            @Override
                            public boolean startsInstead(final String refusal) {
                                seen.add("instead " + refusal);
                                return startInstead;
                            }

                            @Override
                            public String followedCheckout(
                                    final TaskWorkspace workspace,
                                    final Path checkout,
                                    final String branch) {
                                throw new AssertionError("no workspace opened");
                            }

                            @Override
                            public @Nullable TaskBase startingBranch(
                                    final TaskWorkspace workspace,
                                    final Project project,
                                    final @Nullable TaskBase base) {
                                throw new AssertionError("no workspace opened");
                            }

                            @Override
                            public boolean secretsClean(
                                    final TaskWorkspace workspace,
                                    final Project settled,
                                    final String repository,
                                    final String branch) {
                                throw new AssertionError("no workspace opened");
                            }
                        })
                .run(
                        new WorkspaceToOpen(
                                request(), PROJECT, PROJECT, APP, gated, previewRefusal),
                        notices);
    }

    private static StartResult.Refused refusal(final StepOutcome<WorkspaceOpened> outcome) {
        assertThat(outcome).isInstanceOf(StepOutcome.Refused.class);
        return ((StepOutcome.Refused<WorkspaceOpened>) outcome).refusal();
    }

    @Test
    void aBranchAnotherTaskHoldsRefusesTheStartAndIsKeptForTheDaemon() {
        branchHeld = "the task's branch 'task/t' is marker's already";

        final StartResult.Refused refused = refusal(open(true, null, new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.BRANCH_TAKEN);
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(refused.detail()).containsExactly(branchHeld);
        assertThat(seen).containsExactly("opening", "taken t task/t");
    }

    @Test
    void aStartWithoutAGateOpensNothingAndGoesOnWithoutAWorkspace() {
        final StepOutcome<WorkspaceOpened> outcome = open(false, null, new RecordedNotices());

        final WorkspaceOpened opened = ((StepOutcome.GoOn<WorkspaceOpened>) outcome).value();
        assertThat(opened.workspace()).isNull();
        assertThat(opened.startingBranch()).isNull();
        assertThat(seen).containsExactly("open false");
    }

    @Test
    void earlierWorkOfTheNameRefusesTheStartAfterAskingForAnotherName() {
        earlier = "earlier work of 't' waits at the gate";

        final StartResult.Refused refused = refusal(open(true, null, new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.EARLIER_WORK);
        assertThat(refused.detail()).containsExactly(earlier);
        assertThat(seen).contains("instead " + earlier);
    }

    @Test
    void aPersonWhoTakesAnotherNameEndsTheStartForARetry() {
        earlier = "earlier work of 't' waits at the gate";
        startInstead = true;

        final StepOutcome<WorkspaceOpened> outcome = open(true, null, new RecordedNotices());

        assertThat(outcome).isInstanceOf(StepOutcome.Ended.class);
        assertThat(((StepOutcome.Ended<WorkspaceOpened>) outcome).result().exitCode())
                .isEqualTo(TaskLaunch.RETRY);
    }

    @Test
    void aRefusedPreviewWithNoWorkspaceRefusesTheSettingsAndNamesTheMirrorAge() {
        final StartResult.Refused refused =
                refusal(open(true, new ProjectException("mirror marker"), new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.SETTINGS_REFUSED);
        assertThat(refused.detail())
                .containsExactly("mirror marker", TaskImageNaming.MIRROR_IMAGE_AGE_DETAIL);
    }
}
