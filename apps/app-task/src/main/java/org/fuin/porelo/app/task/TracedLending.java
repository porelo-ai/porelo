package org.fuin.porelo.app.task;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.fuin.porelo.gate.GitCredentials;

/**
 * Lends what another does, and remembers for which addresses everything lent was an access whose
 * change {@link AccessStamp} shows.
 */
public final class TracedLending implements GitCredentials {

    private final GitCredentials lending;

    private final Set<String> asked = ConcurrentHashMap.newKeySet();

    private final Set<String> untraced = ConcurrentHashMap.newKeySet();

    /**
     * Constructor.
     *
     * @param lending What lends.
     */
    public TracedLending(final GitCredentials lending) {
        this.lending = lending;
    }

    @Override
    public Lease forUrl(final String url) {
        return noted(url, () -> lending.forUrl(url));
    }

    @Override
    public Lease forPush(final String url) {
        return noted(url, () -> lending.forPush(url));
    }

    private Lease noted(final String url, final java.util.function.Supplier<Lease> lend) {
        asked.add(url);
        boolean traced = false;
        try {
            final Lease lease = lend.get();
            traced = lease.traced();
            return lease;
        } finally {
            if (!traced) {
                untraced.add(url);
            }
        }
    }

    /**
     * Tells whether everything lent for an address so far was traced.
     *
     * @param url The address.
     * @return Whether it was; {@code false} for an address nothing was asked for.
     */
    public boolean traced(final String url) {
        return asked.contains(url) && !untraced.contains(url);
    }
}
