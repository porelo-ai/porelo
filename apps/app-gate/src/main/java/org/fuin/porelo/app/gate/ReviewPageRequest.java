package org.fuin.porelo.app.gate;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code ReviewPage} asks.
 *
 * @param project The project's name; "" when the call named none.
 * @param upstream The upstream, or {@code null} when the call sent no string.
 * @param repository The repository, or {@code null} when the call sent no string.
 * @param name The pending push; "" when the call sent no string.
 * @param commit The commit Review answered, as sent; "" when the call sent no string.
 * @param against The base Review read with: "" or a full commit.
 * @param ignoreLineEndings The switch Review read with.
 * @param part Which part is paged: one of {@link #PARTS}.
 * @param from Where the page starts.
 */
public record ReviewPageRequest(
        String project,
        @Nullable String upstream,
        @Nullable String repository,
        String name,
        String commit,
        String against,
        boolean ignoreLineEndings,
        String part,
        int from)
        implements GateNaming {

    /** The parts a review is paged in, in the order a reply holds them. */
    public static final List<String> PARTS = List.of("files", "commits", "log", "diff");

    /** A full commit id, as a page takes its base. */
    private static final Pattern FULL_COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming, in this order, a part not paged, a position that is absent or no
     *     whole number, a base that is neither "" nor a full commit, or a switch that is no
     *     boolean.
     */
    public static ReviewPageRequest from(final Map<String, Object> fields) {
        final String part = RequestFields.text(fields, "part");
        if (!PARTS.contains(part)) {
            throw new BadRequest("part");
        }
        final Integer from = RequestFields.optionalInt(fields, "from");
        if (from == null) {
            throw new BadRequest("from");
        }
        // Required, never a default resolved again: the pages are of the base and the switch
        // Review read with, whatever has moved since.
        if (!(fields.get("against") instanceof String against)
                || !(against.isEmpty() || FULL_COMMIT.matcher(against).matches())) {
            throw new BadRequest("against");
        }
        if (!(fields.get("ignoreLineEndings") instanceof Boolean ignoreLineEndings)) {
            throw new BadRequest("ignoreLineEndings");
        }
        return new ReviewPageRequest(
                RequestFields.text(fields, "project"),
                RequestFields.optionalText(fields, "upstream"),
                RequestFields.optionalText(fields, "repository"),
                RequestFields.text(fields, "name"),
                RequestFields.text(fields, "commit"),
                against,
                ignoreLineEndings,
                part,
                from);
    }

    /**
     * Returns the base the pages are of.
     *
     * @return The commit, or {@code null} for the whole history.
     */
    public @Nullable String base() {
        return against.isEmpty() ? null : against;
    }
}
