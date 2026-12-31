package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.contracts.daemon.taskcontrol.RunningStart;
import org.junit.jupiter.api.Test;

/** How a start under way and a failed one are answered and printed. */
class StartListingTest {

    private static final Instant NOW = Instant.parse("2026-11-12T10:00:00Z");

    private static final StartEntry.Described SHOP =
            new StartEntry.Described("shop", "t1", "", "", "SHELL", "");

    // Harm: the list says there is no task while one is being started.
    @Test
    void aStartUnderWayIsARowThatCountsItsRepositories() {
        final List<String> lines =
                TaskListing.lines(List.of(), rows(entry(3, 12)), List.of(), NOW.plusSeconds(60));

        assertThat(lines.get(1)).contains("t1", "shop", "Starting 3 of 12");
        assertThat(lines).contains("starting: t1 - Building the image");
    }

    // Harm: a person cannot tell a start that takes minutes from one that hangs.
    @Test
    void aStartUnderWaySaysHowLongItProbablyStillTakes() {
        final RunningStart row = rows(entry(null, null)).getFirst();

        assertThat(TaskListing.steps(List.of(row.toBuilder().secondsLeft(40L).build())))
                .containsExactly("starting: t1 - Building the image, about 40 s left");
        assertThat(TaskListing.steps(List.of(row.toBuilder().secondsLeft(61L).build())))
                .containsExactly("starting: t1 - Building the image, about 2 min left");
    }

    // Harm: the person sees that a start failed and not why.
    @Test
    void aFailedStartIsNamedWithItsStepAndCause() {
        final StartEntry failed =
                entry(null, null)
                        .ended(
                                StartEntry.State.FAILED,
                                NOW,
                                "start_failed",
                                List.of("the disk is full"),
                                null,
                                70);

        assertThat(TaskListing.lines(List.of(), rows(failed), List.of(), NOW))
                .anySatisfy(line -> assertThat(line).contains("t1", "Not started"))
                .contains("not started: t1 - Building the image: the disk is full");
    }

    // Harm: a person types the name they read into the next command and stops another task, or
    // none.
    @Test
    void theListNamesWhatACommandTakesAndTheRowCarriesTheReadableName() {
        final StartEntry start =
                entry(
                        new StartEntry.Described(
                                "shop", "t1", "Analysis · #728 · demo", "", "SHELL", ""));

        assertThat(rows(start).getFirst().display()).isEqualTo("Analysis · #728 · demo");
        assertThat(TaskListing.lines(List.of(), rows(start), List.of(), NOW))
                .contains("starting: t1 - Building the image")
                .noneMatch(line -> line.contains("Analysis"));
    }

    // Harm: a client offers to open a container a failed start has taken away.
    @Test
    void aContainerIsNamedOnlyWhileItsTaskIsListed() {
        final StartEntry entry = entry(null, null);

        assertThat(
                        StartRows.of(List.of(entry), Set.of(), java.time.Instant.EPOCH)
                                .getFirst()
                                .container())
                .isNull();
        assertThat(
                        StartRows.of(
                                        List.of(entry),
                                        Set.of("porelo-shop_t1"),
                                        java.time.Instant.EPOCH)
                                .getFirst()
                                .container())
                .isEqualTo("porelo-shop_t1");
    }

    // Harm: another project's starts are printed under the project that was asked for.
    @Test
    void aProjectsListHasItsOwnStartsAlone() {
        final List<RunningStart> rows = rows(entry(null, null));

        assertThat(TaskListing.startsOf(rows, "other")).isEmpty();
        assertThat(TaskListing.startsOf(rows, "shop")).hasSize(1);
        assertThat(TaskListing.startsOf(rows, null)).hasSize(1);
    }

    private static List<RunningStart> rows(final StartEntry entry) {
        return StartRows.of(List.of(entry), Set.of(), java.time.Instant.EPOCH);
    }

    private static StartEntry entry(
            final @org.jspecify.annotations.Nullable Integer done,
            final @org.jspecify.annotations.Nullable Integer of) {
        return entry(SHOP, done, of);
    }

    private static StartEntry entry(final StartEntry.Described described) {
        return entry(described, null, null);
    }

    private static StartEntry entry(
            final StartEntry.Described described,
            final @org.jspecify.annotations.Nullable Integer done,
            final @org.jspecify.annotations.Nullable Integer of) {
        return new StartEntry(
                "0".repeat(32),
                1,
                1,
                "a",
                described,
                "porelo-shop_t1",
                NOW,
                StartEntry.State.STARTING,
                new StartStep(
                        StartStep.Step.IMAGE,
                        StartStep.State.STARTED,
                        "Building the image",
                        "",
                        "",
                        "porelo-shop_t1",
                        ""),
                done,
                of,
                0,
                null,
                0,
                null,
                List.of(),
                null,
                null,
                null,
                null);
    }
}
