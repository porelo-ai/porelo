package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.LogFiles.logOf;
import static org.fuin.porelo.daemon.LogFormatting.formatted;
import static org.fuin.porelo.daemon.TaskRequestMapper.on;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.AnswerSize;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.RecordsFrom;
import org.fuin.porelo.app.task.TaskLogArchiving;
import org.fuin.porelo.app.task.TaskRunRecords;
import org.fuin.porelo.app.task.TaskUsage;
import org.fuin.porelo.app.taskstate.ScreenFile;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.NoSuchLog;
import org.fuin.porelo.contracts.daemon.common.NoSuchTask;
import org.fuin.porelo.contracts.daemon.taskhistory.Log;
import org.fuin.porelo.contracts.daemon.taskhistory.LogArchiveAnswer;
import org.fuin.porelo.contracts.daemon.taskhistory.LogArchiveRequest;
import org.fuin.porelo.contracts.daemon.taskhistory.LogBeforeAnswer;
import org.fuin.porelo.contracts.daemon.taskhistory.LogBeforeRequest;
import org.fuin.porelo.contracts.daemon.taskhistory.LogsAnswer;
import org.fuin.porelo.contracts.daemon.taskhistory.LogsRequest;
import org.fuin.porelo.contracts.daemon.taskhistory.Operation;
import org.fuin.porelo.contracts.daemon.taskhistory.RecordCallsAnswer;
import org.fuin.porelo.contracts.daemon.taskhistory.RecordCallsRequest;
import org.fuin.porelo.contracts.daemon.taskhistory.RecordChanged;
import org.fuin.porelo.contracts.daemon.taskhistory.RecordsAnswer;
import org.fuin.porelo.contracts.daemon.taskhistory.RecordsRequest;
import org.fuin.porelo.contracts.daemon.taskhistory.ScreenBeforeAnswer;
import org.fuin.porelo.contracts.daemon.taskhistory.ScreenBeforeRequest;
import org.fuin.porelo.contracts.daemon.taskhistory.TaskHistoryRoutes;
import org.fuin.porelo.contracts.daemon.taskhistory.TaskHistoryServer;
import org.fuin.porelo.contracts.daemon.taskhistory.Usage;
import org.fuin.porelo.contracts.daemon.taskhistory.UsageAnswer;
import org.fuin.porelo.contracts.daemon.taskhistory.UsageCount;
import org.fuin.porelo.contracts.daemon.taskhistory.UsageGroup;
import org.fuin.porelo.contracts.daemon.taskhistory.UsageRequest;
import org.fuin.porelo.contracts.daemon.taskhistory.UsageTotals;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.UsageSums;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.daemon.LogFormatting.Formatting;
import org.jspecify.annotations.Nullable;

/**
 * Serves the contract of a task's history: its usage, its records, its logs, their archive and
 * pages back through them and through its terminal recording.
 */
final class TaskHistoryMethods implements TaskHistoryServer {

    private final PoreloContext context;

    private final RecordReadings readings;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     */
    TaskHistoryMethods(final PoreloContext context, final ReadingSweep sweep) {
        this.context = context;
        // The same answer as 'porelo task records', from the same code; never the files. A run of
        // pages reads the record files once.
        this.readings =
                new RecordReadings(
                        Instant::now,
                        (project, since) ->
                                new TaskRunRecords(context)
                                        .since(project, since).stream()
                                                .map(TaskHistoryMethods::complete)
                                                .toList(),
                        task ->
                                Files.exists(
                                        context.paths().tasks().workRecord(task),
                                        LinkOption.NOFOLLOW_LINKS));
        sweep.add(readings::release);
    }

    /**
     * Adds this contract to a socket's.
     *
     * @param contracts The socket's contracts.
     * @param server What serves it.
     */
    static void add(final DaemonContracts contracts, final TaskHistoryMethods server) {
        contracts.<Operation>add(
                guard -> TaskHistoryRoutes.of(server, TaskHistoryMethods::allowed, guard));
    }

    /** Whom each call answers. */
    private static Allowed allowed(final Operation operation) {
        return switch (operation) {
            case LOGS, LOG_BEFORE, USAGE -> Allowed.OWNER_OR_TASK;
            case LOG_ARCHIVE, RECORDS, RECORD_CALLS, SCREEN_BEFORE -> Allowed.OWNER;
        };
    }

    @Override
    public UsageAnswer usage(final Call<UsageRequest> call) {
        final String task = call.request().task();
        if (!TaskUsage.validTask(task)) {
            throw new NoSuchTask(task);
        }
        return UsageAnswer.builder().usage(usage(new TaskUsage(context).read(task))).build();
    }

    private static Usage usage(final UsageSums.Summary summary) {
        return Usage.builder()
                .state(summary.state())
                .totals(totals(summary.totals()))
                .models(groups(summary.models()))
                .agents(groups(summary.agents()))
                .days(groups(summary.days()))
                .hours(groups(summary.hours()))
                .build();
    }

    private static List<UsageGroup> groups(final List<UsageSums.Group> groups) {
        return groups.stream()
                .map(
                        each ->
                                UsageGroup.builder()
                                        .name(each.name())
                                        .totals(totals(each.totals()))
                                        .build())
                .toList();
    }

    /** The counts in the order the sums keep them. */
    private static UsageTotals totals(final UsageSums.Totals totals) {
        final List<UsageSums.Count> counts = totals.fields();
        return UsageTotals.builder()
                .requests(totals.requests())
                .input(count(counts.get(0)))
                .cacheRead(count(counts.get(1)))
                .cacheWrite(count(counts.get(2)))
                .output(count(counts.get(3)))
                .reasoning(count(counts.get(4)))
                .build();
    }

    private static UsageCount count(final UsageSums.Count count) {
        final UsageCount.Builder answer = UsageCount.builder().missing(count.missing());
        final Long tokens = count.tokens();
        if (tokens != null) {
            answer.tokens(tokens);
        }
        return answer.build();
    }

    @Override
    public RecordsAnswer records(final Call<RecordsRequest> call) {
        final RecordsRequest request = call.request();
        final String project = projectNamed(request.project());
        final Instant since = TaskRunRecords.parseSince(request.since());
        if (since == null) {
            throw new InvalidParameter("since");
        }
        final RecordsFrom from = RecordsFrom.of(request.from());
        final Map<String, Object> page;
        try {
            page = readings.page(project, since, from, AnswerSize.MOST);
        } catch (final IOException ex) {
            throw new Failed(
                    FileFailure.said("the records of project " + project + " cannot be read", ex));
        }
        return TaskAnswers.written(RecordsAnswer.read(page));
    }

    /**
     * A record with every member the contract requires: one an older build of Porelo wrote lacks
     * its parts and what is known of its agent's end today, which are answered empty.
     */
    static Map<String, Object> complete(final Map<String, Object> record) {
        final Map<String, Object> complete = new LinkedHashMap<>(record);
        complete.putIfAbsent("workspace", "");
        complete.putIfAbsent("rights", List.of());
        complete.putIfAbsent("toolGrants", List.of());
        complete.putIfAbsent("readLanded", List.of());
        complete.putIfAbsent("projectServices", false);
        if (record.get("agentEnded") instanceof Map<?, ?> kept) {
            final Map<String, Object> ended = new LinkedHashMap<>();
            kept.forEach((name, value) -> ended.put(String.valueOf(name), value));
            ended.putIfAbsent("source", "");
            ended.putIfAbsent("unpushed", 0);
            ended.putIfAbsent("answer", "");
            ended.putIfAbsent("answerCut", false);
            ended.putIfAbsent("limit", false);
            complete.put("agentEnded", ended);
        }
        return complete;
    }

    /** {@inheritDoc} For the record as it was answered. */
    @Override
    public RecordCallsAnswer recordCalls(final Call<RecordCallsRequest> call) {
        final RecordCallsRequest request = call.request();
        final String project = projectNamed(request.project());
        final String task = request.task();
        final Map<String, Object> record;
        try {
            record =
                    new TaskRunRecords(context)
                            .record(project, task, request.startedAt())
                            .orElseThrow(() -> new RecordChanged(task));
        } catch (final IOException ex) {
            throw new Failed(
                    FileFailure.said("the record of task " + task + " cannot be read", ex));
        }
        return TaskAnswers.written(
                RecordCallsAnswer.read(
                        RecordPages.calls(
                                record,
                                task,
                                request.updatedAt(),
                                request.from(),
                                AnswerSize.MOST)));
    }

    private static String projectNamed(final String project) {
        if (project.isEmpty()) {
            throw new InvalidParameter("project");
        }
        return project;
    }

    @Override
    public LogsAnswer logs(final Call<LogsRequest> call) throws IOException {
        // Listed, not guessed: which files a task has depends on what it started, and a
        // client that knew the names would open an empty viewer for one that never
        // existed.
        return LogsAnswer.builder()
                .logs(
                        new TaskInventory(TaskInventory.Parts.of(context))
                                .logs(call.request().task()).stream()
                                        .map(TaskHistoryMethods::log)
                                        .toList())
                .build();
    }

    private static Log log(final TaskInventory.Log log) {
        final Log.Builder answer = Log.builder().name(log.name()).bytes(log.bytes()).at(log.at());
        final String what = log.what();
        // Left out rather than sent empty. A client draws absent as nothing; an empty string
        // under a name reads as a description that failed instead of one nobody gave.
        if (what != null && !what.isBlank()) {
            answer.what(what);
        }
        return answer.build();
    }

    @Override
    public LogArchiveAnswer logArchive(final Call<LogArchiveRequest> call) {
        final LogArchiveRequest request = call.request();
        final String task = request.task();
        if (!ContainerName.isTask(task)) {
            throw new NoSuchTask(task);
        }
        final TaskLogArchiving.Result result;
        try {
            result =
                    new TaskLogArchiving(context)
                            .archive(
                                    new TaskLogArchiving.Request(
                                            task, null, on(request.withAgentOutput())));
        } catch (final IOException ex) {
            throw new Failed(
                    FileFailure.said(
                            "the logs of task "
                                    + ContainerName.unprefixed(task)
                                    + " cannot be archived",
                            ex));
        }
        return LogArchiveAnswer.builder()
                .path(result.path().toString())
                .files(result.files())
                .build();
    }

    @Override
    public ScreenBeforeAnswer screenBefore(final Call<ScreenBeforeRequest> call) {
        // A page back through the recording the task's root keeps of its session, for
        // a client scrolling past what Screen shows. Read from files alone, so a task
        // that stopped still has its earlier output.
        final ScreenBeforeRequest request = call.request();
        final int lines = TaskCallChecks.lines(request.lines());
        final long before = TaskCallChecks.fromZero("before", request.before());
        final String task = request.task();
        if (!ContainerName.isTask(task)) {
            throw new NoSuchTask(task);
        }
        return screenBefore(
                context.paths().tasks().containerState(task),
                context.account().keptDays(),
                Instant.now(),
                request.of(),
                before,
                lines,
                on(request.escapes()),
                task);
    }

    @Override
    public LogBeforeAnswer logBefore(final Call<LogBeforeRequest> call) {
        // A page back from a position Tail or this gave out, for a client scrolling up
        // past what Tail sent: read back in blocks, never the whole log.
        final LogBeforeRequest request = call.request();
        final int lines = TaskCallChecks.lines(request.lines());
        final long before = TaskCallChecks.fromZero("before", request.before());
        final String task = request.task();
        final String name = request.log();
        final Path log = logOf(context, task, name);
        if (log == null) {
            throw new NoSuchLog(task, name);
        }
        try (Formatting formatted = Formatting.of(context, on(request.formatted()), log)) {
            return logBefore(log, request.of(), before, lines, formatted.function(), task, name);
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
     * @throws ContractException NoSuchLog for a log that is not the one {@code of} names, as one
     *     made anew since.
     */
    static LogBeforeAnswer logBefore(
            final Path log,
            final String of,
            final long before,
            final int lines,
            final @Nullable Function<List<String>, List<@Nullable String>> formatting,
            final String task,
            final String name) {
        final Supplier<ContractException> gone = () -> new NoSuchLog(task, name);
        // Looked at before the read and after it: a log made anew in between is not the one named.
        named(log, of, gone);
        final LogPages.Page read = LogPages.ofLog(log, before, lines, gone);
        named(log, of, gone);
        // Bound by what is sent: the agent's formatter lengthens lines after the page was read.
        final LogPages.Page page = LogPages.fit(read, formatted(formatting, read.lines()));
        return LogBeforeAnswer.builder()
                .lines(page.lines())
                .offset(page.offset())
                .atStart(page.atStart())
                .build();
    }

    /** Refuses a log or recording that is not the one a client was given positions in. */
    static void named(final Path path, final String of, final Supplier<ContractException> gone) {
        try {
            if (!of.equals(LogIdentity.of(path))) {
                throw gone.get();
            }
        } catch (IOException ex) {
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
     * @throws ContractException NoSuchLog for a recording that is not the one {@code of} names, as
     *     one begun anew since.
     */
    static ScreenBeforeAnswer screenBefore(
            final Path state,
            final int keptDays,
            final Instant now,
            final String of,
            final long before,
            final int lines,
            final boolean escapes,
            final String task) {
        final Supplier<ContractException> gone = () -> new NoSuchLog(task, ScreenFile.RECORDING);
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
            return ScreenBeforeAnswer.builder()
                    .lines(page.lines())
                    .offset(page.offset())
                    .atStart(page.atStart())
                    .build();
        } catch (NoSuchFileException ex) {
            // The writer began a new recording while this one was opened.
            throw gone.get();
        } catch (IOException ex) {
            // A fixed text: the exception's names the path under the state directory.
            throw LogPages.failed(SCREEN_FAILED);
        }
    }

    /** What a client is told when a session recording cannot be read. */
    static final String SCREEN_FAILED = "The terminal session's recording could not be read";
}
