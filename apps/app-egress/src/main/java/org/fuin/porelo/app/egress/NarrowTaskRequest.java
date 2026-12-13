package org.fuin.porelo.app.egress;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code NarrowTask} asks.
 *
 * @param task The running task, by name; "" when the call named none.
 * @param domains Names to take back; empty when the call carried no list.
 * @param scope How far the change goes.
 * @param dryRun Whether only to say what would change; {@code null} reads as false.
 */
public record NarrowTaskRequest(
        String task, List<String> domains, RunningEgress.Scope scope, @Nullable Boolean dryRun) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a dryRun that is no boolean reads as not sent.
     * @throws ScopeMissing For a scope that is empty or no text.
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
