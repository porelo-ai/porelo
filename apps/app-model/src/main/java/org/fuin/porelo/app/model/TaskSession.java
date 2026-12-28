package org.fuin.porelo.app.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.SessionIds;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.taskstate.AgentBinary;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The session an agent was running in a task, so that starting the task again continues the
 * conversation rather than beginning a new one.
 *
 * <p><strong>The task's, not the container's.</strong> Kept under the state directory, which
 * survives a stop, a restart and a reboot, and deleted with everything else when the task is
 * removed - never in the runtime directory, which a reboot wipes.
 *
 * <p><strong>Taken from what the host already has</strong>, where the agent declares it is ({@link
 * SessionIds}): an unattended run's own records, or an attached agent's own session files, read by
 * the host reaching into the container. Nothing is given a way to send it.
 */
public final class TaskSession {

    /** Where an attended task's opening text waits in its state for its session's first start. */
    static final String OPENING = "opening";

    /** Where the session the task's last start continued is kept in its state, "" for none. */
    static final String CONTINUED = "session-continued";

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context Where the paths and podman come from.
     */
    public TaskSession(PoreloContext context) {
        this.context = context;
    }

    /**
     * Returns the session recorded for a task.
     *
     * @param container The task's container.
     * @return The id, or empty when none is recorded.
     */
    public Optional<String> recorded(String container) {
        return recorded(context.paths().tasks(), container);
    }

    /** Reads a recorded session using only the task paths supplied by an activity reader. */
    public static Optional<String> recorded(
            final org.fuin.porelo.app.kernel.TaskPaths paths, final String container) {
        final Path file = paths.sessionRecord(container);
        try {
            if (!Files.isRegularFile(file)) {
                return Optional.empty();
            }
            final String id = Files.readString(file, StandardCharsets.UTF_8).strip();
            return SessionIds.isId(id) ? Optional.of(id) : Optional.empty();
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    /**
     * Records the session a task's agent is running.
     *
     * @param container The task's container.
     * @param id The session id.
     */
    public void record(String container, String id) {
        if (!SessionIds.isId(id)) {
            return;
        }
        final Path file = file(container);
        try {
            Directories.create(file.getParent());
            final Path written =
                    Files.writeString(
                            file.resolveSibling(file.getFileName() + ".new"),
                            id + "\n",
                            StandardCharsets.UTF_8);
            Files.move(
                    written,
                    file,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            throw new UncheckedIOException("could not record the session of " + container, ex);
        }
    }

    /**
     * Records whether a start of the task's agent continued a session, so a program can ask it
     * after the start's own line is gone.
     *
     * @param container The task's container.
     * @param continued The session the start continued, or {@code null} for a fresh one.
     */
    public void recordStarted(String container, @Nullable String continued) {
        final Path file = startFile(container);
        try {
            Directories.create(file.getParent());
            // Written on every start, a fresh one too, so an earlier start's answer never stands
            // for this one.
            final Path written =
                    Files.writeString(
                            file.resolveSibling(file.getFileName() + ".new"),
                            (continued != null && SessionIds.isId(continued) ? continued : "")
                                    + "\n",
                            StandardCharsets.UTF_8);
            Files.move(
                    written,
                    file,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            // An earlier start's answer must not stand for this one, which could not say its own.
            try {
                Files.deleteIfExists(file);
            } catch (IOException gone) {
                ex.addSuppressed(gone);
            }
            throw new UncheckedIOException("could not record the start of " + container, ex);
        }
    }

    /**
     * Says whether the task's last start continued a session.
     *
     * @param container The task's container.
     * @return {@code true} when it did; {@code false} for a fresh one or none recorded.
     */
    public boolean continued(String container) {
        return continued(context.paths().tasks(), container);
    }

    /** Reads whether a start continued a session using only the supplied task paths. */
    public static boolean continued(
            final org.fuin.porelo.app.kernel.TaskPaths paths, final String container) {
        final Path file = paths.containerState(container).resolve(CONTINUED);
        try {
            return Files.isRegularFile(file)
                    && SessionIds.isId(Files.readString(file, StandardCharsets.UTF_8).strip());
        } catch (IOException ex) {
            // Unreadable says nothing was continued, as a missing record does.
            return false;
        }
    }

    private Path startFile(String container) {
        // In the task's own state, not beside the session records: that folder is read for the
        // names of tasks, and the task's state goes with the task.
        return context.paths().tasks().containerState(container).resolve(CONTINUED);
    }

    /**
     * Forgets a task's session, as removing the task does.
     *
     * @param container The task's container.
     */
    public void forget(String container) {
        try {
            Files.deleteIfExists(file(container));
            Files.deleteIfExists(startFile(container));
        } catch (IOException ex) {
            throw new UncheckedIOException("could not forget the session of " + container, ex);
        }
    }

    /**
     * Reads the session an unattended run named in its own records.
     *
     * @param log The run's machine-readable output.
     * @param ids Where the agent declares the id is.
     * @return The id, or empty when the run named none there.
     */
    public static Optional<String> fromRun(Path log, SessionIds ids) {
        if (!Files.isRegularFile(log)) {
            return Optional.empty();
        }
        final List<Object> records = new ArrayList<>();
        try {
            for (final String line : Files.readAllLines(log, StandardCharsets.UTF_8)) {
                try {
                    final Object record = Json.parse(line);
                    if (record != null) {
                        records.add(record);
                    }
                } catch (RuntimeException notARecord) {
                    // A line that is not a record names no session.
                }
            }
        } catch (IOException ex) {
            return Optional.empty();
        }
        return Optional.ofNullable(ids.of(records));
    }

    /**
     * Reads the session an attached agent is keeping, from its own session files inside the running
     * container.
     *
     * <p>The newest file ending in the declared suffix names it: the host looks, the container is
     * told nothing.
     *
     * @param container The task's container, running.
     * @param ids Where the agent declares its session files are.
     * @return The id, or empty when there is no such file or the container cannot be asked.
     */
    Optional<String> fromFiles(String container, SessionIds ids) {
        if (ids.directory() == null || ids.suffix() == null) {
            return Optional.empty();
        }
        // Validation excludes shell metacharacters while allowing the home variable to expand.
        final String directory =
                ids.directory().startsWith("/") ? ids.directory() : "$HOME/" + ids.directory();
        final String script =
                "find \""
                        + directory
                        + "\" -type f -name '*"
                        + ids.suffix()
                        + "' -exec ls -t {} + 2>/dev/null | head -n 1";
        final CommandResult newest;
        try {
            newest = context.commands().ask(container, Map.of(), List.of("sh", "-c", script));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
        final String path = newest.standardOutput().strip();
        if (newest.exitCode() != 0 || path.isEmpty()) {
            return Optional.empty();
        }
        final String name = path.substring(path.lastIndexOf('/') + 1);
        if (!name.endsWith(ids.suffix())) {
            return Optional.empty();
        }
        // From inside the file first, where the agent declares the record its id is in: a file
        // named '<timestamp>_<id>.jsonl' is not an id such an agent takes back, and no rule for
        // cutting the name needs guessing. Only when no record matches is the name the id.
        if (!ids.record().isEmpty() || !ids.fileRecord().isEmpty()) {
            final Optional<String> inside = fromInside(container, path, ids);
            if (inside.isPresent()) {
                return inside;
            }
        }
        final String id = name.substring(0, name.length() - ids.suffix().length());
        return SessionIds.isId(id) ? Optional.of(id) : Optional.empty();
    }

    /** How many of a session file's first lines are read for the record the id is in. */
    static final int HEAD = 50;

    private Optional<String> fromInside(String container, String path, SessionIds ids) {
        final CommandResult head;
        try {
            head =
                    context.commands()
                            .ask(
                                    container,
                                    Map.of(),
                                    List.of("head", "-n", String.valueOf(HEAD), path));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
        if (head.exitCode() != 0) {
            return Optional.empty();
        }
        return Optional.ofNullable(ids.ofFile(records(head.standardOutput())));
    }

    /**
     * Reads the JSON records of a session file's lines, skipping any that is not one.
     *
     * @param text The lines.
     * @return The records, in order.
     */
    static List<Object> records(String text) {
        final List<Object> records = new java.util.ArrayList<>();
        for (final String line : text.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            try {
                records.add(org.fuin.porelo.contracts.base.Json.parse(line));
            } catch (RuntimeException ex) {
                // A line that is not a record is not the one the id is in.
            }
        }
        return records;
    }

    /**
     * Records the session an attended task's agent kept, from its files, before a run continues it:
     * a stop that could not ask its agent, as a panic's, recorded none, or an earlier one is there.
     *
     * @param container The task's container, running.
     * @param definition The task's agent.
     */
    public void rememberFiles(String container, AgentDefinition definition) {
        final org.fuin.porelo.wire.TaskProfile profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(
                        context.paths().tasks().containerState(container));
        final SessionIds ids = definition.supportsResume() ? definition.sessionIds() : null;
        if (ids != null
                && profile != null
                && profile.mode() == org.fuin.porelo.wire.TaskMode.AGENT) {
            fromFiles(container, ids).ifPresent(id -> record(container, id));
        }
    }

    /**
     * Returns the session to continue, when the agent can continue one and one is recorded.
     *
     * @param container The task's container.
     * @param definition The task's agent.
     * @return The id, or empty for a fresh session.
     */
    public Optional<String> toContinue(String container, @Nullable AgentDefinition definition) {
        if (definition == null || !definition.supportsResume() || definition.sessionIds() == null) {
            // Not guessed at: an agent that cannot name its sessions starts fresh, and says so.
            return Optional.empty();
        }
        return recorded(container);
    }

    /**
     * What an attended task's agent said about its session files, asked before the task lock is
     * taken and used under it.
     *
     * @param id The container recorded for the task when its agent was asked, or {@code null}.
     * @param sessions Where the agent keeps its session files.
     */
    public record Asked(@Nullable String id, SessionIds sessions) {}

    /**
     * Asks a running attended task's agent where it keeps its session files, which starts the
     * installed agents' programs: never called while the task lock is held.
     *
     * <p>Never fails the stop it is asked for: an agent that cannot be asked is one whose session
     * the stop does not record.
     *
     * @param container The task's container.
     * @return What it said, or {@code null} when the task does not run, is not attended, or its
     *     agent says nothing.
     */
    @Nullable
    public Asked askAttached(String container) {
        try {
            // Read before the profile: a task made anew in between is then another id, not asked.
            final String id = context.recordedId(container);
            final org.fuin.porelo.wire.TaskProfile profile =
                    org.fuin.porelo.wire.TaskProfile.readFrom(
                            context.paths().tasks().containerState(container));
            if (profile == null
                    || profile.agent() == null
                    || profile.mode() != org.fuin.porelo.wire.TaskMode.AGENT) {
                return null;
            }
            if (context.recognizesTasks() && id == null
                    || context.containers().stateOf(id == null ? container : id)
                            != org.fuin.porelo.runtime.container.ContainerState.UNCONFIRMED) {
                return null;
            }
            try (org.fuin.porelo.agent.api.InstalledAgents agents = context.agents()) {
                return agents.find(profile.agent())
                        .map(org.fuin.porelo.agent.api.InstalledAgent::definition)
                        .filter(AgentDefinition::supportsResume)
                        .map(AgentDefinition::sessionIds)
                        .map(sessions -> new Asked(id, sessions))
                        .orElse(null);
            }
        } catch (RuntimeException ex) {
            // Reported by the start that cannot continue, not by the stop that could not ask.
            return null;
        }
    }

    /**
     * Records the session an attached agent is keeping, read from its files while the container
     * still runs. Starts no agent's program, so it may be called while the task lock is held.
     *
     * <p>What stopping a task does before it stops the container: afterwards there is nothing
     * running to ask. Never fails the stop - a session that could not be read is one the next start
     * does not continue, and says so.
     *
     * @param container The task's container, running.
     * @param recorded The container recorded for the task now, or {@code null}.
     * @param asked What its agent said; nothing is recorded when it was asked about another
     *     container than the recorded one.
     */
    public void rememberAttached(String container, @Nullable String recorded, Asked asked) {
        if (!java.util.Objects.equals(recorded, asked.id())) {
            return;
        }
        try {
            fromFiles(container, asked.sessions()).ifPresent(id -> record(container, id));
        } catch (RuntimeException ex) {
            // Reported by the start that cannot continue, not by the stop that could not read.
        }
    }

    /**
     * Returns what starts an attached task's agent again when its session is gone - continuing the
     * session it was keeping, where the agent can - or {@code null} to join the session that is
     * there, or for a task whose agent is not the point.
     *
     * <p>Only when tmux says there is no session: a live one already has its agent, and a second
     * would be two conversations on one screen; one it cannot answer for is joined, not doubled.
     * Says which of the two it is, so an interface or a person never assumes a continuation that
     * did not happen.
     *
     * @param container The task's container, running.
     * @param out Where the choice is said.
     * @return A shell command, or {@code null}.
     * @throws AgentBinary.Refusal When the agent's binary is refused, which starts nothing.
     * @throws NoAgent When the recorded parts exclude agents.
     * @throws OnlyShell When no agent may be started beside what the task's last run does or left.
     */
    public @Nullable String attachedAgent(String container, java.io.PrintWriter out) {
        NoAgent.requireAgent(context, container);
        final org.fuin.porelo.wire.TaskProfile profile =
                org.fuin.porelo.wire.TaskProfile.readFrom(
                        context.paths().tasks().containerState(container));
        if (profile == null
                || profile.agent() == null
                || profile.mode() != org.fuin.porelo.wire.TaskMode.AGENT) {
            return null;
        }
        // Held from the question to the opening's taking: two callers that both saw no session
        // would both take the opening, and two first turns or none would run.
        return holding(
                        container,
                        () -> java.util.Optional.ofNullable(attachedAgent(container, profile, out)))
                .orElse(null);
    }

    /**
     * Runs something while holding the task's session lock: what decides whether its session is
     * started, and starts it, runs under it, so two callers never both start one.
     *
     * @param <T> What it answers.
     * @param container The task's container, whose state is there.
     * @param locked What runs.
     * @return Its answer.
     * @throws UncheckedIOException If the lock cannot be taken, the task's state being gone.
     */
    public <T> T holding(
            final String container, final org.fuin.porelo.app.account.FileLocks.Locked<T> locked) {
        try {
            return org.fuin.porelo.app.account.FileLocks.holdingInside(
                    context.paths().tasks().containerState(container).resolve(SESSION_LOCK),
                    locked);
        } catch (java.io.IOException ex) {
            throw new UncheckedIOException(
                    "could not hold the session lock of " + container + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * As {@link #holding}, only when nobody holds the lock now: a caller that holds the account's
     * task lock must not wait for a session that is being started.
     *
     * @param <T> What it answers.
     * @param container The task's container, whose state is there.
     * @param locked What runs.
     * @return Its answer, or empty when the lock is held.
     * @throws java.io.IOException Locking or what runs failed.
     */
    public <T> java.util.Optional<T> holdingIfFree(
            final String container, final org.fuin.porelo.app.account.FileLocks.Locked<T> locked)
            throws java.io.IOException {
        return org.fuin.porelo.app.account.FileLocks.holdingIfFree(
                context.paths().tasks().containerState(container).resolve(SESSION_LOCK),
                context.limits(),
                locked);
    }

    /** The lock in a task's state that a session's start is decided and made under. */
    static final String SESSION_LOCK = ".session.lock";

    private @Nullable String attachedAgent(
            final String container,
            final org.fuin.porelo.wire.TaskProfile profile,
            final java.io.PrintWriter out) {
        // Only a session tmux says is gone: one it cannot answer for may still have its agent.
        if (context.sessions().state(container)
                != org.fuin.porelo.runtime.container.SessionState.GONE) {
            return null;
        }
        final AgentDefinition definition;
        try (org.fuin.porelo.agent.api.InstalledAgents agents = context.agents()) {
            definition =
                    agents.find(
                                    java.util.Objects.requireNonNull(
                                            profile.agent(), "an attended task names its agent"))
                            .map(org.fuin.porelo.agent.api.InstalledAgent::definition)
                            .orElse(null);
        }
        if (definition == null) {
            return null;
        }
        if (works(container, java.util.Objects.requireNonNull(profile.agent(), "its agent"))) {
            throw new OnlyShell(container, null);
        }
        try {
            // The agent started here may write over it.
            new org.fuin.porelo.app.taskstate.TaskResult(context.paths())
                    .keepBeforeAgent(container);
        } catch (org.fuin.porelo.app.taskstate.TaskResult.NotKept ex) {
            throw new OnlyShell(container, ex);
        }
        // Before anything is asked of the container: an agent updated since may no longer take it.
        final String gone = effortGone(container, definition, profile.effort());
        if (gone != null) {
            throw new EffortRefusal(gone);
        }
        // Before its opening text is taken: a refused start leaves it for the next.
        final AgentBinary.Pinned binary =
                switch (AgentBinary.check(context.commands(), container, definition)) {
                    case AgentBinary.Pinned pinned -> pinned;
                    case AgentBinary.Refused refused -> throw new AgentBinary.Refusal(refused);
                };
        // The files first: they are what the agent itself kept, and a stop that could not read them
        // left nothing recorded.
        final SessionIds ids = definition.supportsResume() ? definition.sessionIds() : null;
        if (ids != null) {
            fromFiles(container, ids).ifPresent(id -> record(container, id));
        }
        final String id = toContinue(container, definition).orElse(null);
        // Its opening text goes to a fresh session alone, and once: a continued session has had
        // its first turn, and a second fresh one is the person starting over.
        final String opening = id == null ? takeOpening(container) : null;
        final List<String> command =
                binary.running(
                        new TaskGuide(context.paths(), container)
                                .instructing(
                                        definition,
                                        // The effort it was started with, behind the prefix, as
                                        // its unattended run is given it.
                                        definition.efforted(
                                                attachedCommand(
                                                        definition, profile.model(), id, opening),
                                                profile.effort())));
        if (opening != null) {
            out.println("opening   its prompt, as the session's first turn");
        }
        try {
            recordStarted(container, id);
        } catch (UncheckedIOException ex) {
            // Only a program's later question depends on it; the start goes on.
            out.println(
                    "porelo: could not record whether this start continued a session: "
                            + ex.getMessage());
        }
        out.println(
                "session   "
                        + (id != null
                                ? "continuing " + id
                                : ids == null
                                        ? "a fresh one - "
                                                + definition.name()
                                                + " does not say how to continue one"
                                        : "a fresh one - none was recorded"));
        out.flush();
        return sessionCommand(command, profile.endWithAgent());
    }

    /**
     * Builds the agent command for a session, ending it before its fallback shell when chosen.
     *
     * @param command The agent and its arguments.
     * @param endWithAgent Whether the session ends with the agent.
     * @return The command for the session's shell.
     */
    public static String sessionCommand(List<String> command, boolean endWithAgent) {
        final String quoted = org.fuin.porelo.runtime.ShellWords.quote(command);
        if (!endWithAgent) {
            return quoted;
        }
        // The session builder normally leaves a shell after this command. Exit before that
        // fallback, marking only a return of the agent, never a signal, as the session's own end.
        return quoted
                + "; porelo_agent_exit=$?; "
                + org.fuin.porelo.runtime.PodmanSessions.agentEnded("$porelo_agent_exit")
                + "; [ \"$porelo_agent_exit\" -ge 128 ] || : > "
                + org.fuin.porelo.runtime.Containerfile.SESSION_ENDED
                + "; exit \"$porelo_agent_exit\"";
    }

    /**
     * Keeps the text an attended task's agent takes as its session's first turn, until that session
     * starts.
     *
     * @param container The task's container.
     * @param text The opening text.
     * @throws java.io.IOException If it cannot be written.
     */
    public void open(final String container, final String text) throws java.io.IOException {
        final Path file = openingFile(container);
        final Path staged =
                java.nio.file.Files.createTempFile(
                        file.getParent(),
                        ".",
                        ".staged",
                        java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                                java.nio.file.attribute.PosixFilePermissions.fromString(
                                        "rw-------")));
        try {
            java.nio.file.Files.writeString(staged, text, java.nio.charset.StandardCharsets.UTF_8);
            java.nio.file.Files.move(
                    staged,
                    file,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally {
            java.nio.file.Files.deleteIfExists(staged);
        }
    }

    /**
     * Takes the opening text an attended task keeps, once: the next fresh session gets nothing.
     *
     * @param container The task's container.
     * @return The text, or {@code null} when none is kept.
     */
    @Nullable String takeOpening(final String container) {
        final Path file = openingFile(container);
        try {
            if (!java.nio.file.Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            final String text =
                    java.nio.file.Files.readString(file, java.nio.charset.StandardCharsets.UTF_8);
            java.nio.file.Files.delete(file);
            return text;
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    /**
     * Says whether an attended task still keeps its opening text, which the session that takes it
     * runs as its first turn.
     *
     * @param container The task's container.
     * @return {@code true} while it is kept.
     */
    public boolean keepsOpening(final String container) {
        return java.nio.file.Files.isRegularFile(
                openingFile(container), java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    private Path openingFile(final String container) {
        return context.paths().tasks().containerState(container).resolve(OPENING);
    }

    /**
     * Says why a task's recorded reasoning effort cannot be handed to its agent now, if it cannot:
     * the agent was updated and no longer lists it. A task keeps its effort, so the way on is a new
     * task.
     *
     * @param container The task's container.
     * @param definition Its agent, as installed now.
     * @param recorded The effort it was started with, or {@code null} for none.
     * @return The refusal, or {@code null} when it has none or the agent still takes it.
     */
    public static @Nullable String effortGone(
            String container, AgentDefinition definition, @Nullable String recorded) {
        if (recorded == null || definition.effort().values().contains(recorded)) {
            return null;
        }
        return container
                + " was started with effort '"
                + recorded
                + "', which "
                + definition.name()
                + " no longer takes; it takes "
                + (definition.effort().values().isEmpty()
                        ? "no effort"
                        : String.join(", ", definition.effort().values()))
                + " now. A task keeps its effort: start a new task to use another";
    }

    /** A task's recorded effort its agent no longer takes; nothing was started with it. */
    public static final class EffortRefusal extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /**
         * Creates the refusal.
         *
         * @param said What is said, as {@link #effortGone} words it.
         */
        public EffortRefusal(String said) {
            super(said);
        }

        /**
         * Returns what is said.
         *
         * @return The sentence.
         */
        public String said() {
            return String.valueOf(getMessage());
        }
    }

    /**
     * Whether a run of the task still works: something waits on it, or its agent is there without a
     * session. Where the container's processes cannot be read, only an open run says so.
     */
    private boolean works(final String container, final String agent) {
        final java.nio.file.Path state = context.paths().tasks().containerState(container);
        return RunLimit.mayBeWaitedOn(state, RunLimit.Waiter::alive)
                || org.fuin.porelo.app.taskstate.AgentProcesses.runs(
                                context, context::agents, container, agent)
                        .orElseGet(() -> RunLimit.open(state) != null);
    }

    /**
     * No agent may be started in a task's session: its last run still works, or left a file that
     * could not be saved. A person still gets a shell.
     */
    public static final class OnlyShell extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private final String container;

        private final org.fuin.porelo.app.taskstate.TaskResult.@Nullable NotKept unsaved;

        OnlyShell(
                final String container,
                final org.fuin.porelo.app.taskstate.TaskResult.@Nullable NotKept unsaved) {
            super(shell(container, unsaved), unsaved);
            this.container = container;
            this.unsaved = unsaved;
        }

        private static String shell(
                final String container,
                final org.fuin.porelo.app.taskstate.TaskResult.@Nullable NotKept unsaved) {
            return unsaved == null
                    ? "The agent of "
                            + container
                            + " is working on a prompt, so this is only a shell. To reach the"
                            + " agent, leave and attach again once the run has ended."
                    : unsaved.onlyShell(container);
        }

        /**
         * Returns whether a file of the last run is what stands in the way.
         *
         * @return {@code false} when a run still works.
         */
        public boolean unsaved() {
            return unsaved != null;
        }

        /**
         * Returns what a person who gets a shell is told.
         *
         * @return The sentence.
         */
        public String said() {
            return shell(container, unsaved);
        }

        /**
         * Returns what a caller that wanted the agent alone is told.
         *
         * @return The sentence.
         */
        public String refused() {
            return unsaved == null
                    ? "The agent of "
                            + container
                            + " is working on a prompt, so no second one was started. Start it"
                            + " again once the run has ended."
                    : unsaved.refused(container);
        }
    }

    /** Builds an attached agent's command, continuing the recorded session when present. */
    static List<String> attachedCommand(
            AgentDefinition definition, @Nullable String model, @Nullable String id) {
        return attachedCommand(definition, model, id, null);
    }

    /** Builds an attached agent's command, with the opening text of a fresh session. */
    static List<String> attachedCommand(
            AgentDefinition definition,
            @Nullable String model,
            @Nullable String id,
            @Nullable String opening) {
        final List<String> command = new ArrayList<>(definition.attendedCommand(model, opening));
        if (id != null) {
            command.add(
                    java.util.Objects.requireNonNull(
                            definition.resumeFlag(),
                            "an agent continuing a session declares its resume flag"));
            command.add(id);
        }
        return List.copyOf(command);
    }

    private Path file(String container) {
        return context.paths().tasks().sessionRecord(container);
    }
}
