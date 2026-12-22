package org.fuin.porelo.app.task;

import java.nio.file.Path;
import org.fuin.porelo.app.model.RunPlace;
import org.jspecify.annotations.Nullable;

/**
 * Begins the task's run at its pull request or at another task's waiting push, pinned at the head
 * it was named for.
 *
 * <p>It starts once the task's gate, its recorded place and its mailbox exist, and before its agent
 * runs, so the agent's first look finds the conversation. A refusal cleans the task up, in the
 * order of the checks, and is thrown as {@link RunStartRefused}: the start's caller answers with
 * it, and no end is said.
 */
final class RunBeginning implements LaunchStep<RunToBegin, RunBegun> {

    /** What the step takes from the launch. */
    interface Ports {

        /**
         * Begins the run at its place.
         *
         * @param place The place.
         * @throws RuntimeException When the run's start refuses it.
         */
        void begin(RunPlace place);

        /**
         * Moves the workspace of a task that reads another task's work to the head its run was
         * pinned to.
         *
         * @param place The place the run began at.
         * @return Why the workspace could not be moved, or {@code null}.
         */
        @Nullable String atPinnedHead(RunPlace place);

        /**
         * Cleans up what the start made, removing the task.
         *
         * @param code The exit code the start ends with.
         */
        void cleanUp(int code);
    }

    private final Ports ports;

    /**
     * Creates the step.
     *
     * @param ports What it takes from the launch.
     */
    RunBeginning(final Ports ports) {
        this.ports = ports;
    }

    /**
     * Runs the step.
     *
     * @throws RunStartRefused When the run could not begin at its place or the push moved.
     */
    @Override
    public StepOutcome<RunBegun> run(final RunToBegin input, final StartNotices notices) {
        final RunPlace place = input.place();
        final int placeRefused = StartRefusal.RUN_PLACE_NOT_REACHED.exitCode();
        if (place != null) {
            try {
                ports.begin(place);
            } catch (RuntimeException refused) {
                ports.cleanUp(placeRefused);
                throw new RunStartRefused(refused);
            }
            final String unmoved = ports.atPinnedHead(place);
            if (unmoved != null) {
                ports.cleanUp(placeRefused);
                throw new RunStartRefused(new TaskLaunch.RunStarts.Refused(unmoved, null));
            }
            // The push may have moved between the start's check and its run's pin: the head pinned
            // is the one compared, so a commit nobody named is never what is tried.
            final String moved = movedSinceNamed(input.state(), input.commit());
            if (moved != null) {
                ports.cleanUp(placeRefused);
                throw new RunStartRefused(new TaskLaunch.RunStarts.Refused(moved, null));
            }
        }
        return new StepOutcome.GoOn<>(new RunBegun());
    }

    /**
     * Says why a run pinned at another head than the commit its start named does not go on, as the
     * gate's refusal of a push that moved since its review.
     *
     * @param state The task's state directory, where its run recorded the head it pinned.
     * @param commit The commit the start named, or {@code null} when it named none.
     * @return The refusal, or {@code null} when none was named or the pinned head is it.
     */
    static @Nullable String movedSinceNamed(final Path state, final @Nullable String commit) {
        if (commit == null) {
            return null;
        }
        final @Nullable RunPlace recorded = RunPlace.readFrom(state);
        final RunPlace.@Nullable Pin pin = recorded == null ? null : recorded.pinned();
        final String head = pin == null ? "" : pin.head();
        if (commit.equals(head)) {
            return null;
        }
        return org.fuin.porelo.contracts.base.Json.write(
                java.util.Map.of(
                        "refused",
                        "PlaceUnreadable",
                        "reason",
                        "MovedSinceReview",
                        "detail",
                        "the push has moved since the commit named; its run was pinned at "
                                + (head.isEmpty() ? "no head" : head)));
    }
}
