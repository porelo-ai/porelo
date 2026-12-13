package org.fuin.porelo.app.gate;

import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call names to open a gate: the project, the repository and an upstream to gate against.
 *
 * <p>Each is read leniently, as the gate's methods have always read them; the upstream is judged
 * only once the project is known, where the gate is opened, so a call naming no project is told
 * that first.
 */
public interface GateNaming {

    /**
     * Returns the project's name.
     *
     * @return It, "" when the call named none.
     */
    String project();

    /**
     * Returns the upstream the call names.
     *
     * @return It, or {@code null} when the call sent no string.
     */
    @Nullable String upstream();

    /**
     * Returns the repository the call names.
     *
     * @return It, or {@code null} when the call sent no string.
     */
    @Nullable String repository();

    /**
     * Returns the repository as the gate is opened for it.
     *
     * @return Its name, "" for the project's own.
     */
    default String repositoryName() {
        final String repository = repository();
        return repository == null ? "" : repository;
    }

    /**
     * Returns the upstream to gate against, refusing one git would read as an option.
     *
     * @return It, or {@code null} for the repository's own.
     * @throws BadRequest Naming {@code upstream} for a value that starts with a dash.
     */
    default @Nullable String upstreamAddress() {
        final String upstream = upstream();
        if (upstream == null) {
            return null;
        }
        final String address = RequestFields.address(upstream, "upstream");
        return address.isEmpty() ? null : address;
    }
}
