package org.fuin.porelo.daemon;

import java.nio.file.Path;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.contracts.daemon.common.FirstStartRefused;

/**
 * The readings of a first start, which the projects' {@code FirstStart} and {@code
 * ConfirmFirstStart} and the agents' {@code Ecosystems} share: the lookup, the checkout a call
 * names, and its refusal as the contract's error.
 */
final class FirstStartReadings {

    private FirstStartReadings() {}

    static org.fuin.porelo.app.task.FirstStart firstStart(final PoreloContext context) {
        return new org.fuin.porelo.app.task.FirstStart(
                context, org.fuin.porelo.app.account.EcosystemDetector.INSTALLED);
    }

    /** A daemon has a directory of its own: a relative path would name something else. */
    static Path checkout(final String named) throws org.fuin.porelo.app.task.FirstStart.Refused {
        final Path checkout;
        try {
            checkout = Path.of(named);
        } catch (java.nio.file.InvalidPathException ex) {
            throw new org.fuin.porelo.app.task.FirstStart.Refused(
                    org.fuin.porelo.app.task.FirstStart.Reason.NOT_A_CHECKOUT,
                    "a checkout is named by a path this machine can hold");
        }
        if (!checkout.isAbsolute()) {
            throw new org.fuin.porelo.app.task.FirstStart.Refused(
                    org.fuin.porelo.app.task.FirstStart.Reason.NOT_A_CHECKOUT,
                    "a checkout is named by its absolute path");
        }
        return checkout;
    }

    static FirstStartRefused firstStartRefused(
            final org.fuin.porelo.app.task.FirstStart.Refused refused) {
        return new FirstStartRefused(refused.reason().name(), refused.detail());
    }
}
