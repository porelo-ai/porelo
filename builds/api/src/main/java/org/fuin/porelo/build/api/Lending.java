package org.fuin.porelo.build.api;

/** Holds the destination of a lent token for the whole call, or refuses before it is sent. */
@FunctionalInterface
public interface Lending {

    /**
     * Holds an address while its token is lent.
     *
     * @param address The instance or the address the call names; empty for the public API.
     * @return What releases the hold; closing it never throws.
     * @throws LendingRefused When no token may be sent to this address.
     */
    Held hold(String address);

    /** A hold whose release never throws. */
    @FunctionalInterface
    interface Held extends AutoCloseable {
        @Override
        void close();
    }
}
