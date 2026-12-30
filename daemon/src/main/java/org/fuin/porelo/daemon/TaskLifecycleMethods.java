package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.sleep;
import static org.fuin.porelo.daemon.TaskRequestMapper.on;
import static org.fuin.porelo.daemon.TaskStartMethods.ended;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.RestartReturns;
import org.fuin.porelo.app.task.ShownPicture;
import org.fuin.porelo.app.task.ShownSvg;
import org.fuin.porelo.app.task.StartEntry;
import org.fuin.porelo.app.task.StartRows;
import org.fuin.porelo.app.task.StartsHolds;
import org.fuin.porelo.app.task.StartsUnderWay;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.app.task.TaskShown;
import org.fuin.porelo.app.task.UsageStanding;
import org.fuin.porelo.app.taskstate.OpenView;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.app.taskstate.TaskResult;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.common.FileNameRefused;
import org.fuin.porelo.contracts.daemon.common.NoSuchTask;
import org.fuin.porelo.contracts.daemon.common.NotAPicture;
import org.fuin.porelo.contracts.daemon.common.NotAllowed;
import org.fuin.porelo.contracts.daemon.common.NotItsOwn;
import org.fuin.porelo.contracts.daemon.common.PictureTooLarge;
import org.fuin.porelo.contracts.daemon.taskcontrol.CloseViewAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ListAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.NoResultNamed;
import org.fuin.porelo.contracts.daemon.taskcontrol.Operation;
import org.fuin.porelo.contracts.daemon.taskcontrol.RemoveAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.RemoveRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.ResultAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.RunningStart;
import org.fuin.porelo.contracts.daemon.taskcontrol.ShowAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ShowRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StopAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StopStartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ViewNotClosed;
import org.fuin.porelo.contracts.daemon.taskcontrol.WatchAnswer;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.project.ContainerName;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.runtime.ContainerException;
import org.fuin.porelo.runtime.container.FileRead;
import org.fuin.porelo.wire.Directories;

/**
 * Answers the calls of the task core that read and end a task: its list and watch, the picture it
 * shows, its result, its stop and removal, and what the daemon offers and protects a task with.
 */
final class TaskLifecycleMethods {

    private TaskLifecycleMethods() {}

    /**
     * Answers {@code List}: the tasks, and what keeps the account's unattended starts back.
     *
     * @param context The machine.
     * @param inventory The tasks.
     * @return The answer.
     */
    static ListAnswer list(final PoreloContext context, final TaskInventory inventory) {
        return TaskAnswers.written(ListAnswer.read(listed(context, inventory)));
    }

    /**
     * Answers {@code CloseView}: ends the open view of a task, whoever opened it.
     *
     * @param context The machine.
     * @param task The task.
     * @return Whether one was open.
     */
    static CloseViewAnswer closeView(final PoreloContext context, final String task) {
        // Before a path is built from it.
        if (!task.matches(ContainerName.NAME_PATTERN)
                || !(new TaskIdentities(context).lookup(task, null)
                        instanceof TaskIdentities.Found)) {
            throw new NoSuchTask(task);
        }
        return switch (OpenView.close(
                context.paths().tasks().containerState(task), context.limits())) {
            case CLOSED -> new CloseViewAnswer(true);
            case NONE_OPEN -> new CloseViewAnswer(false);
            case NOT_CLOSED -> throw new ViewNotClosed(task);
        };
    }

    /** The document List and an unstreamed Watch answer, as 'porelo task list' prints its rows. */
    static Map<String, Object> listed(final PoreloContext context, final TaskInventory inventory) {
        // The starts before the tasks: one whose task comes up in between is in one of the two.
        final List<StartEntry> starts = StartsUnderWay.of(context).list();
        final List<TaskInventory.Task> found = inventory.tasks();
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put(
                "tasks",
                afterRestart(context, found, inventory.rows(found, TaskLifecycleMethods::logged)));
        answer.put("unrecognized", inventory.unrecognized(found));
        answer.put(
                "starts", StartRows.documents(StartRows.of(starts, names(found), Instant.now())));
        held(context, answer, TaskLifecycleMethods::logged);
        return answer;
    }

    private static Set<String> names(final List<TaskInventory.Task> tasks) {
        return tasks.stream().map(TaskInventory.Task::name).collect(Collectors.toSet());
    }

    /**
     * Answers {@code StopStart}: ends a start under way, whichever process of the account makes it.
     *
     * @param context The machine.
     * @param id The start.
     * @return What became of it.
     * @throws IOException When it cannot be asked to end.
     */
    static StopStartAnswer stopStart(final PoreloContext context, final String id)
            throws IOException {
        final StartsUnderWay.Stopping stopping;
        try {
            stopping = StartsUnderWay.of(context).stop(id);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CalledOff(ex);
        }
        return StopStartAnswer.builder()
                .outcome(stopping.outcome().name())
                .detail(stopping.detail())
                .build();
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
        return new RestartReturns(context).afterRestart(found, rows);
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
            final Consumer<String> skipped) {
        final StartsHolds holds = new StartsHolds(context);
        answer.put("startsHeld", holds.holds().stream().map(StartsHolds.Hold::asMap).toList());
        final String at = holds.restartedAt();
        if (at != null) {
            answer.put("restartedAt", at);
        }
        UsageStanding.put(context, answer, skipped);
    }

    /** Writes a line about a record that was left out of an answer to the daemon's log. */
    static void logged(final String line) {
        ProgramLog.line("porelod: " + line, "a hold or limit record cannot be read");
    }

    /**
     * Keeps a picture the socket's own task shows its person: a copy of a file in its workspace,
     * taken as the agent's user through no link, kept only when its bytes are a picture Porelo
     * keeps and within its project's bounds.
     */
    private static ShowAnswer kept(
            final PoreloContext context, final ShowRequest request, final Caller caller)
            throws IOException {
        final String task = request.task();
        // For itself alone, as Report: a picture under another's name is put before its person.
        if (!(caller instanceof Caller.Task own)
                || !task.equals(own.task())
                || !(new TaskIdentities(context).lookup(task, null)
                        instanceof TaskIdentities.Found found)) {
            throw new NotItsOwn(task, "");
        }
        final String given = request.path();
        final ShownPicture.WorkspacePath place = ShownPicture.workspacePath(given);
        final String path = place.path();
        final String name = ShownPicture.displayName(given);
        if (path == null) {
            throw new FileNameRefused(name, Objects.requireNonNull(place.why()));
        }
        final String project = found.identity().project();
        // Read at each call, as the reports' bound is: a bound the person lowered holds at once.
        final Limits limits;
        try {
            limits = context.projectReader().read(ProjectSource.require(context, project)).limits();
        } catch (ProjectException ex) {
            // Without the reason: it names where the file lies and the machine's other projects.
            throw new NotAllowed(
                    "the file of project '"
                            + project
                            + "' cannot be read, so it allows no picture");
        }
        if (limits.shown() < 1) {
            throw new NotAllowed(
                    "project '"
                            + project
                            + "' lets a task show no pictures: limits.shown is 0, the"
                            + " default");
        }
        final byte[] taken = taken(context, task, path, limits.shownBytes(), name);
        final ShownPicture.Read seen = ShownPicture.read(taken);
        final byte[] bytes;
        final ShownPicture.Read read;
        if ("svg".equals(seen.kind())) {
            // Only the SVG written anew from the allowlist is kept, numbered and handed on.
            final ShownSvg.Outcome outcome = ShownSvg.clean(taken, limits.shownBytes());
            if (outcome instanceof ShownSvg.TooLarge) {
                throw new PictureTooLarge(limits.shownBytes());
            }
            if (!(outcome instanceof ShownSvg.Cleaned cleaned)) {
                throw new NotAPicture("svg");
            }
            bytes = cleaned.bytes();
            read = cleaned.read();
        } else if (seen.kept()) {
            bytes = taken;
            read = seen;
        } else {
            throw new NotAPicture(seen.kind());
        }
        // Checked here, outside the lock: a picture refused is never taken for a task gone.
        final TaskShown.Checked picture;
        try {
            picture = TaskShown.check(read, bytes);
        } catch (IllegalArgumentException notKept) {
            throw new NotAPicture(read.kind());
        }
        final String incarnation = found.identity().recordedId();
        // Under the lock a removal takes, and only for the container the check found.
        final Object kept =
                new TaskReservations(context)
                        .locked(
                                () -> {
                                    if (!(new TaskIdentities(context).lookup(task, null)
                                                    instanceof TaskIdentities.Found now)
                                            || !now.identity().recordedId().equals(incarnation)
                                            || !TaskReservations.matches(
                                                    context.paths(), now.identity())) {
                                        return Boolean.FALSE;
                                    }
                                    try {
                                        return new TaskShown(context.paths())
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
        if (kept instanceof TaskShown.Draft draft) {
            return ShowAnswer.builder().number(draft.number()).build();
        }
        // Removed, or its name started again, since the check: the socket's task is gone.
        throw new NotItsOwn(task, "");
    }

    /** Reads the file out of the task's container, at most one byte past the bound. */
    static byte[] taken(
            final PoreloContext context,
            final String task,
            final String path,
            final long bound,
            final String name)
            throws IOException {
        final Path directory = context.paths().tasks().workRecords();
        Directories.create(directory);
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        final Path copy =
                Files.createTempFile(
                        directory,
                        ".shown-",
                        ".part",
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rw-------")));
        try {
            final FileRead read;
            try {
                read = context.files().read(task, path, bound + 1, copy);
            } catch (ContainerException ex) {
                throw new IOException("the file could not be read in the task", ex);
            }
            switch (read.outcome()) {
                case READ -> {}
                case MISSING -> throw new FileNameRefused(name, "there is no such file");
                case LINKED -> throw new FileNameRefused(name, "a link is on its way");
                case NOT_A_FILE -> throw new FileNameRefused(name, "it is not a regular file");
                case FAILED ->
                        throw new IOException(
                                "the file could not be read in the task (exit "
                                        + read.exitCode()
                                        + ")");
            }
            if (Files.size(copy) > bound) {
                throw new PictureTooLarge(bound);
            }
            return Files.readAllBytes(copy);
        } finally {
            Files.deleteIfExists(copy);
        }
    }

    /** Answers the file a task handed back, or why there is none; from the host's files alone. */
    static ResultAnswer result(final PoreloContext context, final String task) throws IOException {
        return result(context, task, false);
    }

    /**
     * Answers the file a task handed back, or why there is none; with {@code now}, takes the newest
     * file from the task's box first, while it runs or after it ended.
     */
    static ResultAnswer result(final PoreloContext context, final String task, final boolean now)
            throws IOException {
        // A task's name and nothing else: one with a directory part would read beside the results.
        if (!TaskResult.named(task)) {
            throw new NoSuchTask(task);
        }
        final TaskResult results = new TaskResult(context.paths());
        final TaskResult.Answer answer = now ? results.takeNow(task) : results.answer(task);
        if (answer != null) {
            return ResultAnswer.builder()
                    .name(answer.taken().name())
                    .state(answer.taken().state().wire())
                    .bytes(answer.taken().bytes())
                    .content(answer.content())
                    .takenAt(answer.takenAt())
                    .found(answer.found() == null ? null : answer.found().wire())
                    .build();
        }
        if (new TaskIdentities(context).lookup(task, null) instanceof TaskIdentities.Found) {
            throw new NoResultNamed(task);
        }
        throw new NoSuchTask(task);
    }

    /**
     * Answers {@code Show}.
     *
     * @param context The machine.
     * @param call The call.
     * @return The kept picture's number.
     */
    static ShowAnswer show(final PoreloContext context, final Call<ShowRequest> call) {
        TaskCallChecks.onlyKnown(call, Operation.SHOW);
        final ShowRequest request = call.request();
        try {
            return kept(context, request, call.caller());
        } catch (final IOException ex) {
            // Answered, so the task knows its picture was not kept.
            throw new Failed(
                    FileFailure.said(
                            "the picture of task " + request.task() + " cannot be kept", ex));
        }
    }

    /** Answers {@code Stop}. */
    static StopAnswer stop(
            final TaskControl control, final ReviewParts reviews, final String task) {
        // Stops and keeps. What used to be Stop(purge:) is Remove, because one verb
        // that destroys depending on a flag is one people press without reading.
        final var run = reviews.runs().of(task);
        final TaskControl.Stopped result =
                control.stopStarting(task, stopped -> ended(reviews, task, stopped));
        if (result.outcome() == TaskControl.Outcome.STOPPED) {
            // Where another start has the name by now, only the run of the one that was stopped.
            run.ifPresent(over -> reviews.runs().end(task, over));
        }
        return StopAnswer.builder()
                .outcome(result.outcome().name())
                .helpers(result.helpers())
                .surviving(result.surviving())
                .detail(result.detail() == null ? "" : result.detail())
                .build();
    }

    /** Answers {@code Remove}. */
    static RemoveAnswer remove(
            final TaskControl control, final ReviewParts reviews, final RemoveRequest request) {
        final TaskControl.Stopped result =
                control.remove(request.task(), on(request.rescue()), on(request.force()));
        ended(reviews, request.task(), result);
        return removeAnswer(result);
    }

    /**
     * Returns the answer of {@code Remove} for what the removal did.
     *
     * @param result What the removal did.
     * @return The answer.
     */
    static RemoveAnswer removeAnswer(final TaskControl.Stopped result) {
        return RemoveAnswer.builder()
                .outcome(result.outcome().name())
                .work(result.work() == null ? "" : result.work())
                .rescuedRef(result.rescuedRef() == null ? "" : result.rescuedRef())
                .removed(result.removed())
                .detail(result.detail() == null ? "" : result.detail())
                // Left out where the runtime could not count them: absent is unknown, never zero.
                .discarded(result.discarded())
                .build();
    }

    /** Answers {@code Watch}. */
    static void watch(
            final PoreloContext context,
            final TaskInventory inventory,
            final Answers<? super WatchAnswer> answers)
            throws IOException {
        if (!answers.streaming()) {
            // Asked once, which is a client wanting the state now: one call serves both, and a
            // client that cannot stream is not locked out of the data.
            answers.last(TaskAnswers.written(WatchAnswer.read(listed(context, inventory))));
            return;
        }
        List<String> previous = null;
        final StartsUnderWay underWay = StartsUnderWay.of(context);
        final WatchedStarts watched = new WatchedStarts(System::nanoTime);
        while (answers.open()) {
            // Before the tasks, as List reads them.
            final List<StartEntry> starts = underWay.list();
            final List<TaskInventory.Task> tasks = inventory.tasks();
            // Only on change - and "change" cannot include the age. The runtime's state
            // is a phrase carrying one: 'Up 3 seconds' becomes 'Up 4 seconds' a second
            // later, so comparing the whole answer made this fire every second and told
            // a fleet view to redraw because a clock had moved. Measured against a real
            // task, which is the only way this shows up at all.
            final List<String> unrecognized = inventory.unrecognized(tasks);
            // Told the log only with a reply sent, so a journal that stays unreadable
            // is named once per answer, not once a poll.
            final List<String> unreadable = new ArrayList<>();
            final List<Map<String, Object>> rows =
                    afterRestart(context, tasks, inventory.rows(tasks, unreadable::add));
            final List<String> settled =
                    new ArrayList<>(rows.stream().map(WireRows::withoutAge).toList());
            settled.addAll(unrecognized);
            final Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("tasks", rows);
            answer.put("unrecognized", unrecognized);
            final List<RunningStart> due =
                    watched.due(StartRows.of(starts, names(tasks), Instant.now()));
            answer.put("starts", StartRows.documents(due));
            // As documents: a record of the contract prints its members alone, never a value.
            settled.add(String.valueOf(answer.get("starts")));
            // A hold set or lifted is a change; the host's last start moves with the clock only.
            held(context, answer, unreadable::add);
            settled.add(String.valueOf(answer.get("startsHeld")));
            // A limit recorded, cleared or ended, and the deputy's state, are changes too.
            settled.add(String.valueOf(answer.get("usageReached")));
            settled.add(String.valueOf(answer.get("deputy")));
            if (!settled.equals(previous)) {
                answers.more(TaskAnswers.written(WatchAnswer.read(answer)));
                unreadable.forEach(TaskLifecycleMethods::logged);
                previous = settled;
            }
            sleep(PoreloDaemon.watchInterval(context.limits()));
        }
    }
}
