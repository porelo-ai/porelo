package org.fuin.porelo.wire.adapter;

/**
 * The describe contract every adapter serves first, on its socket and by its {@code describe} mode:
 * which services it offers, the functions it serves of each and the credential kinds each takes.
 * The services themselves are versioned apart, as {@link ServiceContract} names them.
 */
public final class AdapterProtocol {

    /** Varlink interface every adapter serves. */
    public static final String INTERFACE = "org.fuin.porelo.Adapter1";

    /** Returns an {@link AdapterDescription}. */
    public static final String DESCRIBE = INTERFACE + ".Describe";

    private AdapterProtocol() {
        throw new UnsupportedOperationException("Constants");
    }
}
