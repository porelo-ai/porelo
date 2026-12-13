package org.fuin.porelo.app.task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.jspecify.annotations.Nullable;

/**
 * The readings and judgments a task's start and its check share: each reading takes the value a
 * call sent for one field and keeps what its type cannot hold among the values not read, so the
 * start refuses it where and as it refused it before it read records.
 */
final class StartFields {

    /** Members the contract no longer has, refused by name rather than ignored. */
    static final List<String> GONE = List.of("role", "reads", "writeAs");

    private StartFields() {}

    /** Keeps each member the contract no longer has that a call still sent. */
    static void gone(final Map<String, Object> fields, final Map<String, Object> unread) {
        for (final String member : GONE) {
            if (fields.containsKey(member)) {
                unread.put(member, Boolean.TRUE);
            }
        }
    }

    /** Keeps a value sent that its field's type cannot hold, and answers none for it. */
    private static <T> @Nullable T unread(
            final Map<String, Object> unread, final String name, final @Nullable Object sent) {
        if (sent != null) {
            unread.put(name, sent);
        }
        return null;
    }

    static @Nullable String string(
            final Map<String, Object> unread, final String name, final @Nullable Object sent) {
        return sent instanceof String text ? text : unread(unread, name, sent);
    }

    static @Nullable Boolean flag(
            final Map<String, Object> unread, final String name, final @Nullable Object sent) {
        return sent instanceof Boolean value ? value : unread(unread, name, sent);
    }

    /** A whole number within an int. */
    static @Nullable Long wholeInt(
            final Map<String, Object> unread, final String name, final @Nullable Object sent) {
        final var whole = VarlinkNumbers.wholeInt(sent);
        return whole.isPresent() ? Long.valueOf(whole.getAsInt()) : unread(unread, name, sent);
    }

    /** A map whose entries are each taken as text. */
    static @Nullable Map<String, String> texts(
            final Map<String, Object> unread, final String name, final @Nullable Object sent) {
        if (!(sent instanceof Map<?, ?> named)) {
            return unread(unread, name, sent);
        }
        final Map<String, String> texts = new LinkedHashMap<>();
        named.forEach((key, value) -> texts.put(String.valueOf(key), String.valueOf(value)));
        return Collections.unmodifiableMap(texts);
    }

    /** A map of strings to strings, every entry one. */
    static @Nullable Map<String, String> files(
            final Map<String, Object> unread, final String name, final @Nullable Object sent) {
        if (!(sent instanceof Map<?, ?> files)) {
            return unread(unread, name, sent);
        }
        final Map<String, String> read = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> each : files.entrySet()) {
            if (!(each.getKey() instanceof String file)
                    || !(each.getValue() instanceof String text)) {
                return unread(unread, name, sent);
            }
            read.put(file, text);
        }
        return Collections.unmodifiableMap(read);
    }

    /**
     * The values a start hands in: an entry that is no map is passed over, one whose values are not
     * all strings leaves the whole field unread.
     */
    static @Nullable Map<String, ParameterValue> values(
            final Map<String, Object> unread, final String name, final @Nullable Object sent) {
        if (!(sent instanceof Map<?, ?> named)) {
            return unread(unread, name, sent);
        }
        final Map<String, ParameterValue> values = new LinkedHashMap<>();
        for (final Map.Entry<?, ?> each : named.entrySet()) {
            if (!(each.getValue() instanceof Map<?, ?> fields)) {
                continue;
            }
            if (!(fields.get("values") instanceof List<?> listed)
                    || !listed.stream().allMatch(String.class::isInstance)) {
                return unread(unread, name, sent);
            }
            final Object origin = fields.get("origin");
            values.put(
                    String.valueOf(each.getKey()),
                    new ParameterValue(
                            listed.stream().map(String::valueOf).toList(),
                            origin == null || String.valueOf(origin).isBlank()
                                    ? "client"
                                    : String.valueOf(origin)));
        }
        return Collections.unmodifiableMap(values);
    }

    /** Rights by their contract word, every element one. */
    static @Nullable List<Right> rights(
            final Map<String, Object> unread, final String name, final @Nullable Object sent) {
        if (!(sent instanceof List<?> named)) {
            return unread(unread, name, sent);
        }
        final List<Right> rights = new ArrayList<>();
        for (final Object each : named) {
            final Optional<Right> right =
                    each instanceof String word ? Right.named(word) : Optional.empty();
            if (right.isEmpty()) {
                return unread(unread, name, sent);
            }
            rights.add(right.get());
        }
        return List.copyOf(rights);
    }

    /** Names of landed work a task reads, each one a launch can read. */
    static @Nullable List<String> landed(
            final Map<String, Object> unread, final String name, final @Nullable Object sent) {
        if (sent instanceof List<?> list && list.stream().allMatch(String.class::isInstance)) {
            final List<String> names = list.stream().map(String.class::cast).toList();
            if (TaskLaunch.unreadable(names) == null) {
                return names;
            }
        }
        return unread(unread, name, sent);
    }

    /** A place of the shape the contract gives it, with exactly one field set. */
    static @Nullable StartPlace place(
            final Map<String, Object> unread, final String name, final @Nullable Object sent) {
        if (!(sent instanceof Map<?, ?> place)) {
            return unread(unread, name, sent);
        }
        final Object push = place.get("gatePush");
        final Object pullRequest = place.get("pullRequest");
        final Object ownPullRequest = place.get("ownPullRequest");
        final long set =
                java.util.stream.Stream.of(push, pullRequest, ownPullRequest)
                        .filter(java.util.Objects::nonNull)
                        .count();
        if (set != 1) {
            return unread(unread, name, sent);
        }
        if (pullRequest instanceof String url) {
            return new StartPlace(null, url, null);
        }
        if (ownPullRequest instanceof Boolean own) {
            return new StartPlace(null, null, own);
        }
        if (push instanceof Map<?, ?> fields
                && fields.get("name") instanceof String pushName
                && (fields.get("repository") == null || fields.get("repository") instanceof String)
                && (fields.get("commit") == null || fields.get("commit") instanceof String)) {
            return new StartPlace(
                    new StartPlace.GatePush(
                            (String) fields.get("repository"),
                            pushName,
                            (String) fields.get("commit")),
                    null,
                    null);
        }
        return unread(unread, name, sent);
    }

    /** A field whose value of another type is refused where it is judged. */
    static <T> @Nullable T judged(
            final Map<String, Object> unread, final String name, final @Nullable T value) {
        if (unread.containsKey(name)) {
            throw new BadRequest(name);
        }
        return value;
    }

    /**
     * The parts a start or its check names, each member named or absent, with its choice of
     * workspace; a member the contract no longer has is refused by its name.
     */
    static TaskParts.Asked parts(
            final Map<String, Object> unread,
            final @Nullable Boolean projectServices,
            final @Nullable List<Right> rights,
            final @Nullable List<String> readLanded,
            final boolean noGate,
            final boolean readOnly,
            final boolean allRepositories,
            final boolean noAgent) {
        for (final String member : GONE) {
            judged(unread, member, null);
        }
        judged(unread, "projectServices", projectServices);
        final @Nullable Set<Right> named =
                judged(unread, "rights", rights) == null ? null : EnumSet.noneOf(Right.class);
        if (named != null && rights != null) {
            named.addAll(rights);
        }
        return new TaskParts.Asked(
                // Named, and none: a start without an agent holds no right, which Start refuses
                // beside it before this.
                noAgent && named == null ? EnumSet.noneOf(Right.class) : named,
                judged(unread, "readLanded", readLanded),
                projectServices,
                noGate,
                readOnly,
                allRepositories,
                noAgent);
    }

    /** The values handed in, as the project reads them; refused when one is malformed. */
    static Map<String, Parameters.Given> given(
            final Map<String, Object> unread, final @Nullable Map<String, ParameterValue> values) {
        if (unread.get("parameters") instanceof Map<?, ?>) {
            throw new BadRequest("parameters");
        }
        final Map<String, Parameters.Given> given = new LinkedHashMap<>();
        if (values != null) {
            values.forEach(
                    (name, value) ->
                            given.put(name, new Parameters.Given(value.values(), value.origin())));
        }
        return given;
    }

    /**
     * A text that becomes an argument of another program, refused when it would be read there as an
     * option.
     */
    static String address(final String name, final @Nullable String value) {
        final String text = text(value);
        if (text.startsWith("-")) {
            throw new BadRequest(name);
        }
        return text;
    }

    static String text(final @Nullable String value) {
        return value == null ? "" : value;
    }

    static @Nullable String orNull(final @Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    static boolean on(final @Nullable Boolean flag) {
        return Boolean.TRUE.equals(flag);
    }

    /** The values not read, without the fields named. */
    static Map<String, Object> without(final Map<String, Object> unread, final String... names) {
        final Map<String, Object> kept = new LinkedHashMap<>(unread);
        for (final String name : names) {
            kept.remove(name);
        }
        return Collections.unmodifiableMap(kept);
    }
}
