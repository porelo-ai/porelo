package org.fuin.porelo.app.task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * The readings and judgments a task's start and its check share: each reading refuses a value of
 * another type than the contract's as the call is read, and keeps a well-typed value its field
 * cannot take among the values not read, so the start refuses it where and as it judges it.
 */
final class StartFields {

    /** Names that are no member of the contract's Start, refused by name rather than ignored. */
    static final List<String> GONE = List.of("role", "reads", "writeAs");

    private StartFields() {}

    /**
     * Refuses a name that is no member of the contract's Start when a call sends it, as {@code
     * null} too, before any other field: a caller that sends it expects a meaning the contract does
     * not give it.
     */
    static void gone(final Map<String, Object> fields) {
        for (final String member : GONE) {
            RequestFields.gone(fields, member);
        }
    }

    /**
     * Keeps a well-typed value its field cannot take, for the start to refuse where it judges it.
     */
    private static <T> @Nullable T unread(
            final Map<String, Object> unread, final String name, final Object sent) {
        unread.put(name, sent);
        return null;
    }

    /**
     * The values a start hands in, each with its values and where they came from; a blank origin is
     * the client's.
     */
    static @Nullable Map<String, ParameterValue> values(
            final Map<String, Object> fields, final String name) {
        final Map<String, ParameterValue> values =
                RequestFields.optionalObjects(
                        fields,
                        name,
                        value -> {
                            final List<String> listed = RequestFields.strings(value, "values");
                            final String origin = RequestFields.text(value, "origin");
                            return new ParameterValue(listed, origin.isBlank() ? "client" : origin);
                        });
        return values == null ? null : Collections.unmodifiableMap(values);
    }

    /** Rights by their contract word, every element one. */
    static @Nullable List<Right> rights(final Map<String, Object> fields, final String name) {
        final List<String> words = RequestFields.optionalStrings(fields, name);
        if (words == null) {
            return null;
        }
        final List<Right> rights = new ArrayList<>();
        for (final String word : words) {
            rights.add(Right.named(word).orElseThrow(() -> new BadRequest(name)));
        }
        return List.copyOf(rights);
    }

    /**
     * Names of landed work a task reads; a list of names a launch cannot read is kept for the start
     * to refuse where it judges it.
     */
    static @Nullable List<String> landed(
            final Map<String, Object> fields, final Map<String, Object> unread, final String name) {
        final List<String> names = RequestFields.optionalStrings(fields, name);
        if (names == null || TaskLaunch.unreadable(names) == null) {
            return names;
        }
        return unread(unread, name, names);
    }

    /** A full commit, as the gate records one. */
    private static final java.util.regex.Pattern COMMIT =
            java.util.regex.Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /**
     * The landed work a task starts on; a task's name or a commit that is none is kept for the
     * start to refuse where it judges it.
     */
    static @Nullable LandedBase fromLanded(
            final Map<String, Object> fields, final Map<String, Object> unread, final String name) {
        final LandedBase base =
                RequestFields.optionalObject(
                        fields,
                        name,
                        landed ->
                                new LandedBase(
                                        RequestFields.text(landed, "task"),
                                        orNull(RequestFields.optionalText(landed, "branch")),
                                        orNull(RequestFields.optionalText(landed, "commit"))));
        if (base == null) {
            return null;
        }
        final boolean reads =
                TaskLaunch.unreadable(List.of(base.task())) == null
                        && (base.commit() == null || COMMIT.matcher(base.commit()).matches());
        return reads ? base : unread(unread, name, base);
    }

    /**
     * The pull request a task goes on in; an address that is none is kept for the start to refuse
     * where it judges it.
     */
    static @Nullable String goesOnIn(
            final Map<String, Object> fields, final Map<String, Object> unread, final String name) {
        final String address = RequestFields.optionalText(fields, name);
        if (address == null) {
            return null;
        }
        try {
            org.fuin.porelo.gate.review.PullRequestRef.of(java.net.URI.create(address));
            return address;
        } catch (final IllegalArgumentException ex) {
            return unread(unread, name, address);
        }
    }

    /**
     * The tasks whose landed work a task reads: those named, and the one whose work it starts on,
     * so it can fetch what that one lands later.
     */
    private static @Nullable List<String> reads(
            final @Nullable List<String> readLanded, final @Nullable LandedBase fromLanded) {
        if (fromLanded == null || readLanded != null && readLanded.contains(fromLanded.task())) {
            return readLanded;
        }
        final List<String> all = new ArrayList<>(readLanded == null ? List.of() : readLanded);
        all.add(fromLanded.task());
        return List.copyOf(all);
    }

    /**
     * A place of the shape the contract gives it; one that sets none or several of its fields is
     * kept for the start to refuse where it judges it.
     */
    static @Nullable StartPlace place(
            final Map<String, Object> fields, final Map<String, Object> unread, final String name) {
        final StartPlace place = RequestFields.optionalObject(fields, name, StartFields::place);
        if (place == null) {
            return null;
        }
        final long set =
                java.util.stream.Stream.of(
                                place.gatePush(), place.pullRequest(), place.ownPullRequest())
                        .filter(java.util.Objects::nonNull)
                        .count();
        return set == 1 ? place : unread(unread, name, place);
    }

    private static StartPlace place(final Map<String, Object> place) {
        return new StartPlace(
                RequestFields.optionalObject(
                        place,
                        "gatePush",
                        push ->
                                new StartPlace.GatePush(
                                        RequestFields.optionalText(push, "repository"),
                                        RequestFields.text(push, "name"),
                                        RequestFields.optionalText(push, "commit"))),
                RequestFields.optionalText(place, "pullRequest"),
                RequestFields.optionalFlag(place, "ownPullRequest"));
    }

    /** The repositories of a new checkout, each of the shape the contract gives it. */
    static @Nullable List<ChosenSource> sources(
            final Map<String, Object> fields, final String name) {
        return RequestFields.optionalObjectList(
                fields,
                name,
                source ->
                        new ChosenSource(
                                RequestFields.address(source, "address"),
                                orNull(RequestFields.optionalText(source, "branch")),
                                orNull(RequestFields.optionalText(source, "directory"))));
    }

    /** Where a new checkout is made. */
    static @Nullable NewCheckout checkout(final Map<String, Object> fields, final String name) {
        return RequestFields.optionalObject(
                fields,
                name,
                checkout ->
                        new NewCheckout(
                                orNull(RequestFields.optionalText(checkout, "folder")),
                                RequestFields.text(checkout, "name")));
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
     * workspace.
     */
    static TaskParts.Asked parts(
            final Map<String, Object> unread,
            final @Nullable Boolean projectServices,
            final @Nullable List<Right> rights,
            final @Nullable List<String> readLanded,
            final @Nullable LandedBase fromLanded,
            final boolean noGate,
            final boolean readOnly,
            final boolean allRepositories,
            final boolean noAgent) {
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
                reads(
                        judged(unread, "readLanded", readLanded),
                        judged(unread, "fromLanded", fromLanded)),
                projectServices,
                noGate,
                readOnly,
                allRepositories,
                noAgent);
    }

    /** The values handed in, as the project reads them. */
    static Map<String, Parameters.Given> given(final @Nullable Map<String, ParameterValue> values) {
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
}
