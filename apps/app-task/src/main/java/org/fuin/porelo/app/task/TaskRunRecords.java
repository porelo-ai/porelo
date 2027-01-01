package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskProtection;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.UsageSums;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.gate.review.HoldJournal;
import org.fuin.porelo.gate.review.ReviewHolds;
import org.jspecify.annotations.Nullable;

/**
 * Keeps one work record per task: what it worked on, from when to when, with which agent and model,
 * the tokens its usage record counts, and one entry per tool call of its unattended runs.
 *
 * <p>Written when the task is made, completed at the end of each run, at a stop and at its removal,
 * and kept past the removal under a fresh name, as its usage record is. Planning reads them through
 * {@link #since}, never the files.
 *
 * <p>Every path that starts, ends, stops or removes a task's work comes through here, so the lines
 * of a task's life in the account's event log are written here too ({@link TaskLife}).
 *
 * <p>Beside them it keeps what the task's row says of how its agent ended, what it declared and
 * where its work landed, as the row answers them when a run ends and when the task is removed.
 *
 * @param context Where the records are.
 * @param reader What reads those three values.
 */
public record TaskRunRecords(PoreloContext context, Reader reader) {

    /** Reads what a task's row says, for the record to keep. */
    public interface Reader {

        /**
         * Returns a task's row as a listing answers it.
         *
         * @param container The task's container name.
         * @return The row, or empty for a task that is not listed.
         */
        java.util.Optional<Map<String, Object>> row(String container);

        /**
         * Returns a task's row as its run just ended: how its agent ended is in it, however short
         * ago the agent wrote its last line.
         *
         * @param container The task's container name.
         * @return The row, or empty for a task that is not listed.
         */
        default java.util.Optional<Map<String, Object>> rowAtEnd(final String container) {
            return row(container);
        }

        /**
         * Returns where a task's work landed, as its row answers it.
         *
         * @param project The task's project.
         * @param repository Its repository, or {@code null}.
         * @param task The task's name in its project.
         * @return One entry per branch; empty for none.
         */
        List<Map<String, Object>> landed(String project, @Nullable String repository, String task);

        /**
         * Returns a task's source repositories and what each got.
         *
         * @param project The project.
         * @param repository The repository, or {@code null} for the project's own.
         * @param task The task's name in its project.
         * @return One entry for each source; empty for none.
         */
        default List<Map<String, Object>> sources(
                final String project, final @Nullable String repository, final String task) {
            return List.of();
        }
    }

    /**
     * Creates the records, reading a task's row from the machine's task listing.
     *
     * @param context Where the records are.
     */
    public TaskRunRecords(final PoreloContext context) {
        this(context, listing(context));
    }

    private static Reader listing(final PoreloContext context) {
        final TaskInventory inventory =
                new TaskInventory(context, null, org.fuin.porelo.app.model.AgentEnding.of(context));
        return new Reader() {
            @Override
            public java.util.Optional<Map<String, Object>> row(final String container) {
                return row(inventory, container);
            }

            @Override
            public java.util.Optional<Map<String, Object>> rowAtEnd(final String container) {
                return row(
                        new TaskInventory(
                                context,
                                null,
                                org.fuin.porelo.app.model.AgentEnding.over(context, container)),
                        container);
            }

            private java.util.Optional<Map<String, Object>> row(
                    final TaskInventory listed, final String container) {
                return listed.tasks().stream()
                        .filter(task -> task.name().equals(container))
                        .findFirst()
                        .map(listed::row);
            }

            @Override
            public List<Map<String, Object>> landed(
                    final String project, final @Nullable String repository, final String task) {
                return inventory.landed(project, repository, task);
            }

            @Override
            public List<Map<String, Object>> sources(
                    final String project, final @Nullable String repository, final String task) {
                return inventory.sources(project, repository, task);
            }
        };
    }

    /** The run ended with exit code 0. */
    public static final String DONE = "done";

    /** The run ended otherwise. */
    public static final String FAILED = "failed";

    /** The task was stopped before anything else ended it. */
    public static final String STOPPED = "stopped";

    /** The task was removed before anything else ended it. */
    public static final String REMOVED = "removed";

    private static final String RETAINED = org.fuin.porelo.app.kernel.TaskPaths.REMOVED_RECORD;

    /**
     * One writer at a time, across processes: porelod and a command line both end a task's record.
     * A record is replaced whole.
     */
    private static final String LOCK = ".lock";

    /** What older records keep that the contract's task record no longer declares. */
    private static final List<String> GONE = List.of("writeAs", "role", "reads", "work");

    /**
     * Writes a new task's record.
     *
     * @param container Its container name.
     * @param project Its project.
     * @param repository The repository it works on, or {@code null}.
     * @param parameters The values it was started with, by name; empty for none.
     * @param agent Its agent, or {@code null}.
     * @param model The model it was started with, or {@code null} for the agent's default.
     * @param modelFrom Where the model was settled from.
     * @throws IOException If it cannot be written.
     */
    public void started(
            final String container,
            final String project,
            final @Nullable String repository,
            final Map<String, org.fuin.porelo.core.project.Parameters.Given> parameters,
            final @Nullable String agent,
            final @Nullable String model,
            final String modelFrom)
            throws IOException {
        started(container, project, repository, parameters, agent, model, modelFrom, null);
    }

    /**
     * Writes a new task's record, with the reasoning effort it was started with.
     *
     * @param container Its container name.
     * @param project Its project.
     * @param repository The repository it works on, or {@code null}.
     * @param parameters The values it was started with, by name; empty for none.
     * @param agent Its agent, or {@code null}.
     * @param model The model it was started with, or {@code null} for the agent's default.
     * @param modelFrom Where the model was settled from.
     * @param effort The effort it was started with, or {@code null} when its start named none.
     * @throws IOException If it cannot be written.
     */
    public void started(
            final String container,
            final String project,
            final @Nullable String repository,
            final Map<String, org.fuin.porelo.core.project.Parameters.Given> parameters,
            final @Nullable String agent,
            final @Nullable String model,
            final String modelFrom,
            final @Nullable String effort)
            throws IOException {
        started(
                container,
                project,
                repository,
                parameters,
                agent,
                model,
                modelFrom,
                effort,
                null,
                org.fuin.porelo.gate.review.TaskParts.ownWork(),
                null,
                TaskProtection.UNKNOWN);
    }

    /**
     * Writes a new task's record, with the key its caller gave it and the role and place of its
     * run.
     *
     * @param container Its container name.
     * @param project Its project.
     * @param repository The repository it works on, or {@code null}.
     * @param parameters The values it was started with, by name; empty for none.
     * @param agent Its agent, or {@code null}.
     * @param model The model it was started with, or {@code null} for the agent's default.
     * @param modelFrom Where the model was settled from.
     * @param effort The effort it was started with, or {@code null} when its start named none.
     * @param callerKey The key its start was given, already checked, or {@code null} for none; the
     *     record carries it only when there is one.
     * @param parts The parts its start recorded.
     * @param place Its run's place, or {@code null} for a task without a gate.
     * @param protection How its start holds it.
     * @throws IOException If it cannot be written.
     */
    public void started(
            final String container,
            final String project,
            final @Nullable String repository,
            final Map<String, org.fuin.porelo.core.project.Parameters.Given> parameters,
            final @Nullable String agent,
            final @Nullable String model,
            final String modelFrom,
            final @Nullable String effort,
            final @Nullable String callerKey,
            final org.fuin.porelo.gate.review.TaskParts parts,
            final @Nullable RunPlace place,
            final TaskProtection protection)
            throws IOException {
        if (!TaskUsage.validTask(container)) {
            return;
        }
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("task", container);
        final String own = within(project, container);
        if (!own.isEmpty()) {
            record.put("name", own);
        }
        record.put("project", project);
        record.put("repository", repository);
        if (parameters.isEmpty()) {
            record.put("parameters", null);
        } else {
            final Map<String, Object> given = new LinkedHashMap<>();
            parameters.forEach(
                    (name, one) ->
                            given.put(
                                    name, Map.of("values", one.values(), "origin", one.origin())));
            record.put("parameters", given);
        }
        record.put("agent", agent);
        record.put("model", model);
        record.put("modelFrom", modelFrom);
        record.put("effort", effort);
        if (callerKey != null && !callerKey.isEmpty()) {
            // Who started it recognizes its own task by this, through the command line too.
            record.put("callerKey", callerKey);
        }
        protection.into(record);
        record.put("startedAt", Instant.now().toString());
        record.put("endedAt", null);
        record.put("end", null);
        record.put("totals", totals(container));
        record.put("toolCallsAsked", ToolCalls.DID_NOT_ASK);
        record.put("toolCalls", List.of());
        record.put("runs", Long.valueOf(0));
        // As the task's row: its parts written out, and its place only for a task with a gate.
        record.putAll(parts.document());
        if (place != null) {
            record.putAll(place.members());
        }
        // Nothing of a run just started is held yet; an answer counts it anew while the task is
        // there.
        record.put("held", Long.valueOf(0));
        final TaskLife life = new TaskLife(container);
        life.created(record);
        locked(
                () -> {
                    write(file(container), record);
                    return Boolean.TRUE;
                });
        life.tell(context);
    }

    /**
     * Keeps how a resume holds a task, in place of what its last start kept.
     *
     * @param container Its container name.
     * @param protection How it is held from now on.
     * @throws IOException If it cannot be written.
     */
    void heldAnew(final String container, final TaskProtection protection) throws IOException {
        update(container, protection::into);
    }

    /**
     * Marks a task working again: a run starts, so its earlier end no longer holds, and its place
     * is the one this run begins at.
     *
     * @param container Its container name.
     * @throws IOException If it cannot be written.
     */
    public void runStarted(final String container) throws IOException {
        final RunPlace place = RunPlace.recordedPlace(context, container);
        final TaskLife life = new TaskLife(container);
        update(
                container,
                record -> {
                    if (place != null) {
                        record.remove(RunPlace.NUMBER);
                        record.putAll(place.members());
                    }
                    record.put("endedAt", null);
                    record.put("end", null);
                    record.remove("agentEnded");
                    record.remove("ended");
                    life.runStarted(record);
                });
        life.tell(context);
    }

    /**
     * Marks a task's open run as being ended by a stop or a removal, before its container ends:
     * whoever then closes the run, the process that waits for it among them, gives it that outcome.
     * Nothing is written when no run is open.
     *
     * @param container Its container name.
     * @param outcome {@link #STOPPED} or {@link #REMOVED}, or {@code null} to take the mark back
     *     when the stop or the removal failed.
     * @throws IOException If it cannot be written.
     */
    void runEnding(final String container, final @Nullable String outcome) throws IOException {
        if (!TaskUsage.validTask(container)) {
            return;
        }
        locked(
                () -> {
                    final Path file = file(container);
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                        return Boolean.FALSE;
                    }
                    final Map<String, Object> record = read(file);
                    if (!new TaskLife(container).ending(record, outcome)) {
                        return Boolean.FALSE;
                    }
                    write(file, record);
                    return Boolean.TRUE;
                });
    }

    /**
     * Completes a task's record at the end of a run, with the run's tool calls: each names the run
     * it came from, counted from 1, so a call id an agent uses again in a later run is another
     * call; every call of every run is kept.
     *
     * @param container Its container name.
     * @param calls The run's tool calls.
     * @param exitCode The run's exit code.
     * @throws IOException If it cannot be written.
     */
    public void runEnded(final String container, final ToolCalls calls, final int exitCode)
            throws IOException {
        runEnded(container, calls, exitCode, true, false);
    }

    /**
     * Completes a task's record as {@link #runEnded(String, ToolCalls, int)} does, for a run whose
     * agent may still be there.
     *
     * @param container Its container name.
     * @param calls The run's tool calls.
     * @param exitCode The run's exit code.
     * @param over Whether the agent is known to be gone; otherwise a line it wrote just now is not
     *     read as its end.
     * @param gone Whether the whole task ended with the run, which is a stop and no failure.
     * @throws IOException If it cannot be written.
     */
    void runEnded(
            final String container,
            final ToolCalls calls,
            final int exitCode,
            final boolean over,
            final boolean gone)
            throws IOException {
        final Seen seen = seen(container, over ? reader::rowAtEnd : reader::row);
        final TaskLife life = new TaskLife(container);
        update(
                container,
                record -> {
                    final List<Object> entries = new ArrayList<>();
                    if (record.get("toolCalls") instanceof List<?> earlier) {
                        entries.addAll(earlier);
                    }
                    final long run = count(record.get("runs")) + 1;
                    final List<Map<String, Object>> made = calls.entries();
                    for (final Map<String, Object> entry : made) {
                        entry.put("run", Long.valueOf(run));
                        entries.add(entry);
                    }
                    record.put("runs", Long.valueOf(run));
                    record.put("toolCalls", entries);
                    record.put(
                            "toolCallsAsked", asked(record.get("toolCallsAsked"), calls.asked()));
                    record.put("endedAt", Instant.now().toString());
                    record.put("end", end(exitCode, gone));
                    final UsageSums.Summary usage = usage(record, container);
                    kept(record, seen, true);
                    // A run ended for its caller, or with its task, has no code of its agent's.
                    life.runEnded(
                            record,
                            end(exitCode, gone),
                            over && !gone ? Integer.valueOf(exitCode) : null,
                            ToolCalls.ASKED.equals(calls.asked()) ? made.size() : null,
                            record.get("endedAt"),
                            usage);
                });
        life.tell(context);
    }

    /**
     * Completes a task's record at the end of a run whose waiter is gone, unless something
     * completed it already. The run's tool calls are not read: what masks the run's secrets in them
     * was that process's, and nothing is recorded unmasked.
     *
     * @param container Its container name.
     * @param exitCode The run's exit code.
     * @param gone Whether the whole task ended with the run, which is a stop and no failure.
     * @throws IOException If it cannot be written.
     */
    public void runSettled(final String container, final int exitCode, final boolean gone)
            throws IOException {
        final Seen seen = seen(container, reader::rowAtEnd);
        final TaskLife life = new TaskLife(container);
        update(
                container,
                record -> {
                    if (record.get("end") != null) {
                        return;
                    }
                    record.put("runs", Long.valueOf(count(record.get("runs")) + 1));
                    record.put("toolCallsAsked", ToolCalls.CANNOT_SAY);
                    record.put("endedAt", Instant.now().toString());
                    record.put("end", end(exitCode, gone));
                    final UsageSums.Summary usage = usage(record, container);
                    kept(record, seen, true);
                    // Its end is when it was found here; when it really ended nobody saw.
                    life.runEnded(
                            record,
                            end(exitCode, gone),
                            gone ? null : Integer.valueOf(exitCode),
                            null,
                            null,
                            usage);
                });
        life.tell(context);
    }

    /** How a run ended, for its record. */
    static String end(final int exitCode, final boolean gone) {
        return gone ? STOPPED : exitCode == 0 ? DONE : FAILED;
    }

    /**
     * What a task's row said of how its agent ended, what it declared and where its work landed,
     * read before the records' lock is taken: the listing asks the runtime and the mirror, which no
     * other task's record waits for.
     *
     * @param row The row, empty when the task is not listed; {@code null} when it did not read.
     * @param landed Where its work landed; {@code null} when that did not read or was not asked.
     */
    private record Seen(
            @Nullable Map<String, Object> row, @Nullable List<Map<String, Object>> landed) {}

    private Seen seen(
            final String container,
            final java.util.function.Function<String, java.util.Optional<Map<String, Object>>>
                    rows) {
        Map<String, Object> row;
        try {
            row = rows.apply(container).orElse(Map.of());
        } catch (RuntimeException unreadable) {
            row = null;
        }
        List<Map<String, Object>> landed = null;
        try {
            // Unlocked: a record is replaced whole, so this reads one write or the next.
            final Path file = file(container);
            if (TaskUsage.validTask(container)
                    && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                final Map<String, Object> record = read(file);
                if (record.get("project") instanceof String project
                        && record.get("task") instanceof String task) {
                    landed =
                            reader.landed(
                                    project,
                                    record.get("repository") instanceof String repository
                                            ? repository
                                            : null,
                                    within(project, task));
                }
            }
        } catch (IOException | RuntimeException unreadable) {
            landed = null;
        }
        return new Seen(row, landed);
    }

    /**
     * Keeps what the task's row said of how its agent ended, what it declared and where its work
     * landed, each as the row puts it. A value the task does not have is left out; one that cannot
     * be read is left out too, and never fails what writes the record.
     *
     * @param replace Whether a value the task does not have now removes an earlier one: a run's end
     *     says how that run ended, while a removal has nothing to read and keeps what was kept.
     */
    private static void kept(
            final Map<String, Object> record, final Seen seen, final boolean replace) {
        final Map<String, Object> row = seen.row();
        if (row != null && row.get("sources") instanceof List<?> sources && !sources.isEmpty()) {
            record.put("sources", sources);
        } else if (replace) {
            record.remove("sources");
        }
        if (row != null && (replace || !row.isEmpty())) {
            for (final String field : List.of("agentEnded", "ended", "checkoutMade", "built")) {
                if (row.get(field) != null) {
                    record.put(field, row.get(field));
                } else if (replace) {
                    record.remove(field);
                }
            }
        } else if (replace) {
            record.remove("agentEnded");
            record.remove("ended");
            record.remove("checkoutMade");
            record.remove("built");
        }
        final List<Map<String, Object>> landed = seen.landed();
        if (landed != null && !landed.isEmpty()) {
            record.put("landed", landed);
        } else if (replace) {
            record.remove("landed");
        }
    }

    /** A count a record keeps, 0 for one an older record does not; held where no sum overflows. */
    private static long count(final @Nullable Object value) {
        return value instanceof Number number
                ? Math.clamp(number.longValue(), 0, Integer.MAX_VALUE)
                : 0;
    }

    private static String asked(final @Nullable Object earlier, final String now) {
        // A run that could not say is never hidden by one that could.
        if (ToolCalls.CANNOT_SAY.equals(earlier) || ToolCalls.CANNOT_SAY.equals(now)) {
            return ToolCalls.CANNOT_SAY;
        }
        return ToolCalls.ASKED.equals(earlier) || ToolCalls.ASKED.equals(now)
                ? ToolCalls.ASKED
                : ToolCalls.DID_NOT_ASK;
    }

    /**
     * Completes a task's record at a stop, unless a run's end completed it already.
     *
     * @param container Its container name.
     * @throws IOException If it cannot be written.
     */
    public void stopped(final String container) throws IOException {
        final TaskLife life = new TaskLife(container);
        update(
                container,
                record -> {
                    final Object before = record.get("end");
                    life.stopped(record, before, ending(record, STOPPED, container));
                });
        life.tell(context);
    }

    /**
     * Completes a task's record at its removal and keeps it under a fresh name, so a later task of
     * the same name starts a record of its own. Called before its usage record is kept, whose
     * totals it takes.
     *
     * @param container Its container name.
     * @throws IOException If it cannot be written or kept.
     */
    public void removed(final String container) throws IOException {
        if (!TaskUsage.validTask(container)) {
            return;
        }
        final Seen seen = seen(container, reader::row);
        final TaskLife life = new TaskLife(container);
        locked(
                () -> {
                    final Path file = file(container);
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                        return Boolean.FALSE;
                    }
                    final Map<String, Object> record = read(file);
                    if ("HELD".equals(record.get("afterRestart"))
                            || "WAITING".equals(record.get("afterRestart"))) {
                        // A task gone does not wait to come back.
                        record.remove("afterRestart");
                        record.remove("afterRestartWhy");
                    }
                    life.removed(record, ending(record, REMOVED, container));
                    kept(record, seen, false);
                    write(file, record);
                    long at = System.currentTimeMillis();
                    Path retained = file.resolveSibling(container + RETAINED + at + ".json");
                    while (Files.exists(retained, LinkOption.NOFOLLOW_LINKS)) {
                        at++;
                        retained = file.resolveSibling(container + RETAINED + at + ".json");
                    }
                    Files.move(file, retained);
                    return Boolean.TRUE;
                });
        life.tell(context);
    }

    private UsageSums.Summary ending(
            final Map<String, Object> record, final String end, final String task) {
        if (record.get("end") == null) {
            record.put("endedAt", Instant.now().toString());
            record.put("end", end);
        }
        return usage(record, task);
    }

    /** Puts the task's totals into its record, and returns the usage they are of. */
    private UsageSums.Summary usage(final Map<String, Object> record, final String task) {
        final UsageSums.Summary usage = new TaskUsage(context).read(task);
        record.put("totals", usage.totals().asMap());
        return usage;
    }

    /**
     * Answers a project's records since a time, removed tasks' among them, oldest first.
     *
     * @param project The project.
     * @param since The earliest end of a record answered; a record not yet ended is answered.
     * @return The records.
     * @throws IOException If the directory cannot be read.
     */
    public List<Map<String, Object>> since(final String project, final Instant since)
            throws IOException {
        final Path directory = context.paths().tasks().workRecords();
        final List<Map<String, Object>> found = new ArrayList<>();
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return found;
        }
        final Map<String, RestartReturns.Standing> standings = standings();
        // Under the writers' lock: a removal between the listing and the reading would move a
        // record away, and its totals with it.
        final List<Map<String, Object>> answered =
                locked(() -> since(directory, project, since, standings));
        for (final Map<String, Object> record : answered) {
            landedNow(record);
        }
        return answered;
    }

    /**
     * Returns the task's own name inside its container's, as the gate names its landings: the one
     * its identity records, since an encoded container name cannot be read back; a legacy name
     * without an identity is read by its shape.
     */
    private String within(final String project, final String container) {
        if (TaskIdentities.retained(context.paths(), container)
                        instanceof TaskIdentities.Found found
                && project.equals(found.identity().project())) {
            return found.identity().task();
        }
        return org.fuin.porelo.core.project.ContainerName.taskIn(project, container);
    }

    /**
     * Gives a record its task's own name, as its start kept it, or read now from the task's
     * identity for a record older than that; "" when neither says it.
     */
    private void named(final Map<String, Object> record) {
        if (record.get("name") instanceof String kept && !kept.isEmpty()) {
            return;
        }
        record.put(
                "name",
                record.get("project") instanceof String project
                                && record.get("task") instanceof String task
                        ? within(project, task)
                        : "");
    }

    /** Marks, for the moment between the lock and the answer, a record whose task is still here. */
    private static final String PRESENT = " present";

    /**
     * Overlays where an ended run's work has landed since, for a task that is still here: the
     * person approves a push after the run that made it ended, and the record is where its landing
     * is read. Read after the writers' lock, as a run's end reads it, since it asks the mirror. A
     * landing that cannot be read now leaves what the record keeps.
     */
    private void landedNow(final Map<String, Object> record) {
        if (record.remove(PRESENT) == null
                || record.get("endedAt") == null
                || !(record.get("project") instanceof String project)
                || !(record.get("task") instanceof String task)) {
            return;
        }
        try {
            final List<Map<String, Object>> landed =
                    reader.landed(
                            project,
                            record.get("repository") instanceof String repository
                                    ? repository
                                    : null,
                            within(project, task));
            if (!landed.isEmpty()) {
                record.put("landed", landed);
            }
            if (record.get("sources") != null) {
                final List<Map<String, Object>> sources =
                        reader.sources(
                                project,
                                record.get("repository") instanceof String repository
                                        ? repository
                                        : null,
                                within(project, task));
                if (!sources.isEmpty()) {
                    record.put("sources", sources);
                }
                // A build may end after the run whose push it is of.
                reader.row(task)
                        .map(row -> row.get("built"))
                        .ifPresent(built -> record.put("built", built));
            }
        } catch (RuntimeException unreadable) {
            // What the record keeps stands.
        }
    }

    /**
     * How a restart of the host left the account's tasks, as List says it: read before the writers'
     * lock is taken, and only where a restart's hold stands or a list is kept.
     */
    private Map<String, RestartReturns.Standing> standings() {
        final RestartReturns returns = new RestartReturns(context);
        return returns.mayStand()
                ? returns.standings(new TaskInventory(context).tasks())
                : Map.of();
    }

    private static void standing(
            final Map<String, Object> record,
            final String task,
            final Map<String, RestartReturns.Standing> standings) {
        final RestartReturns.Standing standing = standings.get(task);
        if (standing == null) {
            return;
        }
        record.put("afterRestart", standing.state().name());
        record.put("afterRestartWhy", standing.why().isEmpty() ? null : standing.why());
        if (standing.resumedAt() != null) {
            record.put("resumedAt", standing.resumedAt());
        }
    }

    private List<Map<String, Object>> since(
            final Path directory,
            final String project,
            final Instant since,
            final Map<String, RestartReturns.Standing> standings)
            throws IOException {
        final List<Map<String, Object>> found = new ArrayList<>();
        final HoldJournal holds = new HoldJournal(context.paths().gate().reviewHolds());
        final List<Path> files;
        try (var entries = Files.list(directory)) {
            files =
                    entries.filter(file -> file.getFileName().toString().endsWith(".json"))
                            .filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                            .toList();
        }
        for (final Path file : files) {
            final Map<String, Object> record;
            try {
                record = read(file);
            } catch (java.nio.file.NoSuchFileException gone) {
                // Removed by hand meanwhile: it says nothing now.
                continue;
            }
            if (!project.equals(record.get("project"))) {
                continue;
            }
            final Instant ended = instant(record.get("endedAt"));
            if (ended != null && ended.isBefore(since)) {
                continue;
            }
            answered(record);
            named(record);
            if (!file.getFileName().toString().contains(RETAINED)
                    && record.get("task") instanceof String task) {
                live(record, task, holds);
                standing(record, task, standings);
                record.put(PRESENT, Boolean.TRUE);
            }
            found.add(record);
        }
        // Ties broken by the task, so a page's position names one place in one order.
        found.sort(
                Comparator.comparing(
                                (Map<String, Object> record) ->
                                        String.valueOf(record.get("startedAt")))
                        .thenComparing(record -> String.valueOf(record.get("task"))));
        return found;
    }

    /**
     * Leaves out what an older record keeps and the contract's record no longer declares: the
     * account a start named, the role, the reads and the work; and what it keeps for the event log
     * alone. The stored file is not changed.
     */
    private static void answered(final Map<String, Object> record) {
        record.remove(TaskLife.MEMBER);
        for (final String gone : GONE) {
            record.remove(gone);
        }
    }

    /** Overlays what a task that is still there counts now: its totals and its held items. */
    private void live(
            final Map<String, Object> record, final String task, final ReviewHolds holds) {
        record.put("totals", totals(task));
        // A journal that cannot be read leaves this record's count out, never the record.
        final Integer held =
                TaskInventory.held(
                        holds,
                        task,
                        ProgramLog.lines("", "the hold journal of a task cannot be read"));
        if (held != null) {
            record.put("held", Long.valueOf(held));
        } else {
            record.remove("held");
        }
    }

    /**
     * Answers one record of a project, a removed task's among them, as it is stored now; a task
     * that is still there with its totals and held items as they are now.
     *
     * @param project The project.
     * @param task The task's container name.
     * @param startedAt The record's start, which tells it from a record of an earlier task of that
     *     name.
     * @return The record, or empty when none is stored.
     * @throws IOException If the directory cannot be read.
     */
    public java.util.Optional<Map<String, Object>> record(
            final String project, final String task, final String startedAt) throws IOException {
        final Path directory = context.paths().tasks().workRecords();
        if (!TaskUsage.validTask(task)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return java.util.Optional.empty();
        }
        final Map<String, RestartReturns.Standing> standings = standings();
        return this.<java.util.Optional<Map<String, Object>>>locked(
                        () -> {
                            final List<Path> files;
                            try (var entries = Files.list(directory)) {
                                files =
                                        entries.filter(
                                                        file -> {
                                                            final String name =
                                                                    file.getFileName().toString();
                                                            return name.equals(task + ".json")
                                                                    || name.startsWith(
                                                                                    task + RETAINED)
                                                                            && name.endsWith(
                                                                                    ".json");
                                                        })
                                                .filter(
                                                        file ->
                                                                Files.isRegularFile(
                                                                        file,
                                                                        LinkOption.NOFOLLOW_LINKS))
                                                .toList();
                            }
                            for (final Path file : files) {
                                final Map<String, Object> record;
                                try {
                                    record = read(file);
                                } catch (java.nio.file.NoSuchFileException gone) {
                                    continue;
                                }
                                if (project.equals(record.get("project"))
                                        && task.equals(record.get("task"))
                                        && startedAt.equals(record.get("startedAt"))) {
                                    answered(record);
                                    named(record);
                                    if (!file.getFileName().toString().contains(RETAINED)) {
                                        live(
                                                record,
                                                task,
                                                new HoldJournal(
                                                        context.paths().gate().reviewHolds()));
                                        standing(record, task, standings);
                                        record.put(PRESENT, Boolean.TRUE);
                                    }
                                    return java.util.Optional.of(record);
                                }
                            }
                            return java.util.Optional.<Map<String, Object>>empty();
                        })
                .map(
                        record -> {
                            landedNow(record);
                            return record;
                        });
    }

    /**
     * Reads the time a caller gives for {@link #since}: an ISO-8601 instant, a date and time with
     * its offset, or a date, which starts in this machine's zone.
     *
     * @param given The text.
     * @return The time, or {@code null} for text that is none.
     */
    public static @Nullable Instant parseSince(final String given) {
        try {
            return OffsetDateTime.parse(given).toInstant();
        } catch (DateTimeParseException notWithOffset) {
            try {
                return LocalDate.parse(given).atStartOfDay(ZoneId.systemDefault()).toInstant();
            } catch (DateTimeParseException notADate) {
                return null;
            }
        }
    }

    private static @Nullable Instant instant(final @Nullable Object value) {
        return value instanceof String text ? parseSince(text) : null;
    }

    private Map<String, Object> totals(final String task) {
        return new TaskUsage(context).read(task).totals().asMap();
    }

    /**
     * Returns when the task of this name now there was made, as its record keeps it: what tells its
     * reports from those of an earlier task of the name.
     *
     * @param container Its container name.
     * @return The start, or {@code null} for a task without a record.
     * @throws IOException If its record cannot be read.
     */
    public @Nullable String startedAt(final String container) throws IOException {
        if (!TaskUsage.validTask(container)) {
            return null;
        }
        final Path file = file(container);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        return read(file).get("startedAt") instanceof String startedAt ? startedAt : null;
    }

    /**
     * Answers the tasks whose record is not ended: a task nothing has stopped, removed or finished.
     *
     * @return Their container names, in name order.
     * @throws IOException If the directory cannot be listed or locked; a record that cannot be read
     *     is left out, for it says nothing of its task.
     */
    public java.util.Set<String> open() throws IOException {
        final Path directory = context.paths().tasks().workRecords();
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return java.util.Set.of();
        }
        return locked(
                () -> {
                    final java.util.Set<String> open = new java.util.TreeSet<>();
                    try (var entries = Files.list(directory)) {
                        for (final Path file : entries.toList()) {
                            final String name = file.getFileName().toString();
                            if (!name.endsWith(".json")
                                    || name.contains(RETAINED)
                                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                                continue;
                            }
                            final String task = name.substring(0, name.length() - ".json".length());
                            if (!TaskUsage.validTask(task)) {
                                continue;
                            }
                            try {
                                if (read(file).get("end") == null) {
                                    open.add(task);
                                }
                            } catch (final IOException | RuntimeException unreadable) {
                                // A record that cannot be read says nothing about its task, and
                                // a panic reaches the others whatever one holds.
                                continue;
                            }
                        }
                    }
                    return open;
                });
    }

    /**
     * Says whether a task's record is open: its task has not ended, been stopped or removed since
     * its last run began.
     *
     * @param container Its container name.
     * @return true when its record has no end; false for an ended one or none.
     * @throws IOException If its record cannot be read.
     */
    public boolean open(final String container) throws IOException {
        if (!TaskUsage.validTask(container)) {
            return false;
        }
        return locked(
                () -> {
                    final Path file = file(container);
                    return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                            && read(file).get("endedAt") == null;
                });
    }

    /**
     * Keeps how a task stands after a restart of the host on its record, so Records answers it
     * through a restart of porelod and after the task was removed.
     *
     * @param container Its container name.
     * @param state HELD, WAITING, BACK, NOT_BACK or PERSON, or {@code null} for a task that leaves
     *     the list: nothing is kept of it then.
     * @param why Why, for a person; "" for none.
     * @param resumedAt When it came back, or {@code null}.
     * @throws IOException If it cannot be written.
     */
    public void afterRestart(
            final String container,
            final @Nullable String state,
            final String why,
            final @Nullable String resumedAt)
            throws IOException {
        update(
                container,
                record -> {
                    if (state == null) {
                        record.remove("afterRestart");
                        record.remove("afterRestartWhy");
                        record.remove("resumedAt");
                        return;
                    }
                    record.put("afterRestart", state);
                    record.put("afterRestartWhy", why.isEmpty() ? null : why);
                    if (resumedAt != null) {
                        record.put("resumedAt", resumedAt);
                    }
                });
    }

    /**
     * Reads the record of a task that is there, as it is stored now.
     *
     * @param container Its container name.
     * @return The record, or an empty map for a task without one.
     * @throws IOException If its record cannot be read.
     */
    public Map<String, Object> current(final String container) throws IOException {
        if (!TaskUsage.validTask(container)) {
            return Map.of();
        }
        return locked(
                () -> {
                    final Path file = file(container);
                    return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                            ? read(file)
                            : Map.<String, Object>of();
                });
    }

    private Path file(final String container) {
        return context.paths().tasks().workRecord(container);
    }

    private interface Change {
        void apply(Map<String, Object> record);
    }

    private void update(final String container, final Change change) throws IOException {
        if (!TaskUsage.validTask(container)) {
            return;
        }
        locked(
                () -> {
                    final Path file = file(container);
                    // A task made before records were kept has none to complete; a removed one's
                    // is kept under another name and never written again.
                    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                        return Boolean.FALSE;
                    }
                    final Map<String, Object> record = read(file);
                    change.apply(record);
                    write(file, record);
                    return Boolean.TRUE;
                });
    }

    private <T> T locked(final FileLocks.Locked<T> locked) throws IOException {
        final Path directory = context.paths().tasks().workRecords();
        org.fuin.porelo.wire.Directories.create(directory);
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        return FileLocks.holding(directory.resolve(LOCK), locked);
    }

    private static Map<String, Object> read(final Path file) throws IOException {
        final Object document;
        try {
            document = Json.parseExact(Files.readString(file, StandardCharsets.UTF_8));
        } catch (RuntimeException ex) {
            throw new IOException(file + " is no task record: " + ex.getMessage(), ex);
        }
        if (!(document instanceof Map<?, ?> parsed)) {
            throw new IOException(file + " is no task record");
        }
        final Map<String, Object> record = new LinkedHashMap<>();
        parsed.forEach((key, value) -> record.put(String.valueOf(key), value));
        return record;
    }

    private static void write(final Path file, final Map<String, Object> record)
            throws IOException {
        record.put("updatedAt", Instant.now().toString());
        final Path directory =
                Objects.requireNonNull(file.getParent(), "work records have a directory");
        org.fuin.porelo.wire.Directories.create(directory);
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        final Path staged = directory.resolve(file.getFileName() + ".new");
        Files.writeString(
                staged,
                Json.write(record),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
        Files.setPosixFilePermissions(staged, PosixFilePermissions.fromString("rw-------"));
        Files.move(
                staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
