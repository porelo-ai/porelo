package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.gate.review.TaskParts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A start that named another task's waiting push at a commit goes on only when its run pinned that
 * commit: a push that moved between the start's check and its run's pin is refused, so what is
 * tried is what was read.
 */
class PinnedCommitHeldTest {

    private static final String NAMED = "a".repeat(40);
    private static final String MOVED = "b".repeat(40);

    private static void pinned(final Path state, final String head) throws IOException {
        new RunPlace(TaskParts.anothersWork(Set.of()), null, "feature")
                .pinnedTo(new RunPlace.Pin(head, null, null, "c".repeat(12)))
                .writeTo(state);
    }

    @Test
    void aRunPinnedAtTheCommitNamedGoesOn(@TempDir Path state) throws IOException {
        pinned(state, NAMED);

        assertThat(RunBeginning.movedSinceNamed(state, NAMED)).isNull();
    }

    @Test
    void aRunPinnedAtAnotherHeadThanTheCommitNamedIsRefusedAsMovedSinceReview(@TempDir Path state)
            throws IOException {
        pinned(state, MOVED);

        assertThat(RunBeginning.movedSinceNamed(state, NAMED))
                .as("the push moved after the start's check")
                .contains("MovedSinceReview")
                .contains(MOVED);
    }

    @Test
    void aRunThatPinnedNothingIsRefusedWhenACommitWasNamed(@TempDir Path state) {
        assertThat(RunBeginning.movedSinceNamed(state, NAMED))
                .as("no pin recorded is no proof of the commit")
                .contains("MovedSinceReview")
                .contains("no head");
    }

    @Test
    void aStartThatNamedNoCommitIsHeldToNone(@TempDir Path state) throws IOException {
        pinned(state, MOVED);

        assertThat(RunBeginning.movedSinceNamed(state, null)).isNull();
    }
}
