package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.GateMode;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.testing.FakeCommandRunner;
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

    private boolean opens;

    private boolean host;

    private boolean certifiable = true;

    private boolean startsUncertified;

    private @Nullable TaskBase requested;

    private String behind = "";

    private @Nullable String goesOnIn;

    private boolean online;

    private @Nullable RuntimeException branchRefused;

    private @Nullable TaskBase startsFrom;

    private boolean secretsClean = true;

    private List<SourceChecks.Check> checks = List.of();

    private List<String> sourceWarnings = List.of();

    private final Path mirror = Path.of("mirror.git");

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
                .base(requested)
                .goesOnIn(goesOnIn)
                .online(online)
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
                                return opens
                                        ? TaskWorkspace.gated(
                                                new GitGate(
                                                        new FakeCommandRunner(),
                                                        mirror,
                                                        GateMode.GATEKEEPING,
                                                        null),
                                                "127.0.0.1")
                                        : null;
                            }

                            @Override
                            public boolean hostPresent() {
                                return host;
                            }

                            @Override
                            public List<String> certifiers(final Project project) {
                                return List.of();
                            }

                            @Override
                            public boolean canCertify(
                                    final Project project, final List<String> certifiers) {
                                return certifiable;
                            }

                            @Override
                            public boolean startsUncertified(final StartNotices notices) {
                                seen.add("asked about uncertified");
                                return startsUncertified;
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
                                seen.add("followed " + checkout + " " + branch);
                                return behind;
                            }

                            @Override
                            public @Nullable TaskBase startingBranch(
                                    final TaskWorkspace workspace,
                                    final Project project,
                                    final @Nullable TaskBase base) {
                                seen.add("starting branch");
                                if (branchRefused != null) {
                                    throw branchRefused;
                                }
                                return startsFrom;
                            }

                            @Override
                            public boolean secretsClean(
                                    final TaskWorkspace workspace,
                                    final Project settled,
                                    final String repository,
                                    final TaskBase base) {
                                seen.add("secrets " + repository + " " + base.branch());
                                return secretsClean;
                            }

                            @Override
                            public SourceStart.Found sources(
                                    final TaskWorkspace workspace,
                                    final Project project,
                                    final Repository repository,
                                    final TaskBase base) {
                                seen.add("sources " + repository.name() + " " + base.branch());
                                return new SourceStart.Found("", checks, sourceWarnings);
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

    @Test
    void aStartThatGoesOnInAPullRequestNeverGoesOnWithoutItsGate() {
        // Harm: a shell in an empty workspace, taken for the pull request's.
        goesOnIn = "https://forge.example/a/b/pull/7";

        assertThat(refusal(open(true, null, new RecordedNotices())).reason())
                .isEqualTo(StartRefusal.GATE_NOT_OPEN);
    }

    // Harm: a task shown as online whose work nothing passes on.
    @Test
    void anOnlineStartNeverGoesOnWithoutItsGate() {
        online = true;

        assertThat(refusal(open(true, null, new RecordedNotices())).reason())
                .isEqualTo(StartRefusal.GATE_NOT_OPEN);
    }

    @Test
    void aPullRequestsBranchThatMovedOrCannotBeFetchedRefusesTheStart() {
        opens = true;
        goesOnIn = "https://forge.example/a/b/pull/7";
        branchRefused =
                new org.fuin.porelo.gate.GateException.PullRequestMoved("porelo/old", "a", "b");
        final StartResult.Refused moved = refusal(open(true, null, new RecordedNotices()));
        assertThat(moved.reason()).isEqualTo(StartRefusal.PULL_REQUEST_MOVED);
        assertThat(moved.reason().exitCode()).isEqualTo(65);
        assertThat(moved.nothingCreated()).isTrue();

        branchRefused = new org.fuin.porelo.gate.GateException("the forge is away");
        assertThat(refusal(open(true, null, new RecordedNotices())).reason())
                .isEqualTo(StartRefusal.GATE_NOT_OPEN);
    }

    @Test
    void aHostThatCanFindNoCertificateRefusesAfterAskingWhetherToGoOnWithoutOne() {
        opens = true;
        host = true;
        certifiable = false;

        assertThatThrownBy(() -> open(true, null, new RecordedNotices()))
                .isInstanceOf(TaskCertification.Refused.class);

        assertThat(seen).containsExactly("opening", "open true", "asked about uncertified");
    }

    @Test
    void aHostThatCanFindNoCertificateGoesOnOnceThePersonAgreedToStartWithoutOne() {
        opens = true;
        host = true;
        certifiable = false;
        startsUncertified = true;

        final StepOutcome<WorkspaceOpened> outcome = open(true, null, new RecordedNotices());

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
    }

    @Test
    void aStartFromTheCheckoutBringsTheMirrorUpAndWarnsOfWhatItIsBehind() {
        opens = true;
        final Path checkout = Path.of("checkout");
        requested = new TaskBase("main", "CHECKOUT", checkout);
        behind = "the mirror is 3 commits behind";
        startsFrom = requested;
        final RecordedNotices notices = new RecordedNotices();

        final StepOutcome<WorkspaceOpened> outcome = open(true, null, notices);

        assertThat(seen)
                .containsSubsequence(
                        "followed " + checkout + " main", "starting branch", "secrets app main");
        assertThat(notices.lines)
                .containsExactly(StartLines.PREFIX + behind, "starts from    main (your checkout)");
        final WorkspaceOpened opened = ((StepOutcome.GoOn<WorkspaceOpened>) outcome).value();
        assertThat(opened.workspace()).isNotNull();
        assertThat(opened.startingBranch()).isEqualTo(startsFrom);
    }

    @Test
    void aStartNotFromTheCheckoutDoesNotFollowIt() {
        opens = true;
        requested = new TaskBase("main", "FROM");
        startsFrom = requested;

        open(true, null, new RecordedNotices());

        assertThat(seen).noneMatch(line -> line.startsWith("followed"));
    }

    // Harm: the person is told the task starts from the mirror's commit, while it does not.
    @Test
    void aStartFromATasksBranchInTheCheckoutLeavesTheMirrorsBranchesAlone() {
        opens = true;
        requested = new TaskBase("porelo/earlier", "CHECKOUT", Path.of("checkout"));
        startsFrom = requested;

        open(true, null, new RecordedNotices());

        assertThat(seen).contains("starting branch").noneMatch(line -> line.startsWith("followed"));
    }

    @Test
    void aStartingBranchThatCannotBeStartedFromRefusesAsWrongUseAndReadsNoTree() {
        opens = true;
        branchRefused = new ProjectException("no branch 'gone' to start from");

        final StartResult.Refused refused = refusal(open(true, null, new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).containsExactly("no branch 'gone' to start from");
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(seen).noneMatch(line -> line.startsWith("secrets"));
    }

    @Test
    void landedWorkThatMovedRefusesWithAWordOfItsOwnBeforeAnyTreeIsRead(
            @org.junit.jupiter.api.io.TempDir final Path landedMirror) throws Exception {
        // Harm: the caller cannot tell work that moved, which it asks about again, from a mistake.
        opens = true;
        branchRefused = landedRefusal(landedMirror, null);
        assertThat(refusal(open(true, null, new RecordedNotices())).reason())
                .as("nothing landed")
                .isEqualTo(StartRefusal.WRONG_USE);

        final Path ref = landedMirror.resolve(GitGate.LANDED + "a/main");
        java.nio.file.Files.createDirectories(ref.getParent());
        java.nio.file.Files.writeString(ref, "b".repeat(40) + "\n");
        branchRefused = landedRefusal(landedMirror, "a".repeat(40));
        final StartResult.Refused refused = refusal(open(true, null, new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.LANDED_MOVED);
        assertThat(refused.reason().exitCode()).isEqualTo(65);
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(seen).noneMatch(line -> line.startsWith("secrets"));
    }

    private static RuntimeException landedRefusal(
            final Path mirror, final @Nullable String commit) {
        return org.assertj.core.api.Assertions.catchThrowableOfType(
                org.fuin.porelo.gate.LandedBaseRefused.class,
                () -> GitGate.landedBase(mirror, "t", "a", null, commit));
    }

    @Test
    void aTreeWithSecretsInItRefusesTheStartAndLeavesWhatWasMade() {
        opens = true;
        startsFrom = new TaskBase("main", "FROM");
        secretsClean = false;

        final StartResult.Refused refused = refusal(open(true, null, new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.SECRETS_FOUND);
        assertThat(refused.detail()).isEmpty();
        assertThat(refused.nothingCreated()).isFalse();
        assertThat(seen).contains("secrets app main");
    }

    @Test
    void aStartWithNoStartingBranchReadsNoTree() {
        opens = true;

        final StepOutcome<WorkspaceOpened> outcome = open(true, null, new RecordedNotices());

        assertThat(((StepOutcome.GoOn<WorkspaceOpened>) outcome).value().startingBranch()).isNull();
        assertThat(seen).noneMatch(line -> line.startsWith("secrets"));
    }

    private static SourceChecks.Check source(
            final String directory,
            final SourceChecks.Outcome outcome,
            final @Nullable Boolean pushChecked) {
        return new SourceChecks.Check(
                directory,
                "/srv/" + directory + ".git",
                "main",
                outcome,
                pushChecked,
                "why " + directory,
                null,
                null,
                "",
                "");
    }

    @Test
    void aSourceThatCannotTakePartRefusesTheStartBeforeAnyTreeIsRead() {
        opens = true;
        startsFrom = new TaskBase("main", "FROM");
        checks =
                List.of(
                        source("lib", SourceChecks.Outcome.ADDRESS_UNCONFIRMED, null),
                        source("ok", SourceChecks.Outcome.READY, false));

        final StartResult.Refused refused = refusal(open(true, null, new RecordedNotices()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.SOURCES_REFUSED);
        assertThat(refused.exitCode()).isEqualTo(65);
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(refused.detail()).containsExactly("'lib' from /srv/lib.git: why lib");
        assertThat(seen).contains("sources app main").noneMatch(line -> line.startsWith("secrets"));
    }

    @Test
    void theSourcesATaskWorksOnAreNamedAndAnUncheckedPushIsWarnedOf() {
        opens = true;
        startsFrom = new TaskBase("main", "FROM");
        checks =
                List.of(
                        source("lib", SourceChecks.Outcome.READY, true),
                        source("docs", SourceChecks.Outcome.READY, false));
        sourceWarnings = List.of("marker warning");
        final RecordedNotices notices = new RecordedNotices();

        assertThat(open(true, null, notices)).isInstanceOf(StepOutcome.GoOn.class);

        assertThat(notices.lines)
                .contains(
                        "source         lib from /srv/lib.git",
                        "source         docs from /srv/docs.git",
                        StartLines.PREFIX + "marker warning",
                        StartLines.PREFIX + "'docs': right to push not checked - why docs")
                .noneMatch(line -> line.contains("'lib': right to push"));
    }

    @Test
    void aRepositoryWithoutSubtreesSaysNothingMore() {
        opens = true;
        startsFrom = new TaskBase("main", "FROM");
        final RecordedNotices notices = new RecordedNotices();

        open(true, null, notices);

        assertThat(notices.lines).hasSize(1).first().asString().startsWith("starts from    main");
    }
}
