package org.fuin.porelo.app.egress;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code SetEgress} asks.
 *
 * @param project The project, by name; "" when the call named none.
 * @param repository Which of its repositories the change is asked for, or {@code null} for the
 *     project's own.
 * @param addSets Sets to declare, or {@code null} for none.
 * @param removeSets Sets to take out, or {@code null} for none.
 * @param addDomains Hosts to declare, or {@code null} for none.
 * @param removeDomains Hosts to take out, or {@code null} for none.
 * @param dryRun Whether only to say what the change would be; {@code null} reads as false.
 */
public record SetEgressRequest(
        String project,
        @Nullable String repository,
        @Nullable List<String> addSets,
        @Nullable List<String> removeSets,
        @Nullable List<String> addDomains,
        @Nullable List<String> removeDomains,
        @Nullable Boolean dryRun) {

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request; a list that is no list reads as not sent, a dryRun that is no boolean as
     *     not sent.
     */
    public static SetEgressRequest from(final Map<String, Object> fields) {
        return new SetEgressRequest(
                RequestFields.text(fields, "project"),
                RequestFields.empty(fields, "repository"),
                RequestFields.optionalStrings(fields, "addSets"),
                RequestFields.optionalStrings(fields, "removeSets"),
                RequestFields.optionalStrings(fields, "addDomains"),
                RequestFields.optionalStrings(fields, "removeDomains"),
                RequestFields.optionalFlag(fields, "dryRun"));
    }

    /**
     * The change asked for, a list not sent read as empty.
     *
     * @return The change.
     */
    public EgressControl.Change change() {
        return new EgressControl.Change(
                orNone(addSets), orNone(removeSets), orNone(addDomains), orNone(removeDomains));
    }

    /**
     * Whether the call asks only for a preview.
     *
     * @return True only for a dryRun sent as {@code true}.
     */
    public boolean preview() {
        return Boolean.TRUE.equals(dryRun);
    }

    private static List<String> orNone(final @Nullable List<String> names) {
        return names == null ? List.of() : names;
    }
}
