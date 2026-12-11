package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.LogFiles.Chunk;
import static org.fuin.porelo.daemon.LogFiles.logOf;
import static org.fuin.porelo.daemon.LogFiles.read;
import static org.fuin.porelo.daemon.LogFiles.startOfLast;
import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.sleep;
import static org.fuin.porelo.daemon.TaskLifecycleMethods.result;
import static org.fuin.porelo.daemon.TaskLifecycleMethods.shown;
import static org.fuin.porelo.daemon.TaskLifecycleMethods.taken;
import static org.fuin.porelo.daemon.TaskStartMethods.agentOf;
import static org.fuin.porelo.daemon.VarlinkParameters.flag;
import static org.fuin.porelo.daemon.VarlinkParameters.text;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * Registers and answers the methods that read a task's log, its archive and its terminal recording.
 */
final class TaskLogMethods {

    private TaskLogMethods() {}

    /** Answers {@code Logs}. */
    static void handleLogs(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // Listed, not guessed: which files a task has depends on what it started, and a
        // client that knew the names would open an empty viewer for one that never
        // existed.
        replies.last(
                Map.of(
                        "logs",
                        new TaskInventory(context)
                                .logs(text(parameters, "task")).stream()
                                        .map(TaskInventory.Log::asMap)
                                        .toList()));
    }

    /** Answers {@code LogArchive}. */
    static void handleLogArchive(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final String task = text(parameters, "task");
        if (!ContainerName.isTask(task)) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        final org.fuin.porelo.app.task.TaskLogArchiving.Result result;
        try {
            result =
                    new org.fuin.porelo.app.task.TaskLogArchiving(context)
                            .archive(
                                    new org.fuin.porelo.app.task.TaskLogArchiving.Request(
                                            task, null, flag(parameters, "withAgentOutput")));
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
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // A page back through the recording the task's root keeps of its session, for
        // a client scrolling past what Screen shows. Read from files alone, so a task
        // that stopped still has its earlier output.
        final String task = text(parameters, "task");
        if (!ContainerName.isTask(task)) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        final int lines = LogPages.lines(parameters);
        final long before = LogPages.before(parameters);
        final String of = LogPages.of(parameters);
        replies.last(
                screenBefore(
                        context.paths().tasks().containerState(task),
                        context.account().keptDays(),
                        java.time.Instant.now(),
                        of,
                        before,
                        lines,
                        Boolean.TRUE.equals(parameters.get("escapes")),
                        task));
    }

    /** Answers {@code LogBefore}. */
    static void handleLogBefore(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // A page back from a position Tail or this gave out, for a client scrolling up
        // past what Tail sent: read back in blocks, never the whole log.
        final String task = text(parameters, "task");
        final String name = text(parameters, "log");
        final int lines = LogPages.lines(parameters);
        final long before = LogPages.before(parameters);
        final String of = LogPages.of(parameters);
        final Path log = logOf(context, task, name);
        if (log == null) {
            throw new VarlinkException(INTERFACE + ".NoSuchLog", Map.of("task", task, "log", name));
        }
        try (Formatting formatted = Formatting.of(context, parameters, log)) {
            replies.last(logBefore(log, of, before, lines, formatted.function(), task, name));
        }
    }

    /** Answers {@code Tail}. */
    static void handleTail(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final Path log = logOf(context, text(parameters, "task"), text(parameters, "log"));
        if (log == null) {
            throw new VarlinkException(
                    INTERFACE + ".NoSuchLog",
                    Map.of("task", text(parameters, "task"), "log", text(parameters, "log")));
        }
        // From its last lines when a client asks: from the first line, a log of 53 MB
        // crossed the socket before an interface could show any of it. Every reply says
        // where its first line starts, for reading back.
        long position = lastLines(parameters) instanceof Integer last ? startOfLast(log, last) : 0;
        // Through the task's own agent when a client asks: its formatter reads one line
        // at a time, so a console showing a log's end gets that end formatted, never
        // the whole file.
        try (Formatting formatted = Formatting.of(context, parameters, log)) {
            final java.util.function.Function<List<String>, List<@Nullable String>> formatting =
                    formatted.function();
            if (!replies.streaming()) {
                Tailed tailed = null;
                // A log made anew under the read is read again, a few times.
                for (int tries = 0; tailed == null && tries < 3; tries++) {
                    tailed = tailNamed(log, position, formatting);
                }
                if (tailed == null) {
                    throw new VarlinkException(
                            INTERFACE + ".NoSuchLog",
                            Map.of(
                                    "task",
                                    text(parameters, "task"),
                                    "log",
                                    text(parameters, "log")));
                }
                replies.last(tailed.reply());
                return;
            }
            boolean first = true;
            while (replies.open()) {
                // Unnamed while the log is made anew under the read: asked again.
                final Tailed tailed = tailNamed(log, position, formatting);
                if (tailed != null) {
                    if (tailed.next() != position || first) {
                        replies.more(tailed.reply());
                        first = false;
                    }
                    position = tailed.next();
                }
                sleep(PoreloDaemon.tailInterval(context.limits()));
            }
        }
    }

    /** Answers {@code Screen}. */
    static void handleScreen(
            PoreloContext context,
            java.util.Map<String, Object> parameters,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // A tile's console for work in a terminal, which has no log to follow: what its
        // session shows, read by tmux in the task without attaching. A snapshot; a
        // client asks again.
        final String task = text(parameters, "task");
        if (!ContainerName.isTask(task)
                || context.containers().poreloTasks().stream()
                        .noneMatch(each -> each.name().equals(task))) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        final org.fuin.porelo.runtime.container.Screen screen =
                context.sessions()
                        .screen(
                                task,
                                Objects.requireNonNullElse(lastLines(parameters), 20),
                                Boolean.TRUE.equals(parameters.get("escapes")));
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("lines", screen.lines());
        reply.put("live", screen.live());
        final Recorded recorded =
                recordingEnd(
                        context.paths().tasks().containerState(task),
                        context.account().keptDays(),
                        java.time.Instant.now());
        if (recorded != null) {
            reply.put("end", recorded.end());
        }
        // What end is a position in, for ScreenBefore; "" without a recording.
        reply.put("of", recorded == null ? "" : recorded.of());
        replies.last(reply);
    }

    /**
     * Each line as the agent shows it, or {@code null} for one it hides, in the lines' places; as
     * they are without an agent to ask, or when it fails.
     */
    static List<@Nullable String> formatted(
            java.util.function.@Nullable Function<List<String>, List<@Nullable String>> formatting,
            List<String> lines) {
        if (formatting == null || lines.isEmpty()) {
            return new ArrayList<@Nullable String>(lines);
        }
        final List<@Nullable String> formatted;
        try {
            formatted = formatting.apply(lines);
        } catch (org.fuin.porelo.wire.varlink.VarlinkException ex) {
            // A log is still worth reading unformatted; a failed formatter must not end the stream.
            return new ArrayList<@Nullable String>(lines);
        }
        return formatted.size() == lines.size()
                ? formatted
                : new ArrayList<@Nullable String>(lines);
    }

    /**
     * Returns the reply of Tail from a position, bounded by what is sent: escaped as JSON and as
     * the agent shows the lines, they fit one message. The lines that do not fit are the next
     * reply's; one line too long alone is sent cut to its first part.
     *
     * @param log The log.
     * @param position Where the read goes on.
     * @param formatting The agent's formatting, or {@code null}.
     * @return The reply, its {@code of} empty.
     */
    static Tailed tail(
            final Path log,
            final long position,
            final java.util.function.@Nullable Function<List<String>, List<@Nullable String>>
                    formatting) {
        final Chunk chunk = read(log, position);
        final List<@Nullable String> shown = formatted(formatting, chunk.lines());
        final List<String> lines = new ArrayList<>();
        long room = LogPages.MOST_SENT;
        int taken = 0;
        while (taken < shown.size()) {
            final @Nullable String line = shown.get(taken);
            // Its quotes and escapes, and the comma before it.
            final long size = line == null ? 0 : LogPages.sent(line) + 1L;
            if (size > room) {
                break;
            }
            room -= size;
            if (line != null) {
                lines.add(line);
            }
            taken++;
        }
        if (taken == 0 && !shown.isEmpty()) {
            lines.add(
                    LogPages.cut(
                            java.util.Objects.requireNonNull(
                                    shown.getFirst(), "a line hidden always fits")));
            taken = 1;
        }
        final long next =
                taken < chunk.starts().size() ? chunk.starts().get(taken) : chunk.position();
        return new Tailed(List.copyOf(lines), chunk.start(), next, "");
    }

    /**
     * Returns the reply of Tail from a position, naming the log it read: read between two looks at
     * the log's identity, so a log made anew under the read is never named as the one before.
     *
     * @return The reply, or {@code null} when the log is not there or was made anew while read.
     */
    static @Nullable Tailed tailNamed(
            final Path log,
            final long position,
            final java.util.function.@Nullable Function<List<String>, List<@Nullable String>>
                    formatting) {
        try {
            final String before = LogIdentity.of(log);
            final Tailed tailed = tail(log, position, formatting);
            if (!before.equals(LogIdentity.of(log))) {
                return null;
            }
            return new Tailed(tailed.lines(), tailed.offset(), tailed.next(), before);
        } catch (java.io.IOException ex) {
            return null;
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
                                        org.fuin.porelo.app.base.ScreenFile.RECORDING));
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
     * Returns where the recording of a task's session ends for reading back, or {@code null} when
     * none is kept or it cannot be read: Screen is a snapshot read every second, and a recording
     * that fails to read costs a client its paging back, never the screen.
     */
    static @Nullable Recorded recordingEnd(
            final Path state, final int keptDays, final java.time.Instant now) {
        try (ScreenRecording recording = ScreenRecording.open(state, keptDays, now)) {
            return recording == null ? null : new Recorded(recording.lineEnd(), recording.of());
        } catch (java.io.IOException ex) {
            return null;
        }
    }

    /**
     * Returns a task's name when it is one of Porelo's and running.
     *
     * @param context The machine.
     * @param task The name a caller gave.
     * @return The same name.
     * @throws VarlinkException NoSuchTask, or NotRunning.
     */
    static String runningTask(final PoreloContext context, final String task) {
        final java.util.Optional<org.fuin.porelo.runtime.ContainerSummary> found =
                ContainerName.isTask(task)
                        ? context.containers().poreloTasks().stream()
                                .filter(each -> each.name().equals(task))
                                .findFirst()
                        : java.util.Optional.empty();
        if (found.isEmpty()) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        if (!found.get().running()) {
            throw new VarlinkException(INTERFACE + ".NotRunning", Map.of("task", task));
        }
        return task;
    }

    static long number(final Map<String, Object> parameters, final String name) {
        return org.fuin.porelo.wire.varlink.VarlinkNumbers.longParameter(parameters, name);
    }

    static @Nullable Integer lastLines(final Map<String, Object> parameters) {
        return org.fuin.porelo.wire.varlink.VarlinkNumbers.intParameter(parameters, "last");
    }

    /** Registers this part's methods. */
    static void register(VarlinkServer server, PoreloContext context) {
        server.method(
                "Logs",
                Allowed.OWNER_OR_TASK,
                (caller, parameters, replies) -> handleLogs(context, parameters, replies));

        server.method(
                "LogArchive",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleLogArchive(context, parameters, replies));

        server.method(
                "ScreenBefore",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleScreenBefore(context, parameters, replies));

        server.method(
                "LogBefore",
                Allowed.OWNER_OR_TASK,
                (caller, parameters, replies) -> handleLogBefore(context, parameters, replies));

        server.method(
                "Tail",
                Allowed.OWNER_OR_TASK,
                (caller, parameters, replies) -> handleTail(context, parameters, replies));

        server.method(
                "Screen",
                Allowed.OWNER,
                (caller, parameters, replies) -> handleScreen(context, parameters, replies));
    }

    /**
     * The formatting a call asked for: the task's own agent's, started for the call and ended with
     * it, or none.
     *
     * @param agents The agents started, or {@code null} when none was asked for.
     * @param function The agent's formatting, or {@code null} for the lines as they are.
     */
    record Formatting(
            org.fuin.porelo.agent.api.@Nullable InstalledAgents agents,
            java.util.function.@Nullable Function<List<String>, List<@Nullable String>> function)
            implements AutoCloseable {

        /**
         * Through the task's own agent when a call asks: as they are when the task has none here.
         * One agent for a whole stream.
         */
        static Formatting of(
                final PoreloContext context, final Map<String, Object> parameters, final Path log) {
            final String agent =
                    Boolean.TRUE.equals(parameters.get("formatted")) && log.getParent() != null
                            ? agentOf(log.getParent())
                            : null;
            if (agent == null) {
                return new Formatting(null, null);
            }
            final org.fuin.porelo.agent.api.InstalledAgents agents = context.agents();
            final org.fuin.porelo.agent.api.InstalledAgent formatter =
                    agents.find(agent).orElse(null);
            return new Formatting(agents, formatter == null ? null : formatter::format);
        }

        @Override
        public void close() {
            if (agents != null) {
                agents.close();
            }
        }
    }

    /**
     * One reply of Tail.
     *
     * @param lines The lines sent, as shown.
     * @param offset Where the first line read starts.
     * @param next Where the next read goes on: after the last line sent.
     * @param of What the positions are positions in, as {@link LogIdentity} names it; empty when
     *     not named.
     */
    record Tailed(List<String> lines, long offset, long next, String of) {

        /**
         * Returns the reply as it goes on the wire.
         *
         * @return {@code lines}, {@code offset} and {@code of}.
         */
        Map<String, Object> reply() {
            return Map.of("lines", lines, "offset", offset, "of", of);
        }
    }

    /**
     * Where the recording of a task's session ends for reading back, and which recording it is.
     *
     * @param end Where its last whole line ends.
     * @param of Its identity, as {@link LogIdentity} names it.
     */
    record Recorded(long end, String of) {}
}
