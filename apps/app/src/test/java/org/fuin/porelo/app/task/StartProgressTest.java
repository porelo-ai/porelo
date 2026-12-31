package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.model.StartStep.State;
import org.fuin.porelo.app.model.StartStep.Step;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.task.StartProgress.Taken;
import org.junit.jupiter.api.Test;

/**
 * Tests how far a start is said to be. Harm: a bar that goes back or stands still while work is
 * done, or a time left that is made up, has a person stop a start that goes well.
 */
class StartProgressTest {

    private static final double NEAR = 1e-9;

    private long nanos = 7;

    private void pass(final long ms) {
        nanos += ms * 1_000_000;
    }

    private StartProgress after(final Taken... before) {
        return new StartProgress(List.of(before), () -> nanos);
    }

    private static Taken steps(final Map<Step, Long> steps) {
        return new Taken(steps, Map.of());
    }

    private static StartStep event(final Step step, final State state) {
        return new StartStep(step, state, "", "", "");
    }

    private static void started(final StartProgress progress, final Step step) {
        progress.step(event(step, State.STARTED));
    }

    private static void done(final StartProgress progress, final Step step) {
        progress.step(event(step, State.DONE));
    }

    @Test
    void withoutAMeasuredStartEveryStepWeighsTheSameAndNoTimeIsSaid() {
        final StartProgress progress = after();

        assertThat(progress.share()).isZero();
        started(progress, Step.SOURCE);
        done(progress, Step.SOURCE);

        assertThat(progress.share()).as("two of nine, one of them skipped").isEqualTo(2d / 9);
        assertThat(progress.secondsLeft()).as("nothing was measured").isNull();
    }

    @Test
    void aStepWeighsTheMedianOfItsKeptTimes() {
        final StartProgress progress =
                after(
                        steps(Map.of(Step.SOURCE, 1_000L, Step.IMAGE, 9_000L)),
                        steps(Map.of(Step.SOURCE, 1_000L, Step.IMAGE, 90_000L)),
                        steps(Map.of(Step.SOURCE, 1_000L, Step.IMAGE, 3_000L)));

        assertThat(progress.secondsLeft()).isEqualTo(10);
        started(progress, Step.SOURCE);
        done(progress, Step.SOURCE);

        assertThat(progress.share()).isCloseTo(0.1, within(NEAR));
        assertThat(progress.secondsLeft()).isEqualTo(9);
    }

    @Test
    void timeAloneMovesTheTimeLeftButNeverTheShare() {
        final StartProgress progress =
                after(steps(Map.of(Step.IMAGE, 10_000L, Step.HELPERS, 5_000L)));
        started(progress, Step.IMAGE);
        final double before = progress.share();

        pass(4_000);
        assertThat(progress.secondsLeft()).as("6 of the image, 5 of the helpers").isEqualTo(11);
        pass(60_000);
        assertThat(progress.secondsLeft())
                .as("a step longer than measured has nothing left, never less")
                .isEqualTo(5);
        assertThat(progress.share()).isEqualTo(before);
    }

    @Test
    void stepsTheStartSkipsCountAsDoneOnceALaterOneBegins() {
        final StartProgress progress =
                after(
                        steps(
                                Map.of(
                                        Step.SOURCE,
                                        4_000L,
                                        Step.CHECKS,
                                        4_000L,
                                        Step.HELPERS,
                                        2_000L)));

        started(progress, Step.HELPERS);

        assertThat(progress.share()).isCloseTo(0.8, within(NEAR));
        assertThat(progress.secondsLeft()).isEqualTo(2);
    }

    // A task that only reads joins its conversation first and fetches its repositories after.
    @Test
    void theRepositoriesFetchedAfterTheConversationAreStillToComeWhenItBegins() {
        final StartProgress progress =
                after(
                        new Taken(
                                Map.of(Step.CONVERSATION, 2_000L, Step.WORKSPACE, 8_000L),
                                Map.of("a", 2_000L, "b", 6_000L)));
        started(progress, Step.CONVERSATION);
        assertThat(progress.share()).as("the fetching is not taken for skipped").isZero();
        assertThat(progress.secondsLeft()).isEqualTo(10);
        done(progress, Step.CONVERSATION);
        started(progress, Step.WORKSPACE);
        assertThat(progress.share()).isCloseTo(0.2, within(NEAR));

        progress.reading(List.of("a", "b"));
        progress.counted(0, 2, null);
        progress.counted(1, 2, fetched("a"));
        assertThat(progress.share()).as("a quarter of the fetching").isCloseTo(0.4, within(NEAR));
        progress.counted(2, 2, fetched("b"));
        assertThat(progress.share()).isCloseTo(1, within(NEAR));
    }

    private static StartSteps.Fetched fetched(final String repository) {
        return new StartSteps.Fetched(repository, java.time.Duration.ofSeconds(3));
    }

    // Harm: times that ran side by side are added up, and the person waits for minutes that are
    // not to come.
    @Test
    void whileRepositoriesAreFetchedAtOnceTheStepsOwnTimeIsSharedAmongThem() {
        final StartProgress progress =
                after(
                        new Taken(
                                Map.of(Step.WORKSPACE, 20_000L, Step.IMAGE, 7_000L),
                                Map.of("a", 10_000L, "b", 20_000L, "c", 60_000L)));
        started(progress, Step.WORKSPACE);
        // The unknown one weighs the median of the others, 35.
        progress.reading(List.of("a", "new", "c", "b"));
        progress.counted(0, 4, null);

        assertThat(progress.secondsLeft()).as("the step and the image").isEqualTo(20 + 7);
        assertThat(progress.laterSeconds()).as("all four run now").isEqualTo(7);
        progress.counted(1, 4, fetched("c"));
        assertThat(progress.secondsLeft())
                .as("the longest ended first: 50 of 110 are left")
                .isEqualTo(10 + 7);
        progress.counted(4, 4, fetched("b"));
        assertThat(progress.taken().repositories())
                .as("each by its own time")
                .containsEntry("c", 3_000L)
                .containsEntry("b", 3_000L);
    }

    @Test
    void whatWaitsBehindTheRepositoriesThatRunDoesNotPassByWaiting() {
        final java.util.Map<String, Long> eight = new java.util.HashMap<>();
        final List<String> names =
                java.util.stream.IntStream.range(0, 8).mapToObj(each -> "r" + each).toList();
        names.forEach(name -> eight.put(name, 1_000L));
        final StartProgress progress = after(new Taken(Map.of(Step.WORKSPACE, 8_000L), eight));
        started(progress, Step.WORKSPACE);
        progress.reading(names);
        progress.counted(0, 8, null);

        assertThat(progress.laterSeconds()).as("two of eight have not begun").isEqualTo(2);
        progress.counted(1, 8, fetched("r3"));
        assertThat(progress.laterSeconds()).isEqualTo(1);
        assertThat(progress.secondsLeft()).isEqualTo(7);
    }

    @Test
    void repositoriesWithoutMeasuredTimesShareTheStepEqually() {
        final StartProgress progress = after();
        started(progress, Step.WORKSPACE);
        final double before = progress.share();
        progress.reading(List.of("a", "b"));
        progress.counted(0, 2, null);
        progress.counted(1, 2, fetched("a"));

        assertThat(progress.share() - before).isCloseTo(0.5 / 9, within(NEAR));
    }

    @Test
    void theShareNeverGoesBackWhenAStartBeginsAgain() {
        final StartProgress progress = after();
        started(progress, Step.IMAGE);
        final double before = progress.share();
        progress.step(event(Step.IMAGE, State.FAILED));
        started(progress, Step.SOURCE);

        assertThat(progress.share()).isEqualTo(before);
    }

    @Test
    void aStepThatFailedIsNotDoneAndLeavesNoTime() {
        final StartProgress progress =
                after(steps(Map.of(Step.IMAGE, 5_000L, Step.HELPERS, 5_000L)));
        started(progress, Step.IMAGE);
        progress.step(event(Step.IMAGE, State.FAILED));

        assertThat(progress.share()).isZero();
        assertThat(progress.secondsLeft()).as("nothing comes after a failure").isNull();
    }

    @Test
    void oneSourceOfACheckoutDoesNotEndTheCheckout() {
        final StartProgress progress =
                after(steps(Map.of(Step.CHECKOUT, 5_000L, Step.SOURCE, 5_000L)));
        progress.step(new StartStep(Step.CHECKOUT, State.STARTED, "", "", "", "", "one"));
        pass(1_000);
        progress.step(new StartStep(Step.CHECKOUT, State.DONE, "", "", "", "", "one"));

        assertThat(progress.share()).as("another source may follow").isZero();
        assertThat(progress.secondsLeft()).isEqualTo(9);
        started(progress, Step.SOURCE);
        assertThat(progress.share()).isCloseTo(0.5, within(NEAR));
    }

    @Test
    void aCountThatDoesNotFitItsRepositoriesIsPassedOver() {
        final StartProgress progress = after();
        started(progress, Step.WORKSPACE);
        final double before = progress.share();
        progress.counted(0, 0, null);
        progress.counted(1, 2, fetched("a"));
        progress.reading(List.of("a", "b"));
        progress.counted(3, 2, null);

        assertThat(progress.share()).isEqualTo(before);
    }
}
