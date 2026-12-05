package org.fuin.porelo.app.task;

import java.io.IOException;
import java.util.function.Predicate;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.TaskDone;
import org.fuin.porelo.app.base.TaskIdentities;
import org.fuin.porelo.app.base.TaskResult;
import org.jspecify.annotations.Nullable;

/** Records a verified task's declaration before taking its handback. */
public final class TaskFinishing {
    /**
     * The declaration and its trusted socket caller; invalidParameter preserves ownership-first
     * refusals.
     */
    public record Request(
            String task,
            @Nullable String caller,
            TaskDone.Outcome outcome,
            String why,
            @Nullable String invalidParameter) {}

    /** Only the socket's verified task can declare its end. */
    public static final class NotItsOwn extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    /** A declaration field cannot be recorded. */
    public static final class InvalidParameter extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String parameter;

        private InvalidParameter(String parameter) {
            this.parameter = parameter;
        }

        /** Returns the invalid field. */
        public String parameter() {
            return parameter;
        }
    }

    @FunctionalInterface
    interface Recorder {
        void record(Request request) throws IOException;
    }

    @FunctionalInterface
    interface Handback {
        void take(String task) throws IOException;
    }

    private final Predicate<String> known;
    private final Recorder recorder;
    private final Handback handback;

    /** Uses the machine's verified identities and host-side records. */
    public TaskFinishing(PoreloContext context) {
        this(
                task ->
                        new TaskIdentities(context).lookup(task, null)
                                instanceof TaskIdentities.Found,
                request ->
                        new TaskDone(context.paths())
                                .record(request.task(), request.outcome(), request.why()),
                task -> new TaskResult(context.paths()).take(task));
    }

    TaskFinishing(Predicate<String> known, Recorder recorder, Handback handback) {
        this.known = known;
        this.recorder = recorder;
        this.handback = handback;
    }

    /** Authenticates the caller, records the declaration and takes the result, in that order. */
    public void finish(Request request) throws IOException {
        if (!request.task().equals(request.caller()) || !known.test(request.task()))
            throw new NotItsOwn();
        if (request.invalidParameter() != null)
            throw new InvalidParameter(request.invalidParameter());
        try {
            recorder.record(request);
        } catch (IllegalArgumentException ex) {
            throw new InvalidParameter("why");
        }
        handback.take(request.task());
    }
}
