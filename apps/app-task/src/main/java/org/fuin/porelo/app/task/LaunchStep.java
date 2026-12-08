package org.fuin.porelo.app.task;

/**
 * One step of a start: takes the record of what it needs and answers an outcome that carries what
 * it found or the refusal.
 *
 * @param <I> What the step reads.
 * @param <O> What the step finds.
 */
@FunctionalInterface
interface LaunchStep<I, O> {

    /**
     * Takes the step.
     *
     * @param input What the step reads.
     * @param notices Where the step says its progress.
     * @return What the start does next.
     * @throws java.io.IOException When the step cannot read or write what it needs.
     */
    StepOutcome<O> run(I input, StartNotices notices) throws java.io.IOException;

    /**
     * Says a line of progress and shows it.
     *
     * @param notices Where the start says it.
     * @param line The line.
     */
    static void say(final StartNotices notices, final String line) {
        notices.notice(Notice.said(line));
        notices.flush();
    }
}
