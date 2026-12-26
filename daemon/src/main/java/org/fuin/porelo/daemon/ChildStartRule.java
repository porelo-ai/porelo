package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.Set;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.task.ChildStartAdmission;
import org.fuin.porelo.app.task.LaunchRequest;
import org.fuin.porelo.app.task.StartNames;
import org.fuin.porelo.app.task.TaskNames;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.Handler;
import org.fuin.porelo.core.project.McpEndpoint;
import org.jspecify.annotations.Nullable;

/**
 * Runs a start over a task's socket that its admission allows while it holds its place among the
 * caller's children, and otherwise answers the admission's refusal. The method is handed the
 * request the admission settled, never one read again.
 */
final class ChildStartRule implements TaskGuard.Rule {

    private final PoreloContext context;

    /** Decides each start over the tasks' sockets and holds the starts running now. */
    private final ChildStartAdmission admission;

    /** Refuses an input of a function the daemon does not offer. */
    private final StartInputs inputs;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param admission The one admission of every task's socket.
     * @param inputs Refuses an input of a function the daemon does not offer.
     */
    ChildStartRule(
            final PoreloContext context,
            final ChildStartAdmission admission,
            final StartInputs inputs) {
        this.context = context;
        this.admission = admission;
        this.inputs = inputs;
    }

    @Override
    public void hold(
            final Caller.Task task,
            final Call<? extends WireRecord> call,
            final Answers<? super WireRecord> answers,
            final Handler handler)
            throws IOException {
        final McpEndpoint endpoint = TaskGuard.ALLOWED.get();
        final Set<String> sent = call.sent();
        // A caller that is no task of the project, and a parameter no task may set, are refused
        // before the call is read; a malformed field before any other refusal of the admission.
        final ChildStartAdmission.Refused screened = admission.screened(task, sent);
        if (screened != null) {
            throw TaskRefusals.of(screened.refusal());
        }
        final Call<StartRequest> start = call.as(StartRequest.class);
        // Before the admission, which reads records, names the task and reserves its place.
        inputs.judge(start.request());
        final ChildStartAdmission.Admitted admitted =
                switch (admission.admit(task, sent, start.request(), endpoint, launch(task))) {
                    case ChildStartAdmission.Refused refused ->
                            throw TaskRefusals.of(refused.refusal());
                    case ChildStartAdmission.Admitted allowed -> allowed;
                };
        final ChildStartAdmission.Reservation place = admitted.reservation();
        try {
            // Credential preflight and its wait belong inside the reservation, before launch
            // effects.
            // The run's lines and answer are what Logs and Tail read: a section that allows neither
            // gets neither through Start.
            ScopedValue.where(TaskStartMethods.TOLD, admitted.told())
                    .<@Nullable Void, IOException>call(
                            () -> {
                                handler.handle(
                                        start.with(admitted.request()),
                                        released(
                                                place,
                                                TaskRightsPolicy.readsTheRun(endpoint)
                                                        ? answers
                                                        : TaskAnswerCuts.withoutTheRun(answers)));
                                return null;
                            });
        } finally {
            place.release();
        }
    }

    /** What the admission asks the daemon's own start about a child's. */
    private ChildStartAdmission.Launch launch(final Caller.Task task) {
        return new ChildStartAdmission.Launch() {
            @Override
            public StartParts taken(final StartRequest asked) {
                // Every member left out resolved to its default, as the daemon's own Start takes
                // them, and checked against Porelo's own start rules. Nothing of another task is
                // looked up for it.
                final String repository = StartNames.repository(asked);
                return RunPlaces.taken(
                        context,
                        asked,
                        ProjectSource.require(context, task.project()),
                        StartNames.named(asked),
                        repository.isEmpty() ? null : repository);
            }

            @Override
            public ChildStartAdmission.Naming naming(final StartRequest asked) {
                final TaskNames.@Nullable Chosen first =
                        StartNames.named(asked).isEmpty()
                                ? TaskRequestMapper.unnamed(asked, context)
                                : null;
                final LaunchRequest request =
                        TaskRequestMapper.request(asked, context, first, task);
                return new ChildStartAdmission.Naming(request.task(), request.shortName(), first);
            }
        };
    }

    /**
     * Returns answers whose last one first ends the start's reservation: a caller told the start
     * ended may start the task again at once, before the start's thread has returned.
     */
    private static Answers<WireRecord> released(
            final ChildStartAdmission.Reservation place,
            final Answers<? super WireRecord> answers) {
        return new Answers<>() {
            @Override
            public boolean streaming() {
                return answers.streaming();
            }

            @Override
            public void more(final WireRecord answer) throws IOException {
                answers.more(answer);
            }

            @Override
            public void last(final WireRecord answer) throws IOException {
                place.release();
                answers.last(answer);
            }

            @Override
            public boolean open() {
                return answers.open();
            }
        };
    }
}
