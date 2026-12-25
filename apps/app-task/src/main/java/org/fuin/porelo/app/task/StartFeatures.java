package org.fuin.porelo.app.task;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.Features;

/**
 * Refuses a start while a part of the installation its task would need is being taken out: the
 * message filter for every task, and the host's forge for a task on a host, which holds a token of
 * it. Each is held for the check alone, with no record, as {@code doc/feature-locks.md} allows a
 * hold for one request; the daemon holds them for the task from its next pass on. A feature that is
 * not installed changes nothing here: a task without a filter runs, and nothing it sends leaves.
 */
final class StartFeatures {

    private StartFeatures() {}

    /**
     * Says why a start is refused for a feature being taken out, before anything is made.
     *
     * @param parts The start's ports.
     * @return The refusal, or empty when the start goes on.
     */
    static Optional<StartResult.Refused> refusal(final LaunchParts parts) {
        return refusal(parts.features(), parts.hostForge());
    }

    /**
     * Says why a task is not started for a feature being taken out, before anything is made: for a
     * first start and for one that brings a stopped task back.
     *
     * @param features The machine's feature locks.
     * @param hostForge Whether the task runs on a host, which holds a token of its forge; it throws
     *     the host's refusal when that cannot be read, which refuses the start.
     * @return The refusal, or empty when the start goes on.
     */
    static Optional<StartResult.Refused> refusal(
            final FeatureLocks features, final java.util.function.BooleanSupplier hostForge) {
        final Optional<StartResult.Refused> filter =
                check(
                        features,
                        Features.FILTER,
                        StartRefusal.FILTER_BEING_TAKEN_OUT,
                        "the message filter");
        if (filter.isPresent()) {
            return filter;
        }
        final boolean onHost;
        try {
            onHost = hostForge.getAsBoolean();
        } catch (HostPerson.Refused ex) {
            // Fail closed: a task is not started where whether it runs on a host is unknown.
            return Optional.of(
                    new StartResult.Refused(
                            StartRefusal.HOST_REFUSED,
                            List.of(String.valueOf(ex.getMessage())),
                            true));
        }
        if (!onHost) {
            return filter;
        }
        return check(
                features, Features.FORGE, StartRefusal.FORGE_BEING_TAKEN_OUT, "this host's forge");
    }

    /**
     * Holds a feature for the check alone and says whether it is being taken out.
     *
     * @param locks The machine's feature locks.
     * @param feature The feature.
     * @param reason The refusal while it is being taken out.
     * @param named What a person reads for it.
     * @return The refusal, or empty when it is not being taken out.
     */
    static Optional<StartResult.Refused> check(
            final FeatureLocks locks,
            final String feature,
            final StartRefusal reason,
            final String named) {
        final FeatureLocks.RequestOutcome outcome;
        try {
            outcome = locks.forRequest(feature);
        } catch (IOException ex) {
            // Fail closed: a removal that cannot be ruled out is not started under.
            return Optional.of(
                    new StartResult.Refused(
                            StartRefusal.START_FAILED,
                            List.of(
                                    "whether "
                                            + named
                                            + " is being taken out cannot be checked: "
                                            + ex.getMessage()),
                            true));
        }
        return switch (outcome) {
            case FeatureLocks.ForRequest held -> {
                try {
                    held.lock().close();
                } catch (Exception ex) {
                    // Closing the descriptor lets the lock go whatever it says.
                }
                yield Optional.empty();
            }
            case FeatureLocks.NotInstalled _ -> Optional.empty();
            case FeatureLocks.BeingTakenOut _ ->
                    Optional.of(
                            new StartResult.Refused(
                                    reason,
                                    List.of(
                                            named
                                                    + " is being taken out of this installation;"
                                                    + " nothing was made, start the task again"
                                                    + " once that removal has ended"),
                                    true));
        };
    }
}
