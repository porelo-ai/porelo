package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.LogFiles.logOf;
import static org.fuin.porelo.daemon.LogFormatting.formatted;
import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.daemon.LogFormatting.Formatting;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * Registers and answers the methods of a task's history: its usage, its records, its logs, their
 * archive and pages back through them and through its terminal recording.
 */
final class TaskHistoryMethods {

    private TaskHistoryMethods() {}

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

    /** Answers {@code Logs}. */
    static void handleLogs(
            PoreloContext context,
            org.fuin.porelo.app.task.TaskRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // Listed, not guessed: which files a task has depends on what it started, and a
        // client that knew the names would open an empty viewer for one that never
        // existed.
        replies.last(
                Map.of(
                        "logs",
                        new TaskInventory(TaskInventory.Parts.of(context))
                                .logs(request.task()).stream()
                                        .map(TaskInventory.Log::asMap)
                                        .toList()));
    }

    /** Answers {@code LogArchive}. */
    static void handleLogArchive(
            PoreloContext context,
            org.fuin.porelo.app.task.LogArchiveRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String task = request.task();
        if (!ContainerName.isTask(task)) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        final org.fuin.porelo.app.task.TaskLogArchiving.Result result;
        try {
            result =
                    new org.fuin.porelo.app.task.TaskLogArchiving(context)
                            .archive(
                                    new org.fuin.porelo.app.task.TaskLogArchiving.Request(
                                            task, null, request.agentOutputAsked()));
        } catch (java.io.IOException ex) {
            throw new VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the logs of task "
                                            + ContainerName.unprefixed(task)
                                            + " cannot be archived",
                                    ex)));
        }
        replies.last(Map.of("path", result.path().toString(), "files", result.files()));
    }

    /** Answers {@code ScreenBefore}. */
    static void handleScreenBefore(
            PoreloContext context,
            org.fuin.porelo.app.task.ScreenBeforeRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // A page back through the recording the task's root keeps of its session, for
        // a client scrolling past what Screen shows. Read from files alone, so a task
        // that stopped still has its earlier output.
        final String task = request.task();
        if (!ContainerName.isTask(task)) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        replies.last(
                screenBefore(
                        context.paths().tasks().containerState(task),
                        context.account().keptDays(),
                        java.time.Instant.now(),
                        request.of(),
                        request.before(),
                        request.lines(),
                        request.escapesAsked(),
                        task));
    }

    /** Answers {@code LogBefore}. */
    static void handleLogBefore(
            PoreloContext context,
            org.fuin.porelo.app.task.LogBeforeRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // A page back from a position Tail or this gave out, for a client scrolling up
        // past what Tail sent: read back in blocks, never the whole log.
        final String task = request.task();
        final String name = request.log();
        final Path log = logOf(context, task, name);
        if (log == null) {
            throw new VarlinkException(INTERFACE + ".NoSuchLog", Map.of("task", task, "log", name));
        }
        try (Formatting formatted = Formatting.of(context, request.formattedAsked(), log)) {
            replies.last(
                    logBefore(
                            log,
                            request.of(),
                            request.before(),
                            request.lines(),
                            formatted.function(),
                            task,
                            name));
        }
    }

    /**
     * Answers LogBefore for a log that is there: its lines before a position, as the agent shows
     * them when a formatting is given.
     *
     * @param log The log.
     * @param of What the position is a position in, as Tail named it.
     * @param before A position the caller was given, {@code 0} or larger.
     * @param lines How many lines at most.
     * @param formatting The agent's formatting, or {@code null}.
     * @param task The container name asked for, for NoSuchLog.
     * @param name The log name asked for, for NoSuchLog.
     * @return The reply.
     * @throws VarlinkException NoSuchLog for a log that is not the one {@code of} names, as one
     *     made anew since.
     */
    static Map<String, Object> logBefore(
            final Path log,
            final String of,
            final long before,
            final int lines,
            final java.util.function.@Nullable Function<List<String>, List<@Nullable String>>
                    formatting,
            final String task,
            final String name) {
        final java.util.function.Supplier<VarlinkException> gone =
                () ->
                        new VarlinkException(
                                INTERFACE + ".NoSuchLog", Map.of("task", task, "log", name));
        // Looked at before the read and after it: a log made anew in between is not the one named.
        named(log, of, gone);
        final LogPages.Page read = LogPages.ofLog(log, before, lines, gone);
        named(log, of, gone);
        // Bound by what is sent: the agent's formatter lengthens lines after the page was read.
        final LogPages.Page page = LogPages.fit(read, formatted(formatting, read.lines()));
        return Map.of("lines", page.lines(), "offset", page.offset(), "atStart", page.atStart());
    }

    /** Refuses a log or recording that is not the one a client was given positions in. */
    static void named(
            final Path path,
            final String of,
            final java.util.function.Supplier<VarlinkException> gone) {
        try {
            if (!of.equals(LogIdentity.of(path))) {
                throw gone.get();
            }
        } catch (java.io.IOException ex) {
            throw gone.get();
        }
    }

    /**
     * Answers ScreenBefore: the lines of a task's session recording before a position.
     *
     * @param state The task's state directory.
     * @param keptDays How many days the recording's files are kept.
     * @param now What "now" is.
     * @param of What the position is a position in, as Screen named it.
     * @param before A position the caller was given, {@code 0} or larger.
     * @param lines How many lines at most.
     * @param escapes Whether to keep the escapes, for a client that draws them.
     * @param task The container name asked for, for NoSuchLog.
     * @return The reply.
     * @throws VarlinkException NoSuchLog for a recording that is not the one {@code of} names, as
     *     one begun anew since.
     */
    static Map<String, Object> screenBefore(
            final Path state,
            final int keptDays,
            final java.time.Instant now,
            final String of,
            final long before,
            final int lines,
            final boolean escapes,
            final String task) {
        final java.util.function.Supplier<VarlinkException> gone =
                () ->
                        new VarlinkException(
                                INTERFACE + ".NoSuchLog",
                                Map.of(
                                        "task",
                                        task,
                                        "log",
                                        org.fuin.porelo.app.taskstate.ScreenFile.RECORDING));
        try (ScreenRecording recording = ScreenRecording.open(state, keptDays, now)) {
            if (recording == null || !recording.of().equals(of)) {
                throw gone.get();
            }
            final LogPages.Page read = LogPages.read(recording, before, lines, gone, SCREEN_FAILED);
            final LogPages.Page page =
                    LogPages.fit(
                            read,
                            read.lines().stream()
                                    .<@Nullable String>map(
                                            line ->
                                                    escapes
                                                            ? line.endsWith("\r")
                                                                    ? line.substring(
                                                                            0, line.length() - 1)
                                                                    : line
                                                            : ScreenRecording.plain(line))
                                    .toList());
            return Map.of(
                    "lines", page.lines(), "offset", page.offset(), "atStart", page.atStart());
        } catch (java.nio.file.NoSuchFileException ex) {
            // The writer began a new recording while this one was opened.
            throw gone.get();
        } catch (java.io.IOException ex) {
            // A fixed text: the exception's names the path under the state directory.
            throw LogPages.failed(SCREEN_FAILED);
        }
    }

    /** What a client is told when a session recording cannot be read. */
    static final String SCREEN_FAILED = "The terminal session's recording could not be read";

    /**
     * Registers this function's methods.
     *
     * @param server Where.
     * @param context The machine.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     */
    static void register(VarlinkServer server, PoreloContext context, ReadingSweep sweep) {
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
                TaskRequests.LOGS,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleLogs(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.LOG_ARCHIVE,
                Allowed.OWNER,
                (caller, request, replies) -> handleLogArchive(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.SCREEN_BEFORE,
                Allowed.OWNER,
                (caller, request, replies) -> handleScreenBefore(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.LOG_BEFORE,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleLogBefore(context, request, replies));
    }
}
