package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.PoreloDaemon.sleep;
import static org.fuin.porelo.daemon.TaskStartMethods.ended;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.task.TaskControl;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/**
 * Registers and answers the methods of the task core that read and end a task: its list and watch,
 * the picture it shows, its result, its stop and removal, and what the daemon offers and protects a
 * task with.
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
     * Keeps a picture the socket's own task shows its person: a copy of a file in its workspace,
     * taken as the agent's user through no link, kept only when its bytes are a picture Porelo
     * keeps and within its project's bounds.
     */
    static Map<String, Object> show(
            final PoreloContext context,
            final org.fuin.porelo.app.task.ShowRequest request,
            final org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {
        final String task = request.task();
        // For itself alone, as Report: a picture under another's name is put before its person.
        if (!(caller instanceof org.fuin.porelo.wire.varlink.Caller.Task own)
                || !task.equals(own.task())
                || !(new org.fuin.porelo.app.taskstate.TaskIdentities(context).lookup(task, null)
                        instanceof org.fuin.porelo.app.taskstate.TaskIdentities.Found found)) {
            throw new VarlinkException(
                    INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
        }
        final String given = request.path();
        final org.fuin.porelo.app.task.ShownPicture.WorkspacePath place =
                org.fuin.porelo.app.task.ShownPicture.workspacePath(given);
        final String path = place.path();
        final String name = org.fuin.porelo.app.task.ShownPicture.displayName(given);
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
                    context.projectReader()
                            .read(org.fuin.porelo.app.model.ProjectSource.require(context, project))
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
        final org.fuin.porelo.app.task.ShownPicture.Read seen =
                org.fuin.porelo.app.task.ShownPicture.read(taken);
        final byte[] bytes;
        final org.fuin.porelo.app.task.ShownPicture.Read read;
        if ("svg".equals(seen.kind())) {
            // Only the SVG written anew from the allowlist is kept, numbered and handed on.
            final org.fuin.porelo.app.task.ShownSvg.Outcome outcome =
                    org.fuin.porelo.app.task.ShownSvg.clean(taken, limits.shownBytes());
            if (outcome instanceof org.fuin.porelo.app.task.ShownSvg.TooLarge) {
                throw new VarlinkException(
                        INTERFACE + ".PictureTooLarge", Map.of("limit", limits.shownBytes()));
            }
            if (!(outcome instanceof org.fuin.porelo.app.task.ShownSvg.Cleaned cleaned)) {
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
        final org.fuin.porelo.app.task.TaskShown.Checked picture;
        try {
            picture = org.fuin.porelo.app.task.TaskShown.check(read, bytes);
        } catch (IllegalArgumentException notKept) {
            throw new VarlinkException(INTERFACE + ".NotAPicture", Map.of("kind", read.kind()));
        }
        final String incarnation = found.identity().recordedId();
        // Under the lock a removal takes, and only for the container the check found.
        final Object kept =
                new org.fuin.porelo.app.taskstate.TaskReservations(context)
                        .locked(
                                () -> {
                                    if (!(new org.fuin.porelo.app.taskstate.TaskIdentities(context)
                                                            .lookup(task, null)
                                                    instanceof
                                                    org.fuin.porelo.app.taskstate.TaskIdentities
                                                                    .Found
                                                            now)
                                            || !now.identity().recordedId().equals(incarnation)
                                            || !org.fuin.porelo.app.taskstate.TaskReservations
                                                    .matches(context.paths(), now.identity())) {
                                        return Boolean.FALSE;
                                    }
                                    try {
                                        return new org.fuin.porelo.app.task.TaskShown(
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
        if (kept instanceof org.fuin.porelo.app.task.TaskShown.Draft draft) {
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

    /** Answers the file a task handed back, or why there is none; from the host's files alone. */
    static Map<String, Object> result(final PoreloContext context, final String task)
            throws java.io.IOException {
        return result(context, task, false);
    }

    /**
     * Answers the file a task handed back, or why there is none; with {@code now}, takes the newest
     * file from the task's box first, while it runs or after it ended.
     */
    static Map<String, Object> result(
            final PoreloContext context, final String task, final boolean now)
            throws java.io.IOException {
        // A task's name and nothing else: one with a directory part would read beside the results.
        if (!org.fuin.porelo.app.taskstate.TaskResult.named(task)) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        final org.fuin.porelo.app.taskstate.TaskResult results =
                new org.fuin.porelo.app.taskstate.TaskResult(context.paths());
        final org.fuin.porelo.app.taskstate.TaskResult.Answer answer =
                now ? results.takeNow(task) : results.answer(task);
        if (answer != null) {
            return answer.asMap();
        }
        if (new org.fuin.porelo.app.taskstate.TaskIdentities(context).lookup(task, null)
                instanceof org.fuin.porelo.app.taskstate.TaskIdentities.Found) {
            throw new VarlinkException(INTERFACE + ".NoResultNamed", Map.of("task", task));
        }
        throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
    }

    /** Answers {@code Show}. */
    static void handleShow(
            PoreloContext context,
            org.fuin.porelo.app.task.ShowRequest request,
            org.fuin.porelo.wire.varlink.VarlinkServer.Replies replies,
            org.fuin.porelo.wire.varlink.Caller caller)
            throws java.io.IOException {

        try {
            replies.last(show(context, request, caller));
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
        replies.last(removeAnswer(result));
    }

    /**
     * Returns the answer of {@code Remove} for what the removal did.
     *
     * @param result What the removal did.
     * @return The answer's fields.
     */
    static Map<String, Object> removeAnswer(final TaskControl.Stopped result) {
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("outcome", result.outcome().name());
        answer.put("work", result.work() == null ? "" : result.work());
        answer.put("rescuedRef", result.rescuedRef() == null ? "" : result.rescuedRef());
        answer.put("removed", result.removed());
        answer.put("detail", result.detail() == null ? "" : result.detail());
        // Left out where the runtime could not count them: absent is unknown, never zero.
        final Long discarded = result.discarded();
        if (discarded != null) {
            answer.put("discarded", discarded);
        }
        return answer;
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

    /** Registers this part's methods. */
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            ReviewParts reviews) {
        register(server, context, inventory, control, reviews, Offers.Kept.of(context));
    }

    /**
     * Registers this part's methods, {@code Describe} answering from the readings given.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The tasks.
     * @param control The task control.
     * @param reviews The review's parts.
     * @param kept This server's readings of the probes.
     */
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            ReviewParts reviews,
            Offers.Kept kept) {
        // The same question 'porelo task list' asks, answered by the same code. A second
        // implementation is how the two come to disagree about what is running.
        TypedMethods.register(
                server,
                TaskRequests.LIST,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> replies.last(list(context, inventory)));

        TypedMethods.register(
                server,
                TaskRequests.SHOW,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleShow(context, request, replies, caller));

        TypedMethods.register(
                server,
                TaskRequests.RESULT,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(result(context, request.task(), request.takeFirst())));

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
                TaskRequests.WATCH,
                Allowed.OWNER_OR_TASK,
                (caller, request, replies) -> handleWatch(context, inventory, replies));

        // What this server answers is read when asked: every function registers on it before a
        // call can come. The probes' reading is this server's, kept as the contract says.
        TypedMethods.register(
                server,
                TaskRequests.DESCRIBE,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(Offers.answer(server.methodNames(), context, kept)));
    }
}
