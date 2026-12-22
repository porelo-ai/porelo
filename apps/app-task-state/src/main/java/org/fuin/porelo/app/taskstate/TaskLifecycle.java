package org.fuin.porelo.app.taskstate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Stops what a task left running, from the pids it recorded.
 *
 * <p>Every helper a task starts writes its pid into the task's state directory, and the poststop
 * hook reads them when the container goes away. That covers a container that ran. It does not cover
 * one that never started - a refused ruleset, an image that will not build - because no hook fires
 * for a container that never existed, and the helpers started before it then outlive the run
 * holding their sockets.
 *
 * <p>It also names the lock one resume of a task holds, which every area that must not overlap a
 * resume takes.
 */
public final class TaskLifecycle {

    private TaskLifecycle() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the lock one resume of a task holds, beside its state directory rather than in it.
     *
     * <p>Taken first wherever another lock of the task is held with it: before the task's clearance
     * lock by a change of its clearance, and before its grant lock by a withdrawal of a name. No
     * holder of either of those takes this one, so no wait goes in a circle; the clearance watcher
     * takes only the grant lock.
     *
     * @param state The task's state directory.
     * @param container The task.
     * @return The lock file.
     */
    public static Path resumeLock(final Path state, final String container) {
        return state.resolveSibling(container + ".resume.lock");
    }

    /**
     * Tells whether the process a pid file names is still running.
     *
     * @param pidFile File holding one pid.
     * @return {@code true} if that process exists.
     */
    public static boolean alive(Path pidFile) {
        return handle(pidFile).map(ProcessHandle::isAlive).orElse(false);
    }

    /**
     * Tells whether a process still runs: alive and not a zombie, which has exited and only waits
     * for its parent to reap it. Where there is no {@code /proc}, alive is running.
     *
     * @param process The process.
     * @return {@code true} if it runs.
     */
    public static boolean living(ProcessHandle process) {
        if (!process.isAlive()) {
            return false;
        }
        try {
            // The state follows the command, which is in parentheses and may hold any character.
            // Read through a stream: a /proc file reports size 0, and Files.readString truncates
            // it in a native image.
            final String stat;
            try (java.io.InputStream in =
                    Files.newInputStream(Path.of("/proc", String.valueOf(process.pid()), "stat"))) {
                stat = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            final int end = stat.lastIndexOf(')');
            return end < 0 || end + 2 >= stat.length() || stat.charAt(end + 2) != 'Z';
        } catch (IOException | RuntimeException ex) {
            return process.isAlive();
        }
    }

    /**
     * Returns handles on every helper the state directory records as running.
     *
     * <p>Taken before anything is stopped: the poststop hook deletes the pid files as it reaps
     * them, so afterwards there is nothing left to count and "how many were stopped" cannot be
     * answered.
     *
     * @param stateDirectory The task's state directory.
     * @return Handles, in no particular order.
     */
    public static java.util.List<ProcessHandle> running(Path stateDirectory) {
        if (!Files.isDirectory(stateDirectory)) {
            return java.util.List.of();
        }
        try (Stream<Path> files = Files.list(stateDirectory)) {
            return files.filter(TaskLifecycle::isPidFile)
                    .map(TaskLifecycle::handle)
                    .flatMap(java.util.Optional::stream)
                    .filter(ProcessHandle::isAlive)
                    .toList();
        } catch (IOException ex) {
            return java.util.List.of();
        }
    }

    /**
     * Stops every helper the state directory records, and forgets the pid files.
     *
     * @param stateDirectory The task's state directory.
     * @return How many running helpers were stopped.
     */
    public static long stopHelpers(Path stateDirectory) {

        if (!Files.isDirectory(stateDirectory)) {
            return 0;
        }
        long stopped = 0;
        try (Stream<Path> files = Files.list(stateDirectory)) {
            for (final Path file : files.filter(TaskLifecycle::isPidFile).toList()) {
                if (handle(file)
                        .map(
                                handle -> {
                                    org.fuin.porelo.wire.HelperPid.stop(handle);
                                    return true;
                                })
                        .orElse(false)) {
                    stopped++;
                }
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ex) {
                    // A pid file that cannot be removed names a process that is already stopped.
                }
            }
        } catch (IOException ex) {
            // Nothing useful can be done: this runs while handling a failure or on the way out.
        }
        return stopped;
    }

    /**
     * Ends every helper the state directory records, and the ones given, killing whatever ignores
     * the signal once the grace has passed, and forgets the pid files.
     *
     * <p>For taking back a start or a resume that failed, where a helper only asked to go - one
     * that came up and ignores {@code SIGTERM} - outlived the failure it was part of.
     *
     * @param stateDirectory The task's state directory.
     * @param also Helpers held by handle, whether or not a pid file names them.
     * @param grace How long they have to go once asked.
     * @param limits The factors the end's own waits follow.
     * @return Whether they and everything they started are gone.
     */
    public static boolean endHelpers(
            Path stateDirectory,
            java.util.Collection<ProcessHandle> also,
            java.time.Duration grace,
            org.fuin.porelo.wire.LimitFactors limits) {
        final java.util.Set<ProcessHandle> helpers = new java.util.LinkedHashSet<>(also);
        helpers.addAll(running(stateDirectory));
        final boolean ended = org.fuin.porelo.wire.HelperPid.endAll(helpers, grace, limits);
        // Forgets the files; what they name is gone, or was asked once more.
        stopHelpers(stateDirectory);
        return ended;
    }

    private static boolean isPidFile(Path file) {
        return file.getFileName().toString().endsWith(".pid");
    }

    private static java.util.Optional<ProcessHandle> handle(Path pidFile) {
        // Verified, not merely parsed. A process id is reused, so the number in a file that
        // outlived its helper can belong to anything this user is running - and signalling on the
        // strength of it is how a tidy-up stops something nobody asked it to touch.
        return org.fuin.porelo.wire.HelperPid.verified(pidFile);
    }
}
