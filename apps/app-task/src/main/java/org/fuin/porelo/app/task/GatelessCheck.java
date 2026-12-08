package org.fuin.porelo.app.task;

import java.util.List;
import org.fuin.porelo.wire.TaskMode;

/**
 * Refuses a gated task whose gate did not open: it would reach nothing it asked for.
 *
 * <p>Nothing is written, so nothing is undone.
 */
final class GatelessCheck implements LaunchStep<GateToCheck, GateChecked> {

    /** {@inheritDoc} */
    @Override
    public StepOutcome<GateChecked> run(final GateToCheck input, final StartNotices notices) {
        final boolean gateless = input.gated() && !input.opened();
        // Every mode: a shell without a gate cannot reach the host services either.
        final String hostServices =
                gateless ? StartCheck.hostServicesWithoutAGate(input.project()) : null;
        if (hostServices != null) {
            return refused(
                    "nothing was created; "
                            + hostServices
                            + ", since it did not open: fix what is said above");
        }
        // No shell offered in its place: a shell without a gate has an empty workspace and fixes
        // nothing about what stopped the gate, which is said above.
        if (gateless && input.mode() != TaskMode.SHELL) {
            // An agent's work leaves through the gate. Started without one, it has an empty
            // workspace and nowhere to hand back what it does - which is how a task in 'default'
            // whose origin was over ssh started, worked on nothing and said exit 0. A shell,
            // which a person drives, still starts.
            return refused(
                    "nothing was created; the agent would work in an empty workspace with nowhere to"
                            + " hand its work back. Fix what is said above, or '--attach shell' starts a shell without"
                            + " a gate");
        }
        return new StepOutcome.GoOn<>(new GateChecked());
    }

    private static StepOutcome<GateChecked> refused(final String line) {
        return new StepOutcome.Refused<>(
                new StartResult.Refused(StartRefusal.GATE_NOT_OPEN, List.of(line), false));
    }
}
