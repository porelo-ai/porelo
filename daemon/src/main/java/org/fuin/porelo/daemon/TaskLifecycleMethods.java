package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.LogFiles.read;
import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.sleep;
import static org.fuin.porelo.daemon.TaskStartMethods.ended;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskPanic;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * Registers and answers the methods that read and end a task: its usage, records, reports, shown
 * screen and result, and its stop, removal, label, panic, lock and watch.
 */
final class TaskLifecycleMethods {

    private TaskLifecycleMethods() {}

    static Map<String, Object> list(final TaskInventory inventory) {
        final List<TaskInventory.Task> found = inventory.tasks();
        return Map.of(
                "tasks", inventory.rows(found, TaskLifecycleMethods::logged),
                "unrecognized", inventory.unrecognized(found));
    }

    /**
     * Answers {@code List}: the tasks, and what keeps the account's unattended starts back.
     *
     * @param context The machine.
     * @param inventory The tasks.
     * @return The answer.
     */
    static Map<String, Object> list(final PoreloContext context, final TaskInventory inventory) {
        final List<TaskInventory.Task> found = inventory.tasks();
        final Map<String, Object> answer = new java.util.LinkedHashMap<>();
        answer.put(
                "tasks",
                afterRestart(context, found, inventory.rows(found, TaskLifecycleMethods::logged)));
        answer.put("unrecognized", inventory.unrecognized(found));
        held(context, answer, TaskLifecycleMethods::logged);
        return answer;
    }

    /**
     * Adds to each row how its task stands after a restart of the host: afterRestart with
     * afterRestartWhy, absent for a task no restart took.
     *
     * @param context The machine.
     * @param found The tasks the rows were made of.
     * @param rows The rows.
     * @return The rows, each a copy where it gained the fields.
     */
    static List<Map<String, Object>> afterRestart(
            final PoreloContext context,
            final List<TaskInventory.Task> found,
            final List<Map<String, Object>> rows) {
        return new org.fuin.porelo.app.task.RestartReturns(context).afterRestart(found, rows);
    }

    /**
     * Puts the account's holds, the host's last start, its agents' usage limits and its deputy into
     * a List or Watch answer: startsHeld always, an empty list being none, restartedAt where it
     * reads, usageReached where the limit records read (empty on a fresh account) and deputy
     * always.
     *
     * @param context The machine.
     * @param answer The answer to add them to.
     * @param skipped Told one line for each limit record that does not read.
     */
    static void held(
            final PoreloContext context,
            final Map<String, Object> answer,
            final java.util.function.Consumer<String> skipped) {
        final org.fuin.porelo.app.task.StartsHolds holds =
                new org.fuin.porelo.app.task.StartsHolds(context);
        answer.put(
                "startsHeld",
                holds.holds().stream()
                        .map(org.fuin.porelo.app.task.StartsHolds.Hold::asMap)
                        .toList());
        final String at = holds.restartedAt();
        if (at != null) {
            answer.put("restartedAt", at);
        }
        org.fuin.porelo.app.task.UsageStanding.put(context, answer, skipped);
    }

    /** Writes a line to the daemon's log. */
    static void logged(final String line) {
        System.err.println("porelod: " + line);
        System.err.flush();
    }

    /**
     * Answers whose task signed a service's request, judged by {@link
     * org.fuin.porelo.app.task.TaskSignatureCheck}.
     *
     * @param context The machine.
     * @param request The call's.
     * @return The principal, its project and its task.
     */
    static Map<String, Object> verifySignature(
            final PoreloContext context,
            final org.fuin.porelo.app.task.VerifySignatureRequest request) {
        final String project = request.project();
        final String service = request.service();
        if (!org.fuin.porelo.core.project.McpEndpoint.SERVICE.matcher(service).matches()) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "service"));
        }
        if (!org.fuin.porelo.app.task.TaskSignatureCheck.isProject(project)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "project"));
        }
        // Where the project's file is here, its list decides; where there is none (a service's
        // machine need not hold a clone), the namespace already binds the service, since SignFor
        // signs only for a service the project lists, and the check below judges as always. A file
        // that is found but cannot be read is no absence: nothing is known, so nothing is judged.
        java.util.@org.jspecify.annotations.Nullable List<String> listed = null;
        final java.nio.file.Path file =
                org.fuin.porelo.app.model.ProjectSource.resolve(context, project).file();
        if (file != null) {
            try {
                listed =
                        org.fuin.porelo.core.project.ProjectReader.endpoint(
                                        org.fuin.porelo.app.model.ProjectSource.require(
                                                context, project))
                                .map(org.fuin.porelo.core.project.McpEndpoint::signed)
                                .orElse(java.util.List.of());
            } catch (org.fuin.porelo.core.project.ProjectException unreadable) {
                throw new VarlinkException(
                        INTERFACE + ".CheckImpossible",
                        Map.of(
                                "reason",
                                org.fuin.porelo.app.task.TaskSignatureCheck.Cannot
                                        .LISTING_UNREADABLE
                                        .word(),
                                "detail",
                                "the project file " + file + " cannot be read"));
            }
        }
        if (listed != null && !listed.contains(service)) {
            throw new VarlinkException(INTERFACE + ".ServiceNotSigned", Map.of("service", service));
        }
        try {
            final org.fuin.porelo.app.task.TaskSignatureCheck.Answer signed =
                    org.fuin.porelo.app.task.TaskSignatureCheck.check(
                            context,
                            service,
                            project,
                            base64(request.bytes(), "bytes"),
                            base64(request.signature(), "signature"));
            return Map.of(
                    "principal", signed.principal(),
                    "project", signed.project(),
                    "task", signed.task());
        } catch (org.fuin.porelo.app.task.TaskSignatureCheck.Refused refused) {
            throw new VarlinkException(
                    INTERFACE + ".SignatureRefused",
                    Map.of(
                            "reason",
                            refused.reason().word(),
                            "detail",
                            Objects.requireNonNull(refused.getMessage())));
        } catch (org.fuin.porelo.app.task.TaskSignatureCheck.Impossible impossible) {
            throw new VarlinkException(
                    INTERFACE + ".CheckImpossible",
                    Map.of(
                            "reason",
                            impossible.reason().word(),
                            "detail",
                            Objects.requireNonNull(impossible.getMessage())));
        }
    }

    /** A field's bytes, in base64 or base64url, with its padding or without. */
    static byte[] base64(final String value, final String name) {
        try {
            return java.util.Base64.getUrlDecoder()
                    .decode(value.replace('+', '-').replace('/', '_'));
        } catch (IllegalArgumentException notBase64) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", name));
        }
    }

    /** Answers {@code Done}: the caller is judged before a malformed field, by TaskFinishing. */
    static void done(
            final PoreloContext context,
            final org.fuin.porelo.app.task.DoneRequest request,
            final TypedMethods.Malformed malformed,
            final org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {
        final String task = request.task();
        final org.fuin.porelo.app.base.BadRequest bad = malformed.bad();
        try {
            new org.fuin.porelo.app.task.TaskFinishing(context)
                    .finish(
                            new org.fuin.porelo.app.task.TaskFinishing.Request(
                                    task,
                                    caller instanceof org.fuin.porelo.wire.varlink.Caller.Task own
                                            ? own.task()
                                            : null,
                                    request.outcomeOrDone(),
                                    request.reason(),
                                    bad == null ? null : bad.field()));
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
            final TypedMethods.Malformed malformed,
            final org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {
        final String task = request.task();
        // For itself alone, as Done: a report under a child's or a sibling's name is words put in
        // its mouth for whoever started it.
        if (!(caller instanceof org.fuin.porelo.wire.varlink.Caller.Task own)
                || !task.equals(own.task())
                || !(new org.fuin.porelo.app.base.TaskIdentities(context).lookup(task, null)
                        instanceof org.fuin.porelo.app.base.TaskIdentities.Found found)) {
            throw new VarlinkException(
                    INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
        }
        malformed.raise();
        final String kind = request.kind();
        final String said = request.text();
        final String project = found.identity().project();
        // Read at each call, as the mail rules are: a bound the person lowered holds at once.
        final int most;
        try {
            most =
                    org.fuin.porelo.core.project.ProjectReader.read(
                                    org.fuin.porelo.app.model.ProjectSource.require(
                                            context, project))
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
                new org.fuin.porelo.app.base.TaskReservations(context)
                        .locked(
                                () -> {
                                    if (!(new org.fuin.porelo.app.base.TaskIdentities(context)
                                                            .lookup(task, null)
                                                    instanceof
                                                    org.fuin.porelo.app.base.TaskIdentities.Found
                                                            now)
                                            || !now.identity().recordedId().equals(incarnation)
                                            || !org.fuin.porelo.app.base.TaskReservations.matches(
                                                    context.paths(), now.identity())) {
                                        return Boolean.FALSE;
                                    }
                                    try {
                                        // Counted by the container the lookup found, never by
                                        // the work record, which a removal may have moved away.
                                        return new org.fuin.porelo.app.base.TaskReports(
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
                                    } catch (org.fuin.porelo.app.base.TaskReports.BoundReached ex) {
                                        return ex;
                                    } catch (IllegalArgumentException noContainer) {
                                        // No container id to count by: refused, never counted.
                                        return Boolean.FALSE;
                                    }
                                });
        if (kept instanceof org.fuin.porelo.app.base.TaskReports.Report report) {
            return Map.of("seq", report.seq());
        }
        if (kept instanceof org.fuin.porelo.app.base.TaskReports.BoundReached ex) {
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
        return new org.fuin.porelo.app.base.TaskReports(context.paths())
                .page(request.task(), request.afterOrStart())
                .asMap();
    }

    /**
     * Keeps a picture the socket's own task shows its person: a copy of a file in its workspace,
     * taken as the agent's user through no link, kept only when its bytes are a picture Porelo
     * keeps and within its project's bounds.
     */
    static Map<String, Object> show(
            final PoreloContext context,
            final org.fuin.porelo.app.task.ShowRequest request,
            final TypedMethods.Malformed malformed,
            final org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {
        final String task = request.task();
        // For itself alone, as Report: a picture under another's name is put before its person.
        if (!(caller instanceof org.fuin.porelo.wire.varlink.Caller.Task own)
                || !task.equals(own.task())
                || !(new org.fuin.porelo.app.base.TaskIdentities(context).lookup(task, null)
                        instanceof org.fuin.porelo.app.base.TaskIdentities.Found found)) {
            throw new VarlinkException(
                    INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
        }
        malformed.raise();
        final String given = request.path();
        final org.fuin.porelo.app.base.ShownPicture.WorkspacePath place =
                org.fuin.porelo.app.base.ShownPicture.workspacePath(given);
        final String path = place.path();
        final String name = org.fuin.porelo.app.base.ShownPicture.displayName(given);
        if (path == null) {
            throw new VarlinkException(
                    INTERFACE + ".FileNameRefused",
                    Map.of("name", name, "reason", java.util.Objects.requireNonNull(place.why())));
        }
        final String project = found.identity().project();
        // Read at each call, as the reports' bound is: a bound the person lowered holds at once.
        final org.fuin.porelo.core.project.Limits limits;
        try {
            limits =
                    org.fuin.porelo.core.project.ProjectReader.read(
                                    org.fuin.porelo.app.model.ProjectSource.require(
                                            context, project))
                            .limits();
        } catch (org.fuin.porelo.core.project.ProjectException ex) {
            // Without the reason: it names where the file lies and the machine's other projects.
            throw new VarlinkException(
                    INTERFACE + ".NotAllowed",
                    Map.of(
                            "message",
                            "the file of project '"
                                    + project
                                    + "' cannot be read, so it allows no picture"));
        }
        if (limits.shown() < 1) {
            throw new VarlinkException(
                    INTERFACE + ".NotAllowed",
                    Map.of(
                            "message",
                            "project '"
                                    + project
                                    + "' lets a task show no pictures: limits.shown is 0, the"
                                    + " default"));
        }
        final byte[] taken = taken(context, task, path, limits.shownBytes(), name);
        final org.fuin.porelo.app.base.ShownPicture.Read seen =
                org.fuin.porelo.app.base.ShownPicture.read(taken);
        final byte[] bytes;
        final org.fuin.porelo.app.base.ShownPicture.Read read;
        if ("svg".equals(seen.kind())) {
            // Only the SVG written anew from the allowlist is kept, numbered and handed on.
            final org.fuin.porelo.app.base.ShownSvg.Outcome outcome =
                    org.fuin.porelo.app.base.ShownSvg.clean(taken, limits.shownBytes());
            if (outcome instanceof org.fuin.porelo.app.base.ShownSvg.TooLarge) {
                throw new VarlinkException(
                        INTERFACE + ".PictureTooLarge", Map.of("limit", limits.shownBytes()));
            }
            if (!(outcome instanceof org.fuin.porelo.app.base.ShownSvg.Cleaned cleaned)) {
                throw new VarlinkException(INTERFACE + ".NotAPicture", Map.of("kind", "svg"));
            }
            bytes = cleaned.bytes();
            read = cleaned.read();
        } else if (seen.kept()) {
            bytes = taken;
            read = seen;
        } else {
            throw new VarlinkException(INTERFACE + ".NotAPicture", Map.of("kind", seen.kind()));
        }
        // Checked here, outside the lock: a picture refused is never taken for a task gone.
        final org.fuin.porelo.app.base.TaskShown.Checked picture;
        try {
            picture = org.fuin.porelo.app.base.TaskShown.check(read, bytes);
        } catch (IllegalArgumentException notKept) {
            throw new VarlinkException(INTERFACE + ".NotAPicture", Map.of("kind", read.kind()));
        }
        final String incarnation = found.identity().recordedId();
        // Under the lock a removal takes, and only for the container the check found.
        final Object kept =
                new org.fuin.porelo.app.base.TaskReservations(context)
                        .locked(
                                () -> {
                                    if (!(new org.fuin.porelo.app.base.TaskIdentities(context)
                                                            .lookup(task, null)
                                                    instanceof
                                                    org.fuin.porelo.app.base.TaskIdentities.Found
                                                            now)
                                            || !now.identity().recordedId().equals(incarnation)
                                            || !org.fuin.porelo.app.base.TaskReservations.matches(
                                                    context.paths(), now.identity())) {
                                        return Boolean.FALSE;
                                    }
                                    try {
                                        return new org.fuin.porelo.app.base.TaskShown(
                                                        context.paths())
                                                .keep(
                                                        task,
                                                        now.identity().recordedId(),
                                                        picture,
                                                        name,
                                                        limits.shown());
                                    } catch (IllegalArgumentException noContainer) {
                                        // Only an id or a name keep does not take: the picture
                                        // was checked above, before the lock.
                                        return Boolean.FALSE;
                                    }
                                });
        if (kept instanceof org.fuin.porelo.app.base.TaskShown.Draft draft) {
            return Map.of("number", draft.number());
        }
        // Removed, or its name started again, since the check: the socket's task is gone.
        throw new VarlinkException(INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
    }

    /** Reads the file out of the task's container, at most one byte past the bound. */
    static byte[] taken(
            final PoreloContext context,
            final String task,
            final String path,
            final long bound,
            final String name)
            throws java.io.IOException {
        final java.nio.file.Path directory = context.paths().tasks().workRecords();
        org.fuin.porelo.wire.Directories.create(directory);
        java.nio.file.Files.setPosixFilePermissions(
                directory, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final java.nio.file.Path copy =
                java.nio.file.Files.createTempFile(
                        directory,
                        ".shown-",
                        ".part",
                        java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                                java.nio.file.attribute.PosixFilePermissions.fromString(
                                        "rw-------")));
        try {
            final org.fuin.porelo.runtime.container.FileRead read;
            try {
                read = context.files().read(task, path, bound + 1, copy);
            } catch (org.fuin.porelo.runtime.ContainerException ex) {
                throw new java.io.IOException("the file could not be read in the task", ex);
            }
            switch (read.outcome()) {
                case READ -> {}
                case MISSING ->
                        throw new VarlinkException(
                                INTERFACE + ".FileNameRefused",
                                Map.of("name", name, "reason", "there is no such file"));
                case LINKED ->
                        throw new VarlinkException(
                                INTERFACE + ".FileNameRefused",
                                Map.of("name", name, "reason", "a link is on its way"));
                case NOT_A_FILE ->
                        throw new VarlinkException(
                                INTERFACE + ".FileNameRefused",
                                Map.of("name", name, "reason", "it is not a regular file"));
                case FAILED ->
                        throw new java.io.IOException(
                                "the file could not be read in the task (exit "
                                        + read.exitCode()
                                        + ")");
            }
            if (java.nio.file.Files.size(copy) > bound) {
                throw new VarlinkException(INTERFACE + ".PictureTooLarge", Map.of("limit", bound));
            }
            return java.nio.file.Files.readAllBytes(copy);
        } finally {
            java.nio.file.Files.deleteIfExists(copy);
        }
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
        final org.fuin.porelo.app.base.TaskShown.Watch watch =
                new org.fuin.porelo.app.base.TaskShown(context.paths()).watch(task);
        final List<Map<String, Object>> first =
                watch.first().stream()
                        .map(org.fuin.porelo.app.base.TaskShown.Draft::asMap)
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
            for (final org.fuin.porelo.app.base.TaskShown.Draft change : watch.next()) {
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
        final org.fuin.porelo.app.base.TaskShown.Part part =
                new org.fuin.porelo.app.base.TaskShown(context.paths())
                        .content(task, number, request.start());
        if (part == null) {
            throw new VarlinkException(
                    INTERFACE + ".NoSuchDraft", Map.of("task", task, "number", number));
        }
        return Map.of(
                "data", java.util.Base64.getEncoder().encodeToString(part.data()),
                "more", part.more());
    }

    /** Answers the file a task handed back, or why there is none; from the host's files alone. */
    static Map<String, Object> result(final PoreloContext context, final String task) {
        // A task's name and nothing else: one with a directory part would read beside the results.
        if (!org.fuin.porelo.app.base.TaskResult.named(task)) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        final org.fuin.porelo.app.base.TaskResult.Answer answer =
                new org.fuin.porelo.app.base.TaskResult(context.paths()).answer(task);
        if (answer != null) {
            return answer.asMap();
        }
        if (new org.fuin.porelo.app.base.TaskIdentities(context).lookup(task, null)
                instanceof org.fuin.porelo.app.base.TaskIdentities.Found) {
            throw new VarlinkException(INTERFACE + ".NoResultNamed", Map.of("task", task));
        }
        throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
    }

    /** Answers {@code Usage}. */
    static void handleUsage(
            PoreloContext context,
            org.fuin.porelo.app.task.TaskRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String task = request.task();
        if (!org.fuin.porelo.app.task.TaskUsage.validTask(task))
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        replies.last(
                Map.of(
                        "usage",
                        new org.fuin.porelo.app.task.TaskUsage(context).read(task).asMap()));
    }

    /** Answers {@code Records}. */
    static void handleRecords(
            RecordReadings recordReadings,
            org.fuin.porelo.app.task.RecordsRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String project = request.project();
        try {
            replies.last(
                    recordReadings.page(
                            project,
                            request.sinceTime(),
                            request.from(),
                            org.fuin.porelo.wire.varlink.VarlinkConnection.MAX_MESSAGE));
        } catch (java.io.IOException ex) {
            throw new org.fuin.porelo.wire.varlink.VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the records of project " + project + " cannot be read", ex)));
        }
    }

    /** Answers {@code RecordCalls}. */
    static void handleRecordCalls(
            PoreloContext context,
            org.fuin.porelo.app.task.RecordCallsRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String project = request.project();
        final String task = request.task();
        final long from = request.from();
        final Map<String, Object> record;
        try {
            record =
                    new org.fuin.porelo.app.task.TaskRunRecords(context)
                            .record(project, task, request.startedAt())
                            .orElseThrow(() -> RecordPages.changed(task));
        } catch (java.io.IOException ex) {
            throw new org.fuin.porelo.wire.varlink.VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the record of task " + task + " cannot be read", ex)));
        }
        replies.last(
                RecordPages.calls(
                        record,
                        task,
                        request.updatedAt(),
                        from,
                        org.fuin.porelo.wire.varlink.VarlinkConnection.MAX_MESSAGE));
    }

    /** Answers {@code Report}. */
    static void handleReport(
            PoreloContext context,
            org.fuin.porelo.app.task.ReportRequest request,
            TypedMethods.Malformed malformed,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {

        try {
            replies.last(report(context, request, malformed, caller));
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

    /** Answers {@code Show}. */
    static void handleShow(
            PoreloContext context,
            org.fuin.porelo.app.task.ShowRequest request,
            TypedMethods.Malformed malformed,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {

        try {
            replies.last(show(context, request, malformed, caller));
        } catch (java.io.IOException ex) {
            // Answered, so the task knows its picture was not kept.
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the picture of task " + request.task() + " cannot be kept",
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

    /** Answers {@code RefreshTask}. */
    static void handleRefreshTask(
            PoreloContext context,
            org.fuin.porelo.app.task.TaskRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final org.fuin.porelo.app.task.TaskRefresh.Result result =
                new org.fuin.porelo.app.task.TaskRefresh(context).refresh(request.task());
        if (result.outcome() == org.fuin.porelo.app.task.TaskRefresh.Outcome.NO_SUCH_TASK) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", request.task()));
        }
        replies.last(result.asMap());
    }

    /** Answers {@code Stop}. */
    static void handleStop(
            TaskControl control,
            ReviewParts reviews,
            org.fuin.porelo.app.task.TaskRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // Stops and keeps. What used to be Stop(purge:) is Remove, because one verb
        // that destroys depending on a flag is one people press without reading.
        final TaskControl.Stopped result = control.stop(request.task());
        ended(reviews, request.task(), result);
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("outcome", result.outcome().name());
        answer.put("helpers", result.helpers());
        answer.put("surviving", result.surviving());
        answer.put("detail", result.detail() == null ? "" : result.detail());
        replies.last(answer);
    }

    /** Answers {@code Remove}. */
    static void handleRemove(
            TaskControl control,
            ReviewParts reviews,
            org.fuin.porelo.app.task.RemoveRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final TaskControl.Stopped result =
                control.remove(request.task(), request.rescued(), request.forced());
        ended(reviews, request.task(), result);
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("outcome", result.outcome().name());
        answer.put("work", result.work() == null ? "" : result.work());
        answer.put("rescuedRef", result.rescuedRef() == null ? "" : result.rescuedRef());
        answer.put("removed", result.removed());
        answer.put("detail", result.detail() == null ? "" : result.detail());
        answer.put("discarded", result.discarded());
        replies.last(answer);
    }

    /** Answers {@code Label}. */
    static void handleLabel(
            TaskControl control,
            org.fuin.porelo.app.task.LabelRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // Through TaskControl, which is what the CLI drives too. A caption written by
        // one surface and invisible to the other would be worse than none.
        final String caption = request.caption();
        final TaskControl.Labelled outcome = control.label(request.task(), caption);
        replies.last(
                Map.of(
                        "outcome",
                        outcome.name(),
                        "label",
                        outcome == TaskControl.Labelled.LABELLED ? caption.strip() : ""));
    }

    /** Answers {@code Panic}. */
    static void handlePanic(
            PoreloContext context,
            org.fuin.porelo.app.task.PanicRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // The same operation the CLI runs, not a faster one. Somebody reaches for this
        // when they do not know what is wrong, which is the worst moment for two
        // implementations of "stop everything" to differ - and it is why shelling out
        // to 'porelo panic' was never an acceptable answer for an interface.
        //
        // It stops and never removes: every workspace, log and unpushed commit
        // survives, and Start brings a task back with the work it had.
        final TaskPanic.Result result =
                new TaskPanic(context).panic(request.previewOnly(), "daemon");
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("tasks", result.tasks().stream().map(TaskPanic.Stopped::asMap).toList());
        answer.put("surviving", result.surviving());
        answer.put("unrecorded", result.unrecorded());
        answer.put("previewed", result.previewed());
        answer.put("journalled", result.journalled());
        if (result.hold() != null) {
            answer.put("hold", result.hold().asMap());
        }
        if (result.holdFailed() != null) {
            answer.put("holdFailed", result.holdFailed());
        }
        replies.last(answer);
    }

    /**
     * Answers {@code LiftStartsHold}: the person's Go on, for this account alone.
     *
     * @param context The machine.
     * @param kind The hold's kind, as a List or Watch answered it.
     * @param id The hold's id, as a List or Watch answered it.
     * @param replies Where the answer goes.
     * @param caller Who asks: the person alone may lift a hold.
     * @throws java.io.IOException When the answer cannot be sent; a lift that cannot be kept is the
     *     contract's Failed.
     */
    static void handleLiftStartsHold(
            PoreloContext context,
            String kind,
            String id,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {
        handleLiftStartsHold(context, kind, id, replies, caller, () -> {});
    }

    /**
     * Answers {@code LiftStartsHold}, then starts bringing back what the lift listed.
     *
     * @param context The machine.
     * @param kind The hold's kind, as a List or Watch answered it.
     * @param id The hold's id, as a List or Watch answered it.
     * @param replies Where the answer goes.
     * @param caller Who asks: the person alone may lift a hold.
     * @param afterLift Starts a pass that brings the listed tasks back, without waiting for it;
     *     after a restart's lift alone.
     * @throws java.io.IOException When the answer cannot be sent; a lift that cannot be kept is the
     *     contract's Failed.
     */
    static void handleLiftStartsHold(
            PoreloContext context,
            String kind,
            String id,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller,
            Runnable afterLift)
            throws java.io.IOException {
        if (!(caller instanceof org.fuin.porelo.wire.varlink.Caller.Owner)) {
            // The person's word alone: a task's endpoint never offers it, and this says so again.
            throw new VarlinkException(
                    INTERFACE + ".NotAllowed",
                    Map.of("message", "LiftStartsHold is the person's alone"));
        }
        final org.fuin.porelo.app.task.StartsHolds holds =
                new org.fuin.porelo.app.task.StartsHolds(context);
        final org.fuin.porelo.app.task.StartsHolds.Lifted lifted;
        try {
            lifted = holds.lift(kind, id, "the person, over the socket");
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of("message", "the lift could not be kept: " + ex.getMessage()));
        }
        switch (lifted) {
            case LIFTED -> {
                replies.last(Map.of("listed", holds.listed()));
                // A restart's lift brings back what the restart stopped; an emergency stop's
                // starts nothing it stopped.
                if (org.fuin.porelo.app.task.StartsHolds.RESTART.equals(kind)) {
                    afterLift.run();
                }
            }
            case NOT_HELD ->
                    throw new VarlinkException(
                            INTERFACE + ".NotHeld", Map.of("kind", kind, "id", id));
            case NOT_LIFTABLE ->
                    throw new VarlinkException(INTERFACE + ".NotLiftable", Map.of("kind", kind));
        }
    }

    /** Answers {@code Lock}. */
    static void handleLock(
            PoreloContext context,
            org.fuin.porelo.app.task.LockRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // The vault part's own check: a vault named must be the daemon's own.
        VaultMethods.requireRequestedVault(context, request.vault());
        final Map<String, Object> answer = new LinkedHashMap<>();
        final boolean keyring = org.fuin.porelo.vault.KernelKeyring.available();
        answer.put("keyring", keyring);
        final org.fuin.porelo.vault.KernelKeyring.Forgotten forgotten =
                new org.fuin.porelo.app.vault.VaultForgetting(context).forget();
        if (forgotten == org.fuin.porelo.vault.KernelKeyring.Forgotten.UNKNOWN) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            "The keyring did not answer; treat the vault as still unlocked and retry"));
        }
        // Only a clearing counts as one. A keyring that could not answer must not read
        // as "there was nothing", which is what a boolean made of it.
        answer.put("wasCached", forgotten == org.fuin.porelo.vault.KernelKeyring.Forgotten.CLEARED);
        // Locking does not reach a running task: its proxy read the credential when it
        // started and holds it in its own memory. Stopping the task is what ends that,
        // and an interface that said "locked" without saying this would be claiming
        // more than happened.
        answer.put(
                "holding",
                context.containers().poreloTasks().stream()
                        .filter(org.fuin.porelo.runtime.ContainerSummary::running)
                        .count());
        replies.last(answer);
    }

    /** Answers {@code Watch}. */
    static void handleWatch(
            PoreloContext context,
            TaskInventory inventory,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        if (!replies.streaming()) {
            // Asked without 'more', which is a client wanting the state once. Answering
            // with the list rather than an error means one method serves both, and a
            // client that cannot stream is not locked out of the data.
            final List<TaskInventory.Task> found = inventory.tasks();
            final Map<String, Object> once = new java.util.LinkedHashMap<>();
            once.put(
                    "tasks",
                    afterRestart(
                            context, found, inventory.rows(found, TaskLifecycleMethods::logged)));
            once.put("unrecognized", inventory.unrecognized(found));
            held(context, once, TaskLifecycleMethods::logged);
            replies.last(once);
            return;
        }
        List<String> previous = null;
        while (replies.open()) {
            final List<TaskInventory.Task> tasks = inventory.tasks();
            // Only on change - and "change" cannot include the age. The runtime's state
            // is a phrase carrying one: 'Up 3 seconds' becomes 'Up 4 seconds' a second
            // later, so comparing the whole answer made this fire every second and told
            // a fleet view to redraw because a clock had moved. Measured against a real
            // task, which is the only way this shows up at all.
            final List<String> unrecognized = inventory.unrecognized(tasks);
            // Told the log only with a reply sent, so a journal that stays unreadable
            // is named once per answer, not once a poll.
            final List<String> unreadable = new java.util.ArrayList<>();
            final List<Map<String, Object>> rows =
                    afterRestart(context, tasks, inventory.rows(tasks, unreadable::add));
            final List<String> settled =
                    new java.util.ArrayList<>(rows.stream().map(WireRows::withoutAge).toList());
            settled.addAll(unrecognized);
            final Map<String, Object> answer = new java.util.LinkedHashMap<>();
            answer.put("tasks", rows);
            answer.put("unrecognized", unrecognized);
            // A hold set or lifted is a change; the host's last start moves with the clock only.
            held(context, answer, unreadable::add);
            settled.add(String.valueOf(answer.get("startsHeld")));
            // A limit recorded, cleared or ended, and the deputy's state, are changes too.
            settled.add(String.valueOf(answer.get("usageReached")));
            settled.add(String.valueOf(answer.get("deputy")));
            if (!settled.equals(previous)) {
                replies.more(answer);
                unreadable.forEach(TaskLifecycleMethods::logged);
                previous = settled;
            }
            sleep(PoreloDaemon.watchInterval(context.limits()));
        }
    }

    /** Answers {@code WorkHeld}. */
    static void handleWorkHeld(
            PoreloContext context,
            org.fuin.porelo.app.task.TaskRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String task = request.task();
        if (!ContainerName.isTask(task)) {
            // The same refusal as everywhere else that takes a container name: a name
            // Porelo did not create belongs to somebody else, and this one runs git
            // inside it.
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        final boolean up =
                context.containers().poreloTasks().stream()
                        .anyMatch(each -> each.name().equals(task) && each.running());
        final org.fuin.porelo.app.model.UnhandedWork.Held held =
                up
                        ? new org.fuin.porelo.app.task.TaskControl(context).heldBy(task)
                        : org.fuin.porelo.app.model.UnhandedWork.read(
                                context.paths().tasks().containerState(task));
        final Map<String, Object> answer = new java.util.LinkedHashMap<>();
        answer.put("readable", Boolean.valueOf(held.readable()));
        answer.put("changedFiles", Integer.valueOf(held.changedFiles()));
        answer.put("unpushedCommits", Integer.valueOf(held.unpushedCommits()));
        if (held.asOf() != null) {
            answer.put("asOf", held.asOf());
        }
        replies.last(answer);
    }

    /** Registers this part's methods. */
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            ReadingSweep sweep,
            ReviewParts reviews) {
        // The same question 'porelo task list' asks, answered by the same code. A second
        // implementation is how the two come to disagree about what is running.
        TypedMethods.register(
                server,
                TaskRequests.USAGE,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleUsage(context, request, replies));

        // The same answer as 'porelo task records', from the same code; never the files. A run of
        // pages reads the record files once.
        final RecordReadings recordReadings =
                new RecordReadings(
                        java.time.Instant::now,
                        (project, since) ->
                                new org.fuin.porelo.app.task.TaskRunRecords(context)
                                        .since(project, since),
                        task ->
                                java.nio.file.Files.exists(
                                        context.paths().tasks().workRecord(task),
                                        java.nio.file.LinkOption.NOFOLLOW_LINKS));

        sweep.add(recordReadings::release);

        TypedMethods.register(
                server,
                TaskRequests.RECORDS,
                Allowed.OWNER,
                (caller, request, replies) -> handleRecords(recordReadings, request, replies));

        // The rest of a record too large alone for one reply, for the record as it was answered.
        TypedMethods.register(
                server,
                TaskRequests.RECORD_CALLS,
                Allowed.OWNER,
                (caller, request, replies) -> handleRecordCalls(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.LIST,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> replies.last(list(context, inventory)));

        TypedMethods.registerDeferring(
                server,
                TaskRequests.DONE,
                org.fuin.porelo.app.task.DoneRequest::malformed,
                Allowed.OWNER_OR_TASK,
                (caller, request, malformed, replies) -> {
                    done(context, request, malformed, caller);
                    replies.last(Map.of());
                });

        TypedMethods.registerDeferring(
                server,
                TaskRequests.REPORT,
                org.fuin.porelo.app.task.ReportRequest::malformed,
                Allowed.OWNER_OR_TASK,
                (caller, request, malformed, replies) ->
                        handleReport(context, request, malformed, replies, caller));

        TypedMethods.registerDeferring(
                server,
                TaskRequests.SHOW,
                org.fuin.porelo.app.task.ShowRequest::malformed,
                Allowed.OWNER_OR_TASK,
                (caller, request, malformed, replies) ->
                        handleShow(context, request, malformed, replies, caller));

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
                TaskRequests.VERIFY_SIGNATURE,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(verifySignature(context, request)));

        TypedMethods.register(
                server,
                TaskRequests.REPORTS,
                Allowed.OWNER,
                (caller, request, replies) -> handleReports(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.RESULT,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(result(context, request.task())));

        TypedMethods.register(
                server,
                TaskRequests.REFRESH_TASK,
                Allowed.OWNER,
                (caller, request, replies) -> handleRefreshTask(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.STOP,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleStop(control, reviews, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.REMOVE,
                Allowed.OWNER,
                (caller, request, replies) -> handleRemove(control, reviews, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.LABEL,
                Allowed.OWNER,
                (caller, request, replies) -> handleLabel(control, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.PANIC,
                Allowed.OWNER,
                (caller, request, replies) -> handlePanic(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.LOCK,
                Allowed.OWNER,
                (caller, request, replies) -> handleLock(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.WATCH,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleWatch(context, inventory, replies));

        TypedMethods.register(
                server,
                TaskRequests.WORK_HELD,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleWorkHeld(context, request, replies));
    }
}
