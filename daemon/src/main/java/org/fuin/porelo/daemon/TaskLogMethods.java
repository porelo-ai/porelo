package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.LogFiles.Chunk;
import static org.fuin.porelo.daemon.LogFiles.logOf;
import static org.fuin.porelo.daemon.LogFiles.read;
import static org.fuin.porelo.daemon.LogFiles.startOfLast;
import static org.fuin.porelo.daemon.LogFormatting.formatted;
import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.sleep;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.daemon.LogFormatting.Formatting;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * Registers and answers the methods of the task core that follow a task's log and show its
 * terminal.
 */
final class TaskLogMethods {

    private TaskLogMethods() {}

    /** Answers {@code Tail}. */
    static void handleTail(
            PoreloContext context,
            org.fuin.porelo.app.task.TailRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        final Path log = logOf(context, request.task(), request.log());
        if (log == null) {
            throw new VarlinkException(
                    INTERFACE + ".NoSuchLog", Map.of("task", request.task(), "log", request.log()));
        }
        // From its last lines when a client asks: from the first line, a log of 53 MB
        // crossed the socket before an interface could show any of it. Every reply says
        // where its first line starts, for reading back.
        long position = request.last() instanceof Integer last ? startOfLast(log, last) : 0;
        // Through the task's own agent when a client asks: its formatter reads one line
        // at a time, so a console showing a log's end gets that end formatted, never
        // the whole file.
        try (Formatting formatted = Formatting.of(context, request.formattedAsked(), log)) {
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
                            Map.of("task", request.task(), "log", request.log()));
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
            org.fuin.porelo.app.task.ScreenRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies)
            throws java.io.IOException {

        // A tile's console for work in a terminal, which has no log to follow: what its
        // session shows, read by tmux in the task without attaching. A snapshot; a
        // client asks again.
        final String task = request.task();
        if (!ContainerName.isTask(task)
                || context.containers().poreloTasks().stream()
                        .noneMatch(each -> each.name().equals(task))) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        final org.fuin.porelo.runtime.container.Screen screen =
                context.sessions().screen(task, request.lines(), request.escapesAsked());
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

    /** Registers this part's methods. */
    static void register(VarlinkServer server, PoreloContext context) {
        TypedMethods.register(
                server,
                TaskRequests.TAIL,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleTail(context, request, replies));

        TypedMethods.register(
                server,
                TaskRequests.SCREEN,
                Allowed.OWNER,
                (caller, request, replies) -> handleScreen(context, request, replies));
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
