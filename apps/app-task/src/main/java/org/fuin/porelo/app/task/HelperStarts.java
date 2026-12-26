package org.fuin.porelo.app.task;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.HelperEnvironment;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.core.process.ServedTask;
import org.fuin.porelo.wire.HelperPid;

/**
 * Starts the helpers of one start or resume, and ends them when this process ends before the task
 * is handed on.
 *
 * <p>A helper runs in a session of its own, so no signal of the terminal reaches it: a start
 * interrupted with Ctrl+C has to end its helpers itself. Once the task is handed on, they outlive
 * this process however it ends.
 */
final class HelperStarts implements AutoCloseable {

    /** Starts one helper process. */
    @FunctionalInterface
    interface Starter {

        /**
         * Starts a helper.
         *
         * @param builder What to start.
         * @return The helper.
         * @throws IOException It could not be started.
         */
        Process start(ProcessBuilder builder) throws IOException;
    }

    private final PoreloContext context;

    private final Teardown teardown;

    private final List<ProcessHandle> started = new ArrayList<>();

    private boolean handedOn;

    private boolean interrupted;

    private HelperStarts(final PoreloContext context) {
        this.context = context;
        this.teardown = Teardown.arm(this::interrupted);
    }

    /**
     * Begins a start or resume, whose helpers end with this process until {@link #handOn()}.
     *
     * @param context The machine.
     * @return What starts them.
     */
    static HelperStarts armed(final PoreloContext context) {
        return new HelperStarts(context);
    }

    /**
     * Starts a helper. The process's end waits for this, and a start that comes after it is
     * refused, so none is left that nobody ends.
     *
     * @param builder What to start.
     * @return The helper.
     * @throws IOException It could not be started, or the start was interrupted.
     */
    synchronized Process start(final ProcessBuilder builder) throws IOException {
        if (interrupted) {
            throw new IOException("the start was interrupted");
        }
        final Process process = builder.start();
        started.add(process.toHandle());
        return process;
    }

    /**
     * Hands a helper that serves the task for as long as it runs the trace of the task's start or
     * resume and the name it records itself under. Any other helper stays as it is.
     *
     * @param helper The helper's name in the task's record.
     * @param builder What starts it.
     * @return The same builder.
     */
    static ProcessBuilder traced(final String helper, final ProcessBuilder builder) {
        final String service =
                switch (helper) {
                    case "vault" -> ServedTask.GATEWAY;
                    case CredentialWiring.REPOSITORY_BROKER -> ServedTask.REPOSITORIES;
                    case "gate" -> ServedTask.GATE;
                    case "watcher" -> ServedTask.CLEARANCE;
                    case "egress" -> ServedTask.EGRESS;
                    case BuildsWiring.HELPER -> ServedTask.BUILDS;
                    default -> null;
                };
        if (service != null) {
            HelperEnvironment.trace(builder.environment(), service);
        }
        return builder;
    }

    /**
     * Clears the record of a helper that was not released, only once it ended: one that did not end
     * keeps it, so whatever cleans up still finds it.
     *
     * @param record The helper's pid record.
     * @param refused Why it was not released, and whether it ended.
     * @return What is said about it.
     * @throws IOException If an ended helper's record cannot be removed.
     */
    static String forget(
            final java.nio.file.Path record, final org.fuin.porelo.shield.JoinGate.Refused refused)
            throws IOException {
        if (refused.ended()) {
            java.nio.file.Files.deleteIfExists(record);
            return refused.why();
        }
        return refused.why() + "; it did not end, so its record " + record + " is kept";
    }

    /** Leaves the helpers to the task: from here they outlive this process, however it ends. */
    void handOn() {
        synchronized (this) {
            handedOn = true;
        }
        teardown.close();
    }

    /** Ends what was started, unless the task was handed on. */
    synchronized void interrupted() {
        if (handedOn) {
            return;
        }
        interrupted = true;
        HelperPid.endAll(
                started, context.limits().machines(GateWiring.HELPER_GRACE), context.limits());
    }

    /** Ends the helpers of a task that was not handed on, whatever its start failed with. */
    @Override
    public void close() {
        teardown.close();
    }
}
