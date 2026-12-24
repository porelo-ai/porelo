package org.fuin.porelo.app.gate;

import org.fuin.porelo.app.model.TaskBase;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.gate.GitHttpServer;
import org.jspecify.annotations.Nullable;

/**
 * A pass-on that, for a task that goes on in a pull request, sends nothing but to the branch the
 * gate keeps for it, and keeps what did not go for a person. Any other task's push goes through.
 */
final class GoingOnPassing implements GitHttpServer.Upstream {

    private final GitGate gate;

    private final String task;

    private final String branch;

    private final boolean recorded;

    private final GitHttpServer.Upstream own;

    /**
     * Constructor.
     *
     * @param gate The gate.
     * @param task The task it serves.
     * @param branch The branch its pushes are passed on as.
     * @param recorded Whether its command line says that it goes on in a pull request.
     * @param own The pass-on it guards.
     */
    GoingOnPassing(
            final GitGate gate,
            final String task,
            final String branch,
            final boolean recorded,
            final GitHttpServer.Upstream own) {
        this.gate = gate;
        this.task = task;
        this.branch = branch;
        this.recorded = recorded;
        this.own = own;
    }

    /** {@inheritDoc} */
    @Override
    public void refresh() {
        own.refresh();
    }

    /** {@inheritDoc} */
    @Override
    public @Nullable String passOn(final String ref, final String commit) {
        String refused;
        try {
            // Read at each push, never remembered: a record gone or changed stops it.
            final GitGate.GoingOn goingOn = gate.goingOn(task);
            if (goingOn == null && !goesOn()) {
                return own.passOn(ref, commit);
            }
            refused =
                    goingOn == null || !goingOn.branch().equals(branch)
                            ? "the gate does not know the branch this task goes on in"
                            : own.passOn(ref, commit);
        } catch (final RuntimeException ex) {
            refused = "the gate could not pass the work on";
            said(ex);
        }
        if (refused == null) {
            gone(commit);
            return null;
        }
        try {
            gate.keepRefused(task, commit);
            return refused + "; the work is kept at the gate and waits for the person";
        } catch (final RuntimeException ex) {
            said(ex);
            return refused + "; and the gate could not keep the work";
        }
    }

    /** A failed git's words hold this machine's paths and the upstream's: never the agent's. */
    private void said(final RuntimeException ex) {
        ProgramLog.failed(
                "porelo: pushing the work of " + task + ": " + ex.getMessage(),
                "pushing the work of a task failed",
                ex);
    }

    private boolean goesOn() {
        final TaskBase base = TaskBase.waiting(gate.mirror(), task);
        return recorded || base != null && TaskBase.PULL_REQUEST.equals(base.source());
    }

    private void gone(final String commit) {
        try {
            gate.dropRefusedIn(task, commit);
        } catch (final RuntimeException ex) {
            // It went; what still waits is said by the gate and can be rejected.
            ProgramLog.failed(
                    "porelo: work of " + task + " still waits: " + ex.getMessage(),
                    "work that went on still waits at the gate",
                    ex);
        }
    }
}
