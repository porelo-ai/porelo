package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.*;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.PoreloContext;
import org.fuin.porelo.app.TaskControl;
import org.fuin.porelo.app.TaskDone;
import org.fuin.porelo.app.TaskInventory;
import org.fuin.porelo.app.TaskLaunch;
import org.fuin.porelo.app.TaskPanic;
import org.fuin.porelo.runtime.ContainerName;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * The daemon's methods for starting, watching, stopping and removing tasks.
 *
 * <p>One class per area, so a change to one area's methods is a change to its own file; {@link
 * PoreloDaemon} only says which areas there are.
 *
 * <p>The one call that runs the CLI rather than calling into it, and the reason is written down
 * rather than glossed: 'task run' is seven hundred lines that build an image, mint a token, install
 * hooks, start four helpers in a fixed order and can hand over a terminal. Extracting that the way
 * stop and resume were extracted is the right end state; doing it hastily to a command that is the
 * whole product is not. Spawning it is behavior parity by construction - it *is* the same code - at
 * the cost of parsing one line of its output for the container name.
 *
 * <p>Started detached and never waited on as a child: a task must outlive whoever asked for it,
 * which is the property that lets this daemon be restarted while tasks run.
 */
final class TaskMethods {

    private TaskMethods() {}

    /** Keeps an attended start's prompt for its session's first turn. */
    static void opened(
            final org.fuin.porelo.app.PoreloContext context,
            final String container,
            final org.fuin.porelo.app.TaskLaunch launch) {
        try {
            new org.fuin.porelo.app.TaskSession(context)
                    .open(container, java.util.Objects.requireNonNull(launch.opening()));
        } catch (java.io.IOException ex) {
            throw new org.fuin.porelo.wire.varlink.VarlinkException(
                    INTERFACE + ".Failed",
                    Map.of(
                            "message",
                            FileFailure.said(
                                    "the session of task "
                                            + ContainerName.unprefixed(container)
                                            + " cannot be opened",
                                    ex)));
        }
    }

    static Map<String, Object> list(final TaskInventory inventory) {
        final List<TaskInventory.Task> found = inventory.tasks();
        return Map.of(
                "tasks", inventory.rows(found, TaskMethods::logged),
                "unrecognized", inventory.unrecognized(found));
    }

    /** Writes a line to the daemon's log. */
    private static void logged(final String line) {
        System.err.println("porelod: " + line);
        System.err.flush();
    }

    /**
     * Answers whose task signed a service's request, judged by {@link
     * org.fuin.porelo.app.TaskSignatureCheck}.
     *
     * @param context The machine.
     * @param parameters The call's parameters.
     * @return The principal, its project and its task.
     */
    static Map<String, Object> verifySignature(
            final PoreloContext context, final Map<String, Object> parameters) {
        final String project = text(parameters, "project");
        if (!org.fuin.porelo.app.TaskSignatureCheck.SERVICE.equals(text(parameters, "service"))) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "service"));
        }
        if (!org.fuin.porelo.app.TaskSignatureCheck.isProject(project)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "project"));
        }
        try {
            final org.fuin.porelo.app.TaskSignatureCheck.Answer signed =
                    org.fuin.porelo.app.TaskSignatureCheck.check(
                            context,
                            project,
                            base64(parameters, "bytes"),
                            base64(parameters, "signature"));
            return Map.of(
                    "principal", signed.principal(),
                    "project", signed.project(),
                    "task", signed.task());
        } catch (org.fuin.porelo.app.TaskSignatureCheck.Refused refused) {
            throw new VarlinkException(
                    INTERFACE + ".SignatureRefused",
                    Map.of(
                            "reason",
                            refused.reason().word(),
                            "detail",
                            Objects.requireNonNull(refused.getMessage())));
        } catch (org.fuin.porelo.app.TaskSignatureCheck.Impossible impossible) {
            throw new VarlinkException(
                    INTERFACE + ".CheckImpossible",
                    Map.of(
                            "reason",
                            impossible.reason().word(),
                            "detail",
                            Objects.requireNonNull(impossible.getMessage())));
        }
    }

    /** A parameter's bytes, in base64 or base64url, with its padding or without. */
    private static byte[] base64(final Map<String, Object> parameters, final String name) {
        try {
            return java.util.Base64.getUrlDecoder()
                    .decode(text(parameters, name).replace('+', '-').replace('/', '_'));
        } catch (IllegalArgumentException notBase64) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", name));
        }
    }

    /**
     * Signs a planner request as a task: the task is its socket's, never a parameter, and its key
     * and certificate are read from the vault at this call and dropped after it.
     *
     * @param context The machine.
     * @param container The socket's task, by its container name.
     * @param project The socket's project.
     * @param parameters The call's {@code bytes}.
     * @return The reply: the armored signature and the principal it names.
     */
    static Map<String, Object> signForPlanner(
            final PoreloContext context,
            final String container,
            final String project,
            final Map<String, Object> parameters) {
        final byte[] bytes;
        try {
            bytes = java.util.Base64.getDecoder().decode(text(parameters, "bytes"));
        } catch (IllegalArgumentException notBase64) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "bytes"));
        }
        if (!(new org.fuin.porelo.app.TaskIdentities(context).lookup(container, project)
                instanceof org.fuin.porelo.app.TaskIdentities.Found found)) {
            throw new VarlinkException(
                    INTERFACE + ".TaskUncertified",
                    Map.of("reason", "the identity of " + container + " cannot be read"));
        }
        final org.fuin.porelo.app.TaskIdentity identity = found.identity();
        final org.fuin.porelo.app.TaskSecrets secrets =
                new org.fuin.porelo.app.TaskSecrets(context);
        try {
            final org.fuin.porelo.app.PlannerSigner.Signed signed =
                    org.fuin.porelo.app.PlannerSigner.sign(
                            project,
                            identity.task(),
                            bytes,
                            () -> secrets.signing(identity),
                            java.time.Instant.now());
            return Map.of("signature", signed.signature(), "principal", signed.principal());
        } catch (org.fuin.porelo.app.PlannerSigner.Refused refused) {
            throw switch (refused.why()) {
                case NOT_A_REQUEST ->
                        new VarlinkException(
                                "org.varlink.service.InvalidParameter",
                                Map.of("parameter", "bytes"));
                case UNCERTIFIED ->
                        new VarlinkException(
                                INTERFACE + ".TaskUncertified",
                                Map.of("reason", Objects.requireNonNull(refused.getMessage())));
                case ENDED ->
                        new VarlinkException(
                                INTERFACE + ".CertificateEnded",
                                Map.of(
                                        "principal",
                                        org.fuin.porelo.app.PlannerSigner.principal(
                                                project, identity.task()),
                                        "ended",
                                        refused.ended().map(String::valueOf).orElse("")));
            };
        }
    }

    static void done(final PoreloContext context, final Map<String, Object> parameters)
            throws java.io.IOException {
        final String task = text(parameters, "task");
        String invalid = null;
        for (final String parameter : parameters.keySet()) {
            if (!java.util.Set.of("task", "outcome", "why").contains(parameter)) {
                invalid = parameter;
                break;
            }
        }
        final Object outcomeValue = parameters.get("outcome");
        TaskDone.Outcome outcome = TaskDone.Outcome.DONE;
        if (outcomeValue instanceof String value
                && (value.equals("DONE") || value.equals("BLOCKED"))) {
            outcome = TaskDone.Outcome.valueOf(value);
        } else if (outcomeValue != null && invalid == null) {
            invalid = "outcome";
        }
        final Object whyValue = parameters.get("why");
        if (whyValue != null && !(whyValue instanceof String) && invalid == null) invalid = "why";
        try {
            new org.fuin.porelo.app.TaskFinishing(context)
                    .finish(
                            new org.fuin.porelo.app.TaskFinishing.Request(
                                    task,
                                    McpTaskSockets.caller(),
                                    outcome,
                                    whyValue instanceof String why ? why : "",
                                    invalid));
        } catch (org.fuin.porelo.app.TaskFinishing.NotItsOwn ex) {
            throw new VarlinkException(
                    INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
        } catch (org.fuin.porelo.app.TaskFinishing.InvalidParameter ex) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", ex.parameter()));
        }
    }

    /** Keeps a report the socket's own task hands back, within its project's bound. */
    static Map<String, Object> report(
            final PoreloContext context, final Map<String, Object> parameters)
            throws java.io.IOException {
        final String task = text(parameters, "task");
        // For itself alone, as Done: a report under a child's or a sibling's name is words put in
        // its mouth for whoever started it.
        if (!task.equals(McpTaskSockets.caller())
                || !(new org.fuin.porelo.app.TaskIdentities(context).lookup(task, null)
                        instanceof org.fuin.porelo.app.TaskIdentities.Found found)) {
            throw new VarlinkException(
                    INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
        }
        for (final String parameter : new java.util.TreeSet<>(parameters.keySet())) {
            if (!java.util.Set.of("task", "kind", "text").contains(parameter)) {
                throw new VarlinkException(
                        "org.varlink.service.InvalidParameter", Map.of("parameter", parameter));
            }
        }
        if (!(parameters.get("kind") instanceof String kind)
                || !org.fuin.porelo.app.TaskReports.validKind(kind)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "kind"));
        }
        if (!(parameters.get("text") instanceof String said)
                || !org.fuin.porelo.app.TaskReports.validText(said)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "text"));
        }
        final String project = found.identity().project();
        // Read at each call, as the mail rules are: a bound the person lowered holds at once.
        final int most;
        try {
            most =
                    org.fuin.porelo.core.project.ProjectReader.read(
                                    org.fuin.porelo.app.ProjectSource.require(context, project))
                            .limits()
                            .reports();
        } catch (org.fuin.porelo.core.project.ProjectException ex) {
            // Without the reason: it names where the file lies and the machine's other projects.
            throw new VarlinkException(
                    INTERFACE + ".NotAllowed",
                    Map.of(
                            "message",
                            "the file of project '"
                                    + project
                                    + "' cannot be read, so it allows no report"));
        }
        if (most < 1) {
            throw new VarlinkException(
                    INTERFACE + ".NotAllowed",
                    Map.of(
                            "message",
                            "project '"
                                    + project
                                    + "' allows a task no reports: limits.reports is 0, the"
                                    + " default"));
        }
        final String incarnation = found.identity().recordedId();
        // Under the lock a removal takes, and only for the container the check found: a
        // replacement of the name would be counted the report of the task it replaced.
        final Object kept =
                new org.fuin.porelo.app.TaskReservations(context)
                        .locked(
                                () -> {
                                    if (!(new org.fuin.porelo.app.TaskIdentities(context)
                                                            .lookup(task, null)
                                                    instanceof
                                                    org.fuin.porelo.app.TaskIdentities.Found now)
                                            || !now.identity().recordedId().equals(incarnation)
                                            || !org.fuin.porelo.app.TaskReservations.matches(
                                                    context.paths(), now.identity())) {
                                        return Boolean.FALSE;
                                    }
                                    try {
                                        // Counted by the container the lookup found, never by
                                        // the work record, which a removal may have moved away.
                                        return new org.fuin.porelo.app.TaskReports(context.paths())
                                                .report(
                                                        task,
                                                        now.identity().recordedId(),
                                                        new org.fuin.porelo.app.TaskWorkRecords(
                                                                        context)
                                                                .startedAt(task),
                                                        kind,
                                                        said,
                                                        most);
                                    } catch (org.fuin.porelo.app.TaskReports.BoundReached ex) {
                                        return ex;
                                    } catch (IllegalArgumentException noContainer) {
                                        // No container id to count by: refused, never counted.
                                        return Boolean.FALSE;
                                    }
                                });
        if (kept instanceof org.fuin.porelo.app.TaskReports.Report report) {
            return Map.of("seq", report.seq());
        }
        if (kept instanceof org.fuin.porelo.app.TaskReports.BoundReached ex) {
            throw new VarlinkException(
                    INTERFACE + ".NotAllowed",
                    Map.of(
                            "message",
                            "this task has reported "
                                    + ex.most()
                                    + " times, the most limits.reports of project '"
                                    + project
                                    + "' allows"));
        }
        // Removed, or its name started again, since the check: the socket's task is gone.
        throw new VarlinkException(INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
    }

    /**
     * Answers a task's reports after a number, a removed task's too; the person's alone, never a
     * task socket's.
     */
    static Map<String, Object> reports(
            final PoreloContext context, final Map<String, Object> parameters)
            throws java.io.IOException {
        for (final String parameter : new java.util.TreeSet<>(parameters.keySet())) {
            if (!java.util.Set.of("task", "after").contains(parameter)) {
                throw new VarlinkException(
                        "org.varlink.service.InvalidParameter", Map.of("parameter", parameter));
            }
        }
        if (!(parameters.get("task") instanceof String task)
                || !org.fuin.porelo.app.TaskResult.named(task)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "task"));
        }
        final long after =
                parameters.get("after") == null
                        ? 0
                        : org.fuin.porelo.wire.varlink.VarlinkNumbers.longParameter(
                                parameters, "after");
        if (after < 0) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "after"));
        }
        return new org.fuin.porelo.app.TaskReports(context.paths()).page(task, after).asMap();
    }

    /**
     * Keeps a picture the socket's own task shows its person: a copy of a file in its workspace,
     * taken as the agent's user through no link, kept only when its bytes are a picture Porelo
     * keeps and within its project's bounds.
     */
    static Map<String, Object> show(
            final PoreloContext context, final Map<String, Object> parameters)
            throws java.io.IOException {
        final String task = text(parameters, "task");
        // For itself alone, as Report: a picture under another's name is put before its person.
        if (!task.equals(McpTaskSockets.caller())
                || !(new org.fuin.porelo.app.TaskIdentities(context).lookup(task, null)
                        instanceof org.fuin.porelo.app.TaskIdentities.Found found)) {
            throw new VarlinkException(
                    INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
        }
        for (final String parameter : new java.util.TreeSet<>(parameters.keySet())) {
            if (!java.util.Set.of("task", "path").contains(parameter)) {
                throw new VarlinkException(
                        "org.varlink.service.InvalidParameter", Map.of("parameter", parameter));
            }
        }
        if (!(parameters.get("path") instanceof String given)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "path"));
        }
        final org.fuin.porelo.app.ShownPicture.WorkspacePath place =
                org.fuin.porelo.app.ShownPicture.workspacePath(given);
        final String path = place.path();
        final String name = org.fuin.porelo.app.ShownPicture.displayName(given);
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
                    org.fuin.porelo.core.project.ProjectReader.read(
                                    org.fuin.porelo.app.ProjectSource.require(context, project))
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
        final org.fuin.porelo.app.ShownPicture.Read seen =
                org.fuin.porelo.app.ShownPicture.read(taken);
        final byte[] bytes;
        final org.fuin.porelo.app.ShownPicture.Read read;
        if ("svg".equals(seen.kind())) {
            // Only the SVG written anew from the allowlist is kept, numbered and handed on.
            final org.fuin.porelo.app.ShownSvg.Outcome outcome =
                    org.fuin.porelo.app.ShownSvg.clean(taken, limits.shownBytes());
            if (outcome instanceof org.fuin.porelo.app.ShownSvg.TooLarge) {
                throw new VarlinkException(
                        INTERFACE + ".PictureTooLarge", Map.of("limit", limits.shownBytes()));
            }
            if (!(outcome instanceof org.fuin.porelo.app.ShownSvg.Cleaned cleaned)) {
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
        final org.fuin.porelo.app.TaskShown.Checked picture;
        try {
            picture = org.fuin.porelo.app.TaskShown.check(read, bytes);
        } catch (IllegalArgumentException notKept) {
            throw new VarlinkException(INTERFACE + ".NotAPicture", Map.of("kind", read.kind()));
        }
        final String incarnation = found.identity().recordedId();
        // Under the lock a removal takes, and only for the container the check found.
        final Object kept =
                new org.fuin.porelo.app.TaskReservations(context)
                        .locked(
                                () -> {
                                    if (!(new org.fuin.porelo.app.TaskIdentities(context)
                                                            .lookup(task, null)
                                                    instanceof
                                                    org.fuin.porelo.app.TaskIdentities.Found now)
                                            || !now.identity().recordedId().equals(incarnation)
                                            || !org.fuin.porelo.app.TaskReservations.matches(
                                                    context.paths(), now.identity())) {
                                        return Boolean.FALSE;
                                    }
                                    try {
                                        return new org.fuin.porelo.app.TaskShown(context.paths())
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
        if (kept instanceof org.fuin.porelo.app.TaskShown.Draft draft) {
            return Map.of("number", draft.number());
        }
        // Removed, or its name started again, since the check: the socket's task is gone.
        throw new VarlinkException(INTERFACE + ".NotItsOwn", Map.of("task", task, "parent", ""));
    }

    /** Reads the file out of the task's container, at most one byte past the bound. */
    private static byte[] taken(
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
            final int exit;
            try {
                exit = context.podman().readFile(task, path, bound + 1, copy);
            } catch (org.fuin.porelo.runtime.ContainerException ex) {
                throw new java.io.IOException("the file could not be read in the task", ex);
            }
            switch (exit) {
                case 0 -> {}
                case org.fuin.porelo.runtime.Podman.READ_MISSING ->
                        throw new VarlinkException(
                                INTERFACE + ".FileNameRefused",
                                Map.of("name", name, "reason", "there is no such file"));
                case org.fuin.porelo.runtime.Podman.READ_LINKED ->
                        throw new VarlinkException(
                                INTERFACE + ".FileNameRefused",
                                Map.of("name", name, "reason", "a link is on its way"));
                case org.fuin.porelo.runtime.Podman.READ_NOT_A_FILE ->
                        throw new VarlinkException(
                                INTERFACE + ".FileNameRefused",
                                Map.of("name", name, "reason", "it is not a regular file"));
                default ->
                        throw new java.io.IOException(
                                "the file could not be read in the task (exit " + exit + ")");
            }
            if (java.nio.file.Files.size(copy) > bound) {
                throw new VarlinkException(INTERFACE + ".PictureTooLarge", Map.of("limit", bound));
            }
            return java.nio.file.Files.readAllBytes(copy);
        } finally {
            java.nio.file.Files.deleteIfExists(copy);
        }
    }

    /** A task named as a caller of Shown or ShownContent names it, a removed one's too. */
    private static String shownTask(
            final Map<String, Object> parameters, final java.util.Set<String> known) {
        for (final String parameter : new java.util.TreeSet<>(parameters.keySet())) {
            if (!known.contains(parameter)) {
                throw new VarlinkException(
                        "org.varlink.service.InvalidParameter", Map.of("parameter", parameter));
            }
        }
        if (!(parameters.get("task") instanceof String task)
                || !org.fuin.porelo.app.TaskResult.named(task)) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "task"));
        }
        return task;
    }

    /** How often a watch of a task's pictures looks for a change. */
    private static final java.time.Duration SHOWN_POLL = java.time.Duration.ofMillis(500);

    /**
     * Sends a task's kept pictures, then, streaming, each change: a new one, or one pushed out
     * again with dropped. The person's alone, never a task socket's.
     */
    static void shown(
            final PoreloContext context,
            final Map<String, Object> parameters,
            final VarlinkServer.Replies replies)
            throws java.io.IOException {
        final String task = shownTask(parameters, java.util.Set.of("task"));
        // One read for the first answer, and each change after it once, across a compaction too.
        final org.fuin.porelo.app.TaskShown.Watch watch =
                new org.fuin.porelo.app.TaskShown(context.paths()).watch(task);
        final List<Map<String, Object>> first =
                watch.first().stream().map(org.fuin.porelo.app.TaskShown.Draft::asMap).toList();
        if (!replies.streaming()) {
            replies.last(Map.of("drafts", first));
            return;
        }
        replies.more(Map.of("drafts", first));
        while (replies.open()) {
            try {
                Thread.sleep(SHOWN_POLL);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
            for (final org.fuin.porelo.app.TaskShown.Draft change : watch.next()) {
                replies.more(Map.of("drafts", List.of(change.asMap())));
            }
        }
    }

    /** Answers a part of one kept picture's bytes; the person's alone, never a task socket's. */
    static Map<String, Object> shownContent(
            final PoreloContext context, final Map<String, Object> parameters)
            throws java.io.IOException {
        final String task = shownTask(parameters, java.util.Set.of("task", "number", "offset"));
        final long number =
                org.fuin.porelo.wire.varlink.VarlinkNumbers.longParameter(parameters, "number");
        final long offset =
                parameters.get("offset") == null
                        ? 0
                        : org.fuin.porelo.wire.varlink.VarlinkNumbers.longParameter(
                                parameters, "offset");
        if (offset < 0) {
            throw new VarlinkException(
                    "org.varlink.service.InvalidParameter", Map.of("parameter", "offset"));
        }
        final org.fuin.porelo.app.TaskShown.Part part =
                new org.fuin.porelo.app.TaskShown(context.paths()).content(task, number, offset);
        if (part == null) {
            throw new VarlinkException(
                    INTERFACE + ".NoSuchDraft", Map.of("task", task, "number", number));
        }
        return Map.of(
                "data", java.util.Base64.getEncoder().encodeToString(part.data()),
                "more", part.more());
    }

    /** Answers the file a task handed back, or why there is none; from the host's files alone. */
    static Map<String, Object> result(final PoreloContext context, final String task) {
        // A task's name and nothing else: one with a directory part would read beside the results.
        if (!org.fuin.porelo.app.TaskResult.named(task)) {
            throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
        }
        final org.fuin.porelo.app.TaskResult.Answer answer =
                new org.fuin.porelo.app.TaskResult(context.paths()).answer(task);
        if (answer != null) {
            return answer.asMap();
        }
        if (new org.fuin.porelo.app.TaskIdentities(context).lookup(task, null)
                instanceof org.fuin.porelo.app.TaskIdentities.Found) {
            throw new VarlinkException(INTERFACE + ".NoResultNamed", Map.of("task", task));
        }
        throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
    }

    static org.fuin.porelo.app.FirstStart firstStart(final PoreloContext context) {
        return new org.fuin.porelo.app.FirstStart(
                context, org.fuin.porelo.app.EcosystemDetector.INSTALLED);
    }

    /** A daemon has a directory of its own: a relative path would name something else. */
    static Path checkout(final Map<String, Object> parameters)
            throws org.fuin.porelo.app.FirstStart.Refused {
        final Path checkout;
        try {
            checkout = Path.of(text(parameters, "checkout"));
        } catch (java.nio.file.InvalidPathException ex) {
            throw new org.fuin.porelo.app.FirstStart.Refused(
                    org.fuin.porelo.app.FirstStart.Reason.NOT_A_CHECKOUT,
                    "a checkout is named by a path this machine can hold");
        }
        if (!checkout.isAbsolute()) {
            throw new org.fuin.porelo.app.FirstStart.Refused(
                    org.fuin.porelo.app.FirstStart.Reason.NOT_A_CHECKOUT,
                    "a checkout is named by its absolute path");
        }
        return checkout;
    }

    static VarlinkException firstStartRefused(
            final org.fuin.porelo.app.FirstStart.Refused refused) {
        return new VarlinkException(
                INTERFACE + ".FirstStartRefused",
                Map.of("reason", refused.reason().name(), "detail", refused.detail()));
    }

    /** Maps the common start gate to the daemon's typed refusals. */
    static void containerNameRefused(
            org.fuin.porelo.app.TaskReservations.@Nullable ContainerNameTaken taken) {
        if (taken == null) return;
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("container", taken.container);
        fields.put("project", taken.project);
        fields.put("task", taken.task);
        if (taken.ownerProject != null) fields.put("ownerProject", taken.ownerProject);
        if (taken.ownerTask != null) fields.put("ownerTask", taken.ownerTask);
        throw new VarlinkException(INTERFACE + ".ContainerNameTaken", fields);
    }

    static void credentialRefused(TaskLaunch.@Nullable CredentialRefusal refused) {
        if (refused == null) {
            return;
        }
        if (refused.locked()) {
            throw new VarlinkException(INTERFACE + ".VaultLocked", Map.of());
        }
        final Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("agent", refused.agent());
        if (refused.running() != null) {
            fields.put("running", refused.running());
        }
        throw new VarlinkException(INTERFACE + ".SignInNeeded", fields);
    }

    /** Maps the wire's preflight choices onto the same start validation the CLI uses. */
    static org.fuin.porelo.app.StartCheck.Result canStart(
            PoreloContext context,
            Map<String, Object> parameters,
            java.nio.file.@org.jspecify.annotations.Nullable Path projectFile) {
        return org.fuin.porelo.app.StartCheck.check(
                context,
                projectFile,
                empty(parameters, "task"),
                empty(parameters, "agent"),
                empty(parameters, "provider"),
                empty(parameters, "credentialType"),
                empty(parameters, "repository"),
                !flag(parameters, "noGate"),
                credentials(parameters),
                values(parameters),
                empty(parameters, "branch"),
                PoreloDaemon.shortName(parameters),
                flag(parameters, "allRepositories"),
                // Start's own, and refused by the same rule before anything else.
                PoreloDaemon.work(parameters),
                flag(parameters, "readOnly"),
                PoreloDaemon.givenFiles(parameters),
                PoreloDaemon.effort(parameters),
                empty(parameters, "from"),
                // As Start reads it: a leading dash is InvalidParameter here too.
                upstream(parameters));
    }

    /** The upstream a CanStart names, read as Start reads it, or {@code null} for none. */
    private static @Nullable String upstream(final Map<String, Object> parameters) {
        final String upstream = PoreloDaemon.address(parameters, "upstream");
        return upstream.isEmpty() ? null : upstream;
    }

    /**
     * Ends a task's run once the task is stopped or gone; its held items stay for the owner.
     *
     * @param reviews The daemon's review parts.
     * @param container The task's container.
     * @param result What the stop or removal answered.
     */
    static void ended(
            final ReviewParts reviews, final String container, final TaskControl.Stopped result) {
        if (result.outcome() == TaskControl.Outcome.STOPPED
                || result.outcome() == TaskControl.Outcome.NOTHING_TO_STOP) {
            reviews.end(container);
        }
    }

    /**
     * Refuses the parts and place a CanStart names as Start would refuse them: Porelo's own start
     * rules and the account to write as too, with a place named or without one.
     *
     * @param context The machine.
     * @param parameters The call's parameters.
     * @param projectFile Its project's file.
     */
    static void canStartAt(
            final PoreloContext context,
            final Map<String, Object> parameters,
            final java.nio.file.Path projectFile) {
        // Named and placed as Start names and places it, so its own push is the same here and
        // there.
        RunPlaces.taken(
                context,
                parameters,
                projectFile,
                PoreloDaemon.taskName(parameters, PoreloDaemon.unnamed(parameters, context)),
                PoreloDaemon.repositoryKey(projectFile, parameters));
    }

    /**
     * Registers this area's methods.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     * @param signIns The daemon's one sign-in registry.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     */
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.AgentSignInRuns signIns,
            ReadingSweep sweep) {
        register(
                server,
                context,
                inventory,
                control,
                signIns,
                sweep,
                ReviewParts.of(context, new org.fuin.porelo.app.HeldRuns()));
    }

    /**
     * Registers this area's methods, a start at a pull request and a task's end going through the
     * daemon's one run record.
     *
     * @param server Where.
     * @param context The machine.
     * @param inventory The daemon's one task inventory.
     * @param control The daemon's one task control.
     * @param signIns The daemon's one sign-in registry.
     * @param sweep What releases this server's kept readings once their keep time has passed.
     * @param reviews The daemon's one set of the review's parts.
     */
    @SuppressWarnings("unused")
    static void register(
            VarlinkServer server,
            PoreloContext context,
            TaskInventory inventory,
            TaskControl control,
            org.fuin.porelo.app.AgentSignInRuns signIns,
            ReadingSweep sweep,
            ReviewParts reviews) {
        // The same question 'porelo task list' asks, answered by the same code. A second
        // implementation is how the two come to disagree about what is running.
        server.method(
                "Usage",
                (parameters, replies) -> {
                    final String task = text(parameters, "task");
                    if (!org.fuin.porelo.app.TaskUsage.validTask(task))
                        throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
                    replies.last(
                            Map.of(
                                    "usage",
                                    new org.fuin.porelo.app.TaskUsage(context).read(task).asMap()));
                });

        // The same answer as 'porelo task records', from the same code; never the files. A run of
        // pages reads the record files once.
        final RecordReadings recordReadings =
                new RecordReadings(
                        java.time.Instant::now,
                        (project, since) ->
                                new org.fuin.porelo.app.TaskWorkRecords(context)
                                        .since(project, since),
                        task ->
                                java.nio.file.Files.exists(
                                        context.paths().tasks().workRecord(task),
                                        java.nio.file.LinkOption.NOFOLLOW_LINKS));
        sweep.add(recordReadings::release);
        server.method(
                "Records",
                (parameters, replies) -> {
                    final String project = text(parameters, "project");
                    final java.time.Instant since =
                            org.fuin.porelo.app.TaskWorkRecords.parseSince(
                                    text(parameters, "since"));
                    if (project.isEmpty() || since == null) {
                        throw new VarlinkException(
                                "org.varlink.service.InvalidParameter",
                                Map.of("parameter", project.isEmpty() ? "project" : "since"));
                    }
                    final RecordPages.From from = RecordPages.from(parameters);
                    try {
                        replies.last(
                                recordReadings.page(
                                        project,
                                        since,
                                        from,
                                        org.fuin.porelo.wire.varlink.VarlinkConnection
                                                .MAX_MESSAGE));
                    } catch (java.io.IOException ex) {
                        throw new org.fuin.porelo.wire.varlink.VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of(
                                        "message",
                                        FileFailure.said(
                                                "the records of project "
                                                        + project
                                                        + " cannot be read",
                                                ex)));
                    }
                });

        // The rest of a record too large alone for one reply, for the record as it was answered.
        server.method(
                "RecordCalls",
                (parameters, replies) -> {
                    final String project = text(parameters, "project");
                    if (project.isEmpty()) {
                        throw new VarlinkException(
                                "org.varlink.service.InvalidParameter",
                                Map.of("parameter", "project"));
                    }
                    final String task = text(parameters, "task");
                    final long from =
                            org.fuin.porelo.wire.varlink.VarlinkNumbers.longParameter(
                                    parameters, "from");
                    final Map<String, Object> record;
                    try {
                        record =
                                new org.fuin.porelo.app.TaskWorkRecords(context)
                                        .record(project, task, text(parameters, "startedAt"))
                                        .orElseThrow(() -> RecordPages.changed(task));
                    } catch (java.io.IOException ex) {
                        throw new org.fuin.porelo.wire.varlink.VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of(
                                        "message",
                                        FileFailure.said(
                                                "the record of task " + task + " cannot be read",
                                                ex)));
                    }
                    replies.last(
                            RecordPages.calls(
                                    record,
                                    task,
                                    parameters.get("updatedAt") instanceof String updatedAt
                                            ? updatedAt
                                            : null,
                                    from,
                                    org.fuin.porelo.wire.varlink.VarlinkConnection.MAX_MESSAGE));
                });

        server.method(
                "List",
                (parameters, replies) -> {
                    replies.last(list(inventory));
                });

        server.method(
                "Done",
                (parameters, replies) -> {
                    done(context, parameters);
                    replies.last(Map.of());
                });

        server.method(
                "Report",
                (parameters, replies) -> {
                    try {
                        replies.last(report(context, parameters));
                    } catch (java.io.IOException ex) {
                        // Answered, so the task knows its report was not kept.
                        throw new VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of(
                                        "message",
                                        FileFailure.said(
                                                "the report of task "
                                                        + parameters.get("task")
                                                        + " cannot be kept",
                                                ex)));
                    }
                });

        server.method(
                "Show",
                (parameters, replies) -> {
                    try {
                        replies.last(show(context, parameters));
                    } catch (java.io.IOException ex) {
                        // Answered, so the task knows its picture was not kept.
                        throw new VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of(
                                        "message",
                                        FileFailure.said(
                                                "the picture of task "
                                                        + parameters.get("task")
                                                        + " cannot be kept",
                                                ex)));
                    }
                });

        server.method(
                "Shown",
                (parameters, replies) -> {
                    try {
                        shown(context, parameters, replies);
                    } catch (java.io.IOException ex) {
                        throw new VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of(
                                        "message",
                                        FileFailure.said(
                                                "the pictures of task "
                                                        + parameters.get("task")
                                                        + " cannot be read",
                                                ex)));
                    }
                });

        server.method(
                "ShownContent",
                (parameters, replies) -> {
                    try {
                        replies.last(shownContent(context, parameters));
                    } catch (java.io.IOException ex) {
                        throw new VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of(
                                        "message",
                                        FileFailure.said(
                                                "the picture of task "
                                                        + parameters.get("task")
                                                        + " cannot be read",
                                                ex)));
                    }
                });

        server.method(
                "VerifySignature",
                (parameters, replies) -> replies.last(verifySignature(context, parameters)));

        server.method(
                "Reports",
                (parameters, replies) -> {
                    try {
                        replies.last(reports(context, parameters));
                    } catch (java.io.IOException ex) {
                        throw new VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of(
                                        "message",
                                        FileFailure.said(
                                                "the reports of task "
                                                        + parameters.get("task")
                                                        + " cannot be read",
                                                ex)));
                    }
                });

        server.method(
                "Result",
                (parameters, replies) -> {
                    replies.last(result(context, text(parameters, "task")));
                });

        server.method(
                "RefreshTask",
                (parameters, replies) -> {
                    final org.fuin.porelo.app.TaskRefresh.Result result =
                            new org.fuin.porelo.app.TaskRefresh(context)
                                    .refresh(text(parameters, "task"));
                    if (result.outcome() == org.fuin.porelo.app.TaskRefresh.Outcome.NO_SUCH_TASK) {
                        throw new VarlinkException(
                                INTERFACE + ".NoSuchTask",
                                Map.of("task", text(parameters, "task")));
                    }
                    replies.last(result.asMap());
                });

        server.method(
                "Stop",
                (parameters, replies) -> {
                    // Stops and keeps. What used to be Stop(purge:) is Remove, because one verb
                    // that destroys depending on a flag is one people press without reading.
                    final TaskControl.Stopped result = control.stop(text(parameters, "task"));
                    ended(reviews, text(parameters, "task"), result);
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("outcome", result.outcome().name());
                    answer.put("helpers", result.helpers());
                    answer.put("surviving", result.surviving());
                    answer.put("detail", result.detail() == null ? "" : result.detail());
                    replies.last(answer);
                });

        server.method(
                "Remove",
                (parameters, replies) -> {
                    final TaskControl.Stopped result =
                            control.remove(
                                    text(parameters, "task"),
                                    flag(parameters, "rescue"),
                                    flag(parameters, "force"));
                    ended(reviews, text(parameters, "task"), result);
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("outcome", result.outcome().name());
                    answer.put("work", result.work() == null ? "" : result.work());
                    answer.put(
                            "rescuedRef", result.rescuedRef() == null ? "" : result.rescuedRef());
                    answer.put("removed", result.removed());
                    answer.put("detail", result.detail() == null ? "" : result.detail());
                    answer.put("discarded", result.discarded());
                    replies.last(answer);
                });

        server.method(
                "Label",
                (parameters, replies) -> {
                    // Through TaskControl, which is what the CLI drives too. A caption written by
                    // one surface and invisible to the other would be worse than none.
                    final String caption = text(parameters, "label");
                    final TaskControl.Labelled outcome =
                            control.label(text(parameters, "task"), caption);
                    replies.last(
                            Map.of(
                                    "outcome",
                                    outcome.name(),
                                    "label",
                                    outcome == TaskControl.Labelled.LABELLED
                                            ? caption.strip()
                                            : ""));
                });

        server.method(
                "Panic",
                (parameters, replies) -> {
                    // The same operation the CLI runs, not a faster one. Somebody reaches for this
                    // when they do not know what is wrong, which is the worst moment for two
                    // implementations of "stop everything" to differ - and it is why shelling out
                    // to 'porelo panic' was never an acceptable answer for an interface.
                    //
                    // It stops and never removes: every workspace, log and unpushed commit
                    // survives, and Start brings a task back with the work it had.
                    final TaskPanic.Result result =
                            new TaskPanic(context).panic(flag(parameters, "dryRun"), "daemon");
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put(
                            "tasks",
                            result.tasks().stream().map(TaskPanic.Stopped::asMap).toList());
                    answer.put("surviving", result.surviving());
                    answer.put("previewed", result.previewed());
                    answer.put("journalled", result.journalled());
                    replies.last(answer);
                });

        server.method(
                "Lock",
                (parameters, replies) -> {
                    VaultMethods.requireRequestedVault(context, parameters);
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    final boolean keyring = org.fuin.porelo.vault.KernelKeyring.available();
                    answer.put("keyring", keyring);
                    final org.fuin.porelo.vault.KernelKeyring.Forgotten forgotten =
                            new org.fuin.porelo.app.VaultForgetting(context).forget();
                    if (forgotten == org.fuin.porelo.vault.KernelKeyring.Forgotten.UNKNOWN) {
                        throw new VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of(
                                        "message",
                                        "The keyring did not answer; treat the vault as still unlocked and retry"));
                    }
                    // Only a clearing counts as one. A keyring that could not answer must not read
                    // as "there was nothing", which is what a boolean made of it.
                    answer.put(
                            "wasCached",
                            forgotten == org.fuin.porelo.vault.KernelKeyring.Forgotten.CLEARED);
                    // Locking does not reach a running task: its proxy read the credential when it
                    // started and holds it in its own memory. Stopping the task is what ends that,
                    // and an interface that said "locked" without saying this would be claiming
                    // more than happened.
                    answer.put(
                            "holding",
                            context.podman().poreloTasks().stream()
                                    .filter(org.fuin.porelo.runtime.ContainerSummary::running)
                                    .count());
                    replies.last(answer);
                });

        server.method(
                "Watch",
                (parameters, replies) -> {
                    if (!replies.streaming()) {
                        // Asked without 'more', which is a client wanting the state once. Answering
                        // with the list rather than an error means one method serves both, and a
                        // client that cannot stream is not locked out of the data.
                        final List<TaskInventory.Task> found = inventory.tasks();
                        replies.last(
                                Map.of(
                                        "tasks",
                                        inventory.rows(found, TaskMethods::logged),
                                        "unrecognized",
                                        inventory.unrecognized(found)));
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
                                inventory.rows(tasks, unreadable::add);
                        final List<String> settled =
                                new java.util.ArrayList<>(
                                        rows.stream().map(PoreloDaemon::withoutAge).toList());
                        settled.addAll(unrecognized);
                        if (!settled.equals(previous)) {
                            replies.more(Map.of("tasks", rows, "unrecognized", unrecognized));
                            unreadable.forEach(TaskMethods::logged);
                            previous = settled;
                        }
                        sleep(PoreloDaemon.watchInterval(context.limits()));
                    }
                });

        server.method(
                "Prepare",
                (parameters, replies) -> {
                    final java.io.StringWriter collected = new java.io.StringWriter();
                    // Streamed as it happens, for the same reason Start is: a build takes minutes.
                    final PrintWriter sink =
                            replies.streaming()
                                    ? new PrintWriter(new StreamingWriter(replies), true)
                                    : new PrintWriter(collected, true);

                    final String asked = text(parameters, "rebuild");
                    final org.fuin.porelo.runtime.Podman.Rebuild rebuild;
                    try {
                        rebuild =
                                asked.isEmpty()
                                        ? org.fuin.porelo.runtime.Podman.Rebuild.CACHED
                                        : org.fuin.porelo.runtime.Podman.Rebuild.valueOf(asked);
                    } catch (IllegalArgumentException ex) {
                        // Refused rather than defaulted: silently doing the cheapest thing when
                        // somebody asked for the most expensive is the failure this whole feature
                        // exists to avoid.
                        throw new VarlinkException(
                                INTERFACE + ".UnknownRebuild", Map.of("rebuild", asked));
                    }

                    final String given = text(parameters, "project");
                    final String project = preparedName(context, given);
                    if (project == null) {
                        replies.last(
                                prepareRefused(
                                        org.fuin.porelo.app.Preparation.Outcome.NO_SUCH_PROJECT,
                                        rebuild,
                                        "this machine reports no project at " + given));
                        return;
                    }
                    // As a start does: read anew, and nothing built on what the last start placed.
                    final Path file;
                    try {
                        org.fuin.porelo.app.ProjectTaking.take(context, project);
                        file = org.fuin.porelo.app.ProjectSource.require(context, project);
                    } catch (final org.fuin.porelo.app.ProjectTaking.Refused ex) {
                        replies.last(
                                prepareRefused(
                                        org.fuin.porelo.app.Preparation.Outcome.FAILED,
                                        rebuild,
                                        ex.reason() + ": " + ex.getMessage()));
                        return;
                    } catch (final org.fuin.porelo.core.project.ProjectException ex) {
                        replies.last(
                                prepareRefused(
                                        org.fuin.porelo.app.Preparation.Outcome.NO_SUCH_PROJECT,
                                        rebuild,
                                        String.valueOf(ex.getMessage())));
                        return;
                    }
                    final org.fuin.porelo.app.Preparation.Result result =
                            org.fuin.porelo.app.Preparation.prepare(
                                    context,
                                    file,
                                    absent(parameters, "agent"),
                                    rebuild,
                                    flag(parameters, "dryRun"),
                                    sink);
                    sink.flush();
                    replies.last(
                            Map.of(
                                    "outcome",
                                    result.outcome().name(),
                                    "image",
                                    result.image(),
                                    "rebuild",
                                    result.rebuild().name(),
                                    "output",
                                    replies.streaming()
                                            ? List.of()
                                            : collected.toString().lines().toList(),
                                    "detail",
                                    result.detail()));
                });

        server.method(
                "Logs",
                (parameters, replies) -> {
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
                });

        server.method(
                "LogArchive",
                (parameters, replies) -> {
                    final String task = text(parameters, "task");
                    if (!ContainerName.isTask(task)) {
                        throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
                    }
                    final org.fuin.porelo.app.TaskLogArchiving.Result result;
                    try {
                        result =
                                new org.fuin.porelo.app.TaskLogArchiving(context)
                                        .archive(
                                                new org.fuin.porelo.app.TaskLogArchiving.Request(
                                                        task,
                                                        null,
                                                        flag(parameters, "withAgentOutput")));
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
                });

        server.method(
                "WorkHeld",
                (parameters, replies) -> {
                    final String task = text(parameters, "task");
                    if (!ContainerName.isTask(task)) {
                        // The same refusal as everywhere else that takes a container name: a name
                        // Porelo did not create belongs to somebody else, and this one runs git
                        // inside it.
                        throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
                    }
                    final boolean up =
                            context.podman().poreloTasks().stream()
                                    .anyMatch(each -> each.name().equals(task) && each.running());
                    final org.fuin.porelo.app.UnhandedWork.Held held =
                            up
                                    ? new org.fuin.porelo.app.TaskControl(context).heldBy(task)
                                    : org.fuin.porelo.app.UnhandedWork.read(
                                            context.paths().tasks().containerState(task));
                    final Map<String, Object> answer = new java.util.LinkedHashMap<>();
                    answer.put("readable", Boolean.valueOf(held.readable()));
                    answer.put("changedFiles", Integer.valueOf(held.changedFiles()));
                    answer.put("unpushedCommits", Integer.valueOf(held.unpushedCommits()));
                    if (held.asOf() != null) {
                        answer.put("asOf", held.asOf());
                    }
                    replies.last(answer);
                });

        server.method(
                "ScreenBefore",
                (parameters, replies) -> {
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
                });

        server.method(
                "LogBefore",
                (parameters, replies) -> {
                    // A page back from a position Tail or this gave out, for a client scrolling up
                    // past what Tail sent: read back in blocks, never the whole log.
                    final String task = text(parameters, "task");
                    final String name = text(parameters, "log");
                    final int lines = LogPages.lines(parameters);
                    final long before = LogPages.before(parameters);
                    final String of = LogPages.of(parameters);
                    final Path log = logOf(context, task, name);
                    if (log == null) {
                        throw new VarlinkException(
                                INTERFACE + ".NoSuchLog", Map.of("task", task, "log", name));
                    }
                    try (Formatting formatted = Formatting.of(context, parameters, log)) {
                        replies.last(
                                logBefore(
                                        log, of, before, lines, formatted.function(), task, name));
                    }
                });

        server.method(
                "Tail",
                (parameters, replies) -> {
                    final Path log =
                            logOf(context, text(parameters, "task"), text(parameters, "log"));
                    if (log == null) {
                        throw new VarlinkException(
                                INTERFACE + ".NoSuchLog",
                                Map.of(
                                        "task",
                                        text(parameters, "task"),
                                        "log",
                                        text(parameters, "log")));
                    }
                    // From its last lines when a client asks: from the first line, a log of 53 MB
                    // crossed the socket before an interface could show any of it. Every reply says
                    // where its first line starts, for reading back.
                    long position =
                            lastLines(parameters) instanceof Integer last
                                    ? startOfLast(log, last)
                                    : 0;
                    // Through the task's own agent when a client asks: its formatter reads one line
                    // at a time, so a console showing a log's end gets that end formatted, never
                    // the whole file.
                    try (Formatting formatted = Formatting.of(context, parameters, log)) {
                        final java.util.function.Function<List<String>, List<@Nullable String>>
                                formatting = formatted.function();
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
                });

        server.method(
                "HandIn",
                (parameters, replies) -> {
                    // A file for a running task, in parts: a reply is one message, so a large file
                    // is several calls, and a client on another machine carries bytes, never a
                    // path. It reaches the task only whole.
                    final String task = runningTask(context, text(parameters, "task"));
                    final byte[] part;
                    try {
                        part = java.util.Base64.getDecoder().decode(text(parameters, "part"));
                    } catch (IllegalArgumentException ex) {
                        throw new VarlinkException(
                                "org.varlink.service.InvalidParameter",
                                Map.of("parameter", "part"));
                    }
                    try {
                        final org.fuin.porelo.app.HandIns.Progress progress =
                                org.fuin.porelo.app.HandIns.of(context)
                                        .part(
                                                task,
                                                text(parameters, "name"),
                                                number(parameters, "bytes"),
                                                text(parameters, "sha256"),
                                                number(parameters, "offset"),
                                                part,
                                                account());
                        final Map<String, Object> reply = new java.util.LinkedHashMap<>();
                        reply.put("received", progress.received());
                        if (progress.file() != null) {
                            reply.put("file", progress.file().asMap());
                        }
                        replies.last(reply);
                        if (progress.file() != null) {
                            // Its agent, when it waits at its prompt; otherwise the next message
                            // pass tells it.
                            new org.fuin.porelo.app.AgentWake(context).announceFiles(task);
                        }
                    } catch (org.fuin.porelo.app.HandIns.Refused refused) {
                        throw new VarlinkException(
                                INTERFACE + "." + refused.error(), refused.parameters());
                    } catch (java.io.IOException ex) {
                        throw new VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of(
                                        "message",
                                        FileFailure.said(
                                                "the file cannot be handed into task "
                                                        + ContainerName.unprefixed(task),
                                                ex)));
                    }
                });

        server.method(
                "TakeBack",
                (parameters, replies) -> {
                    final String task = runningTask(context, text(parameters, "task"));
                    try {
                        replies.last(
                                Map.of(
                                        "file",
                                        org.fuin.porelo.app.HandIns.of(context)
                                                .takeBack(task, text(parameters, "name"), account())
                                                .asMap()));
                    } catch (org.fuin.porelo.app.HandIns.Refused refused) {
                        throw new VarlinkException(
                                INTERFACE + "." + refused.error(), refused.parameters());
                    } catch (java.io.IOException ex) {
                        throw new VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of(
                                        "message",
                                        FileFailure.said(
                                                "the file cannot be taken back from task "
                                                        + ContainerName.unprefixed(task),
                                                ex)));
                    }
                });

        server.method(
                "HandIns",
                (parameters, replies) -> {
                    // Answered for a task that is gone too: the record outlives it, which is what
                    // it is for.
                    final String task = text(parameters, "task");
                    if (!ContainerName.isTask(task)) {
                        throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
                    }
                    try {
                        replies.last(
                                Map.of(
                                        "record",
                                        org.fuin.porelo.app.HandIns.of(context)
                                                .record(task)
                                                .stream()
                                                .map(org.fuin.porelo.app.HandIns.Entry::asMap)
                                                .toList()));
                    } catch (java.io.IOException ex) {
                        throw new VarlinkException(
                                INTERFACE + ".Failed",
                                Map.of(
                                        "message",
                                        FileFailure.said(
                                                "the hand-ins of task "
                                                        + ContainerName.unprefixed(task)
                                                        + " cannot be read",
                                                ex)));
                    }
                });

        server.method(
                "Screen",
                (parameters, replies) -> {
                    // A tile's console for work in a terminal, which has no log to follow: what its
                    // session shows, read by tmux in the task without attaching. A snapshot; a
                    // client asks again.
                    final String task = text(parameters, "task");
                    if (!ContainerName.isTask(task)
                            || context.podman().poreloTasks().stream()
                                    .noneMatch(each -> each.name().equals(task))) {
                        throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
                    }
                    final org.fuin.porelo.runtime.Podman.Screen screen =
                            context.podman()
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
                });

        server.method(
                "ImageSettings",
                (parameters, replies) -> {
                    final String task = text(parameters, "task");
                    if (!ContainerName.isTask(task)
                            || context.podman().poreloTasks().stream()
                                    .noneMatch(each -> each.name().equals(task))) {
                        throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
                    }
                    try {
                        replies.last(org.fuin.porelo.app.TaskImageSettings.read(context, task));
                    } catch (org.fuin.porelo.runtime.NotATaskException ex) {
                        // Named like a task, with no id recorded: no method acts on one of those.
                        throw new VarlinkException(INTERFACE + ".NoSuchTask", Map.of("task", task));
                    }
                });

        server.method(
                "CanStart",
                (parameters, replies) -> {
                    // The rule lives in one place and this is not it: StartCheck delegates every
                    // decision to the same objects a launch uses, so this and an actual Start
                    // cannot come to different conclusions. That was the whole argument for a
                    // method over a reply field - the rule needs four inputs and a client has one
                    // of them.
                    final String project = text(parameters, "project");
                    // A name this machine does not have is an ANSWER here, not an error: asking
                    // whether work can start is a question a client is entitled to ask about a
                    // project that turns out not to exist, and making it throw would hand it an
                    // exception for asking.
                    String refused = null;
                    if (!project.isEmpty()) {
                        try {
                            org.fuin.porelo.app.ProjectTaking.takeToAsk(context, project);
                        } catch (final org.fuin.porelo.app.ProjectTaking.Refused ex) {
                            refused = ex.reason() + ": " + ex.getMessage();
                        }
                    }
                    final java.nio.file.Path named =
                            project.isEmpty() || refused != null
                                    ? null
                                    : org.fuin.porelo.app.ProjectSource.resolve(context, project)
                                            .file();
                    if (!project.isEmpty() && named == null) {
                        replies.last(
                                withoutSettings(
                                        Map.of(
                                                "ready",
                                                false,
                                                "outcome",
                                                "NO_PROJECT_FILE",
                                                "agent",
                                                "",
                                                "provider",
                                                "",
                                                "credential",
                                                "",
                                                "host",
                                                "",
                                                "hostKeys",
                                                java.util.List.of(),
                                                "detail",
                                                refused != null
                                                        ? refused
                                                        : "no project '"
                                                                + project
                                                                + "' here. This machine has: "
                                                                + String.join(
                                                                        ", ",
                                                                        org.fuin.porelo.app
                                                                                .ProjectSource
                                                                                .names(context)))));
                        return;
                    }
                    // A member the contract no longer has, or one of the wrong shape, is refused
                    // first, with a project or without one.
                    RunPlaces.asked(parameters);
                    if (named != null) {
                        // Refused as Start refuses them, and before anything else is asked.
                        canStartAt(context, parameters, named);
                    }
                    final Map<String, Object> answer =
                            new LinkedHashMap<>(canStart(context, parameters, named).asMap());
                    // What the host offers, asked only when it is the question: it reaches the
                    // network.
                    answer.put(
                            "hostKeys",
                            "UNKNOWN_HOST_KEY".equals(answer.get("outcome"))
                                    ? org.fuin.porelo.app.HostKeys.offeredBy(
                                                    context, String.valueOf(answer.get("host")))
                                            .stream()
                                            .map(org.fuin.porelo.app.HostKeys.Offered::asMap)
                                            .toList()
                                    : java.util.List.of());
                    // A repository's own settings: the fields stand before the logic,
                    // which comes with the allowance and the signature check and answers here.
                    answer.putIfAbsent("settingsToAllow", java.util.List.of());
                    answer.putIfAbsent("settingsHash", "");
                    answer.putIfAbsent("file", "");
                    answer.putIfAbsent("commit", "");
                    replies.last(answer);
                });

        server.method(
                "AllowSettings",
                (parameters, replies) -> {
                    // Allowed only as shown: a file changed since CanStart asks again.
                    final String repository = String.valueOf(parameters.get("repository"));
                    final String hash = String.valueOf(parameters.get("hash"));
                    // Read as CanStart reads it: an empty project is none.
                    final String project = text(parameters, "project");
                    boolean allowed;
                    try {
                        allowed =
                                project.isEmpty() || org.fuin.porelo.app.DefaultProject.is(project)
                                        ? org.fuin.porelo.app.RepositoryOwnSettings
                                                .allowIfUnchanged(context, repository, hash)
                                        : org.fuin.porelo.app.ImageChoice.allowIfUnchanged(
                                                context, project, repository, hash);
                    } catch (RuntimeException ex) {
                        // A file that no longer reads allows nothing; CanStart says why.
                        allowed = false;
                    }
                    replies.last(Map.of("outcome", allowed ? "ALLOWED" : "CHANGED"));
                });

        final org.fuin.porelo.app.CertificateWaits certificates =
                new org.fuin.porelo.app.CertificateWaits(context.limits());
        // One for every call: the yes meets the lookup its question made.
        final org.fuin.porelo.app.FirstStart firstStart = firstStart(context);
        server.method(
                "FirstStart",
                (parameters, replies) -> {
                    try {
                        // The caller's proxy settings, never this daemon's own environment.
                        final var answer =
                                firstStart.look(
                                        checkout(parameters),
                                        org.fuin.porelo.app.EcosystemLookup.proxies(
                                                parameters.get("proxy")));
                        // Discarded before the reply, so that a caller who has it finds nothing
                        // left.
                        final java.util.Map<String, Object> reply;
                        try {
                            reply = answer.asMap();
                        } finally {
                            answer.discard();
                        }
                        replies.last(reply);
                    } catch (org.fuin.porelo.app.FirstStart.Refused ex) {
                        throw firstStartRefused(ex);
                    }
                });

        server.method(
                "ConfirmFirstStart",
                (parameters, replies) -> {
                    try {
                        replies.last(
                                Map.of(
                                        "project",
                                        firstStart.confirm(
                                                checkout(parameters),
                                                text(parameters, "hash"),
                                                org.fuin.porelo.app.EcosystemLookup.proxies(
                                                        parameters.get("proxy")))));
                    } catch (org.fuin.porelo.app.FirstStart.Refused ex) {
                        throw firstStartRefused(ex);
                    }
                });

        server.method(
                "Certify",
                (parameters, replies) -> replies.last(certified(certificates, parameters)));

        // A start that is not the daemon's own begins its run here, where every task's run is kept.
        server.method(
                "BeginRun",
                (parameters, replies) -> replies.last(reviews.begun(text(parameters, "task"))));

        server.method(
                "Start",
                refusingAnAgent(
                        (parameters, replies) -> {
                            final StartReplies progress =
                                    new StartReplies(replies, flag(parameters, "steps"));
                            final java.io.StringWriter collected = new java.io.StringWriter();
                            final PrintWriter sink =
                                    replies.streaming()
                                            // Streamed as it happens: building an image takes
                                            // minutes, and
                                            // an interface showing nothing for that long is
                                            // indistinguishable from one that hung.
                                            ? new PrintWriter(progress.stream(), true)
                                            : new PrintWriter(collected, true);
                            // Wrong use, as at the command line, before anything is asked or made:
                            // a value
                            // read as a lower number, or dropped, would bound the agent to
                            // something nobody
                            // asked for, and a host or a task looked up for it reached the network
                            // and the
                            // runtime for a start that was going to be refused.
                            final String badShort =
                                    org.fuin.porelo.core.project.ShortName.refusal(
                                                    PoreloDaemon.shortName(parameters))
                                            .map(reason -> "short: " + reason)
                                            .orElse(null);
                            String wrongUse = badShort;
                            if (wrongUse == null)
                                wrongUse = PoreloDaemon.noAgentRefused(parameters);
                            if (wrongUse == null)
                                wrongUse = PoreloDaemon.subagentsRefused(parameters);
                            if (wrongUse == null)
                                wrongUse = PoreloDaemon.minutesRefused(parameters);
                            if (wrongUse != null) {
                                sink.println("porelo: " + wrongUse);
                                sink.println("porelo: nothing was created");
                                sink.flush();
                                System.out.println(startLine(text(parameters, "task"), "", 64));
                                final Map<String, Object> reply = new LinkedHashMap<>();
                                reply.put("container", "");
                                reply.put("exitCode", 64);
                                // Refused as a start that would have created, as every refusal
                                // before one.
                                reply.put("action", "CREATE");
                                reply.put(
                                        "output",
                                        replies.streaming()
                                                ? List.of()
                                                : List.of(collected.toString().split("\n", -1)));
                                progress.finish(reply);
                                replies.last(reply);
                                return;
                            }
                            // Every start of an organization's project reads it anew, before
                            // anything else
                            // asks for its file.
                            final org.fuin.porelo.app.TaskStarting starting =
                                    org.fuin.porelo.app.TaskStarting.of(context);
                            try {
                                starting.take(text(parameters, "project"));
                            } catch (final org.fuin.porelo.app.ProjectTaking.Refused ex) {
                                sink.println("porelo: " + ex.reason() + ": " + ex.getMessage());
                                sink.println("porelo: nothing was created");
                                sink.flush();
                                System.out.println(
                                        startLine(text(parameters, "task"), "", ex.code()));
                                final Map<String, Object> reply = new LinkedHashMap<>();
                                reply.put("container", "");
                                reply.put("exitCode", ex.code());
                                reply.put("action", "CREATE");
                                reply.put(
                                        "output",
                                        replies.streaming()
                                                ? List.of()
                                                : List.of(collected.toString().split("\n", -1)));
                                progress.finish(reply);
                                replies.last(reply);
                                return;
                            }
                            // Into the domain, not out to a subprocess. Until TaskLaunch existed
                            // this
                            // spawned 'porelo task run' and read one line of its output for the
                            // container
                            // name, because running the command was the only way to start a task.
                            // Now the
                            // CLI and this call the same object, so neither can grow a behavior the
                            // other
                            // lacks - and there is because the name comes back as a value.
                            final java.util.concurrent.atomic.AtomicReference<String> started =
                                    new java.util.concurrent.atomic.AtomicReference<>("");
                            final String callerKey = callerKey(parameters);
                            // Chosen once: the name the task runs under and the note about it are
                            // one
                            // value.
                            final org.fuin.porelo.app.TaskNames.Chosen unnamed =
                                    unnamed(parameters, context);
                            final TaskLaunch.Request asked = request(parameters, context, unnamed);
                            // Checked before anything is made, whether the task runs or not.
                            final org.fuin.porelo.app.StartParts runPlace =
                                    RunPlaces.taken(
                                            context,
                                            parameters,
                                            asked.projectFile(),
                                            asked.task(),
                                            asked.repository(),
                                            org.fuin.porelo.app.RunPlaceCheck.Forges.of(context),
                                            reviews.checked());
                            final TaskLaunch launch =
                                    new TaskLaunch(
                                                    context,
                                                    asked,
                                                    new org.fuin.porelo.app.StartSteps(
                                                            progress, sink))
                                            .waitingForSignIn(
                                                    signIns, flag(parameters, "waitForSignIn"))
                                            .keyedBy(callerKey)
                                            .at(runPlace)
                                            .startingRuns(reviews::begin)
                                            .nameHeld(
                                                    unnamed != null
                                                            ? unnamed.note()
                                                            : parameters.get(PoreloDaemon.NAME_NOTE)
                                                                            instanceof
                                                                            PoreloDaemon.Own(
                                                                                    String said)
                                                                    ? said
                                                                    : null);
                            if (replies.streaming()) {
                                // The run's own lines as it writes them, apart from Porelo's.
                                launch.followRun(
                                        line -> progress.stream().send(Map.of("runLine", line)));
                            }
                            if (flag(parameters, "certify") && replies.streaming()) {
                                launch.certifyingBy(
                                        certificates,
                                        new org.fuin.porelo.app.CertificateWaits.Asker() {
                                            @Override
                                            public void ask(final Map<String, Object> request) {
                                                progress.stream().send(request);
                                            }

                                            @Override
                                            public boolean open() {
                                                return replies.open();
                                            }
                                        });
                            }
                            // A task that already exists is brought back, not created again - the
                            // same call
                            // the CLI makes first, so a stopped task answers the same over the
                            // socket as at
                            // a terminal.
                            final TaskLaunch.Existing existing = launch.startExisting(sink, sink);
                            if (existing != null && empty(parameters, "prompt") != null) {
                                org.fuin.porelo.app.NoAgent.requireAgent(
                                        context, existing.container());
                            }
                            // A task brought back with other parts, or whose parts break a rule
                            // with this
                            // start, is the contract's error rather than a line among others.
                            final TaskLaunch.PartsRefused partsRefused = launch.partsRefused();
                            if (existing != null && partsRefused != null) {
                                final org.fuin.porelo.gate.review.TaskParts.Broken rule =
                                        partsRefused.rule();
                                if (rule == null) {
                                    throw new VarlinkException(
                                            INTERFACE + ".RightsChanged", Map.of());
                                }
                                throw new VarlinkException(
                                        INTERFACE + ".StartRuleBroken",
                                        Map.of("rule", rule.rule(), "detail", rule.detail()));
                            }
                            // Options that cannot go together are refused by the launch, first, as
                            // at the
                            // command line: no host is looked up and no credential checked for a
                            // start
                            // that was never going to be made.
                            if (existing == null
                                    && asked.allRepositoriesRefusal() == null
                                    && asked.readOnlyRefusal() == null
                                    && asked.resultRefusal() == null
                                    && asked.givenRefusal() == null
                                    && asked.sessionEndRefusal() == null) {
                                // Refused as itself before anything is launched, the credentials
                                // too: a
                                // destination nobody declared is a typed answer an interface can
                                // show, not
                                // a
                                // launch line among others. A host never met is a typed refusal,
                                // before
                                // anything is made. The host the start will fetch from: the
                                // upstream it was
                                // given, as the launch asks it.
                                // Not for a task that reads every repository: each one's gate names
                                // a host
                                // it never met, and only that repository is left out.
                                final org.fuin.porelo.app.TaskStarting.Refusal refusal =
                                        starting.refusal(
                                                projectFile(parameters, context),
                                                empty(parameters, "repository"),
                                                address(parameters, "upstream"),
                                                credentials(parameters),
                                                asked.allRepositories());
                                if (refusal
                                        instanceof
                                        org.fuin.porelo.app.TaskStarting.UnknownHost(
                                                String unmet)) {
                                    throw new VarlinkException(
                                            INTERFACE + ".UnknownHostKey",
                                            Map.of(
                                                    "host",
                                                    unmet,
                                                    "hostKeys",
                                                    org.fuin.porelo.app.HostKeys.offeredBy(
                                                                    context, unmet)
                                                            .stream()
                                                            .map(
                                                                    org.fuin.porelo.app.HostKeys
                                                                                    .Offered
                                                                            ::asMap)
                                                            .toList(),
                                                    "detail",
                                                    "this machine has never met "
                                                            + unmet
                                                            + "; confirm its key with TrustHostKey"
                                                            + " against what its owner publishes, and start again"));
                                }
                                if (refusal
                                        instanceof
                                        org.fuin.porelo.app.TaskStarting.Undeclared(
                                                String undeclared)) {
                                    throw new VarlinkException(
                                            INTERFACE + ".NoSuchDestination",
                                            Map.of("name", undeclared));
                                }
                                if (!launch.credentialsReady(sink, sink)) {
                                    containerNameRefused(launch.containerNameTaken());
                                    credentialRefused(launch.credentialRefusal());
                                    final Map<String, Object> reply = new LinkedHashMap<>();
                                    reply.put("container", "");
                                    reply.put("exitCode", launch.credentialCheckCode());
                                    reply.put("action", "CREATE");
                                    reply.put(
                                            "output",
                                            replies.streaming()
                                                    ? List.of()
                                                    : collected.toString().lines().toList());
                                    progress.finish(reply);
                                    replies.last(reply);
                                    return;
                                }
                            }
                            credentialRefused(launch.credentialRefusal());
                            final int code;
                            // What Start did, or the refusal it answered with - on the final reply,
                            // as the
                            // contract says.
                            final String action = existing == null ? "CREATE" : existing.action();
                            if (existing != null) {
                                started.set(existing.container());
                                // Brought back with a prompt, it runs - continuing its session
                                // where the
                                // agent can - as a new task with a prompt does. A start that
                                // ignored it
                                // would report a run nobody performed.
                                // An opening text is a new attended task's: one that exists has had
                                // its
                                // first turn, or is of another mode, and would silently drop it.
                                if (existing.code() == 0 && launch.opening() != null) {
                                    sink.println(
                                            "porelo: "
                                                    + existing.container()
                                                    + " exists, and only a new attended task takes a"
                                                    + " prompt as its first turn: attach to it, or start"
                                                    + " a new task");
                                    sink.flush();
                                }
                                code =
                                        existing.code() != 0
                                                ? existing.code()
                                                : launch.opening() != null
                                                        ? 64
                                                        : empty(parameters, "prompt") == null
                                                                ? (!"RUNNING"
                                                                                        .equals(
                                                                                                existing
                                                                                                        .action())
                                                                                && launch
                                                                                        .continuesFromInbox(
                                                                                                existing
                                                                                                        .container())
                                                                        ? launch.runAgentFromInbox(
                                                                                existing
                                                                                        .container(),
                                                                                null,
                                                                                sink,
                                                                                sink)
                                                                        : 0)
                                                                : launch.runAgentInExisting(
                                                                        existing.container(),
                                                                        null,
                                                                        sink,
                                                                        sink);
                            } else {
                                code =
                                        launch.launch(
                                                sink,
                                                sink,
                                                running -> {
                                                    started.set(running.container());
                                                    // Attended, its prompt is its session's first
                                                    // turn:
                                                    // kept for that session, and nothing runs now.
                                                    if (launch.opening() != null) {
                                                        opened(
                                                                context,
                                                                running.container(),
                                                                launch);
                                                        return 0;
                                                    }
                                                    // With a prompt this is an unattended run and
                                                    // has to
                                                    // actually run: a task started over the socket
                                                    // is as
                                                    // unattended as one started at a terminal, and
                                                    // a client
                                                    // that got "started" for a run nobody performed
                                                    // would
                                                    // wait for output that was never going to come.
                                                    // Without
                                                    // one, there is no terminal on the far end of a
                                                    // socket,
                                                    // so the task is up and that is all.
                                                    if (empty(parameters, "prompt") == null) {
                                                        return 0;
                                                    }
                                                    final int ran =
                                                            launch.runAgent(
                                                                    running.runner(),
                                                                    running.selected(),
                                                                    running.container(),
                                                                    running.environment(),
                                                                    sink,
                                                                    sink);
                                                    // A task that reads its project is stopped and
                                                    // kept
                                                    // at its run's end, or removed with rm, as at a
                                                    // terminal.
                                                    final int ended =
                                                            launch.promptEnded(
                                                                    running.container(),
                                                                    ran,
                                                                    sink,
                                                                    sink);
                                                    return ran == TaskLaunch.NO_AGENT ? ran : ended;
                                                });
                            }
                            sink.flush();
                            containerNameRefused(launch.containerNameTaken());
                            credentialRefused(launch.credentialRefusal());
                            final org.fuin.porelo.gate.GitGate.Waiting earlier =
                                    launch.earlierWork();
                            if (existing == null && code != 0 && earlier != null) {
                                // Typed, so an interface offers the waiting work or another name in
                                // the
                                // same dialog; nothing was made.
                                System.out.println(startLine(text(parameters, "task"), "", code));
                                throw new VarlinkException(
                                        INTERFACE + ".EarlierWorkWaits",
                                        Map.of(
                                                "task",
                                                text(parameters, "task"),
                                                "commit",
                                                earlier.commit(),
                                                "subject",
                                                earlier.subject()));
                            }
                            final org.fuin.porelo.app.TaskLaunch.BranchTaken taken =
                                    launch.branchTaken();
                            if (existing == null && code != 0 && taken != null) {
                                // Typed, so an interface asks for another branch in the same
                                // dialog;
                                // nothing was made.
                                System.out.println(startLine(text(parameters, "task"), "", code));
                                throw new VarlinkException(
                                        INTERFACE + ".BranchTaken",
                                        Map.of(
                                                "task",
                                                taken.task(),
                                                "branch",
                                                taken.branch(),
                                                "detail",
                                                taken.detail()));
                            }
                            final org.fuin.porelo.app.UpstreamProbe.Answer unreadable =
                                    launch.unreadableUpstream();
                            if (existing == null && code != 0 && unreadable != null) {
                                // Typed, as CanStart answers it, so an interface shows the cause
                                // and its
                                // fix; nothing was made.
                                System.out.println(startLine(text(parameters, "task"), "", code));
                                throw new VarlinkException(
                                        INTERFACE + ".UpstreamUnreadable",
                                        Map.of(
                                                "cause",
                                                unreadable.cause().name(),
                                                "detail",
                                                unreadable.detail(),
                                                "fix",
                                                unreadable.fix()));
                            }
                            // The one trace a start leaves on the machine: what was output went to
                            // the
                            // caller only.
                            final String container =
                                    java.util.Objects.requireNonNullElse(started.get(), "");
                            System.out.println(
                                    startLine(
                                            text(parameters, "task"),
                                            container,
                                            code,
                                            launch.hostRefusal()));
                            final Map<String, Object> reply = new LinkedHashMap<>();
                            reply.put("container", container);
                            reply.put("exitCode", code);
                            if (launch.nameNote() != null) {
                                reply.put("nameNote", launch.nameNote());
                            }
                            if (launch.startingBranch() != null) {
                                reply.put("baseBranch", launch.startingBranch().branch());
                                reply.put("baseSource", launch.startingBranch().source());
                            }
                            reply.put(
                                    "output",
                                    replies.streaming()
                                            ? List.of()
                                            : List.of(collected.toString().split("\n", -1)));
                            if (action != null) {
                                // A run again is answered only when the agent's run began: a start
                                // refused
                                // before it (its opening text, no agent installed, its binary
                                // refused) left
                                // the task as it was.
                                final boolean ranAgain = existing == null || launch.runBegun();
                                reply.put(
                                        "action",
                                        !ranAgain
                                                        && org.fuin.porelo.app.TaskLaunch.RERUN
                                                                .equals(action)
                                                ? "RUNNING"
                                                : action);
                            }
                            final org.fuin.porelo.app.RunResult result = launch.runResult();
                            if (result != null) {
                                reply.put("result", result.text());
                                reply.put("resultKind", result.kind().name());
                                reply.put("resultCut", result.cut());
                            }
                            if (replies.streaming() && launch.runLinesDropped() > 0) {
                                // Of the run, so it goes where the run's lines go and nowhere else.
                                progress.stream()
                                        .send(
                                                Map.of(
                                                        "runLine",
                                                        "porelo: "
                                                                + launch.runLinesDropped()
                                                                + " of the run's lines were not sent,"
                                                                + " read too slowly; Logs has them all"));
                            }
                            progress.finish(reply);
                            replies.last(reply);
                        }));
    }

    /**
     * The project a path this machine reports stands for, so that it is judged as its name is: a
     * path the daemon never handed out answers {@code null}, and anything else is taken as a name.
     */
    private static @Nullable String preparedName(
            final PoreloContext context, final String project) {
        if (!project.startsWith("/")) {
            return project;
        }
        final Path asked = Path.of(project).normalize();
        return org.fuin.porelo.app.ProjectSource.names(context).stream()
                .filter(
                        name ->
                                asked.equals(
                                        org.fuin.porelo.app.ProjectSource.resolve(context, name)
                                                .file()))
                .findFirst()
                .orElse(null);
    }

    private static Map<String, Object> prepareRefused(
            final org.fuin.porelo.app.Preparation.Outcome outcome,
            final org.fuin.porelo.runtime.Podman.Rebuild rebuild,
            final String detail) {
        return Map.of(
                "outcome",
                outcome.name(),
                "image",
                "",
                "rebuild",
                rebuild.name(),
                "output",
                List.of(),
                "detail",
                detail);
    }

    /**
     * The agent a task runs, from its profile, or {@code null} when it has none or nothing says.
     */
    private static @Nullable String agentOf(Path state) {
        try {
            final org.fuin.porelo.wire.TaskProfile profile =
                    org.fuin.porelo.wire.TaskProfile.readFrom(state);
            return profile == null ? null : profile.agent();
        } catch (RuntimeException ex) {
            return null;
        }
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
     * The formatting a call asked for: the task's own agent's, started for the call and ended with
     * it, or none.
     *
     * @param agents The agents started, or {@code null} when none was asked for.
     * @param function The agent's formatting, or {@code null} for the lines as they are.
     */
    private record Formatting(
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
    private static @Nullable Tailed tailNamed(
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
    private static void named(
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
                                        org.fuin.porelo.app.ScreenFile.RECORDING));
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
     * Where the recording of a task's session ends for reading back, and which recording it is.
     *
     * @param end Where its last whole line ends.
     * @param of Its identity, as {@link LogIdentity} names it.
     */
    private record Recorded(long end, String of) {}

    /**
     * Returns where the recording of a task's session ends for reading back, or {@code null} when
     * none is kept or it cannot be read: Screen is a snapshot read every second, and a recording
     * that fails to read costs a client its paging back, never the screen.
     */
    private static @Nullable Recorded recordingEnd(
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
    private static String runningTask(final PoreloContext context, final String task) {
        final java.util.Optional<org.fuin.porelo.runtime.ContainerSummary> found =
                ContainerName.isTask(task)
                        ? context.podman().poreloTasks().stream()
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

    private static long number(final Map<String, Object> parameters, final String name) {
        return org.fuin.porelo.wire.varlink.VarlinkNumbers.longParameter(parameters, name);
    }

    private static @Nullable Integer lastLines(final Map<String, Object> parameters) {
        return org.fuin.porelo.wire.varlink.VarlinkNumbers.intParameter(parameters, "last");
    }

    /**
     * The key a start's caller gives it, taken as given: none when not given, refused when no
     * listing could give it back as it was given.
     */
    static @Nullable String callerKey(final Map<String, Object> parameters) {
        final Object given = parameters.get("callerKey");
        if (given == null) {
            return null;
        }
        if (given instanceof String key && TaskLaunch.callerKeyRefusal(key) == null) {
            return key;
        }
        throw new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", "callerKey"));
    }

    /** Who calls: the account the daemon runs as, which is the only one its socket lets in. */
    private static String account() {
        return System.getProperty("user.name", "");
    }

    /** Answers a waiting start, on a connection of its own: its first is streaming. */
    static Map<String, Object> certified(
            final org.fuin.porelo.app.CertificateWaits waits,
            final Map<String, Object> parameters) {
        final String start = text(parameters, "start");
        try {
            // An empty refusal still ends the start: only the absent parameter is no answer.
            if (!waits.answer(
                    start,
                    parameters.get("certificate") instanceof String line ? line : null,
                    parameters.get("refused") instanceof String words ? words : null)) {
                throw new VarlinkException(INTERFACE + ".NoSuchStart", Map.of("start", start));
            }
        } catch (IllegalArgumentException ex) {
            throw new VarlinkException(INTERFACE + ".Failed", Map.of("message", ex.getMessage()));
        }
        return Map.of();
    }

    /**
     * An answer that asks nothing about a repository's own settings, in the fields that carry them.
     */
    private static Map<String, Object> withoutSettings(final Map<String, Object> answer) {
        final Map<String, Object> all = new LinkedHashMap<>(answer);
        all.put("settingsToAllow", java.util.List.of());
        all.put("settingsHash", "");
        all.put("file", "");
        all.put("commit", "");
        all.put("missing", java.util.List.of());
        return all;
    }

    /**
     * Answers a start that would bring an agent into a task started without one as the contract's
     * {@code NoAgent}, naming the task, wherever in the start it is refused.
     *
     * @param method The method.
     * @return It, its refusal of an agent mapped.
     */
    static VarlinkServer.Method refusingAnAgent(final VarlinkServer.Method method) {
        return (parameters, replies) -> {
            try {
                method.call(parameters, replies);
            } catch (org.fuin.porelo.app.NoAgent refused) {
                throw new VarlinkException(INTERFACE + ".NoAgent", Map.of("task", refused.task()));
            }
        };
    }
}
