package org.fuin.porelo.app.gate;

import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Review} asks.
 *
 * @param project The project's name; "" when the call named none.
 * @param upstream The upstream, or {@code null} when the call sent no string.
 * @param repository The repository, or {@code null} when the call sent no string.
 * @param name The pending push; "" when the call sent no string.
 * @param against The base to compare with, or {@code null} when the call sent no string.
 * @param ignoreLineEndings The line-ending switch, or {@code null} when the call sent no boolean.
 */
public record ReviewRequest(
        String project,
        @Nullable String upstream,
        @Nullable String repository,
        String name,
        @Nullable String against,
        @Nullable Boolean ignoreLineEndings)
        implements GateNaming {

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static ReviewRequest from(final Map<String, Object> fields) {
        return new ReviewRequest(
                RequestFields.text(fields, "project"),
                RequestFields.optionalText(fields, "upstream"),
                RequestFields.optionalText(fields, "repository"),
                RequestFields.text(fields, "name"),
                RequestFields.optionalText(fields, "against"),
                RequestFields.optionalFlag(fields, "ignoreLineEndings"));
    }

    /**
     * Returns the base the call names.
     *
     * @return It as sent, or {@code null} when it named none or a blank one: the default base.
     */
    public @Nullable String namedBase() {
        return against == null || against.isBlank() ? null : against;
    }

    /**
     * Returns whether whitespace at line endings is ignored.
     *
     * @return True only when the call said so.
     */
    public boolean ignoringLineEndings() {
        return Boolean.TRUE.equals(ignoreLineEndings);
    }

    /**
     * Returns the same request comparing with another base, as a guard that resolved the one named
     * hands it on: the commit it checked, never the name again.
     *
     * @param base The base.
     * @return The request.
     */
    public ReviewRequest withAgainst(final String base) {
        return new ReviewRequest(project, upstream, repository, name, base, ignoreLineEndings);
    }
}
