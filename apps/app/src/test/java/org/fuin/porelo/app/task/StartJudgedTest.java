package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.model.StartStep.Step;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.task.StartProgress.Taken;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests a whole start of a task that reads two repositories, told by its steps alone, and the one
 * after it. Harm: a step that never reaches the judging leaves the bar standing, and a start that
 * keeps wrong times spoils the time left of every one after it.
 */
class StartJudgedTest {

    @TempDir Path dir;

    private long nanos;

    private final List<Double> shares = new ArrayList<>();

    private final List<Long> left = new ArrayList<>();

    private StartProgress progress;

    private void pass(final long ms) {
        nanos += ms * 1_000_000;
    }

    private void look() {
        shares.add(progress.share());
        left.add(progress.secondsLeft());
    }

    private void start(final StartTimes times) {
        shares.clear();
        left.clear();
        progress = new StartProgress(times.of("shop"), () -> nanos);
        // What the start tells its reader is told after the judging, so both agree.
        final StartSteps steps = new StartSteps(step -> look()).judgedBy(progress);
        pass(500);
        steps.started(Step.SOURCE);
        pass(500);
        steps.started(Step.CHECKS);
        pass(1_000);
        steps.started(Step.CREDENTIALS);
        pass(1_000);
        steps.noConversation("none");
        steps.started(Step.WORKSPACE);
        steps.reading(List.of("front", "back"));
        steps.counted(0, 2, null);
        pass(2_000);
        steps.counted(1, 2, new StartSteps.Fetched("front", java.time.Duration.ofSeconds(2)));
        look();
        pass(4_000);
        steps.counted(2, 2, new StartSteps.Fetched("back", java.time.Duration.ofSeconds(4)));
        look();
        steps.imageStarted();
        pass(10_000);
        steps.imageDone();
        steps.containerStarted();
        pass(1_000);
        steps.containerDone();
        steps.placingFiles();
        pass(3_000);
        steps.started(Step.HELPERS);
        pass(2_000);
        steps.done(Step.HELPERS);
        steps.taskUp();
        look();
        steps.started(Step.AGENT);
        pass(90_000);
        steps.finish(1);
        look();
    }

    @Test
    void theNextStartIsJudgedByTheTimesOfTheOneBefore() throws Exception {
        final StartTimes times = new StartTimes(dir, LimitFactors.DEFAULT);

        start(times);

        assertThat(shares).as("the share of the first start").isSorted().endsWith(1d, 1d);
        assertThat(shares.stream().distinct().count()).as("it moves on the way").isGreaterThan(8);
        assertThat(left).as("nothing was measured before it").containsOnlyNulls();
        final Taken first = progress.taken();
        assertThat(first)
                .as("each step with what came before it, and nothing of the agent's run")
                .isEqualTo(
                        new Taken(
                                Map.of(
                                        Step.SOURCE, 1_000L,
                                        Step.CHECKS, 1_000L,
                                        Step.CREDENTIALS, 1_000L,
                                        Step.CONVERSATION, 0L,
                                        Step.WORKSPACE, 6_000L,
                                        Step.IMAGE, 10_000L,
                                        Step.CONTAINER, 1_000L,
                                        Step.HELPERS, 5_000L),
                                Map.of("front", 2_000L, "back", 4_000L)));
        times.keep("shop", first);

        start(times);

        assertThat(shares).as("the share of the second start").isSorted().endsWith(1d, 1d);
        assertThat(left).as("the time left of the second start").doesNotContainNull();
        assertThat(left.getFirst()).as("25 seconds, half a one gone").isEqualTo(25);
        assertThat(left).endsWith(0L, 0L).isSortedAccordingTo((a, b) -> Long.compare(b, a));
    }
}
