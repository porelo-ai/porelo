package org.fuin.porelo.app.task;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.FileLocks;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * The tasks a restart of the host interrupted, and how each came back at the person's Go on.
 *
 * <p>At the lift, under the hold's lock and before the hold reads as lifted, every task of the
 * account that was running when the host went down - its container does not run and its work record
 * has no end - is put on a list kept in the account's lasting state with the boot it belongs to. An
 * unattended one waits to come back ({@link State#WAITING}); one a person drove is not started,
 * since nobody is at its terminal ({@link State#PERSON}). A task with no record is named and not
 * brought back.
 *
 * <p>Whoever brings them back - porelod, or the lift command where no porelod runs - claims each
 * one under the list's lock first, so two lifts, or a porelod restarted in between, bring nothing
 * back twice. A task that was stopped, removed or started by a person in the meantime leaves the
 * list; one whose vault is locked, or that another hold keeps back, stays waiting and comes back at
 * the next pass without a new Go on; one that cannot come back is named with its reason and not
 * tried again by itself.
 */
public final class RestartReturns {

    /** How a task stands after a restart of the host. */
    public enum State {
        /** Interrupted by the restart, and the person has not said Go on yet. */
        HELD,
        /** On the list, waiting to come back: at the next pass, or after the vault is unlocked. */
        WAITING,
        /** Brought back at the person's Go on. */
        BACK,
        /** It could not come back; the reason says why, and the person's own start is the way. */
        NOT_BACK,
        /** A person drove it: it stays for the person to open. */
        PERSON
    }

    /**
     * How one task stands.
     *
     * @param state Its state.
     * @param why Why, for a person; "" for {@link State#BACK}.
     * @param resumedAt When it came back, ISO-8601 UTC, or {@code null}.
     */
    public record Standing(State state, String why, @Nullable String resumedAt) {}

    /**
     * What a start of one task brought back answered.
     *
     * @param back Whether it runs again.
     * @param why Why not, for a person; "" when it came back.
     * @param later Whether the refusal may clear by itself, as a locked vault or another hold does:
     *     the task then waits again and comes back at a later pass.
     */
    public record Outcome(boolean back, String why, boolean later) {

        /**
         * Says how a start ended that cannot be tried again by itself.
         *
         * @param back Whether it runs again.
         * @param why Why not, for a person; "" when it came back.
         */
        public Outcome(final boolean back, final String why) {
            this(back, why, false);
        }

        /**
         * Says a start was refused for a reason that may clear: the task waits and comes back once
         * it does.
         *
         * @param why Why it waits, for a person.
         * @return The outcome.
         */
        public static Outcome later(final String why) {
            return new Outcome(false, why, true);
        }
    }

    /** What keeps the lifting of a hold apart from the list: nothing is lifted without a list. */
    @FunctionalInterface
    public interface Lift {

        /**
         * Keeps the lift.
         *
         * @throws IOException If it cannot be kept.
         */
        void keep() throws IOException;
    }

    /** Brings one task back as a person's start of it would, with nobody attached. */
    @FunctionalInterface
    public interface Starter {

        /**
         * Starts one task again: its container, helpers and kept tokens, then its agent from its
         * inbox.
         *
         * @param task The task, as the account lists it.
         * @return What it answered.
         */
        Outcome start(TaskInventory.Task task);
    }

    /** Held internally while one pass brings a task back; read as {@link State#WAITING}. */
    private static final String BRINGING = "BRINGING";

    private static final String VAULT_LOCKED =
            "the vault is locked; it comes back after 'porelo vault unlock'";

    private static final String HELD_ELSE =
            "another hold keeps the account's unattended starts back";

    private static final String UNRECORDED =
            "nothing recorded its run, so nothing says how it ended";

    private final PoreloContext context;

    /**
     * Reads and keeps an account's list.
     *
     * @param context The account.
     */
    public RestartReturns(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Writes the list at the person's Go on and keeps the lift, in this order, under the list's
     * lock and the hold's: a pass never finds the hold lifted without its list, and a lift that
     * cannot be kept leaves no list and no standing on any record.
     *
     * @param boot The hold's id, which names the boot the list belongs to.
     * @param lift Keeps the lift once the list is written.
     * @return The names put on the list, in the order of the account's tasks.
     * @throws IOException If the list cannot be written or the lift cannot be kept.
     */
    public List<String> lifting(final String boot, final Lift lift) throws IOException {
        final List<TaskInventory.Task> tasks = new TaskInventory(context).tasks();
        final TaskRunRecords records = new TaskRunRecords(context);
        final Map<String, Object> entries = new LinkedHashMap<>();
        final List<String> unrecorded = new ArrayList<>();
        final List<String> names =
                FileLocks.holding(
                        lockFile(),
                        () -> {
                            for (final TaskInventory.Task task : tasks) {
                                final @Nullable State state = interrupted(task, records);
                                if (state == null) {
                                    continue;
                                }
                                final Map<String, Object> entry = new LinkedHashMap<>();
                                if (records.startedAt(task.name()) == null) {
                                    entry.put("state", State.NOT_BACK.name());
                                    entry.put("why", UNRECORDED);
                                    unrecorded.add(task.name());
                                } else if (state == State.PERSON) {
                                    entry.put("state", State.PERSON.name());
                                    entry.put("why", personWhy(task));
                                } else {
                                    entry.put("state", State.WAITING.name());
                                    entry.put("why", "");
                                }
                                entries.put(task.name(), entry);
                            }
                            final Map<String, Object> list = new LinkedHashMap<>();
                            list.put("boot", boot);
                            list.put("listedAt", Instant.now().toString());
                            list.put("tasks", entries);
                            write(list);
                            try {
                                lift.keep();
                            } catch (IOException | RuntimeException ex) {
                                Files.deleteIfExists(file());
                                throw ex;
                            }
                            for (final Map.Entry<String, Object> entry : entries.entrySet()) {
                                kept(entry.getKey(), entryOf(entry.getValue()));
                            }
                            return List.copyOf(entries.keySet());
                        });
        for (final String name : unrecorded) {
            EventLog.record(context, EventLog.TASK_NOT_BACK, "", name, UNRECORDED);
        }
        return names;
    }

    /**
     * Brings back the tasks on the list that wait and may come back now, one at a time: each is
     * claimed after its container and record are read again under the list's lock, so a task
     * stopped, removed or started by hand meanwhile is never started. The starter returns once the
     * task works again, never when its agent's run ends.
     *
     * @param starter How a task is brought back.
     * @return The names brought back by this pass.
     * @throws IOException If the list cannot be read or written.
     */
    public List<String> bringBack(final Starter starter) throws IOException {
        if (!Files.exists(file(), LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        final Set<String> tried = new HashSet<>();
        final List<String> back = new ArrayList<>();
        while (true) {
            final TaskInventory.@Nullable Task task = claim(tried);
            if (task == null) {
                return back;
            }
            tried.add(task.name());
            Outcome outcome;
            try {
                outcome = starter.start(task);
            } catch (RuntimeException ex) {
                outcome = new Outcome(false, "its start failed: " + ex.getMessage());
            }
            settle(task.name(), outcome);
            if (outcome.back()) {
                back.add(task.name());
            }
        }
    }

    /**
     * Says whether a restart of the host may have left something to read: a hold stands or a list
     * is kept.
     *
     * @return false when neither does, so a view need not ask the runtime.
     */
    public boolean mayStand() {
        return Files.exists(file(), LinkOption.NOFOLLOW_LINKS)
                || new StartsHolds(context)
                        .holds().stream().anyMatch(hold -> StartsHolds.RESTART.equals(hold.kind()));
    }

    /**
     * Says whether any task waits to come back, read cheaply: a pass is worth starting.
     *
     * @return true when the list holds a waiting task and nothing keeps the pass from starting it.
     */
    public boolean waiting() {
        try {
            final Map<String, Object> list = read();
            if (list == null
                    || tasksOf(list).values().stream()
                            .map(RestartReturns::entryOf)
                            .noneMatch(
                                    entry ->
                                            State.WAITING.name().equals(entry.get("state"))
                                                    || BRINGING.equals(entry.get("state")))) {
                return false;
            }
            final Gate gate = gate();
            final @Nullable String boot = gate.boot();
            return !gate.closed() && boot != null && boot.equals(list.get("boot"));
        } catch (IOException ex) {
            return false;
        }
    }

    /**
     * Adds to each row how its task stands after a restart of the host: afterRestart with
     * afterRestartWhy, absent for a task no restart took.
     *
     * @param found The tasks the rows were made of.
     * @param rows The rows.
     * @return The rows, each a copy where it gained the fields.
     */
    public List<Map<String, Object>> afterRestart(
            final List<TaskInventory.Task> found, final List<Map<String, Object>> rows) {
        final Map<String, Standing> standings = standings(found);
        if (standings.isEmpty()) {
            return rows;
        }
        final List<Map<String, Object>> answered = new ArrayList<>();
        for (final Map<String, Object> row : rows) {
            final Standing standing = standings.get(String.valueOf(row.get("name")));
            if (standing == null) {
                answered.add(row);
                continue;
            }
            final Map<String, Object> copy = new LinkedHashMap<>(row);
            copy.put("afterRestart", standing.state().name());
            if (!standing.why().isEmpty()) {
                copy.put("afterRestartWhy", standing.why());
            }
            answered.add(copy);
        }
        return answered;
    }

    /**
     * How each task of the account stands after a restart of the host; a task no restart took is
     * absent.
     *
     * @param tasks The account's tasks.
     * @return By container name.
     */
    public Map<String, Standing> standings(final List<TaskInventory.Task> tasks) {
        final Map<String, Standing> standings = new LinkedHashMap<>();
        final boolean held =
                new StartsHolds(context)
                        .holds().stream().anyMatch(hold -> StartsHolds.RESTART.equals(hold.kind()));
        final TaskRunRecords records = new TaskRunRecords(context);
        if (held) {
            // A restart nobody has said Go on to yet: judged now, whatever an earlier list says.
            for (final TaskInventory.Task task : tasks) {
                final @Nullable State state = interrupted(task, records);
                if (state == null) {
                    continue;
                }
                if (unrecorded(task, records)) {
                    standings.put(task.name(), new Standing(State.NOT_BACK, UNRECORDED, null));
                } else if (state == State.HELD) {
                    standings.put(
                            task.name(),
                            new Standing(
                                    State.HELD,
                                    "the host restarted; 'porelo lift restart' brings it back",
                                    null));
                } else {
                    standings.put(task.name(), new Standing(State.PERSON, personWhy(task), null));
                }
            }
            return standings;
        }
        final Map<String, Object> list;
        try {
            list = read();
        } catch (IOException ex) {
            return standings;
        }
        if (list == null) {
            return standings;
        }
        for (final Map.Entry<String, Object> each : tasksOf(list).entrySet()) {
            final Map<String, Object> entry = entryOf(each.getValue());
            standings.put(each.getKey(), standingOf(entry));
        }
        return standings;
    }

    /**
     * How one task stands after a restart of the host.
     *
     * @param container Its container name.
     * @return Its standing, or {@code null} when no restart took it.
     */
    public @Nullable Standing standing(final String container) {
        final List<TaskInventory.Task> tasks =
                new TaskInventory(context)
                        .tasks().stream().filter(task -> task.name().equals(container)).toList();
        final Standing found = standings(tasks).get(container);
        if (found != null || !tasks.isEmpty()) {
            return found;
        }
        // A task removed since keeps what the list says of it.
        return standings(List.of()).get(container);
    }

    /** Whether a task was interrupted by the restart: HELD when unattended, PERSON when driven. */
    private static @Nullable State interrupted(
            final TaskInventory.Task task, final TaskRunRecords records) {
        if (task.running()) {
            return null;
        }
        final boolean unattended = TaskInventory.INTERRUPTED.equals(task.startDetail());
        if (!unattended && !TaskInventory.RESTARTED.equals(task.startDetail())) {
            return null;
        }
        try {
            if (records.startedAt(task.name()) != null && !records.open(task.name())) {
                // Stopped by a person, caught by panic or ended by itself before the restart.
                return null;
            }
        } catch (IOException ex) {
            return null;
        }
        return unattended ? State.HELD : State.PERSON;
    }

    private static boolean unrecorded(final TaskInventory.Task task, final TaskRunRecords records) {
        try {
            return records.startedAt(task.name()) == null;
        } catch (IOException ex) {
            return true;
        }
    }

    private static String personWhy(final TaskInventory.Task task) {
        return "a person drove it; 'porelo task attach "
                + task.name()
                + "' or 'porelo task start --restarted' brings it back";
    }

    /**
     * What stands over a pass now.
     *
     * @param closed Whether a restart hold stands: nothing comes back before the person says Go on.
     * @param held Whether another hold keeps the account's unattended starts back.
     * @param boot The boot the person let go on, as a list names it, or {@code null} when it cannot
     *     be read.
     */
    private record Gate(boolean closed, boolean held, @Nullable String boot) {}

    /** Read outside the list's lock: the hold's lock is taken before it, never after. */
    private Gate gate() {
        final StartsHolds holds = new StartsHolds(context);
        final List<StartsHolds.Hold> standing = holds.holds();
        return new Gate(
                standing.stream().anyMatch(hold -> StartsHolds.RESTART.equals(hold.kind())),
                standing.stream().anyMatch(hold -> !StartsHolds.RESTART.equals(hold.kind())),
                holds.liftedBoot());
    }

    /**
     * Claims the next task that may come back now, under the list's lock, after reading its
     * container and its record again; what may not come back is kept waiting or named.
     */
    private TaskInventory.@Nullable Task claim(final Set<String> tried) throws IOException {
        final Gate gate = gate();
        final @Nullable String lifted = gate.boot();
        if (gate.closed() || lifted == null) {
            return null;
        }
        final TaskRunRecords records = new TaskRunRecords(context);
        final List<Map.Entry<String, Map<String, Object>>> changed = new ArrayList<>();
        final List<TaskInventory.Task> claimed = new ArrayList<>();
        FileLocks.holding(
                lockFile(),
                () -> {
                    final Map<String, Object> list = read();
                    if (list == null || !lifted.equals(list.get("boot"))) {
                        return Boolean.FALSE;
                    }
                    final List<TaskInventory.Task> tasks = new TaskInventory(context).tasks();
                    final Map<String, Object> entries = tasksOf(list);
                    for (final String name : List.copyOf(entries.keySet())) {
                        final Map<String, Object> entry = entryOf(entries.get(name));
                        final Object state = entry.get("state");
                        final boolean bringing = BRINGING.equals(state);
                        if (bringing && claimantLives(entry)) {
                            continue;
                        }
                        if (!bringing && !State.WAITING.name().equals(state)) {
                            continue;
                        }
                        if (tried.contains(name)) {
                            continue;
                        }
                        final TaskInventory.Task task =
                                tasks.stream()
                                        .filter(each -> each.name().equals(name))
                                        .findFirst()
                                        .orElse(null);
                        if (bringing && task != null && task.running()) {
                            // Its claimant is gone, and it runs: it came back.
                            entry.put("state", State.BACK.name());
                            entry.put("why", "");
                            entry.put("resumedAt", Instant.now().toString());
                            entry.remove("pid");
                            entry.remove("processStart");
                            entries.put(name, entry);
                            changed.add(Map.entry(name, entry));
                            continue;
                        }
                        if (task == null
                                || task.running()
                                || !records.open(name)
                                || !TaskInventory.INTERRUPTED.equals(task.startDetail())) {
                            // Removed, started by a person, or stopped since: it leaves the list.
                            entries.remove(name);
                            changed.add(Map.entry(name, Map.of()));
                            continue;
                        }
                        final String before = entry.get("state") + "/" + entry.get("why");
                        if (gate.held()) {
                            entry.put("state", State.WAITING.name());
                            entry.put("why", HELD_ELSE);
                        } else if ("NEEDS_VAULT".equals(task.startAction())) {
                            entry.put("state", State.WAITING.name());
                            entry.put("why", VAULT_LOCKED);
                        } else {
                            final @Nullable String ended =
                                    new TaskState(context).certificateEnd(name);
                            if (ended != null) {
                                entry.put("state", State.NOT_BACK.name());
                                entry.put("why", "its certificate ended at " + ended);
                                changed.add(Map.entry(name, entry));
                                entries.put(name, entry);
                                EventLog.record(
                                        context,
                                        EventLog.TASK_NOT_BACK,
                                        "",
                                        name,
                                        entry.get("why") + "");
                                continue;
                            }
                            entry.put("state", BRINGING);
                            entry.put("why", "");
                            entry.put("pid", Long.toString(ProcessHandle.current().pid()));
                            entry.put("processStart", processStart(ProcessHandle.current()));
                            claimed.add(task);
                            entries.put(name, entry);
                            break;
                        }
                        if (!before.equals(entry.get("state") + "/" + entry.get("why"))) {
                            changed.add(Map.entry(name, entry));
                        }
                        entries.put(name, entry);
                    }
                    list.put("tasks", entries);
                    write(list);
                    return Boolean.TRUE;
                });
        for (final Map.Entry<String, Map<String, Object>> each : changed) {
            if (each.getValue().isEmpty()) {
                new TaskRunRecords(context).afterRestart(each.getKey(), null, "", null);
            } else {
                kept(each.getKey(), each.getValue());
                if (State.BACK.name().equals(each.getValue().get("state"))) {
                    EventLog.record(
                            context,
                            EventLog.TASK_BACK,
                            "",
                            each.getKey(),
                            "at the person's Go on");
                }
            }
        }
        return claimed.isEmpty() ? null : claimed.getFirst();
    }

    /** Writes how a claimed task's start ended. */
    private void settle(final String name, final Outcome outcome) throws IOException {
        final Map<String, Object> entry = new LinkedHashMap<>();
        final boolean listed =
                FileLocks.holding(
                        lockFile(),
                        () -> {
                            final Map<String, Object> list = read();
                            if (list == null) {
                                return Boolean.FALSE;
                            }
                            final Map<String, Object> entries = tasksOf(list);
                            if (outcome.later()) {
                                entry.put("state", State.WAITING.name());
                            } else {
                                entry.put(
                                        "state",
                                        outcome.back() ? State.BACK.name() : State.NOT_BACK.name());
                            }
                            entry.put("why", outcome.back() ? "" : outcome.why());
                            if (outcome.back()) {
                                entry.put("resumedAt", Instant.now().toString());
                            }
                            entries.put(name, entry);
                            list.put("tasks", entries);
                            write(list);
                            return Boolean.TRUE;
                        });
        if (!listed) {
            return;
        }
        kept(name, entry);
        if (!outcome.later()) {
            EventLog.record(
                    context,
                    outcome.back() ? EventLog.TASK_BACK : EventLog.TASK_NOT_BACK,
                    "",
                    name,
                    outcome.back() ? "at the person's Go on" : outcome.why());
        }
    }

    /** Keeps a task's standing on its work record, which outlives the task and porelod. */
    private void kept(final String name, final Map<String, Object> entry) throws IOException {
        final Standing standing = standingOf(entry);
        new TaskRunRecords(context)
                .afterRestart(name, standing.state().name(), standing.why(), standing.resumedAt());
    }

    private static Standing standingOf(final Map<String, Object> entry) {
        final Object state = entry.get("state");
        final State read =
                BRINGING.equals(state)
                        ? State.WAITING
                        : java.util.Arrays.stream(State.values())
                                .filter(each -> each.name().equals(state))
                                .findFirst()
                                .orElse(State.NOT_BACK);
        final Object why = entry.get("why");
        final Object resumedAt = entry.get("resumedAt");
        return new Standing(
                read,
                why instanceof String text ? text : "",
                resumedAt instanceof String at ? at : null);
    }

    private static boolean claimantLives(final Map<String, Object> entry) {
        final long pid;
        try {
            pid = Long.parseLong(String.valueOf(entry.get("pid")));
        } catch (NumberFormatException unreadable) {
            return false;
        }
        return ProcessHandle.of(pid)
                .filter(ProcessHandle::isAlive)
                .map(
                        process ->
                                String.valueOf(entry.get("processStart"))
                                        .equals(processStart(process)))
                .orElse(false);
    }

    private static String processStart(final ProcessHandle process) {
        return process.info().startInstant().map(Instant::toString).orElse("");
    }

    /** The list's tasks as a map of its own, which a caller puts back before it writes. */
    private static Map<String, Object> tasksOf(final Map<String, Object> list) {
        final Map<String, Object> tasks = new LinkedHashMap<>();
        if (list.get("tasks") instanceof Map<?, ?> found) {
            found.forEach((key, value) -> tasks.put(String.valueOf(key), value));
        }
        return tasks;
    }

    private static Map<String, Object> entryOf(final @Nullable Object value) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, each) -> entry.put(String.valueOf(key), each));
        }
        return entry;
    }

    private Path file() {
        return context.paths().tasks().afterRestart();
    }

    private @Nullable Map<String, Object> read() throws IOException {
        final PosixFileAttributes attributes;
        try {
            attributes =
                    Files.readAttributes(
                            file(), PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException absent) {
            return null;
        }
        if (!attributes.isRegularFile()) {
            throw new IOException(file() + " is no regular file");
        }
        if (!attributes.owner().equals(Files.getOwner(Path.of("/proc/self")))) {
            throw new IOException(file() + " is another account's");
        }
        final String text;
        try (var in = Files.newInputStream(file(), LinkOption.NOFOLLOW_LINKS)) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (NoSuchFileException absent) {
            return null;
        }
        final Object document;
        try {
            document = Json.parseExact(text);
        } catch (RuntimeException ex) {
            throw new IOException(file() + " does not read: " + ex.getMessage(), ex);
        }
        if (!(document instanceof Map<?, ?> parsed)) {
            throw new IOException(file() + " does not read");
        }
        final Map<String, Object> list = new LinkedHashMap<>();
        parsed.forEach((key, value) -> list.put(String.valueOf(key), value));
        return list;
    }

    private void write(final Map<String, Object> list) throws IOException {
        final Path file = file();
        final Path directory = java.util.Objects.requireNonNull(file.getParent());
        Directories.create(directory);
        final Path temp =
                Files.createTempFile(
                        directory,
                        ".after-restart-",
                        ".tmp",
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
        try {
            Files.writeString(temp, Json.write(list) + "\n", StandardCharsets.UTF_8);
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            Files.move(
                    temp,
                    file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** The list's lock, between processes and between this process's threads. */
    private Path lockFile() {
        final Path file = file();
        return file.resolveSibling(file.getFileName() + ".lock");
    }
}
