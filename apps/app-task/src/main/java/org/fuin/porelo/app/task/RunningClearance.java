package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.base.EventLog;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.wire.TaskProfile;

/**
 * Turns enforcement on or off on a task that is already running.
 *
 * <p><strong>The state was chosen before anybody saw what the task would do.</strong> `Start` takes
 * a clearance mode and nothing changed it afterwards, so somebody watching a task ask about the
 * same host for the twentieth time had to stop it and start again to make it stop asking.
 *
 * <p><strong>Deliberately not part of widening or narrowing.</strong> Those grant and withdraw
 * names, and that the firewall stays loaded is what they mean. Folding "stop asking about anything"
 * into them would make one method mean two unrelated things, and the quiet one would be the
 * dangerous one.
 *
 * <p><strong>What it cannot undo.</strong> Turning enforcement off does not recall a connection
 * that was already refused - the packet was dropped and nothing retries it - and turning it back on
 * does not recall anything waved through while it was off. The firewall is loaded throughout, so
 * the change never opens anything by itself; what changes is whether a blocked connection produces
 * a question.
 */
public final class RunningClearance {

    /** The modes a task can be in. */
    public static final Set<String> MODES = Set.of("prompt", "allow", "deny", "off");

    /** What happened. */
    public enum Outcome {

        /** Enforcement is now in the mode that was asked for. */
        CHANGED,

        /** It was already in that mode. Nothing was restarted. */
        UNCHANGED,

        /** What would happen, having changed nothing. */
        PREVIEWED,

        /** No such task. */
        NO_SUCH_TASK,

        /** The task exists and is not up, so there is no watcher to start or stop. */
        NOT_RUNNING,

        /** A mode this daemon does not know. */
        UNKNOWN_MODE,

        /** The task was started by a Porelo that recorded no profile. */
        NOT_RECORDED,

        /** The change could not be made. */
        FAILED
    }

    /**
     * What a change did.
     *
     * @param outcome What happened.
     * @param was The mode before, or "" when nothing recorded one.
     * @param now The mode after, or "" when nothing changed.
     * @param detail Why it failed, or "".
     */
    public record Result(Outcome outcome, String was, String now, String detail) {}

    private RunningClearance() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** Whether the old watcher was absent or ended. */
    private enum WatcherStop {
        NONE,
        ENDED
    }

    /** The watcher's pid record in a task's state directory. */
    private static final String PID_FILE = "watcher.pid";

    /**
     * Stops the watcher a task has, if it has one.
     *
     * @param context The machine.
     * @param container The task.
     * @return Whether there was no watcher or it ended.
     * @throws java.io.IOException Reading or removing the pid file failed, or the watcher still
     *     runs after it was signalled and then killed; the exception names its pid.
     */
    private static WatcherStop stopWatcher(PoreloContext context, String container)
            throws java.io.IOException {
        final Path pidFile = context.paths().tasks().containerState(container).resolve(PID_FILE);
        if (!Files.isRegularFile(pidFile)) {
            return WatcherStop.NONE;
        }
        // Verified first: the record has to still name the watcher. An id alone is reused, and
        // 'kill' does not ask whether the process it is given is the one that was meant.
        final java.util.Optional<ProcessHandle> watcher =
                org.fuin.porelo.wire.HelperPid.verified(pidFile);
        if (watcher.isEmpty()) {
            // A record that cannot be verified stays as it is: it names nothing this may signal,
            // and whether a watcher still runs behind it is a known limit, not guessed at here.
            return WatcherStop.NONE;
        }
        if (!watcher.get().isAlive()) {
            Files.deleteIfExists(pidFile);
            return WatcherStop.NONE;
        }
        // Through the runner rather than ProcessHandle: the watcher is a child of whatever
        // started the task, which is not this process when the daemon is asked.
        context.runner()
                .run(
                        org.fuin.porelo.core.process.Command.of(
                                List.of("kill", String.valueOf(watcher.get().pid()))));
        final java.time.Duration grace = context.limits().machines(GateWiring.HELPER_GRACE);
        try {
            watcher.get().onExit().get(grace.toNanos(), java.util.concurrent.TimeUnit.NANOSECONDS);
        } catch (java.util.concurrent.TimeoutException
                | java.util.concurrent.ExecutionException ex) {
            // The handle is checked below even when the wait could not observe its exit.
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        // One that ignored the signal is killed by its verified handle, with whatever it started.
        if (watcher.get().isAlive()
                && !org.fuin.porelo.wire.HelperPid.end(watcher.get(), grace, context.limits())) {
            // Its record is kept, so another attempt can still find the watcher that did not end.
            throw new java.io.IOException(
                    "the clearance watcher "
                            + watcher.get().pid()
                            + " did not end, not even when killed");
        }
        Files.deleteIfExists(pidFile);
        return WatcherStop.ENDED;
    }

    /**
     * Changes what a running task does about a blocked connection.
     *
     * @param context The machine.
     * @param container The task.
     * @param mode prompt, allow, deny or off.
     * @param dryRun Says what would happen and changes nothing.
     * @param out Where progress goes.
     * @param by Who changed it, as the event log names them.
     * @return What happened.
     */
    public static Result set(
            PoreloContext context,
            String container,
            String mode,
            boolean dryRun,
            PrintWriter out,
            Caller by) {

        if (!MODES.contains(mode)) {
            return new Result(
                    Outcome.UNKNOWN_MODE,
                    "",
                    "",
                    "expected one of " + String.join(", ", MODES.stream().sorted().toList()));
        }
        if (!org.fuin.porelo.core.project.ContainerName.isTask(container)) {
            return new Result(Outcome.NO_SUCH_TASK, "", "", container + " is not a Porelo task");
        }
        final Path state = context.paths().tasks().containerState(container);
        if (!Files.isDirectory(state)) {
            return new Result(Outcome.NO_SUCH_TASK, "", "", "nothing here knows " + container);
        }
        if (!"off".equals(mode) && context.processes().isEmpty()) {
            // Before any lock is taken or anything is read or stopped: a watcher enters the task's
            // network namespace, which a runtime that tells no process of its tasks never gives.
            return new Result(
                    Outcome.FAILED,
                    "",
                    "",
                    org.fuin.porelo.app.base.RuntimeRole.PROCESSES.refusal("a clearance watcher"));
        }
        if (dryRun) {
            return change(context, container, state, mode, true, out, by);
        }
        try {
            // Both the terminal and daemon enter here. Read the profile under the lock as well:
            // a change that waited must compare against what its predecessor recorded. Inside the
            // state directory only: a task removed meanwhile is not made again by its lock.
            // The resume's lock first, as everywhere: a resume restarts the watcher from its
            // record, and one overlapping a change started the watcher the change had just
            // stopped, or recorded a mode the change had just replaced.
            return FileLocks.holdingInside(
                    org.fuin.porelo.app.taskstate.TaskLifecycle.resumeLock(state, container),
                    () ->
                            FileLocks.holdingInside(
                                    state.resolve(ClearanceWiring.LOCK),
                                    () -> change(context, container, state, mode, false, out, by)));
        } catch (java.nio.file.NoSuchFileException ex) {
            out.flush();
            return new Result(Outcome.NO_SUCH_TASK, "", "", "nothing here knows " + container);
        } catch (java.io.IOException | RuntimeException ex) {
            out.flush();
            return new Result(Outcome.FAILED, "", "", String.valueOf(ex.getMessage()));
        }
    }

    /** Checks and changes one mode; a real change holds the task's lock throughout. */
    private static Result change(
            PoreloContext context,
            String container,
            Path state,
            String mode,
            boolean dryRun,
            PrintWriter out,
            Caller by) {
        final TaskProfile profile = TaskProfile.readFrom(state);
        if (profile == null) {
            // Changing it without a profile would mean inventing the rest of one, which would claim
            // a mode and a start time nobody recorded.
            return new Result(
                    Outcome.NOT_RECORDED, "", "", "started by a Porelo that recorded no profile");
        }
        final String was = profile.clearance() == null ? "" : profile.clearance();
        if (was.equals(mode)) {
            return new Result(Outcome.UNCHANGED, was, was, "");
        }
        final org.fuin.porelo.wire.Sidecar sidecar = sidecarOf(context, container);
        if (sidecar == null) {
            // Without it the watcher cannot be told which project and task a prompt is about, and a
            // prompt that names neither is one nobody can act on.
            return new Result(
                    Outcome.NOT_RECORDED, was, "", "no sidecar recorded for " + container);
        }
        final var selected = new TaskIdentities(context).lookup(container, sidecar.project());
        if (!(selected instanceof TaskIdentities.Found found)) {
            return new Result(
                    Outcome.NOT_RECORDED,
                    was,
                    "",
                    "no verified identity recorded for " + container);
        }
        // Turning it off never needs the container, nor the runtime's processes; turning it on
        // over a runtime without them was refused before the change began.
        final org.fuin.porelo.runtime.container.TaskProcesses processes =
                context.processes().orElse(null);
        java.util.Optional<org.fuin.porelo.shield.TaskEntry> process;
        try {
            process =
                    processes == null
                            ? java.util.Optional.empty()
                            : org.fuin.porelo.shield.TaskEntry.current(
                                    context.containers(), processes, container);
        } catch (final org.fuin.porelo.runtime.RuntimeUnreachable ex) {
            if (!"off".equals(mode)) {
                // Not "not running": the container may well run, and nothing about it is known.
                return new Result(
                        Outcome.FAILED,
                        was,
                        "",
                        container + ": " + TaskControl.UNASKED + ": " + ex.getMessage());
            }
            // Turning it off never needs the container.
            process = java.util.Optional.empty();
        }
        if (!"off".equals(mode) && process.isEmpty()) {
            // Turning it off never needs the container: it is stopping a process. Turning it on
            // does, because the watcher enters the container's network namespace.
            return new Result(
                    Outcome.NOT_RUNNING,
                    was,
                    "",
                    container + " reports no process, so no watcher can be started for it");
        }
        if (dryRun) {
            return new Result(Outcome.PREVIEWED, was, mode, "");
        }

        // Taken before anything changes, so a failed change can put them back as they were.
        final java.util.Optional<String> helpersBefore;
        final java.util.Optional<String> profileBefore;
        try {
            helpersBefore = contentOf(state.resolve(TaskHelpers.FILE));
            profileBefore = contentOf(state.resolve(TaskProfile.FILE));
            final WatcherStop stopped = stopWatcher(context, container);
            if (stopped == WatcherStop.ENDED) {
                out.println(
                        "stopped   the watcher that was running in "
                                + (was.isEmpty() ? "an unrecorded" : was)
                                + " mode");
            }
        } catch (java.io.IOException | RuntimeException ex) {
            // Nothing changed yet: a watcher that did not end still runs in the old mode.
            out.flush();
            return new Result(Outcome.FAILED, was, "", String.valueOf(ex.getMessage()));
        }

        ProcessHandle started = null;
        try {
            if ("off".equals(mode)) {
                out.println(
                        "clearance off - nothing is asked, and what nobody allowed stays blocked; this"
                                + " opens nothing by itself");
                forgetWatcher(state);
            } else {
                final List<String> command =
                        ClearanceWiring.watcherCommand(
                                context,
                                sidecar.project(),
                                found.identity().task(),
                                process.get(),
                                container,
                                mode);
                if (process.get().ask() != org.fuin.porelo.runtime.container.RunAnswer.RUNS) {
                    // Checked right before the start: a run that ended, or one the runtime cannot
                    // answer for, is never entered, and the old mode cannot run either.
                    out.flush();
                    return new Result(
                            Outcome.NOT_RUNNING,
                            was,
                            "",
                            container
                                    + "'s process is no longer the task's, so no watcher was"
                                    + " started");
                }
                started = ClearanceWiring.startWatcher(context, container, command);
                rememberWatcher(state, command);
                out.println("clearance " + mode + ", log at " + state.resolve("clearance.log"));
            }
            profile.withClearance(mode).writeTo(state);
            new TaskState(context).save(container);
            // Last, so the event log names only a change that stood.
            EventLog.record(
                    context,
                    EventLog.CLEARANCE,
                    sidecar.project(),
                    container,
                    "mode " + (was.isEmpty() ? "unrecorded" : was) + " to " + mode,
                    by);
            out.flush();
            return new Result(Outcome.CHANGED, was, mode, "");
        } catch (java.io.IOException | RuntimeException ex) {
            final String back =
                    rollBack(
                            context,
                            container,
                            state,
                            was,
                            process,
                            started,
                            helpersBefore,
                            profileBefore,
                            sidecar.project(),
                            found.identity().task());
            out.flush();
            return new Result(Outcome.FAILED, was, "", String.valueOf(ex.getMessage()) + back);
        }
    }

    /**
     * Undoes a change that failed after the old watcher was stopped: ends a new watcher that is up
     * but not recorded, puts the records back and starts a watcher in the old mode again, so a
     * failed change never leaves the task with nobody to ask.
     *
     * @return What the roll-back did, as a clause to append to the failure.
     */
    private static String rollBack(
            PoreloContext context,
            String container,
            Path state,
            String was,
            java.util.Optional<org.fuin.porelo.shield.TaskEntry> process,
            @org.jspecify.annotations.Nullable ProcessHandle started,
            java.util.Optional<String> helpersBefore,
            java.util.Optional<String> profileBefore,
            String project,
            String task) {
        final StringBuilder said = new StringBuilder();
        if (started != null) {
            // Ended by the handle its own pid record verified, never by an id alone.
            final java.time.Duration grace = context.limits().machines(GateWiring.HELPER_GRACE);
            if (org.fuin.porelo.wire.HelperPid.end(started, grace, context.limits())) {
                try {
                    Files.deleteIfExists(state.resolve(PID_FILE));
                } catch (java.io.IOException ex) {
                    // The next watcher's start removes it before it starts.
                }
            } else {
                said.append("; the new watcher ").append(started.pid()).append(" did not end");
            }
        }
        try {
            putBack(state.resolve(TaskHelpers.FILE), helpersBefore);
            putBack(state.resolve(TaskProfile.FILE), profileBefore);
        } catch (java.io.IOException | RuntimeException ex) {
            said.append("; its records could not be put back: ").append(ex.getMessage());
        }
        if (MODES.contains(was) && !"off".equals(was)) {
            if (process.isEmpty()) {
                said.append("; no watcher was started in ")
                        .append(was)
                        .append(" mode again: the container reports no process");
            } else if (process.get().ask() != org.fuin.porelo.runtime.container.RunAnswer.RUNS) {
                said.append("; no watcher was started in ")
                        .append(was)
                        .append(" mode again: the container's process is no longer the task's");
            } else {
                try {
                    ClearanceWiring.startWatcher(
                            context,
                            container,
                            ClearanceWiring.watcherCommand(
                                    context, project, task, process.get(), container, was));
                    said.append("; the watcher runs in ").append(was).append(" mode again");
                } catch (java.io.IOException | RuntimeException ex) {
                    said.append("; no watcher could be started in ")
                            .append(was)
                            .append(" mode again: ")
                            .append(ex.getMessage());
                }
            }
        }
        new TaskState(context).save(container);
        return said.toString();
    }

    private static java.util.Optional<String> contentOf(Path file) throws java.io.IOException {
        try {
            return java.util.Optional.of(
                    Files.readString(file, java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.nio.file.NoSuchFileException ex) {
            return java.util.Optional.empty();
        }
    }

    private static void putBack(Path file, java.util.Optional<String> content)
            throws java.io.IOException {
        if (content.isPresent()) {
            // Put in place whole: porelod reads the helpers' record beside this, under no lock.
            final Path fresh = file.resolveSibling(file.getFileName() + ".back");
            try {
                Files.writeString(fresh, content.get(), java.nio.charset.StandardCharsets.UTF_8);
                Files.setPosixFilePermissions(
                        fresh,
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                Files.move(fresh, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(fresh);
            }
        } else {
            Files.deleteIfExists(file);
        }
    }

    private static org.fuin.porelo.wire.@org.jspecify.annotations.Nullable Sidecar sidecarOf(
            PoreloContext context, String container) {
        try {
            return org.fuin.porelo.wire.Sidecar.readFrom(
                    context.paths().tasks().containerState(container).resolve("sidecar.json"));
        } catch (java.io.IOException | RuntimeException ex) {
            return null;
        }
    }

    /**
     * Replaces the watcher a resume would restart, so a resumed task comes back in the mode it was
     * changed to rather than the one it was started in.
     *
     * @param state The task's state directory.
     * @param command The new watcher command.
     * @throws java.io.IOException If the record cannot be written.
     */
    private static void rememberWatcher(Path state, List<String> command)
            throws java.io.IOException {
        final List<TaskHelpers.Helper> kept =
                new java.util.ArrayList<>(
                        TaskHelpers.readFrom(state).helpers().stream()
                                .filter(helper -> !"watcher".equals(helper.name()))
                                .toList());
        kept.add(new TaskHelpers.Helper("watcher", command, java.util.Map.of(), TaskHelpers.AFTER));
        new TaskHelpers(List.copyOf(kept)).writeTo(state);
    }

    /**
     * Takes the watcher out of what a resume would restart.
     *
     * @param state The task's state directory.
     * @throws java.io.IOException If the record cannot be written.
     */
    private static void forgetWatcher(Path state) throws java.io.IOException {
        new TaskHelpers(
                        TaskHelpers.readFrom(state).helpers().stream()
                                .filter(helper -> !"watcher".equals(helper.name()))
                                .toList())
                .writeTo(state);
    }
}
