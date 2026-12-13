package org.fuin.porelo.app.egress;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code NarrowTask} asks.
 *
 * @param task The running task, by name.
 * @param domains Names to take back.
 * @param scope How far the change goes.
 * @param dryRun Whether only to say what would change; {@code null} reads as false.
 */
public record NarrowTaskRequest(
        String task, List<String> domains, RunningEgress.Scope scope, @Nullable Boolean dryRun) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws ScopeMissing For a scope sent as "".
     * @throws BadRequest Naming the first field that is missing or of another type, or a scope that
     *     names none.
     */
    public static NarrowTaskRequest from(final Map<String, Object> fields) {
        final RunningEgress.Scope scope =
                RunningEgress.Scope.said(RequestFields.text(fields, "scope"));
        return new NarrowTaskRequest(
                RequestFields.text(fields, "task"),
                RequestFields.strings(fields, "domains"),
                scope,
                RequestFields.optionalFlag(fields, "dryRun"));
    }

    /**
     * Whether the call asks only for a preview.
     *
     * @return True only for a dryRun sent as {@code true}.
     */
    public boolean preview() {
        return Boolean.TRUE.equals(dryRun);
    }
}
