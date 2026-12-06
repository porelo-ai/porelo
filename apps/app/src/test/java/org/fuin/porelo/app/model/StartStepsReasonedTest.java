package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Tests for {@link StartSteps#reasoned}: the cause a stage fails with when its reason is known. */
class StartStepsReasonedTest {

    private final List<StartStep> events = new ArrayList<>();

    private final StartSteps steps = new StartSteps(events::add);

    private StartStep failedWith(final List<List<String>> details) {
        steps.started(StartStep.Step.SOURCE);
        details.forEach(steps::reasoned);
        steps.finish(69);
        return events.getLast();
    }

    @Test
    void theFirstLineOfTheDetailIsTheCauseOfTheStageThatFails() {
        final StartStep last = failedWith(List.of(List.of("no credential here", "set one first")));

        assertThat(last.state()).isEqualTo(StartStep.State.FAILED);
        assertThat(last.cause()).isEqualTo("no credential here");
    }

    @Test
    void theFirstCauseWins() {
        final StartStep last = failedWith(List.of(List.of("first"), List.of("second")));

        assertThat(last.cause()).isEqualTo("first");
    }

    @Test
    void anEmptyDetailChangesNothing() {
        final StartStep last = failedWith(List.of(List.of()));

        assertThat(last.state()).isEqualTo(StartStep.State.FAILED);
        assertThat(last.cause()).as("no cause was given").isEmpty();
    }
}
