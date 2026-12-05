package org.fuin.porelo.build.api;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Who opened a pull request, from which branch of whose repository, into which branch and when, as
 * the review service answers it beside a pull request's facts and in each listed row. Every field
 * is absent only where the forge does not say; a caller that needs one refuses its absence.
 *
 * @param author The login of the account that opened it.
 * @param authorId That account's id at the forge, which a renamed account keeps.
 * @param branch The head branch's name.
 * @param sourceOwner The owner of the repository the head branch lies in; absent in a list row
 *     whose fork is gone, while a pull request's own read of such a one answers {@code Failed}.
 * @param baseBranch The base branch's name.
 * @param openedAt When it was opened.
 */
public record PullRequestOpening(
        @Nullable String author,
        @Nullable String authorId,
        @Nullable String branch,
        @Nullable String sourceOwner,
        @Nullable String baseBranch,
        @Nullable Instant openedAt) {

    /** A pull request the forge said nothing of its opening about. */
    public static final PullRequestOpening UNKNOWN =
            new PullRequestOpening(null, null, null, null, null, null);

    /** RFC 3339 in UTC, as the contract writes a time: a date, a time, its fraction if any, Z. */
    private static final Pattern UTC =
            Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z");

    /**
     * Refuses a login, an owner or an id that is blank, past its bound or holds a control
     * character, and a branch git would not accept.
     */
    public PullRequestOpening {
        if (author != null && !AdapterText.isPlain(author, ReviewFacts.Account.MOST_LOGIN)) {
            throw new IllegalArgumentException(
                    "the author is blank, past 256 characters or not plain");
        }
        if (authorId != null && !AdapterText.isPlain(authorId, ReviewFacts.Account.MOST_ID)) {
            throw new IllegalArgumentException(
                    "the author's id is blank, past 64 characters or not plain");
        }
        if (sourceOwner != null
                && !AdapterText.isPlain(sourceOwner, ReviewFacts.Account.MOST_LOGIN)) {
            throw new IllegalArgumentException(
                    "the source owner is blank, past 256 characters or not plain");
        }
        if (branch != null && !AdapterText.isBranch(branch)) {
            throw new IllegalArgumentException("the branch is no branch name git accepts");
        }
        if (baseBranch != null && !AdapterText.isBranch(baseBranch)) {
            throw new IllegalArgumentException("the base branch is no branch name git accepts");
        }
    }

    /**
     * Writes the fields given into an answer on the wire, leaving the absent ones out.
     *
     * @param map The answer.
     */
    void putInto(final Map<String, Object> map) {
        if (author != null) {
            map.put("author", author);
        }
        if (authorId != null) {
            map.put("authorId", authorId);
        }
        if (branch != null) {
            map.put("branch", branch);
        }
        if (sourceOwner != null) {
            map.put("sourceOwner", sourceOwner);
        }
        if (baseBranch != null) {
            map.put("baseBranch", baseBranch);
        }
        if (openedAt != null) {
            map.put("openedAt", openedAt.toString());
        }
    }

    /**
     * Reads the opening fields of an answer on the wire.
     *
     * @param map The answer.
     * @return Its opening.
     * @throws IllegalArgumentException When a field is given and is not what the contract says.
     */
    public static PullRequestOpening of(final Map<?, ?> map) {
        return new PullRequestOpening(
                optional(map, "author"),
                optional(map, "authorId"),
                optional(map, "branch"),
                optional(map, "sourceOwner"),
                optional(map, "baseBranch"),
                time(optional(map, "openedAt"), "openedAt"));
    }

    /**
     * Reads a time the contract wrote, refusing one that is no RFC 3339 time in UTC.
     *
     * @param text The time, or {@code null}.
     * @param name The field's name, for the message.
     * @return The time, or {@code null}.
     */
    static @Nullable Instant time(final @Nullable String text, final String name) {
        if (text == null) {
            return null;
        }
        if (!UTC.matcher(text).matches()) {
            throw new IllegalArgumentException(name + " is no RFC 3339 time in UTC");
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException(name + " is no RFC 3339 time in UTC", ex);
        }
    }

    private static @Nullable String optional(final Map<?, ?> map, final String name) {
        final Object value = map.get(name);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw new IllegalArgumentException(name + " is not a string");
        }
        return text;
    }
}
