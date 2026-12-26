package org.fuin.porelo.daemon;

import java.io.IOException;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.task.TaskFinishing;
import org.fuin.porelo.app.task.TaskRunRecords;
import org.fuin.porelo.app.task.TaskShown;
import org.fuin.porelo.app.taskstate.TaskDone;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReports;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.NotAllowed;
import org.fuin.porelo.contracts.daemon.common.NotItsOwn;
import org.fuin.porelo.contracts.daemon.taskreports.DoneAnswer;
import org.fuin.porelo.contracts.daemon.taskreports.DoneOutcome;
import org.fuin.porelo.contracts.daemon.taskreports.DoneRequest;
import org.fuin.porelo.contracts.daemon.taskreports.NoSuchDraft;
import org.fuin.porelo.contracts.daemon.taskreports.Operation;
import org.fuin.porelo.contracts.daemon.taskreports.ReportAnswer;
import org.fuin.porelo.contracts.daemon.taskreports.ReportRequest;
import org.fuin.porelo.contracts.daemon.taskreports.ReportsAnswer;
import org.fuin.porelo.contracts.daemon.taskreports.ReportsRequest;
import org.fuin.porelo.contracts.daemon.taskreports.ShownAnswer;
import org.fuin.porelo.contracts.daemon.taskreports.ShownContentAnswer;
import org.fuin.porelo.contracts.daemon.taskreports.ShownContentRequest;
import org.fuin.porelo.contracts.daemon.taskreports.ShownDraft;
import org.fuin.porelo.contracts.daemon.taskreports.ShownRequest;
import org.fuin.porelo.contracts.daemon.taskreports.TaskReport;
import org.fuin.porelo.contracts.daemon.taskreports.TaskReportsRoutes;
import org.fuin.porelo.contracts.daemon.taskreports.TaskReportsServer;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.project.ProjectException;
import org.jspecify.annotations.Nullable;

/**
 * Serves the contract of a task's reports: its end and the reports it hands back, and the pictures
 * it shows its person.
 */
final class TaskReportsMethods implements TaskReportsServer {

    /** How often a watch of a task's pictures looks for a change. */
    static final Duration SHOWN_POLL = Duration.ofMillis(500);

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    TaskReportsMethods(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Adds this contract to a socket's.
     *
     * @param contracts The socket's contracts.
     * @param server What serves it.
     */
    static void add(final DaemonContracts contracts, final TaskReportsMethods server) {
        contracts.<Operation>add(
                guard -> TaskReportsRoutes.of(server, TaskReportsMethods::allowed, guard));
    }

    /** Whom each call answers. */
    private static Allowed allowed(final Operation operation) {
        return switch (operation) {
            case DONE, REPORT -> Allowed.OWNER_OR_TASK;
            case REPORTS, SHOWN, SHOWN_CONTENT -> Allowed.OWNER;
        };
    }

    /** {@inheritDoc} The caller is judged by {@link TaskFinishing}. */
    @Override
    public DoneAnswer done(final Call<DoneRequest> call) throws IOException {
        TaskCallChecks.onlyKnown(call, Operation.DONE);
        final DoneRequest request = call.request();
        final String task = request.task();
        final String why = request.why();
        try {
            new TaskFinishing(context)
                    .finish(
                            new TaskFinishing.Request(
                                    task,
                                    call.caller() instanceof Caller.Task own ? own.task() : null,
                                    outcome(request.outcome()),
                                    why == null ? "" : why));
        } catch (final TaskFinishing.NotItsOwn ex) {
            throw new NotItsOwn(task, "");
        } catch (final TaskFinishing.InvalidParameter ex) {
            throw new InvalidParameter(ex.parameter());
        }
        return DoneAnswer.builder().build();
    }

    /** How the task ended: done, when the call does not say. */
    private static TaskDone.Outcome outcome(final @Nullable DoneOutcome outcome) {
        return outcome == DoneOutcome.BLOCKED ? TaskDone.Outcome.BLOCKED : TaskDone.Outcome.DONE;
    }

    @Override
    public ReportAnswer report(final Call<ReportRequest> call) {
        TaskCallChecks.onlyKnown(call, Operation.REPORT);
        final ReportRequest request = call.request();
        if (!TaskReports.validKind(request.kind())) {
            throw new InvalidParameter("kind");
        }
        if (!TaskReports.validText(request.text())) {
            throw new InvalidParameter("text");
        }
        try {
            return ReportAnswer.builder().seq(kept(request, call.caller()).seq()).build();
        } catch (final IOException ex) {
            // Answered, so the task knows its report was not kept.
            throw new Failed(
                    FileFailure.said(
                            "the report of task " + request.task() + " cannot be kept", ex));
        }
    }

    /** Keeps a report the socket's own task hands back, within its project's bound. */
    private TaskReports.Report kept(final ReportRequest request, final Caller caller)
            throws IOException {
        final String task = request.task();
        // For itself alone, as Done: a report under a child's or a sibling's name is words put in
        // its mouth for whoever started it.
        if (!(caller instanceof Caller.Task own)
                || !task.equals(own.task())
                || !(new TaskIdentities(context).lookup(task, null)
                        instanceof TaskIdentities.Found found)) {
            throw new NotItsOwn(task, "");
        }
        final String project = found.identity().project();
        final int most = most(project);
        final String incarnation = found.identity().recordedId();
        // Under the lock a removal takes, and only for the container the check found: a
        // replacement of the name would be counted the report of the task it replaced.
        final Object kept =
                new TaskReservations(context)
                        .locked(
                                () -> {
                                    if (!(new TaskIdentities(context).lookup(task, null)
                                                    instanceof TaskIdentities.Found now)
                                            || !now.identity().recordedId().equals(incarnation)
                                            || !TaskReservations.matches(
                                                    context.paths(), now.identity())) {
                                        return Boolean.FALSE;
                                    }
                                    try {
                                        // Counted by the container the lookup found, never by
                                        // the work record, which a removal may have moved away.
                                        return new TaskReports(context.paths())
                                                .report(
                                                        task,
                                                        now.identity().recordedId(),
                                                        new TaskRunRecords(context).startedAt(task),
                                                        request.kind(),
                                                        request.text(),
                                                        most);
                                    } catch (final TaskReports.BoundReached ex) {
                                        return ex;
                                    } catch (final IllegalArgumentException noContainer) {
                                        // No container id to count by: refused, never counted.
                                        return Boolean.FALSE;
                                    }
                                });
        if (kept instanceof TaskReports.Report report) {
            return report;
        }
        if (kept instanceof TaskReports.BoundReached ex) {
            throw new NotAllowed(
                    "this task has reported "
                            + ex.most()
                            + " times, the most limits.reports of project '"
                            + project
                            + "' allows");
        }
        // Removed, or its name started again, since the check: the socket's task is gone.
        throw new NotItsOwn(task, "");
    }

    /**
     * How many reports a project allows a task. Read at each call, as the mail rules are: a bound
     * the person lowered holds at once.
     */
    private int most(final String project) {
        final int most;
        try {
            most =
                    context.projectReader()
                            .read(ProjectSource.require(context, project))
                            .limits()
                            .reports();
        } catch (final ProjectException ex) {
            // Without the reason: it names where the file lies and the machine's other projects.
            throw new NotAllowed(
                    "the file of project '" + project + "' cannot be read, so it allows no report");
        }
        if (most < 1) {
            throw new NotAllowed(
                    "project '"
                            + project
                            + "' allows a task no reports: limits.reports is 0, the"
                            + " default");
        }
        return most;
    }

    /** {@inheritDoc} A removed task's too; the person's alone, never a task socket's. */
    @Override
    public ReportsAnswer reports(final Call<ReportsRequest> call) {
        TaskCallChecks.onlyKnown(call, Operation.REPORTS);
        final ReportsRequest request = call.request();
        final String task = TaskCallChecks.taskNamed(request.task());
        final long after = TaskCallChecks.fromZero("after", request.after());
        try {
            final TaskReports.Page page = new TaskReports(context.paths()).page(task, after);
            return ReportsAnswer.builder()
                    .reports(page.reports().stream().map(TaskReportsMethods::report).toList())
                    .last(page.last())
                    .more(page.more())
                    .build();
        } catch (final IOException ex) {
            throw new Failed(
                    FileFailure.said("the reports of task " + task + " cannot be read", ex));
        }
    }

    private static TaskReport report(final TaskReports.Report report) {
        return TaskReport.builder()
                .seq(report.seq())
                .kind(report.kind())
                .text(report.text())
                .at(report.at())
                .build();
    }

    /**
     * {@inheritDoc}
     *
     * <p>Sends a task's kept pictures, then, streaming, each change: a new one, or one pushed out
     * again with dropped. The person's alone, never a task socket's.
     */
    @Override
    public void shown(final Call<ShownRequest> call, final Answers<? super ShownAnswer> answers) {
        TaskCallChecks.onlyKnown(call, Operation.SHOWN);
        final String task = TaskCallChecks.taskNamed(call.request().task());
        try {
            shown(task, answers);
        } catch (final IOException ex) {
            throw new Failed(
                    FileFailure.said("the pictures of task " + task + " cannot be read", ex));
        }
    }

    private void shown(final String task, final Answers<? super ShownAnswer> answers)
            throws IOException {
        // One read for the first answer, and each change after it once, across a compaction too.
        final TaskShown.Watch watch = new TaskShown(context.paths()).watch(task);
        final ShownAnswer first = drafts(watch.first());
        if (!answers.streaming()) {
            answers.last(first);
            return;
        }
        answers.more(first);
        while (answers.open()) {
            try {
                Thread.sleep(SHOWN_POLL);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            for (final TaskShown.Draft change : watch.next()) {
                answers.more(drafts(List.of(change)));
            }
        }
    }

    private static ShownAnswer drafts(final List<TaskShown.Draft> drafts) {
        return ShownAnswer.builder()
                .drafts(drafts.stream().map(TaskReportsMethods::draft).toList())
                .build();
    }

    /** A picture's facts; width, height and dropped only where set. */
    private static ShownDraft draft(final TaskShown.Draft draft) {
        final ShownDraft.Builder answer =
                ShownDraft.builder()
                        .number(draft.number())
                        .at(draft.at())
                        .kind(draft.kind())
                        .size(draft.size())
                        .sha256(draft.sha256())
                        .name(draft.name());
        final Integer width = draft.width();
        if (width != null) {
            answer.width(width.longValue());
        }
        final Integer height = draft.height();
        if (height != null) {
            answer.height(height.longValue());
        }
        if (draft.dropped()) {
            answer.dropped(true);
        }
        return answer.build();
    }

    /** {@inheritDoc} The person's alone, never a task socket's. */
    @Override
    public ShownContentAnswer shownContent(final Call<ShownContentRequest> call) {
        TaskCallChecks.onlyKnown(call, Operation.SHOWN_CONTENT);
        final ShownContentRequest request = call.request();
        final String task = TaskCallChecks.taskNamed(request.task());
        final long offset = TaskCallChecks.fromZero("offset", request.offset());
        final TaskShown.Part part;
        try {
            part = new TaskShown(context.paths()).content(task, request.number(), offset);
        } catch (final IOException ex) {
            throw new Failed(
                    FileFailure.said("the picture of task " + task + " cannot be read", ex));
        }
        if (part == null) {
            throw new NoSuchDraft(task, request.number());
        }
        return ShownContentAnswer.builder()
                .data(Base64.getEncoder().encodeToString(part.data()))
                .more(part.more())
                .build();
    }
}
