package org.fuin.porelo.core.process;

import java.time.Duration;
import org.fuin.porelo.wire.LimitFactors;

/**
 * How long a repository's host may take for its first answer: a host that takes a connection and
 * then stays silent is left out after it. It never holds for the transfer after an answer, since a
 * host that has answered is not silent.
 */
public final class FirstAnswer {

    /** The limit before any factor. */
    public static final Duration LIMIT = Duration.ofSeconds(30);

    private FirstAnswer() {}

    /**
     * Returns the limit of an account.
     *
     * @param limits The account's factors.
     * @return {@link #LIMIT} under {@code services}.
     */
    public static Duration limit(final LimitFactors limits) {
        return limits.services(LIMIT);
    }
}
