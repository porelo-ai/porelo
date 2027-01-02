package org.fuin.porelo.app.model;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Predicate;
import org.fuin.porelo.agent.api.AgentCallFailed;
import org.fuin.porelo.agent.api.AgentEnd;
import org.fuin.porelo.agent.api.Waiting;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.AgentProcesses;
import org.fuin.porelo.app.taskstate.MemoryEnding;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.runtime.container.AgentExit;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.jspecify.annotations.Nullable;

/**
 * Says how a task's agent ended its run, when it has.
 *
 * <p>A provider answered 402 and the agent ended; the task said "idle", then "working", and nothing
 * pointed the person at what had happened. The agent reads its own end (each ends its output its
 * own way); this asks it about the last lines of the task's log, and adds what the workspace holds
 * that never reached the gate - an agent can finish its report and end before it pushes.
 *
 * <p><strong>Asked only of a quiet log, and once per size and write.</strong> A log still growing
 * is a run still going, and asking on every pass would start every agent twice a second for every
 * running task.
 *
 * <p><strong>What it answered, from the same lines.</strong> The record the agent's definition
 * declares as its last message is taken from the lines read for its end, so a person or a client
 * reads the answer without a second read of the log.
 */
public final class AgentEnding {

    /** How long a log must have been still before its end is asked for. */
    public static final Duration QUIET = Duration.ofSeconds(10);

    /**
     * How much of a log's end is read for its last lines. An agent's end line can carry every
     * message of its run, tool output included, so 64 KiB cut it and the end was never read; each
     * line goes to the agent in one answer of at most 4 MiB, which leaves room for its escaping.
     */
    static final int TAIL = 2 * 1024 * 1024;

    /** How many lines from the end are offered to the agent. */
    static final int LINES = 40;

    /**
     * The most of an answer that is kept, in UTF-8 bytes: its end, where a work order asks for the
     * last line.
     */
    static final int ANSWER = 16 * 1024;

    /** Asks an agent which of its last lines is the end of its run. */
    @FunctionalInterface
    public interface Reader {

        /**
         * Reads lines for an end.
         *
         * @param agent The agent's name.
         * @param fromEnd Lines of its output, the last first.
         * @return How its run ended, or {@code null} when none of them is its end.
         */
        @Nullable AgentEnd ended(String agent, List<String> fromEnd);
    }

    /** How long an attended session that answered is not asked again, its agent ended or not. */
    static final Duration SESSION_ASKED = Duration.ofSeconds(5);

    /**
     * How long a listing of the daemon waits for all sessions together. One that needs longer goes
     * on being asked, and the next listing takes its answer.
     */
    static final Duration SESSIONS_SHOWN = Duration.ofSeconds(2);

    /**
     * How long sessions have for their answers: a small, busy machine needs seconds for the few
     * commands of one. A list that is asked once waits for all of it.
     */
    static final Duration SESSIONS_ANSWER = Duration.ofSeconds(10);

    /**
     * How long at most a session that did not answer in time is not asked again: first {@link
     * #SESSION_ASKED}, and twice as long after each further silence, since one that was late once,
     * as its agent ended, mostly answers the next time.
     */
    static final Duration SESSION_SILENT = Duration.ofMinutes(1);

    /** How many sessions are asked at once. */
    private static final int SESSIONS_AT_ONCE = 8;

    /** How far a container's clock may be ahead, as one with a kernel of its own can be. */
    private static final Duration AHEAD = Duration.ofSeconds(2);

    /**
     * What an attended task's session answered.
     *
     * @param seen When a process of its agent was seen, never later than it was there, or {@code
     *     null} when none was.
     * @param exit How the agent it started ended, or {@code null} while one may still run.
     */
    public record Session(@Nullable Instant seen, @Nullable AgentExit exit) {}

    /** Keeps why a task's agent ended, before its end is read. */
    @FunctionalInterface
    public interface Reasons {

        /**
         * Looks at a task.
         *
         * @param container The task.
         */
        void look(String container);

        /** Forgets what earlier looks kept of tasks that are gone. */
        default void forgetGone() {}
    }

    /** Asks an attended task's session how its agent ended. */
    @FunctionalInterface
    public interface SessionEnd {

        /**
         * Asks it.
         *
         * @param container The task.
         * @param agent Its agent's name.
         * @return What it answered.
         */
        Session of(String container, String agent);
    }

    /**
     * An attended task whose session is asked.
     *
     * @param container The task, whose container is up.
     * @param agent Its agent's name.
     * @param since When its container started: an end from before says nothing of this run.
     * @param state Its state directory.
     */
    public record Attended(String container, String agent, java.time.Instant since, Path state) {}

    /**
     * How a task's agent ended.
     *
     * @param at When its log was last written, ISO 8601.
     * @param finished Whether it answered its prompt to the end.
     * @param error Empty when finished; else the text as the agent or its provider gave it.
     * @param source {@code provider} or {@code agent}, or {@code porelo} when porelo ended it.
     * @param status The provider's HTTP status, when the provider refused.
     * @param unpushed Changed files and commits in the workspace that never reached the gate.
     * @param answer The agent's last message, as the record its definition declares gives it; ""
     *     when it declares none or none was written. At most its last {@link #ANSWER} bytes.
     * @param answerCut Whether the answer was longer and only its end is kept.
     * @param limit Whether porelo ended it because its time limit passed.
     * @param endedBy The contract's word for the memory bound that ended it, which the task's row
     *     carries beside this; {@code null} when none is known to have.
     */
    public record Ended(
            String at,
            boolean finished,
            String error,
            String source,
            @Nullable Integer status,
            int unpushed,
            String answer,
            boolean answerCut,
            boolean limit,
            @Nullable String endedBy) {

        /** An end no memory bound is known to have made. */
        public Ended(
                String at,
                boolean finished,
                String error,
                String source,
                @Nullable Integer status,
                int unpushed,
                String answer,
                boolean answerCut,
                boolean limit) {
            this(at, finished, error, source, status, unpushed, answer, answerCut, limit, null);
        }

        /** An end its agent said, not one porelo made at a time limit. */
        public Ended(
                String at,
                boolean finished,
                String error,
                String source,
                @Nullable Integer status,
                int unpushed,
                String answer,
                boolean answerCut) {
            this(at, finished, error, source, status, unpushed, answer, answerCut, false);
        }

        /**
         * Returns it as an interface reads it.
         *
         * @return The fields; the status only when there is one.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> map = new LinkedHashMap<>();
            map.put("at", at);
            map.put("finished", finished);
            map.put("error", error);
            map.put("source", source);
            if (status != null) {
                map.put("status", status);
            }
            map.put("unpushed", unpushed);
            map.put("answer", answer);
            map.put("answerCut", answerCut);
            map.put("limit", limit);
            return map;
        }
    }

    private record Seen(long size, java.time.Instant written, @Nullable Ended ended) {}

    private final java.util.function.Supplier<org.fuin.porelo.runtime.container.TaskCommands>
            commands;

    private final Clock clock;

    private final Reader reader;

    private final Function<String, Waiting.@Nullable LastMessage> declared;

    private final @Nullable String over;

    private final Reasons sessions;

    private final SessionEnd attended;

    /** How long a listing waits for all sessions together. */
    private final Duration shown;

    /** How long the sessions have for their answers. */
    private final Duration answer;

    /**
     * What is known of an attended session.
     *
     * @param next When its container is asked again.
     * @param seen When a process of its agent was last seen, or {@code null}.
     * @param gone When that process was first missed, where nothing says how it ended.
     * @param silence How long it is left alone for its last silence, zero once it answered.
     * @param end How its agent ended, kept until a process of it is seen again, or {@code null}.
     */
    private record SessionKept(
            java.time.Instant next,
            java.time.@Nullable Instant seen,
            java.time.@Nullable Instant gone,
            Duration silence,
            @Nullable End end) {

        /** What is kept of a session that answered. */
        SessionKept(
                final java.time.Instant next,
                final java.time.@Nullable Instant seen,
                final java.time.@Nullable Instant gone,
                final @Nullable End end) {
            this(next, seen, gone, Duration.ZERO, end);
        }

        /** The end that is known of this run of the container, or {@code null}. */
        @Nullable Ended endOf(final Attended task) {
            return end != null && end.since().equals(task.since()) ? end.ended() : null;
        }

        /** Whether it is asked now by one that leaves so long between two questions, or longer. */
        boolean isDue(final Instant now, final Duration apart) {
            final Duration pause = silence.isZero() ? SESSION_ASKED : silence;
            return !now.isBefore(next) && !now.isBefore(next.minus(pause).plus(apart));
        }

        /** What is kept while a listing asks: no other one asks meanwhile. */
        static SessionKept asking(
                final java.time.Instant until, final @Nullable SessionKept before) {
            return before == null
                    ? new SessionKept(until, null, null, null)
                    : new SessionKept(
                            until, before.seen(), before.gone(), before.silence(), before.end());
        }

        /** What is kept of a session that did not answer in time. */
        static SessionKept silent(final java.time.Instant now, final @Nullable SessionKept before) {
            final Duration twice =
                    before == null ? Duration.ZERO : before.silence().multipliedBy(2);
            final Duration silence =
                    twice.isZero()
                            ? SESSION_ASKED
                            : twice.compareTo(SESSION_SILENT) < 0 ? twice : SESSION_SILENT;
            return new SessionKept(
                    now.plus(silence),
                    before == null ? null : before.seen(),
                    before == null ? null : before.gone(),
                    silence,
                    before == null ? null : before.end());
        }
    }

    /**
     * An end that was read.
     *
     * @param since When the container it was read in started: a later run has not ended by it.
     * @param ended The end.
     */
    private record End(java.time.Instant since, Ended ended) {}

    private final Map<String, SessionKept> sessionsKept = new ConcurrentHashMap<>();

    private final Map<String, Seen> seen = new ConcurrentHashMap<>();

    /** What a task ended for memory held, asked once per end: its container may stay up. */
    private record Census(java.time.Instant at, boolean running, int unpushed) {}

    private final Map<String, Census> census = new ConcurrentHashMap<>();

    /**
     * How often a task was forgotten. A read that began before the last time keeps nothing new: it
     * may be of the task that is gone, and one of another task is only read once more.
     */
    private final AtomicLong forgotten = new AtomicLong();

    /**
     * Creates it.
     *
     * @param podman The container runtime the workspace's census is asked through.
     * @param clock The time.
     * @param reader Asks an agent about its lines.
     */
    public AgentEnding(ContainerRuntime podman, Clock clock, Reader reader) {
        this(podman, clock, reader, agent -> null);
    }

    /**
     * Creates it with where each agent declares its last message.
     *
     * @param podman The container runtime the workspace's census is asked through.
     * @param clock The time.
     * @param reader Asks an agent about its lines.
     * @param declared The record an agent declares as its last message, by its name, or {@code
     *     null} when it declares none.
     */
    public AgentEnding(
            ContainerRuntime podman,
            Clock clock,
            Reader reader,
            Function<String, Waiting.@Nullable LastMessage> declared) {
        this(new Parts(podman::commands, clock, reader, declared));
    }

    /** The command and agent readers used to describe how a run ended. */
    public record Parts(
            java.util.function.Supplier<org.fuin.porelo.runtime.container.TaskCommands> commands,
            Clock clock,
            Reader reader,
            Function<String, Waiting.@Nullable LastMessage> declared,
            Reasons sessions,
            SessionEnd attended) {

        /** Parts that ask no session how its agent ended. */
        public Parts(
                final java.util.function.Supplier<org.fuin.porelo.runtime.container.TaskCommands>
                        commands,
                final Clock clock,
                final Reader reader,
                final Function<String, Waiting.@Nullable LastMessage> declared) {
            this(
                    commands,
                    clock,
                    reader,
                    declared,
                    container -> {},
                    (container, agent) -> new Session(null, null));
        }

        /** Requires each dependency at the composition boundary without reading it. */
        public Parts {
            java.util.Objects.requireNonNull(commands, "commands");
            java.util.Objects.requireNonNull(clock, "clock");
            java.util.Objects.requireNonNull(reader, "reader");
            java.util.Objects.requireNonNull(declared, "declared");
            java.util.Objects.requireNonNull(sessions, "sessions");
            java.util.Objects.requireNonNull(attended, "attended");
        }

        /** Composes the machine's readers of run endings and last messages. */
        public static Parts of(final PoreloContext context) {
            final MemoryEnding memory = MemoryEnding.of(context);
            return new Parts(
                    context::commands,
                    Clock.systemUTC(),
                    (agent, fromEnd) -> readEnd(context, agent, fromEnd),
                    agent -> lastMessage(context, agent),
                    new Reasons() {
                        @Override
                        public void look(final String container) {
                            AgentEnding.look(memory, container);
                        }

                        @Override
                        public void forgetGone() {
                            memory.forgetGone();
                        }
                    },
                    new LeftSession(context));
        }
    }

    /** Creates an ending reader from explicit dependencies. */
    public AgentEnding(final Parts parts) {
        this(parts, null, SESSIONS_SHOWN, SESSIONS_ANSWER);
    }

    AgentEnding(
            final Parts parts,
            final @Nullable String over,
            final Duration shown,
            final Duration answer) {
        this.shown = shown;
        this.answer = answer;
        this.commands = parts.commands();
        this.clock = parts.clock();
        this.reader = parts.reader();
        this.declared = parts.declared();
        this.sessions = parts.sessions();
        this.attended = parts.attended();
        this.over = over;
    }

    /**
     * Creates it for a machine, asking its installed agents.
     *
     * @param context The machine.
     * @return The reading.
     */
    public static AgentEnding of(PoreloContext context) {
        return new AgentEnding(Parts.of(context));
    }

    /**
     * Creates it for a list that is asked once: it waits longer for a session's answer.
     *
     * @param context The machine.
     * @return The reading.
     */
    static AgentEnding once(final PoreloContext context) {
        return new AgentEnding(Parts.of(context), null, SESSIONS_ANSWER, SESSIONS_ANSWER);
    }

    /**
     * Creates it for a machine on which one task's run is known to be over: its log is read at
     * once, since nothing writes it any more, while every other task's must still have been quiet.
     *
     * @param context The machine.
     * @param container The task whose run is over.
     * @return The reading.
     */
    public static AgentEnding over(final PoreloContext context, final String container) {
        return new AgentEnding(Parts.of(context), container, SESSIONS_SHOWN, SESSIONS_ANSWER);
    }

    private static void look(final MemoryEnding memory, final String container) {
        try {
            memory.look(container);
        } catch (IOException ex) {
            // Asked again by the next listing.
            ProgramLog.failed(
                    "porelo: why " + container + "'s agent ended was not kept: " + ex.getMessage(),
                    "why a task's agent ended was not kept",
                    ex);
        }
    }

    private static @Nullable AgentEnd readEnd(
            PoreloContext context, String agent, List<String> fromEnd) {
        try (org.fuin.porelo.agent.api.InstalledAgents agents = context.agents()) {
            final org.fuin.porelo.agent.api.InstalledAgent installed =
                    agents.find(agent).orElse(null);
            if (installed == null) {
                return null;
            }
            return lastEnd(installed::ended, fromEnd);
        } catch (RuntimeException ex) {
            // An agent that cannot be asked, or leaves out the function ended, says
            // nothing about its end.
            return null;
        }
    }

    private static Waiting.@Nullable LastMessage lastMessage(PoreloContext context, String agent) {
        try (org.fuin.porelo.agent.api.InstalledAgents agents = context.agents()) {
            final org.fuin.porelo.agent.api.InstalledAgent installed =
                    agents.find(agent).orElse(null);
            final Waiting waiting = installed == null ? null : installed.definition().waiting();
            return waiting == null ? null : waiting.lastMessage();
        } catch (RuntimeException ex) {
            // An agent that will not describe itself declares no last message.
            return null;
        }
    }

    /**
     * Finds the end of a run among a log's last lines.
     *
     * @param asking Asks the agent about one line.
     * @param fromEnd The lines, the last one first.
     * @return How it ended, or {@code null} when no line says.
     */
    static @Nullable AgentEnd lastEnd(
            java.util.function.Function<String, @Nullable AgentEnd> asking, List<String> fromEnd) {
        for (final String line : fromEnd) {
            try {
                final AgentEnd ended = asking.apply(line);
                if (ended != null) {
                    return ended;
                }
            } catch (AgentCallFailed ex) {
                // The agent answered that it failed on this line, so it can still read the others.
                // No error name means no answer: the connection is gone, and so is every other try.
                if (ex.errorName() == null) {
                    throw ex;
                }
            }
        }
        return null;
    }

    /**
     * Says how a task's agent ended, if it has.
     *
     * @param container The task.
     * @param running Whether its container is up: the workspace is asked only then.
     * @param agent Its agent's name, or {@code null} when it has none.
     * @param state Its state directory, holding {@code task.log}.
     * @return How it ended, or {@code null} while it runs, or when its agent does not say.
     */
    public @Nullable Ended about(
            String container, boolean running, @Nullable String agent, Path state) {
        final long begun = forgotten.get();
        sessions.look(container);
        // Before the time limit, whose record a later session never clears.
        final MemoryEnding.Ended byMemory = MemoryEnding.endedBy(state);
        if (byMemory != null) {
            // An agent that said it finished did, whatever ended it then. A session writes no log:
            // one that is there is an earlier run's.
            final Ended own =
                    agent == null || byMemory.attended()
                            ? null
                            : fromLog(container, running, agent, state, false, begun);
            return own != null && own.finished()
                    ? own
                    : new Ended(
                            byMemory.at().toString(),
                            false,
                            byMemory.error(),
                            "porelo",
                            null,
                            unpushedAt(byMemory.at(), container, running, state, begun),
                            "",
                            false,
                            false,
                            byMemory.by().word());
        }
        // Porelo's own end comes first: the agent was stopped mid-run, so its log says nothing.
        final RunLimit.Ended byLimit = RunLimit.endedBy(state);
        if (byLimit != null) {
            // Unless it does: an agent that ended its run as the limit passed finished, and the
            // limit only ended what had already ended. Read at once only once the container is
            // stopped: while the limit's stop is still going, the agent may write a line that
            // reads as an end.
            final Ended own =
                    agent == null
                            ? null
                            : fromLog(container, running, agent, state, running, begun);
            if (own != null) {
                return own;
            }
            return new Ended(
                    byLimit.at(),
                    false,
                    "its time limit of " + byLimit.minutes() + " minutes passed",
                    "porelo",
                    null,
                    unpushed(container, running, state),
                    "",
                    false,
                    true);
        }
        return agent == null
                ? null
                : fromLog(container, running, agent, state, !container.equals(over), begun);
    }

    /**
     * Says whether a listing has something to take from an attended session: an end that is known,
     * or an answer that is due.
     */
    boolean asksSession(final String container) {
        return asksSession(container, SESSION_ASKED);
    }

    /** The same for one that leaves so long between two questions, whoever asked the last. */
    boolean asksSession(final String container, final Duration apart) {
        final SessionKept kept = sessionsKept.get(container);
        return kept != null && kept.end() != null || due(container, apart);
    }

    /** Whether an attended session is to be asked now, or was asked too short a time ago. */
    private boolean due(final String container, final Duration apart) {
        final SessionKept kept = sessionsKept.get(container);
        return kept == null || kept.isDue(clock.instant(), apart);
    }

    /**
     * Says how the agents of attended sessions ended, which write no log: by what each session
     * wrote down in its own container, once no process of the agent runs there. They are asked at
     * once, and one that is slow or silent holds up no other: the listing waits only for a while,
     * and what comes later is kept for the next one.
     *
     * <p>An end that was read stays until a process of the agent is seen again or the container was
     * started again. An answer that is missing takes nothing back. Between two questions the end
     * that is known is said again, and nothing is run for it.
     *
     * @param tasks The tasks.
     * @return How each ended whose end is known, by its container.
     */
    public Map<String, Ended> ofSessions(final List<Attended> tasks) {
        return ofSessions(tasks, SESSION_ASKED);
    }

    /**
     * Says the same for one that leaves longer between two questions: what others learned in
     * between it takes without one.
     *
     * @param apart How long after the last question a session is asked again, whoever asked it.
     */
    Map<String, Ended> ofSessions(final List<Attended> tasks, final Duration apart) {
        final long begun = forgotten.get();
        final List<Attended> due =
                tasks.stream().filter(task -> due(task.container(), apart)).toList();
        if (!due.isEmpty()) {
            final Thread asker =
                    org.fuin.porelo.core.process.RunningTelemetry.carrying(
                                    Thread.ofPlatform().daemon().name("porelo-sessions").factory())
                            .newThread(() -> askSessions(due, begun));
            asker.start();
            try {
                asker.join(shown);
            } catch (final InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        final Map<String, Ended> ended = new LinkedHashMap<>();
        for (final Attended task : tasks) {
            final SessionKept kept = sessionsKept.get(task.container());
            final Ended known = kept == null ? null : kept.endOf(task);
            if (known != null) {
                ended.put(task.container(), known);
            }
        }
        return ended;
    }

    /**
     * Asks the sessions and keeps what each says, for the listing that waits and for later ones.
     */
    private void askSessions(final List<Attended> due, final long begun) {
        final java.time.Instant from = clock.instant();
        final java.util.Set<String> asking = ConcurrentHashMap.newKeySet();
        // Platform threads: each waits on a process, which a virtual thread is not to do in the
        // daemon.
        final java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(
                        Math.min(SESSIONS_AT_ONCE, due.size()),
                        org.fuin.porelo.core.process.RunningTelemetry.carrying(
                                Thread.ofPlatform().daemon().name("porelo-session-", 0).factory()));
        try {
            pool.invokeAll(
                    due.stream()
                            .map(
                                    task ->
                                            java.util.concurrent.Executors.callable(
                                                    () -> look(task, from, asking, begun)))
                            .toList(),
                    answer.toMillis(),
                    java.util.concurrent.TimeUnit.MILLISECONDS);
            for (final String silent : asking) {
                sessionsKept.computeIfPresent(
                        silent, (name, before) -> SessionKept.silent(clock.instant(), before));
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            // Not waited for: a program that does not end at once would hold the next question.
            pool.shutdownNow();
        }
    }

    /**
     * Looks at a session, where no other listing does so now, and keeps what it found.
     *
     * @param asking Holds the sessions that were asked and have not answered yet.
     * @param begun What {@link #forgotten} was as the listing began.
     */
    private void look(
            final Attended task,
            final java.time.Instant from,
            final java.util.Set<String> asking,
            final long begun) {
        final String container = task.container();
        final @Nullable SessionKept known =
                sessionsKept.compute(
                        container,
                        (name, before) -> {
                            if (before != null && from.isBefore(before.next())) {
                                return before;
                            }
                            if (before == null && forgotten.get() != begun) {
                                // Forgotten before its turn came: the next listing asks it, if it
                                // is there.
                                return null;
                            }
                            asking.add(name);
                            return SessionKept.asking(from.plus(answer), before);
                        });
        if (known != null && asking.contains(container)) {
            final SessionKept found = asked(task, from, known, begun);
            // One that is late was called off, and its silence is counted.
            if (!Thread.currentThread().isInterrupted() && asking.remove(container)) {
                keep(container, from, found);
            }
        }
    }

    /**
     * Keeps what a look found, unless the task was forgotten meanwhile or one that began later saw
     * a process of the agent: what the older one read is past then.
     */
    private void keep(
            final String container, final java.time.Instant from, final SessionKept found) {
        sessionsKept.computeIfPresent(
                container,
                (name, before) ->
                        before.seen() != null && before.seen().isAfter(from) ? before : found);
    }

    private SessionKept asked(
            final Attended task,
            final java.time.Instant from,
            final SessionKept known,
            final long begun) {
        final Ended end = known.endOf(task);
        final Session session = attended.of(task.container(), task.agent());
        final java.time.Instant now = clock.instant();
        final SessionKept before = sessionsKept.get(task.container());
        // By when it was there, not by when the question began: one started again while a slow
        // question ran would seem to have run before the end that is written down.
        final java.time.Instant sighting = session.seen();
        final java.time.Instant seen =
                sighting != null ? sighting : before == null ? null : before.seen();
        final AgentExit exit = session.exit();
        final java.time.Instant said = exit == null ? null : exit.at();
        if (exit == null
                || said == null
                || said.isAfter(now.plus(AHEAD))
                || said.isBefore(task.since().truncatedTo(java.time.temporal.ChronoUnit.SECONDS))) {
            return end != null && sighting == null
                    ? new SessionKept(
                            now.plus(SESSION_ASKED), known.seen(), known.gone(), known.end())
                    : new SessionKept(now.plus(SESSION_ASKED), seen, null, null);
        }
        // The session writes down the end of the agent it started alone. One seen later was started
        // by hand, and nothing says how that one ended.
        final boolean later = seen != null && isAfterEnd(seen, said);
        final java.time.Instant missed = before == null ? null : before.gone();
        final java.time.Instant gone = later ? missed == null ? now : missed : null;
        final java.time.Instant at = gone != null ? gone : said.isAfter(now) ? now : said;
        final boolean finished = !later && exit.code() == 0;
        final Ended ended =
                new Ended(
                        at.toString(),
                        finished,
                        finished
                                ? ""
                                : later
                                        ? "the agent's program was started again by hand and has"
                                                + " ended; how it ended is not known"
                                        : "the agent's program ended with exit code " + exit.code(),
                        AgentEnd.AGENT,
                        null,
                        unpushedAt(
                                gone != null ? gone : said,
                                task.container(),
                                true,
                                task.state(),
                                begun),
                        "",
                        false);
        if (Thread.currentThread().isInterrupted()) {
            // Called off while git was asked: what it would have found was not counted.
            census.remove(task.container());
        }
        return new SessionKept(now.plus(SESSION_ASKED), seen, gone, new End(task.since(), ended));
    }

    /**
     * Whether a process was seen after an end. One written in whole seconds, as by an image whose
     * {@code date} knows no fraction, may lie anywhere in its second.
     */
    private static boolean isAfterEnd(final Instant seen, final Instant end) {
        return end.getNano() == 0 ? !seen.isBefore(end.plusSeconds(1)) : seen.isAfter(end);
    }

    /** How often a watch asks at most how a run or an attended session's agent ended. */
    static final java.time.Duration ASKED_AGAIN = java.time.Duration.ofMinutes(1);

    private record Asked(
            java.time.Instant at, long size, java.time.Instant written, boolean ended) {}

    private final Map<String, Asked> asked = new ConcurrentHashMap<>();

    /**
     * Whether a running task's agent ended, as {@link #about} says it, for a watch that needs no
     * more: neither the workspace nor the kernel's memory counts are asked, and the agent only once
     * per quiet log and {@link #ASKED_AGAIN}. A log that changed meanwhile has not ended yet.
     */
    boolean hasEnded(final String container, final @Nullable String agent, final Path state) {
        final long begun = forgotten.get();
        if (MemoryEnding.endedBy(state) != null || RunLimit.endedBy(state) != null) {
            return true;
        }
        final Path log = state.resolve("task.log");
        if (agent == null || !Files.isRegularFile(log)) {
            return false;
        }
        final long size;
        final java.time.Instant written;
        try {
            size = Files.size(log);
            written = Files.getLastModifiedTime(log).toInstant();
        } catch (IOException ex) {
            return false;
        }
        if (written.isAfter(clock.instant().minus(QUIET))) {
            return false;
        }
        final Asked before = asked.get(container);
        if (before != null && before.size() == size && before.written().equals(written)) {
            return before.ended();
        }
        final java.time.Instant now = clock.instant();
        if (before != null && before.at().plus(ASKED_AGAIN).isAfter(now)) {
            return false;
        }
        final boolean ended = reader.ended(agent, fromEnd(wholeLines(log, size))) != null;
        keepUnlessForgotten(asked, container, new Asked(now, size, written, ended), begun);
        return ended;
    }

    /** Forgets a task that is gone, also what a read of it that is still under way would keep. */
    void forget(final String container) {
        // First, so that what is kept before it is removed below, and nothing is kept after it.
        forgotten.incrementAndGet();
        asked.remove(container);
        sessionsKept.remove(container);
        seen.remove(container);
        census.remove(container);
    }

    /**
     * Forgets every task that is gone, for a pass that runs now and then: also one no other look of
     * that pass ever saw.
     *
     * @param isGone Whether a container's task is gone.
     */
    public void forgetGone(final Predicate<String> isGone) {
        final Set<String> kept = new HashSet<>(asked.keySet());
        kept.addAll(sessionsKept.keySet());
        kept.addAll(seen.keySet());
        kept.addAll(census.keySet());
        kept.stream().filter(isGone).forEach(this::forget);
        sessions.forgetGone();
    }

    /** Keeps what a read found, unless a task was forgotten since the read began. */
    private <V> void keepUnlessForgotten(
            final Map<String, V> kept, final String container, final V found, final long begun) {
        kept.compute(container, (name, before) -> forgotten.get() == begun ? found : before);
    }

    /**
     * Reads how the agent ended from its log.
     *
     * @param quiet Whether a log written to lately is taken as a run still going.
     * @param begun What {@link #forgotten} was as the read began.
     */
    private @Nullable Ended fromLog(
            String container,
            boolean running,
            String agent,
            Path state,
            boolean quiet,
            long begun) {
        final Path log = state.resolve("task.log");
        if (!Files.isRegularFile(log)) {
            return null;
        }
        final long size;
        final java.time.Instant written;
        try {
            size = Files.size(log);
            written = Files.getLastModifiedTime(log).toInstant();
        } catch (IOException ex) {
            return null;
        }
        if (quiet && written.isAfter(clock.instant().minus(QUIET))) {
            return null;
        }
        final Seen known = seen.get(container);
        if (known != null && known.size() == size && known.written().equals(written)) {
            return known.ended();
        }
        final List<String> lines = wholeLines(log, size);
        final AgentEnd end = reader.ended(agent, fromEnd(lines));
        final Answer answer = end == null ? Answer.NONE : answer(agent, lines);
        final Ended ended =
                end == null
                        ? null
                        : new Ended(
                                written.toString(),
                                end.finished(),
                                end.error(),
                                end.source(),
                                end.status(),
                                unpushed(container, running, state),
                                answer.text(),
                                answer.cut());
        keepUnlessForgotten(seen, container, new Seen(size, written, ended), begun);
        return ended;
    }

    private int unpushedAt(
            java.time.Instant at, String container, boolean running, Path state, long begun) {
        final Census known = census.get(container);
        if (known != null && known.at().equals(at) && known.running() == running) {
            return known.unpushed();
        }
        final int held = unpushed(container, running, state);
        keepUnlessForgotten(census, container, new Census(at, running, held), begun);
        return held;
    }

    private int unpushed(String container, boolean running, Path state) {
        // A stopped task is not asked: what it held was written down when it stopped.
        final UnhandedWork.Held held =
                running ? UnhandedWork.ask(commands.get(), container) : UnhandedWork.read(state);
        return held.readable() ? held.changedFiles() + held.unpushedCommits() : 0;
    }

    private record Answer(String text, boolean cut) {

        static final Answer NONE = new Answer("", false);
    }

    private Answer answer(String agent, List<String> lines) {
        final Waiting.LastMessage where = declared.apply(agent);
        if (where == null) {
            return Answer.NONE;
        }
        final List<Object> records = new ArrayList<>();
        for (final String line : lines) {
            try {
                final Object record = Json.parse(line);
                if (record != null) {
                    records.add(record);
                }
            } catch (RuntimeException notARecord) {
                // A line that is not a record - an error printed around the stream - says nothing
                // here.
            }
        }
        final String said = where.of(records);
        return said == null ? Answer.NONE : kept(said);
    }

    /**
     * Keeps the end of an answer, at most {@link #ANSWER} bytes of its UTF-8, starting at a whole
     * character.
     */
    private static Answer kept(String said) {
        final byte[] bytes = said.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= ANSWER) {
            return new Answer(said, false);
        }
        int from = bytes.length - ANSWER;
        // A continuation byte is the middle of a character: start at the next whole one.
        while (from < bytes.length && (bytes[from] & 0xC0) == 0x80) {
            from++;
        }
        return new Answer(
                new String(bytes, from, bytes.length - from, StandardCharsets.UTF_8), true);
    }

    private static List<String> fromEnd(List<String> lines) {
        final List<String> fromEnd = new ArrayList<>();
        for (int i = lines.size() - 1; i >= 0 && fromEnd.size() < LINES; i--) {
            if (!lines.get(i).isBlank()) {
                fromEnd.add(lines.get(i));
            }
        }
        return fromEnd;
    }

    private static List<String> wholeLines(Path log, long size) {
        final int length = (int) Math.min(size, TAIL);
        final byte[] tail = new byte[length];
        try (RandomAccessFile file = new RandomAccessFile(log.toFile(), "r")) {
            file.seek(size - length);
            file.readFully(tail);
        } catch (IOException ex) {
            return List.of();
        }
        final List<String> lines = List.of(new String(tail, StandardCharsets.UTF_8).split("\n"));
        // The first line of a cut read may be the end of a longer one: only whole lines are
        // offered.
        return size > length && !lines.isEmpty() ? lines.subList(1, lines.size()) : lines;
    }

    /**
     * Reads how the agent of an attended session ended, where its shell goes on.
     *
     * <p>The container's processes come first, read on the host: while one is the agent's, started
     * again by hand in the shell too, nothing ended and no program runs for the question. They are
     * read again after what the session wrote, so an agent started meanwhile is seen. What cannot
     * be read counts as running.
     */
    private static final class LeftSession implements SessionEnd {

        /** How long a binary's name is kept: asking for it can start the agent's adapter. */
        private static final Duration KEPT = Duration.ofMinutes(1);

        private record Binary(Instant at, @Nullable String name) {}

        private final PoreloContext context;

        private final Map<String, Binary> binaries = new ConcurrentHashMap<>();

        LeftSession(final PoreloContext context) {
            this.context = context;
        }

        @Override
        public Session of(final String container, final String agent) {
            final String binary = binary(agent);
            if (binary == null) {
                return new Session(null, null);
            }
            final Instant looked = Instant.now();
            final Optional<Boolean> before = AgentProcesses.runs(context, container, binary);
            if (before.orElse(Boolean.TRUE)) {
                return new Session(before.isPresent() ? looked : null, null);
            }
            final AgentExit exit = context.sessions().agentExit(container);
            if (exit == null) {
                return new Session(null, null);
            }
            final Instant again = Instant.now();
            final Optional<Boolean> after = AgentProcesses.runs(context, container, binary);
            return after.orElse(Boolean.TRUE)
                    ? new Session(after.isPresent() ? again : null, null)
                    : new Session(null, exit);
        }

        private @Nullable String binary(final String agent) {
            final Instant now = Instant.now();
            Binary known = binaries.get(agent);
            if (known == null || !now.isBefore(known.at().plus(KEPT))) {
                known = new Binary(now, AgentProcesses.binaryOf(context::agents, agent));
                binaries.put(agent, known);
            }
            return known.name();
        }
    }
}
