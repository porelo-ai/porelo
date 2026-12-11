package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * What a task that reads another task's work is answered on its own endpoint: only what concerns
 * itself and the push that is its place, never the name, prompt, branch or commit id of another
 * task of its project.
 *
 * <p>Whether the caller reads another's work is asked at each reply, from its record as it reads
 * then, and a record that is missing or cannot be read counts as a reader. A task that works on its
 * own is answered as before.
 *
 * <p>A push of the same name in another repository of the project shows to a reader as a blanked
 * row, as the push it reads does: the name is all the events say of a push.
 */
final class ReaderCuts {

    /** The methods whose answers name other tasks of the caller's project. */
    static final Set<String> METHODS =
            Set.of("List", "Watch", "Events", "Arrivals", "Prompts", "Talk", "Authorizations");

    /** The events a push's place is told by: the push's name is the row's task. */
    private static final Set<String> PLACE_KINDS = Set.of("rejected", "arrived");

    /** The events of a task's own whose detail names another task or a commit. */
    private static final Set<String> NAMING_KINDS = Set.of("rejected", "started", "arrived");

    private ReaderCuts() {}

    /**
     * Returns replies that cut each answer of a method to what a reader may see, and pass it whole
     * for a task that works on its own.
     *
     * @param context The machine.
     * @param caller The calling task, as its socket established it for the call.
     * @param method The method, without the interface; one of {@link #METHODS}.
     * @param replies Where the cut replies go.
     * @return The replies to answer through.
     */
    static VarlinkServer.Replies of(
            final PoreloContext context,
            final org.fuin.porelo.wire.varlink.Caller.Task caller,
            final String method,
            final VarlinkServer.Replies replies) {
        final String task = caller.task();
        return new VarlinkServer.Replies() {
            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                if (!reads(context, task)) {
                    replies.more(parameters);
                    return;
                }
                final Map<String, Object> cut = cut(context, task, method, parameters);
                if (cut != null) {
                    replies.more(cut);
                }
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                if (!reads(context, task)) {
                    replies.last(parameters);
                    return;
                }
                final Map<String, Object> cut = cut(context, task, method, parameters);
                replies.last(cut != null ? cut : Map.of());
            }

            @Override
            public boolean streaming() {
                return replies.streaming();
            }

            @Override
            public boolean open() {
                return replies.open();
            }
        };
    }

    /**
     * Whether the caller reads another's work. Only a record that is read and says the task works
     * on its own lets an answer pass whole; a record that is missing, as a removal leaves it, or
     * cannot be read counts as a reader.
     */
    private static boolean reads(final PoreloContext context, final String caller) {
        try {
            final TaskParts parts = RunPlace.recordedParts(context, caller);
            return parts == null || parts.readsAnothersWork();
        } catch (RuntimeException unreadable) {
            return true;
        }
    }

    /** The place the caller's start recorded, read once per reply; {@code null} when none reads. */
    private static @Nullable RunPlace placeOf(final PoreloContext context, final String caller) {
        try {
            return RunPlace.recordedPlace(context, caller);
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    /** Returns the answer cut for a reader, or {@code null} for a streamed row it may not see. */
    private static @Nullable Map<String, Object> cut(
            final PoreloContext context,
            final String caller,
            final String method,
            final Map<String, Object> reply) {
        final RunPlace place = placeOf(context, caller);
        return switch (method) {
            case "List", "Watch" -> tasks(caller, reply);
            case "Arrivals" -> arrivals(place, reply);
            default -> rows(place, caller, "Events".equals(method), reply);
        };
    }

    /** The keys of a List or Watch answer are known; nothing else of the reply is passed. */
    private static Map<String, Object> tasks(final String caller, final Map<String, Object> reply) {
        final Map<String, Object> answer = new LinkedHashMap<>();
        // Names of containers the person's records do not recognize are other tasks'.
        answer.put("unrecognized", List.of());
        answer.put(
                "tasks",
                reply.get("tasks") instanceof List<?> tasks
                        ? tasks.stream()
                                .filter(
                                        row ->
                                                row instanceof Map<?, ?> each
                                                        && caller.equals(each.get("name")))
                                .toList()
                        : List.of());
        return answer;
    }

    /**
     * The keys of an Arrivals answer are known; the entries are those of the pinned push. The
     * base's entries lose ref and signer, which name whoever pushed that earlier commit.
     */
    private static Map<String, Object> arrivals(
            final @Nullable RunPlace place, final Map<String, Object> reply) {
        final Map<String, Object> answer = new LinkedHashMap<>();
        for (final String key : List.of("state", "why")) {
            if (reply.containsKey(key)) {
                answer.put(key, reply.get(key));
            }
        }
        final RunPlace.Pin pin =
                place == null || place.pullRequest() != null ? null : place.pinned();
        final List<Object> kept = new java.util.ArrayList<>();
        if (pin != null && reply.get("entries") instanceof List<?> entries) {
            for (final Object entry : entries) {
                if (entry instanceof Map<?, ?> each
                        && each.get("commit") instanceof String commit) {
                    if (commit.equals(pin.head())) {
                        kept.add(copy(each));
                    } else if (commit.equals(pin.base())) {
                        final Map<String, Object> based = copy(each);
                        based.remove("ref");
                        based.remove("signer");
                        kept.add(based);
                    }
                }
            }
        }
        answer.put("entries", kept);
        return answer;
    }

    /** Cuts a row, or the {@code events} list of a last answer, to the caller's own. */
    private static @Nullable Map<String, Object> rows(
            final @Nullable RunPlace place,
            final String caller,
            final boolean events,
            final Map<String, Object> reply) {
        if (reply.get("events") instanceof List<?> rows) {
            final Map<String, Object> answer = new LinkedHashMap<>(reply);
            answer.put(
                    "events",
                    rows.stream()
                            .map(
                                    row ->
                                            row instanceof Map<?, ?> each
                                                    ? row(place, caller, events, each)
                                                    : null)
                            .filter(java.util.Objects::nonNull)
                            .toList());
            return answer;
        }
        return row(place, caller, events, reply);
    }

    private static @Nullable Map<String, Object> row(
            final @Nullable RunPlace place,
            final String caller,
            final boolean events,
            final Map<?, ?> row) {
        if (!(row.get("task") instanceof String task)) {
            return null;
        }
        // A row's task is a container name, as the caller is; the push's name below is the
        // in-project task name, which is not the container name.
        if (caller.equals(task)) {
            return events && kindIn(row, NAMING_KINDS)
                    ? unchained(withoutDetail(row))
                    : copyOf(events, row);
        }
        if (events
                && kindIn(row, PLACE_KINDS)
                && place != null
                && place.pullRequest() == null
                && task.equals(place.name())) {
            // The push it reads: told, but with no other task's name and no commit id.
            final Map<String, Object> blanked = unchained(withoutDetail(row));
            blanked.put("task", "");
            return blanked;
        }
        return null;
    }

    private static Map<String, Object> copyOf(final boolean events, final Map<?, ?> row) {
        return events ? unchained(copy(row)) : copy(row);
    }

    /**
     * Blanks the hash chain of an event: an unkeyed hash lets a reader test a guess of a detail.
     */
    private static Map<String, Object> unchained(final Map<String, Object> row) {
        for (final String key : List.of("hash", "previous")) {
            if (row.containsKey(key)) {
                row.put(key, "");
            }
        }
        return row;
    }

    private static boolean kindIn(final Map<?, ?> row, final Set<String> kinds) {
        return row.get("kind") instanceof String kind && kinds.contains(kind);
    }

    private static Map<String, Object> copy(final Map<?, ?> row) {
        final Map<String, Object> copy = new LinkedHashMap<>();
        row.forEach((key, value) -> copy.put(String.valueOf(key), value));
        return copy;
    }

    private static Map<String, Object> withoutDetail(final Map<?, ?> row) {
        final Map<String, Object> copy = copy(row);
        if (copy.containsKey("detail")) {
            copy.put("detail", "");
        }
        return copy;
    }
}
