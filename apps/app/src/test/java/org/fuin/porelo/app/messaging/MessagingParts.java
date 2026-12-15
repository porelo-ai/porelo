package org.fuin.porelo.app.messaging;

import java.time.Duration;
import org.fuin.porelo.app.mailbox.TransportDirectory;

/**
 * Builds the messaging classes from given parts for a test in another package; the members it calls
 * stay package-private, so main code of another module cannot hand them a stand-in vault, opener,
 * runner or cache.
 */
public final class MessagingParts {

    private MessagingParts() {}

    /**
     * Returns a lifecycle made of the given parts.
     *
     * @param parts The parts, fakes in a test.
     * @param transports Where the adapters are.
     * @return The lifecycle.
     */
    public static TransportLifecycle lifecycle(
            final TransportLifecycle.Parts parts, final TransportDirectory transports) {
        return TransportLifecycle.of(parts, transports);
    }

    /**
     * Returns a message watch made of the given parts, with no review assembly.
     *
     * @param parts The parts, fakes in a test.
     * @param interval How often to look.
     * @return The watch.
     */
    public static MessageWatch watch(final MessageWatch.Parts parts, final Duration interval) {
        return MessageWatch.of(parts, interval);
    }

    /**
     * Returns the conversations made of the given parts.
     *
     * @param parts The parts, fakes in a test.
     * @param transports Where the adapters are.
     * @return The conversations.
     */
    public static TransportConversations conversations(
            final TransportConversations.Parts parts, final TransportDirectory transports) {
        return new TransportConversations(parts, transports);
    }
}
