package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests {@link RunBeginning} alone, over fake ports and a recorded pin. */
class RunBeginningTest {

    private static final String NAMED = "a".repeat(40);

    private static final String MOVED = "b".repeat(40);

    private static final int PLACE_REFUSED = StartRefusal.RUN_PLACE_NOT_REACHED.exitCode();

    private final List<String> seen = new ArrayList<>();

    private @Nullable RuntimeException beginRefused;

    private @Nullable String unmoved;

    private static RunPlace place() {
        return new RunPlace(TaskParts.anothersWork(Set.of()), null, "feature");
    }

    private static void pinned(final Path state, final String head) throws IOException {
        place().pinnedTo(new RunPlace.Pin(head, null, null, "c".repeat(12))).writeTo(state);
    }

    private StepOutcome<RunBegun> begin(
            final @Nullable RunPlace at, final @Nullable String commit, final Path state) {
        return new RunBeginning(
                        new RunBeginning.Ports() {
                            @Override
                            public void begin(final RunPlace given) {
                                seen.add("begin");
                                if (beginRefused != null) {
                                    throw beginRefused;
                                }
                            }

                            @Override
                            public @Nullable String atPinnedHead(final RunPlace given) {
                                seen.add("pinned head");
                                return unmoved;
                            }

                            @Override
                            public void cleanUp(final int code) {
                                seen.add("clean up " + code);
                            }
                        })
                .run(new RunToBegin(at, commit, state), new RecordedNotices());
    }

    @Test
    void aRunAtItsPlaceBeginsAndGoesOn(@TempDir final Path state) throws IOException {
        pinned(state, NAMED);

        final StepOutcome<RunBegun> outcome = begin(place(), NAMED, state);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(seen).containsExactly("begin", "pinned head");
    }

    @Test
    void aTaskWithoutAPlaceBeginsNothing(@TempDir final Path state) {
        final StepOutcome<RunBegun> outcome = begin(null, NAMED, state);

        assertThat(outcome).isInstanceOf(StepOutcome.GoOn.class);
        assertThat(seen).isEmpty();
    }

    @Test
    void aRunThatRefusesCleansUpOnceWithTheCodeOfAPlaceNotReachedAndThrowsItsRefusal(
            @TempDir final Path state) {
        beginRefused = new IllegalArgumentException("marker refused");

        assertThatThrownBy(() -> begin(place(), null, state))
                .isInstanceOfSatisfying(
                        RunStartRefused.class,
                        thrown -> assertThat(thrown.refusal()).isSameAs(beginRefused));

        assertThat(seen).containsExactly("begin", "clean up " + PLACE_REFUSED);
    }

    @Test
    void aWorkspaceThatCannotBeMovedToThePinnedHeadIsRefusedAfterTheCleanUp(
            @TempDir final Path state) {
        unmoved = "the workspace could not be moved";

        assertThatThrownBy(() -> begin(place(), null, state))
                .isInstanceOfSatisfying(
                        RunStartRefused.class,
                        thrown ->
                                assertThat(thrown.refusal())
                                        .isInstanceOf(TaskLaunch.RunStarts.Refused.class)
                                        .hasMessage("the workspace could not be moved"));

        assertThat(seen).containsExactly("begin", "pinned head", "clean up " + PLACE_REFUSED);
    }

    @Test
    void aPlaceThatMovedSinceItWasNamedIsRefusedAfterTheCleanUp(@TempDir final Path state)
            throws IOException {
        pinned(state, MOVED);

        assertThatThrownBy(() -> begin(place(), NAMED, state))
                .isInstanceOfSatisfying(
                        RunStartRefused.class,
                        thrown ->
                                assertThat(thrown.refusal())
                                        .isInstanceOf(TaskLaunch.RunStarts.Refused.class)
                                        .hasMessageContaining("MovedSinceReview")
                                        .hasMessageContaining(MOVED));

        assertThat(seen).containsExactly("begin", "pinned head", "clean up " + PLACE_REFUSED);
    }
}
