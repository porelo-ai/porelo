package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests {@link RequestCheck} alone, over hand-built requests and fake ports. */
class RequestCheckTest {

    private static LaunchRequest.Builder request() {
        return LaunchRequest.builder()
                .task("marker")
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
                .minutes(60);
    }

    private static LaunchParts parts(
            final Optional<String> missingInit, final Optional<String> filterRule) {
        return parts(
                missingInit,
                (peer, text) -> filterRule,
                FeatureLocks.at(Path.of("/nonexistent-porelo-features")),
                false);
    }

    private static LaunchParts parts(
            final Optional<String> missingInit,
            final GivenScreen.Filter filter,
            final FeatureLocks features,
            final boolean hostForge) {
        return new LaunchParts(
                () -> missingInit,
                () -> filter,
                file -> {
                    throw new AssertionError("a request check reads no project file");
                },
                name -> {
                    throw new AssertionError("a request check resolves no project");
                },
                (task, project) -> {
                    throw new AssertionError("a request check looks up no task");
                },
                (project, task) -> {
                    throw new AssertionError("a request check judges no task name");
                },
                features,
                () -> hostForge);
    }

    /** The features' directory of a machine with the filter and the forge installed. */
    private static FeatureLocks installed(final Path directory) throws IOException {
        for (final String feature : List.of("filter", "forge")) {
            Files.createFile(directory.resolve(feature + ".lock"));
            Files.createDirectory(directory.resolve(feature + ".d"));
        }
        return FeatureLocks.at(directory);
    }

    private static StepOutcome<Requested> checkWith(
            final LaunchRequest request, final FeatureLocks features, final boolean hostForge) {
        return new RequestCheck(
                        parts(
                                Optional.empty(),
                                (peer, text) -> Optional.empty(),
                                features,
                                hostForge))
                .run(new Requested(request), new Silent());
    }

    @Test
    void aStartWhileTheFilterIsBeingTakenOutIsRefusedSayingSo(@TempDir Path dir) throws Exception {
        final FeatureLocks features = installed(dir);
        final var removal = (FeatureLocks.Taken) features.take("filter");
        final StartResult.Refused refused;
        try (AutoCloseable taken = removal.lock()) {
            refused = refusedBy(checkWith(request().build(), features, false));
        }

        assertThat(refused.reason()).isEqualTo(StartRefusal.FILTER_BEING_TAKEN_OUT);
        assertThat(refused.reason().exitCode()).isEqualTo(75);
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(refused.detail())
                .singleElement()
                .asString()
                .contains("message filter is being taken out");
    }

    @Test
    void aStartWithAGivenFileWhileTheFilterIsBeingTakenOutIsRefusedForThatBeforeAnyScreening(
            @TempDir Path dir) throws Exception {
        final FeatureLocks features = installed(dir);
        final List<String> screened = new ArrayList<>();
        final var removal = (FeatureLocks.Taken) features.take("filter");
        final StartResult.Refused refused;
        try (AutoCloseable taken = removal.lock()) {
            refused =
                    refusedBy(
                            new RequestCheck(
                                            parts(
                                                    Optional.empty(),
                                                    (peer, text) -> {
                                                        screened.add(text);
                                                        return Optional.of("rejected");
                                                    },
                                                    features,
                                                    false))
                                    .run(
                                            new Requested(
                                                    request()
                                                            .given(Map.of("notes.txt", "marker"))
                                                            .build()),
                                            new Silent()));
        }

        assertThat(refused.reason()).isEqualTo(StartRefusal.FILTER_BEING_TAKEN_OUT);
        assertThat(screened).as("the filter being taken out is not asked").isEmpty();
    }

    @Test
    void aStartWithTheFilterInstalledAndFreeGoesOnAndHoldsNothingAfter(@TempDir Path dir)
            throws Exception {
        final FeatureLocks features = installed(dir);
        final LaunchRequest asked = request().build();

        assertThat(checkWith(asked, features, true))
                .isEqualTo(new StepOutcome.GoOn<>(new Requested(asked)));
        assertThat(dir.resolve("filter.d"))
                .as("a hold for one request writes no record")
                .isEmptyDirectory();
        final var taken = features.take("filter");
        assertThat(taken)
                .as("the start's hold ended with its check")
                .isInstanceOf(FeatureLocks.Taken.class);
        ((FeatureLocks.Taken) taken).lock().close();
    }

    @Test
    void aStartWithTheFilterNotInstalledGoesOnAsBefore(@TempDir Path dir) {
        final LaunchRequest asked = request().build();

        assertThat(checkWith(asked, FeatureLocks.at(dir), true))
                .as("nothing it sends leaves, as before; the start itself is not refused")
                .isEqualTo(new StepOutcome.GoOn<>(new Requested(asked)));
    }

    @Test
    void aStartWithTheFiltersAdapterMissingAndAGivenFileIsRefusedAsUnscreened(@TempDir Path dir) {
        final StartResult.Refused refused =
                refusedBy(
                        new RequestCheck(
                                        parts(
                                                Optional.empty(),
                                                (peer, text) -> {
                                                    throw new IOException(
                                                            "no message filter is installed");
                                                },
                                                FeatureLocks.at(dir),
                                                false))
                                .run(
                                        new Requested(
                                                request()
                                                        .given(Map.of("notes.txt", "marker"))
                                                        .build()),
                                        new Silent()));

        assertThat(refused.reason())
                .as("never given unscreened: the filter's adapter and its lock file are missing")
                .isEqualTo(StartRefusal.GIVEN_UNSCREENED);
    }

    @Test
    void aStartOnAHostWhileItsForgeIsBeingTakenOutIsRefusedSayingSo(@TempDir Path dir)
            throws Exception {
        final FeatureLocks features = installed(dir);
        final var removal = (FeatureLocks.Taken) features.take("forge");
        try (AutoCloseable taken = removal.lock()) {
            final StartResult.Refused refused =
                    refusedBy(checkWith(request().build(), features, true));
            assertThat(refused.reason()).isEqualTo(StartRefusal.FORGE_BEING_TAKEN_OUT);
            assertThat(refused.reason().exitCode()).isEqualTo(75);
            assertThat(refused.detail())
                    .singleElement()
                    .asString()
                    .contains("forge is being taken out");

            final LaunchRequest asked = request().build();
            assertThat(checkWith(asked, features, false))
                    .as("a machine whose tasks take no host forge token does not ask the forge")
                    .isEqualTo(new StepOutcome.GoOn<>(new Requested(asked)));
        }
    }

    private static StepOutcome<Requested> check(
            final LaunchRequest request,
            final Optional<String> missingInit,
            final Optional<String> filterRule) {
        return new RequestCheck(parts(missingInit, filterRule))
                .run(new Requested(request), new Silent());
    }

    private static StartResult.Refused refusedBy(final StepOutcome<Requested> outcome) {
        assertThat(outcome).isInstanceOf(StepOutcome.Refused.class);
        return ((StepOutcome.Refused<Requested>) outcome).refusal();
    }

    @Test
    void aRequestWithNothingWrongGoesOnUnchanged() {
        final LaunchRequest asked = request().build();

        final StepOutcome<Requested> outcome = check(asked, Optional.empty(), Optional.empty());

        assertThat(outcome).isEqualTo(new StepOutcome.GoOn<>(new Requested(asked)));
    }

    @Test
    void aBadShortNameIsRefusedAsWrongUse() {
        final StartResult.Refused refused =
                refusedBy(
                        check(
                                request().shortName("Not A Short Name!").build(),
                                Optional.empty(),
                                Optional.empty()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.nothingCreated()).isFalse();
        assertThat(refused.detail()).hasSize(1);
        assertThat(refused.detail().getFirst()).startsWith("--short: ");
    }

    @Test
    void aRequestWithTwoFaultsIsRefusedForTheOneCheckedFirst() {
        final LaunchRequest asked =
                request()
                        .shortName("Not A Short Name!")
                        .allRepositories(true)
                        .repository("r")
                        .build();

        final StartResult.Refused refused =
                refusedBy(check(asked, Optional.empty(), Optional.empty()));

        assertThat(refused.detail()).hasSize(1);
        assertThat(refused.detail().getFirst())
                .as("the short name is checked before the repositories")
                .startsWith("--short: ");
    }

    @Test
    void aSessionEndFaultBesideAMachineNotSetUpIsRefusedForTheSessionEnd() {
        final LaunchRequest asked = request().keep(false).stopOnExit(true).build();

        final StartResult.Refused refused =
                refusedBy(
                        check(
                                asked,
                                Optional.of("the container helper is missing"),
                                Optional.empty()));

        assertThat(refused.reason())
                .as("the options are judged before the machine is asked")
                .isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).containsExactly(asked.sessionEndRefusal());
    }

    @Test
    void readOnlyBesideAllRepositoriesIsRefusedForTheReadOnly() {
        final LaunchRequest asked = request().readOnly(true).allRepositories(true).build();

        final StartResult.Refused refused =
                refusedBy(check(asked, Optional.empty(), Optional.empty()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail())
                .containsExactly(
                        "--read-only works on one repository read only and with no gate, so it takes no"
                                + " --all-repositories");
    }

    @Test
    void allRepositoriesBesideARepositoryIsRefused() {
        final LaunchRequest asked = request().allRepositories(true).repository("r").build();

        final StartResult.Refused refused =
                refusedBy(check(asked, Optional.empty(), Optional.empty()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).containsExactly(asked.allRepositoriesRefusal());
    }

    @Test
    void readOnlyBesideNoGateIsRefused() {
        final LaunchRequest asked = request().readOnly(true).noGate(true).build();

        final StartResult.Refused refused =
                refusedBy(check(asked, Optional.empty(), Optional.empty()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).containsExactly(asked.readOnlyRefusal());
        assertThat(refused.detail().getFirst()).isNotBlank();
    }

    @Test
    void aResultFileThatIsNoFileNameIsRefused() {
        final LaunchRequest asked = request().result("../escape").build();

        final StartResult.Refused refused =
                refusedBy(check(asked, Optional.empty(), Optional.empty()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).containsExactly(asked.resultRefusal());
        assertThat(refused.detail().getFirst()).startsWith("--result: ");
    }

    @Test
    void aGivenFileThatIsNoFileNameIsRefused() {
        final LaunchRequest asked = request().given(Map.of("../escape", "text")).build();

        final StartResult.Refused refused =
                refusedBy(check(asked, Optional.empty(), Optional.empty()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).containsExactly(asked.givenRefusal());
        assertThat(refused.detail().getFirst()).startsWith("--given: ");
    }

    @Test
    void aGivenFileTheFilterWithholdsStopsTheStartNamingTheFileAlone() {
        final LaunchRequest asked = request().given(Map.of("notes.txt", "marker")).build();

        final StartResult.Refused refused =
                refusedBy(check(asked, Optional.empty(), Optional.of("a rule")));

        assertThat(refused.reason()).isEqualTo(StartRefusal.GIVEN_WITHHELD);
        assertThat(refused.given()).isEqualTo("notes.txt");
        assertThat(refused.nothingCreated()).isTrue();
        assertThat(refused.detail())
                .containsExactly("--given: notes.txt was withheld by the message filter");
    }

    @Test
    void aGivenFileIsNotScreenedWhenTheRequestAsksNotTo() {
        final LaunchRequest asked =
                request().given(Map.of("notes.txt", "marker")).screenGiven(false).build();

        final StepOutcome<Requested> outcome =
                check(asked, Optional.empty(), Optional.of("a rule"));

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
    }

    @Test
    void aSessionEndThatCannotGoWithTheRequestIsRefused() {
        final LaunchRequest asked = request().keep(false).stopOnExit(true).build();

        final StartResult.Refused refused =
                refusedBy(check(asked, Optional.empty(), Optional.empty()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.WRONG_USE);
        assertThat(refused.detail()).containsExactly(asked.sessionEndRefusal());
        assertThat(refused.detail().getFirst()).contains("--stop-on-exit");
    }

    @Test
    void aMachineNotSetUpIsRefusedWithWhatItLacks() {
        final StartResult.Refused refused =
                refusedBy(
                        check(
                                request().build(),
                                Optional.of("the container helper is missing"),
                                Optional.empty()));

        assertThat(refused.reason()).isEqualTo(StartRefusal.NOT_SET_UP);
        assertThat(refused.nothingCreated()).isFalse();
        assertThat(refused.detail()).containsExactly("the container helper is missing");
    }

    @Test
    void aDryRunDoesNotAskWhetherTheMachineIsSetUp() {
        final StepOutcome<Requested> outcome =
                check(
                        request().dryRun(true).build(),
                        Optional.of("the container helper is missing"),
                        Optional.empty());

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
    }

    @Test
    void aRefusalSaysNothingAsANotice() {
        final Silent notices = new Silent();

        new RequestCheck(parts(Optional.of("missing"), Optional.empty()))
                .run(new Requested(request().build()), notices);

        assertThat(notices.said).isEmpty();
    }

    /** Takes the notices a step says. */
    private static final class Silent implements StartNotices {

        final List<Notice> said = new ArrayList<>();

        @Override
        public void notice(final Notice notice) {
            said.add(notice);
        }

        @Override
        public void ended(final StartResult result) {}
    }

    @Test
    void aStartOnLandedWorkTakesNothingThatSettlesItsBaseOtherwise() {
        // Harm: one of the two bases would win unseen, and the task work on the wrong state.
        final LandedBase landed = new LandedBase("a", null, null);
        final Map<String, LaunchRequest.Builder> beside = new java.util.LinkedHashMap<>();
        beside.put("--from", request().base(org.fuin.porelo.app.model.TaskBase.named("main")));
        beside.put("--upstream", request().upstream("https://forge.example/a/b.git"));
        beside.put("--no-gate", request().noGate(true));
        beside.put("--all-repositories", request().allRepositories(true));
        beside.put("--read-only", request().readOnly(true));
        beside.put("--source", request().checkout(new NewCheckout("/f", "c")));
        beside.forEach(
                (option, asked) -> {
                    final StartResult.Refused refused =
                            refusedBy(
                                    checkWith(
                                            asked.fromLanded(landed).build(),
                                            FeatureLocks.at(
                                                    Path.of("/nonexistent-porelo-features")),
                                            false));
                    assertThat(refused.reason()).as(option).isEqualTo(StartRefusal.WRONG_USE);
                    assertThat(refused.detail())
                            .containsExactly(LaunchRequest.landedBeside(option));
                });
        assertThat(
                        request()
                                .base(new org.fuin.porelo.app.model.TaskBase("main", "CHECKOUT"))
                                .fromLanded(landed)
                                .build()
                                .landedRefusal())
                .as("the branch of the caller's checkout is no choice of the caller's")
                .isNull();
    }

    @Test
    void aStartThatGoesOnInAPullRequestTakesNothingThatSettlesItsBranchOrBaseOtherwise() {
        // Harm: the named branch or base would win or lose unseen, and the work go elsewhere.
        final Map<String, LaunchRequest.Builder> beside = new java.util.LinkedHashMap<>();
        beside.put("--from", request().base(org.fuin.porelo.app.model.TaskBase.named("main")));
        beside.put(
                "landed work to start on", request().fromLanded(new LandedBase("a", null, null)));
        beside.put("--branch", request().branch("porelo/x"));
        beside.put("--upstream", request().upstream("https://forge.example/a/b.git"));
        beside.put("--no-gate", request().noGate(true));
        beside.put("--all-repositories", request().allRepositories(true));
        beside.put("--read-only", request().readOnly(true));
        beside.put("--source", request().checkout(new NewCheckout("/f", "c")));
        beside.put("--online", request().online(true));
        beside.forEach(
                (option, asked) -> {
                    final StartResult.Refused refused =
                            refusedBy(
                                    checkWith(
                                            asked.goesOnIn("https://forge.example/a/b/pull/7")
                                                    .build(),
                                            FeatureLocks.at(
                                                    Path.of("/nonexistent-porelo-features")),
                                            false));
                    assertThat(refused.reason()).as(option).isEqualTo(StartRefusal.WRONG_USE);
                    assertThat(refused.detail())
                            .containsExactly(LaunchRequest.goesOnInBeside(option));
                });
        assertThat(
                        request()
                                .base(new org.fuin.porelo.app.model.TaskBase("main", "CHECKOUT"))
                                .goesOnIn("https://forge.example/a/b/pull/7")
                                .build()
                                .goesOnInRefusal())
                .as("the branch of the caller's checkout is no choice of the caller's")
                .isNull();
    }
}
