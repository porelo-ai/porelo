package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * Registers and answers the methods of a task's reports: its end and the reports it hands back, and
 * the pictures it shows its person.
 */
final class TaskReportsMethods {

    private TaskReportsMethods() {}

    /** Answers {@code Done}: the caller is judged by TaskFinishing. */
    static void done(
            final PoreloContext context,
            final org.fuin.porelo.app.task.DoneRequest request,
            final org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {
        final String task = request.task();
        try {
            new org.fuin.porelo.app.task.TaskFinishing(context)
                    .finish(
                            new org.fuin.porelo.app.task.TaskFinishing.Request(
                                    task,
                                    caller instanceof org.fuin.porelo.wire.varlink.Caller.Task own
                                            ? own.task()
                                            : null,
                                    request.outcomeOrDone(),
                                    request.reason()));
        } catch (org.fuin.porelo.app.task.TaskFinishing.NotItsOwn ex) {
            throw new VarlinkException(
                    INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
        } catch (org.fuin.porelo.app.task.TaskFinishing.InvalidParameter ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", ex.parameter()));
        }
    }

    /** Keeps a report the socket's own task hands back, within its project's bound. */
    static Map<String, Object> report(
            final PoreloContext context,
            final org.fuin.porelo.app.task.ReportRequest request,
            final org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {
        final String task = request.task();
        // For itself alone, as Done: a report under a child's or a sibling's name is words put in
        // its mouth for whoever started it.
        if (!(caller instanceof org.fuin.porelo.wire.varlink.Caller.Task own)
                || !task.equals(own.task())
                || !(new org.fuin.porelo.app.taskstate.TaskIdentities(context).lookup(task, null)
                        instanceof org.fuin.porelo.app.taskstate.TaskIdentities.Found found)) {
            throw new VarlinkException(
                    INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
        }
        final String kind = request.kind();
        final String said = request.text();
        final String project = found.identity().project();
        // Read at each call, as the mail rules are: a bound the person lowered holds at once.
        final int most;
        try {
            most =
                    context.projectReader()
                            .read(org.fuin.porelo.app.model.ProjectSource.require(context, project))
                            .limits()
                            .reports();
        } catch (org.fuin.porelo.core.project.ProjectException ex) {
            // Without the reason: it names where the file lies and the machine's other projects.
            throw new VarlinkException(
                    INTERFACE + ".NotAllowed",
                    Map.of(
                            "message",
                            "the file of project '"
                                    + project
                                    + "' cannot be read, so it allows no report"));
        }
        if (most < 1) {
            throw new VarlinkException(
                    INTERFACE + ".NotAllowed",
                    Map.of(
                            "message",
                            "project '"
                                    + project
                                    + "' allows a task no reports: limits.reports is 0, the"
                                    + " default"));
        }
        final String incarnation = found.identity().recordedId();
        // Under the lock a removal takes, and only for the container the check found: a
        // replacement of the name would be counted the report of the task it replaced.
        final Object kept =
                new org.fuin.porelo.app.taskstate.TaskReservations(context)
                        .locked(
                                () -> {
                                    if (!(new org.fuin.porelo.app.taskstate.TaskIdentities(context)
                                                            .lookup(task, null)
                                                    instanceof
                                                    org.fuin.porelo.app.taskstate.TaskIdentities
                                                                    .Found
                                                            now)
                                            || !now.identity().recordedId().equals(incarnation)
                                            || !org.fuin.porelo.app.taskstate.TaskReservations
                                                    .matches(context.paths(), now.identity())) {
                                        return Boolean.FALSE;
                                    }
                                    try {
                                        // Counted by the container the lookup found, never by
                                        // the work record, which a removal may have moved away.
                                        return new org.fuin.porelo.app.taskstate.TaskReports(
                                                        context.paths())
                                                .report(
                                                        task,
                                                        now.identity().recordedId(),
                                                        new org.fuin.porelo.app.task.TaskRunRecords(
                                                                        context)
                                                                .startedAt(task),
                                                        kind,
                                                        said,
                                                        most);
                                    } catch (
                                            org.fuin.porelo.app.taskstate.TaskReports.BoundReached
                                                    ex) {
                                        return ex;
                                    } catch (IllegalArgumentException noContainer) {
                                        // No container id to count by: refused, never counted.
                                        return Boolean.FALSE;
                                    }
                                });
        if (kept instanceof org.fuin.porelo.app.taskstate.TaskReports.Report report) {
            return Map.of("seq", report.seq());
        }
        if (kept instanceof org.fuin.porelo.app.taskstate.TaskReports.BoundReached ex) {
            throw new VarlinkException(
                    INTERFACE + ".NotAllowed",
                    Map.of(
                            "message",
                            "this task has reported "
                                    + ex.most()
                                    + " times, the most limits.reports of project '"
                                    + project
                                    + "' allows"));
        }
        // Removed, or its name started again, since the check: the socket's task is gone.
        throw new VarlinkException(INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
    }

    /**
     * Answers a task's reports after a number, a removed task's too; the person's alone, never a
     * task socket's.
     */
    static Map<String, Object> reports(
            final PoreloContext context, final org.fuin.porelo.app.task.ReportsRequest request)
            throws java.io.IOException {
        return new org.fuin.porelo.app.taskstate.TaskReports(context.paths())
                .page(request.task(), request.afterOrStart())
                .asMap();
    }

    /** How often a watch of a task's pictures looks for a change. */
    static final java.time.Duration SHOWN_POLL = java.time.Duration.ofMillis(500);

    /**
     * Sends a task's kept pictures, then, streaming, each change: a new one, or one pushed out
     * again with dropped. The person's alone, never a task socket's.
     */
    static void shown(
            final PoreloContext context, final String task, final VarlinkServer.Replies replies)
            throws java.io.IOException {
        // One read for the first answer, and each change after it once, across a compaction too.
        final org.fuin.porelo.app.task.TaskShown.Watch watch =
                new org.fuin.porelo.app.task.TaskShown(context.paths()).watch(task);
        final List<Map<String, Object>> first =
                watch.first().stream()
                        .map(org.fuin.porelo.app.task.TaskShown.Draft::asMap)
                        .toList();
        if (!replies.streaming()) {
            replies.last(Map.of("drafts", first));
            return;
        }
        replies.more(Map.of("drafts", first));
        while (replies.open()) {
            try {
                Thread.sleep(SHOWN_POLL);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            for (final org.fuin.porelo.app.task.TaskShown.Draft change : watch.next()) {
                replies.more(Map.of("drafts", List.of(change.asMap())));
            }
        }
    }

    /** Answers a part of one kept picture's bytes; the person's alone, never a task socket's. */
    static Map<String, Object> shownContent(
            final PoreloContext context, final org.fuin.porelo.app.task.ShownContentRequest request)
            throws java.io.IOException {
        final String task = request.task();
        final long number = request.number();
        final org.fuin.porelo.app.task.TaskShown.Part part =
                new org.fuin.porelo.app.task.TaskShown(context.paths())
                        .content(task, number, request.start());
        if (part == null) {
            throw new VarlinkException(
                    INTERFACE + ".NoSuchDraft", Map.of("task", task, "number", number));
        }
        return Map.of(
                "data", java.util.Base64.getEncoder().encodeToString(part.data()),
                "more", part.more());
    }

    /** Answers {@code Report}. */
    static void handleReport(
            PoreloContext context,
            org.fuin.porelo.app.task.ReportRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {

        try {
            replies.last(report(context, request, caller));
        } catch (java.io.IOException ex) {
            // Answered, so the task knows its report was not kept.
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the report of task " + request.task() + " cannot be kept",
                                    ex)));
        }
    }

    /** Answers {@code Shown}. */
    static void handleShown(
            PoreloContext context,
            org.fuin.porelo.app.task.ShownRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        try {
            shown(context, request.task(), replies);
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the pictures of task " + request.task() + " cannot be read",
                                    ex)));
        }
    }

    /** Answers {@code ShownContent}. */
    static void handleShownContent(
            PoreloContext context,
            org.fuin.porelo.app.task.ShownContentRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        try {
            replies.last(shownContent(context, request));
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the picture of task " + request.task() + " cannot be read",
                                    ex)));
        }
    }

    /** Answers {@code Reports}. */
    static void handleReports(
            PoreloContext context,
            org.fuin.porelo.app.task.ReportsRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        try {
            replies.last(reports(context, request));
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the reports of task " + request.task() + " cannot be read",
                                    ex)));
        }
    }

    /** Registers this function's methods. */
    static void register(VarlinkServer server, PoreloContext context) {
        TypedMethods.register(
                server,
                TaskRequests.DONE,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> {
                    done(context, request, caller);
                    replies.last(Map.of());
                });

        TypedMethods.register(
                server,
                TaskRequests.REPORT,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleReport(context, request, replies, caller));

        TypedMethods.register(
                server,
                TaskRequests.SHOWN,
                Allowed.OWNER,
                (caller, request, replies) -> handleShown(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.SHOWN_CONTENT,
                Allowed.OWNER,
                (caller, request, replies) -> handleShownContent(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.REPORTS,
                Allowed.OWNER,
                (caller, request, replies) -> handleReports(context, request, replies));
    }
}
