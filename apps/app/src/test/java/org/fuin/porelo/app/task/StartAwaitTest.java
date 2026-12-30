package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What a terminal that waits for a start takes from the start's record. */
class StartAwaitTest {

    private static final AwaitedStarts.Start FRESH =
            new AwaitedStarts.Start("start-1", "uc", "fresh", null);

    @TempDir private Path dir;

    private PoreloContext context;

    /** What the record of the start reads at each look; the last one stays. */
    private final Deque<AwaitedStarts.Reading> readings = new ArrayDeque<>();

    private final StringWriter err = new StringWriter();

    /** How often the wait let time pass. */
    private int looks;

    private StartAwait.Pause pause = () -> {};

    @BeforeEach
    void machine() {
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        new XdgPaths(
                                                dir.resolve("config"),
                                                dir.resolve("data"),
                                                dir.resolve("state"),
                                                dir.resolve("run"),
                                                dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private StartAwait await(final AwaitedStarts.Start... starts) {
        return new StartAwait(
                new StartAwait.Parts(
                        new TaskReservations(context),
                        new TaskIdentities(context)::retained,
                        new AwaitedStarts() {
                            @Override
                            public List<Start> underWay() {
                                return List.of(starts);
                            }

                            @Override
                            public Reading read(final String id) {
                                assertThat(id).as("the one start is followed").isEqualTo("start-1");
                                return readings.size() > 1 ? readings.poll() : readings.peek();
                            }
                        },
                        () -> {
                            assertThat(++looks).as("the wait ends").isLessThan(50);
                            pause.next();
                        }));
    }

    private static AwaitedStarts.Reading reading(
            final AwaitedStarts.State state,
            final StartStep.Step step,
            final String cause,
            final Integer code) {
        return new AwaitedStarts.Reading(state, "porelo-uc-fresh", step, cause, code);
    }

    private StartAwait.Ended waited(final StartAwait await) {
        return await.await(await.ofTask("fresh").getFirst(), new PrintWriter(err));
    }

    // Harm: the terminal closes and the person never learns why there is no task.
    @ParameterizedTest
    @CsvSource(
            value = {"77, 77", "null, 69", "0, 69"},
            nullValues = "null")
    void aFailedStartIsSaidWithItsStepAndCauseAndEndsWithItsExit(
            final Integer code, final int exit) {
        readings.add(reading(AwaitedStarts.State.STARTING, StartStep.Step.WORKSPACE, "", null));
        readings.add(
                reading(
                        AwaitedStarts.State.FAILED,
                        StartStep.Step.IMAGE,
                        "\u001b[31mno space left",
                        code));

        final StartAwait.Ended ended = waited(await(FRESH));

        assertThat(ended.code()).isEqualTo(exit);
        assertThat(err.toString().lines())
                .containsExactly(
                        "porelo: fresh is still being started; waiting for its start to end, which"
                                + " Ctrl+C leaves alone",
                        "porelo: the start of fresh failed at the step image: no space left");
    }

    // Harm: a start refused before any step reads as one that failed in a step named null.
    @Test
    void aStartRefusedBeforeAnyStepNamesNone() {
        readings.add(reading(AwaitedStarts.State.FAILED, null, "the project is unknown", 65));

        assertThat(waited(await(FRESH)).code()).isEqualTo(65);

        assertThat(err.toString())
                .contains("porelo: the start of fresh failed: the project is unknown");
    }

    // Harm: a start somebody stopped reads as a fault.
    @Test
    void aStoppedStartIsSaidStopped() {
        readings.add(reading(AwaitedStarts.State.STOPPED, null, "", null));

        assertThat(waited(await(FRESH)).code()).isEqualTo(69);

        assertThat(err.toString())
                .contains("the start of fresh was stopped")
                .doesNotContain("fail");
    }

    // Harm: a start accepted a moment ago, its name not claimed yet, is answered as no task.
    @Test
    void aStartThatHasNotClaimedItsNameYetIsAwaitedByItsRecord() {
        readings.add(reading(AwaitedStarts.State.STARTING, null, "", null));
        readings.add(reading(AwaitedStarts.State.STARTING, StartStep.Step.IMAGE, "", null));
        readings.add(reading(AwaitedStarts.State.SUCCEEDED, null, "", 0));

        final StartAwait.Ended ended = waited(await(FRESH));

        assertThat(ended).isEqualTo(new StartAwait.Ended(0, "porelo-uc-fresh"));
        assertThat(looks).isEqualTo(2);
    }

    // Harm: the terminal goes in while the start still has the name, which was the fault.
    @Test
    void aTaskThatIsUpIsGoneIntoOnlyOnceItsNameIsLetGo() throws Exception {
        readings.add(reading(AwaitedStarts.State.SUCCEEDED, null, "", 0));
        final var starter = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            final TaskReservations.Lease lease =
                    starter.submit(
                                    () ->
                                            new TaskReservations(context)
                                                    .start("uc", "fresh", "porelo-uc-fresh"))
                            .get();
            pause =
                    () -> {
                        if (looks == 3) {
                            try {
                                starter.submit(
                                                () -> {
                                                    lease.close();
                                                    return null;
                                                })
                                        .get();
                            } catch (final java.util.concurrent.ExecutionException ex) {
                                throw new IllegalStateException(ex);
                            }
                        }
                    };

            assertThat(waited(await(FRESH)).code()).isZero();

            assertThat(looks).as("it waited until the name was free").isEqualTo(3);
        } finally {
            starter.shutdownNow();
        }
    }

    // Harm: a record that is gone or does not read holds the terminal for ever.
    @Test
    void aRecordThatIsGoneLeavesTheClaimToDecide() {
        assertThat(waited(await(FRESH))).isEqualTo(new StartAwait.Ended(0, null));
        assertThat(looks).isZero();
    }

    // Harm: a second start of the task, refused for its name, is followed instead of the first.
    @Test
    void ofTwoStartsOfOneTaskTheFirstIsFollowed() {
        readings.add(reading(AwaitedStarts.State.SUCCEEDED, null, "", 0));
        final StartAwait await =
                await(FRESH, new AwaitedStarts.Start("start-2", "uc", "fresh", null));

        assertThat(await.ofTask("fresh")).extracting("id").containsExactly("start-1");
        assertThat(waited(await).code()).isZero();
    }

    // Harm: a start that failed is said to have ended, without its cause, while it cleans up.
    @Test
    void theClaimsOwnStartIsFollowedThoughAnotherOfTheNameWasAcceptedBefore() throws Exception {
        readings.add(
                reading(AwaitedStarts.State.FAILED, StartStep.Step.IMAGE, "no space left", 70));
        held(
                reservations -> reservations.start("uc", "fresh", "porelo-uc-fresh", "start-1"),
                () -> {
                    final StartAwait await =
                            await(new AwaitedStarts.Start("start-0", "uc", "fresh", null));

                    assertThat(waited(await).code()).isEqualTo(70);
                    assertThat(err.toString()).contains("no space left");
                });
    }

    // Harm: a terminal waits for the daemon's care of a running task as for a start of it.
    @Test
    void whatOnlyKeepsARunningTasksHelpersIsNoStart() throws Exception {
        held(
                reservations -> {
                    reservations.start("uc", "fresh", "porelo-uc-fresh", "start-1").close();
                    return reservations.keep("porelo-uc-fresh").orElseThrow();
                },
                () -> {
                    assertThat(await().ofContainer("porelo-uc-fresh")).isEmpty();
                    assertThat(await().ofTask("fresh")).isEmpty();
                });
    }

    private interface Holding {
        TaskReservations.Lease take(TaskReservations reservations) throws Exception;
    }

    private interface Looking {
        void look() throws Exception;
    }

    /** Looks while another thread holds the name. */
    private void held(final Holding holding, final Looking looking) throws Exception {
        final var starter = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            final TaskReservations.Lease lease =
                    starter.submit(() -> holding.take(new TaskReservations(context))).get();
            looking.look();
            starter.submit(
                            () -> {
                                lease.close();
                                return null;
                            })
                    .get();
        } finally {
            starter.shutdownNow();
        }
    }
}
