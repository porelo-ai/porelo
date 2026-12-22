package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.fuin.porelo.app.model.StartStep;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.http.Answers;

/**
 * Keeps the streamed and collected forms of Start's progress consistent. A start goes on when
 * whoever asked for it is gone, so what cannot be sent on its way is left out and nothing after it
 * is tried.
 */
final class StartReplies implements Consumer<StartStep> {

    private final Answers<? super StartAnswer> answers;

    private final boolean steps;

    private final List<StartStep> collected = new ArrayList<>();

    private boolean gone;

    StartReplies(final Answers<? super StartAnswer> answers) {
        this(answers, false);
    }

    StartReplies(final Answers<? super StartAnswer> answers, final boolean steps) {
        this.answers = answers;
        this.steps = steps;
    }

    /**
     * Sends one answer on the way of the start.
     *
     * @param answer The answer.
     */
    synchronized void send(final StartAnswer answer) {
        if (gone) {
            return;
        }
        try {
            answers.more(answer);
        } catch (final IOException ex) {
            gone = true;
        }
    }

    /** {@inheritDoc} */
    @Override
    public void accept(final StartStep step) {
        if (answers.streaming()) {
            if (steps) {
                send(StartAnswer.builder().step(TaskAnswers.startStep(step)).build());
            }
        } else {
            synchronized (collected) {
                collected.add(step);
            }
        }
    }

    /**
     * Puts the steps into the final answer of a start that was not streamed.
     *
     * @param reply The final answer.
     */
    void finish(final StartAnswer.Builder reply) {
        if (!answers.streaming()) {
            synchronized (collected) {
                reply.steps(collected.stream().map(TaskAnswers::startStep).toList());
            }
        }
    }
}
