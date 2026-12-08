package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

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
        return new LaunchParts(
                () -> missingInit,
                () -> (peer, text) -> filterRule,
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
                });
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
}
