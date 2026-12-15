package org.fuin.porelo.app.messaging;

import java.util.Optional;
import org.fuin.porelo.app.kernel.TaskIdentity;

/**
 * Takes a task's reply in a review thread, after the message filter passed it.
 *
 * <p>The messaging area routes a message addressed to {@code review} here and never knows the
 * review's parts; the assembly implements it over the review's intake. A stand-in records what it
 * was given and answers a fixed refusal or none.
 */
public interface ReviewReplies {

    /**
     * Takes one reply.
     *
     * @param task The task that sent it, as this machine recorded it for the mailbox the reply came
     *     through, never from the message's own words; the assembly binds the reply to the push
     *     recorded for this identity's project and recorded container id, so a later task of the
     *     same name, or a task of another project, reaches no thread of it.
     * @param thread The thread it answers, from the message's metadata.
     * @param text The reply's text.
     * @return The refusal's words (its error name and rule, never the reply's text), which bounce
     *     to the task, or empty when the reply was kept.
     */
    Optional<String> take(TaskIdentity task, String thread, String text);

    /**
     * Takes one reply no certified key signed, when its thread is on a push of the task's own at
     * the gate, found as {@link #take} finds it: kept there marked unsigned, since nothing of it
     * leaves the machine.
     *
     * <p>Without the review's parts no push is found, so the reply goes the way of the task's run,
     * where it is judged and, toward a pull request, held.
     *
     * @param task The task that sent it, as {@link #take} is given it.
     * @param thread The thread it answers.
     * @param text The reply's text.
     * @return Empty when the thread is on no push of the task's own, so nothing was taken;
     *     otherwise the refusal's words, as {@link #take} answers them, or {@code ""} when the
     *     reply was kept.
     */
    default Optional<String> takeUnsigned(
            final TaskIdentity task, final String thread, final String text) {
        return Optional.empty();
    }
}
