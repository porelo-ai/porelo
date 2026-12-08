package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Tests {@link LaunchUndo} alone. */
class LaunchUndoTest {

    @Test
    void runsWhatWasAddedLastFirstAndOnlyOnce() {
        final List<String> ran = new ArrayList<>();
        final LaunchUndo undo = new LaunchUndo();
        undo.add(() -> ran.add("first"));
        undo.add(() -> ran.add("second"));

        undo.run();
        undo.run();

        assertThat(ran).containsExactly("second", "first");
    }

    @Test
    void aFailingActionDoesNotStopTheOthersAndItsFailureIsThrownAfterThem() {
        final List<String> ran = new ArrayList<>();
        final LaunchUndo undo = new LaunchUndo();
        undo.add(() -> ran.add("first"));
        undo.add(
                () -> {
                    throw new IllegalStateException("marker");
                });
        undo.add(() -> ran.add("third"));

        assertThatThrownBy(undo::run)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("marker");
        assertThat(ran).containsExactly("third", "first");
    }

    @Test
    void anUndoWithNothingAddedRunsNothing() {
        new LaunchUndo().run();
    }
}
