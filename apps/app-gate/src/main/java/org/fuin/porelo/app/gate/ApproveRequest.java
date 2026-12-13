package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Approve} asks.
 *
 * @param project The project's name; "" when the call named none.
 * @param upstream The upstream, or {@code null} when the call sent no string.
 * @param repository The repository, or {@code null} when the call sent no string.
 * @param name The pending push; "" when the call sent no string.
 * @param branch The branch named, or {@code null} when the call named none, an empty one or no
 *     string: the task's own.
 * @param signed Whether to merge as a signed commit, or {@code null} when the call sent no boolean.
 * @param commit The commit reviewed, as sent, or {@code null} when the call sent no string.
 */
public record ApproveRequest(
        String project,
        @Nullable String upstream,
        @Nullable String repository,
        String name,
        @Nullable String branch,
        @Nullable Boolean signed,
        @Nullable String commit)
        implements GateNaming {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ApproveRequest from(final Map<String, Object> fields) {
        return new ApproveRequest(
                RequestFields.text(fields, "project"),
                RequestFields.optionalText(fields, "upstream"),
                RequestFields.optionalText(fields, "repository"),
                RequestFields.text(fields, "name"),
                RequestFields.empty(fields, "branch"),
                RequestFields.optionalFlag(fields, "signed"),
                RequestFields.optionalText(fields, "commit"));
    }

    /**
     * Returns the commit the person reviewed.
     *
     * @return It stripped, "" when the call named none.
     */
    public String reviewed() {
        return commit == null ? "" : commit.strip();
    }

    /**
     * Returns whether the work is merged as a signed commit.
     *
     * @return True only when the call said so.
     */
    public boolean signing() {
        return Boolean.TRUE.equals(signed);
    }
}
