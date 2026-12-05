package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.IdlCutter.cut;
import static org.fuin.porelo.daemon.McpTaskSockets.checked;
import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;
import static org.fuin.porelo.daemon.TaskRightsPolicy.noSuchPush;
import static org.fuin.porelo.daemon.TaskRightsPolicy.readsTheRun;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.TaskIdentities;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * Narrows the replies a task is given to what it owns: its own project, prompts, rows and tasks,
 * never what another task said or wrote.
 */
final class ReplyFilters {

    private ReplyFilters() {}

    /**
     * Returns replies that keep, of the pushes {@code Pending} lists, only the one at a place, and
     * of a pinned place only the commit it is pinned to.
     *
     * @param place The caller's place at this gate, or {@code null} for none: no row is kept.
     * @param replies Where the cut replies go.
     * @return The replies to answer through.
     */
    static VarlinkServer.Replies onlyAt(
            final @Nullable RunPlace place, final VarlinkServer.Replies replies) {
        return new VarlinkServer.Replies() {
            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                replies.more(cut(parameters));
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                replies.last(cut(parameters));
            }

            @Override
            public boolean streaming() {
                return replies.streaming();
            }

            @Override
            public boolean open() {
                return replies.open();
            }

            private Map<String, Object> cut(final Map<String, Object> parameters) {
                final Map<String, Object> answer = new LinkedHashMap<>(parameters);
                if (parameters.get("pending") instanceof List<?> rows) {
                    answer.put("pending", rows.stream().filter(this::at).toList());
                }
                return answer;
            }

            private boolean at(final Object row) {
                if (place == null || !(row instanceof Map<?, ?> push)) {
                    return false;
                }
                final RunPlace.Pin pin = place.pinned();
                return place.name().equals(push.get("name"))
                        && (pin == null || pin.head().equals(push.get("commit")));
            }
        };
    }

    /**
     * Returns replies that send a review only of the commit checked: one the push moved to since is
     * refused as {@code NoSuchPush} rather than shown.
     */
    static VarlinkServer.Replies ofCommit(final String head, final VarlinkServer.Replies replies) {
        return new VarlinkServer.Replies() {
            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                replies.more(checked(parameters));
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                replies.last(checked(parameters));
            }

            @Override
            public boolean streaming() {
                return replies.streaming();
            }

            @Override
            public boolean open() {
                return replies.open();
            }

            private Map<String, Object> checked(final Map<String, Object> parameters) {
                if (parameters.get("commit") instanceof String commit && !head.equals(commit)) {
                    throw noSuchPush();
                }
                return parameters;
            }
        };
    }

    /**
     * Returns a start's parameters with the name the endpoint settled for it.
     *
     * @param parameters What the start carries.
     * @param name The task's name, as given or as the endpoint picked it.
     * @param unnamed Whether the start carried no name, so the endpoint picked it.
     * @return A copy, marked as named by nobody when the endpoint picked the name.
     */
    static Map<String, Object> settled(
            final Map<String, Object> parameters, final String name, final boolean unnamed) {
        final Map<String, Object> held = new LinkedHashMap<>(parameters);
        held.put("task", name);
        if (unnamed) {
            // Picked here, not given: the started task shows its short name.
            held.put(TaskRequestMapper.UNNAMED, new TaskRequestMapper.Own(true));
        }
        return held;
    }

    /**
     * What a listed task carries of what its run said, which Logs and Tail read: the file it handed
     * back among it.
     */
    private static final Set<String> WHAT_IT_SAID =
            Set.of("lastMessage", "agentEnded", "ended", "result");

    /**
     * What a listed task carries of what its agent wrote and every row has, sent as 0 instead: the
     * number of its last report, which says the task wrote something.
     */
    private static final Set<String> WHAT_IT_WROTE = Set.of("reports");

    private static Object withoutWhatItSaid(final Object task) {
        final Map<Object, Object> kept = new LinkedHashMap<>((Map<?, ?>) task);
        kept.keySet().removeAll(WHAT_IT_SAID);
        for (final String field : WHAT_IT_WROTE) {
            kept.replace(field, 0L);
        }
        return kept;
    }

    /** What a start's replies carry of its run, which Logs and Tail read. */
    private static final Set<String> THE_RUN =
            Set.of("runLine", "result", "resultKind", "resultCut");

    /**
     * Returns replies without what a start says of its run.
     *
     * @param replies Where the replies go.
     * @return The replies to answer through.
     */
    static VarlinkServer.Replies withoutTheRun(final VarlinkServer.Replies replies) {
        return new VarlinkServer.Replies() {
            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                if (parameters.containsKey("runLine")) {
                    return;
                }
                replies.more(cut(parameters));
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                replies.last(cut(parameters));
            }

            @Override
            public boolean streaming() {
                return replies.streaming();
            }

            @Override
            public boolean open() {
                return replies.open();
            }

            private Map<String, Object> cut(final Map<String, Object> parameters) {
                final Map<String, Object> answer = new LinkedHashMap<>(parameters);
                answer.keySet().removeAll(THE_RUN);
                return answer;
            }
        };
    }

    /**
     * Returns replies that keep, of a list of tasks, those of one project alone.
     *
     * @param project The caller's project.
     * @param replies Where the cut replies go.
     * @return The replies to answer through.
     */
    static VarlinkServer.Replies ownProject(
            final PoreloContext context,
            final String project,
            final VarlinkServer.Replies replies) {
        return ownProject(context, project, true, replies);
    }

    /**
     * Returns replies that pass, of the clearance questions and answers of every task, only those
     * of one project's tasks: a task's question names where it tried to go, its project and its
     * name, and none of it is another project's to read.
     *
     * @param context Where the tasks' records are.
     * @param project The caller's project.
     * @param replies Where the kept events go.
     * @return The replies to answer through.
     */
    static VarlinkServer.Replies ownPrompts(
            final PoreloContext context,
            final String project,
            final VarlinkServer.Replies replies) {
        return new VarlinkServer.Replies() {
            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                if (ours(parameters)) {
                    replies.more(parameters);
                }
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                replies.last(ours(parameters) ? parameters : Map.of());
            }

            @Override
            public boolean streaming() {
                return replies.streaming();
            }

            @Override
            public boolean open() {
                return replies.open();
            }

            private boolean ours(final Map<String, Object> event) {
                // By the task's own record, not the project the event says: the watcher writes
                // that from what its start was told.
                return event.get("task") instanceof String task
                        && new TaskIdentities(context).lookup(task, project)
                                instanceof TaskIdentities.Found;
            }
        };
    }

    /**
     * Returns replies that keep, of a list of tasks, those of one project alone, and without what a
     * run said where the section allows no reading of it. A Watch reply the cut leaves as the last
     * one sent is not sent again: a change the caller may not see, another project's or what
     * another task wrote, would otherwise reach it as a notification, which counts them.
     *
     * @param project The caller's project.
     * @param readsTheRun Whether the section allows Logs or Tail.
     * @param replies Where the cut replies go.
     * @return The replies to answer through.
     */
    static VarlinkServer.Replies ownProject(
            final PoreloContext context,
            final String project,
            final boolean readsTheRun,
            final VarlinkServer.Replies replies) {
        return new VarlinkServer.Replies() {
            private @Nullable String sent;

            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                final Map<String, Object> answer = cut(parameters);
                // Compared as the daemon's Watch compares, without what changes on its own.
                final String settled = settled(answer);
                if (settled.equals(sent)) {
                    return;
                }
                sent = settled;
                replies.more(answer);
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                replies.last(cut(parameters));
            }

            @Override
            public boolean streaming() {
                return replies.streaming();
            }

            @Override
            public boolean open() {
                return replies.open();
            }

            private Map<String, Object> cut(final Map<String, Object> parameters) {
                final Map<String, Object> answer = new LinkedHashMap<>(parameters);
                if (parameters.get("tasks") instanceof List<?> tasks) {
                    answer.put(
                            "tasks",
                            tasks.stream()
                                    .filter(
                                            task ->
                                                    task instanceof Map<?, ?> each
                                                            && project.equals(each.get("project"))
                                                            && each.get("name")
                                                                    instanceof String name
                                                            && new TaskIdentities(context)
                                                                            .lookup(name, project)
                                                                    instanceof TaskIdentities.Found)
                                    .map(task -> readsTheRun ? task : withoutWhatItSaid(task))
                                    .toList());
                }
                if (parameters.get("unrecognized") instanceof List<?> names) {
                    // Unrecognized ownership cannot authorize visibility on a task socket.
                    answer.put("unrecognized", List.of());
                }
                return answer;
            }
        };
    }

    /** Returns a reply of tasks as Watch compares it, without what changes on its own. */
    static String settled(final Map<String, Object> answer) {
        final Map<String, Object> settled = new LinkedHashMap<>(answer);
        if (answer.get("tasks") instanceof List<?> tasks) {
            settled.put(
                    "tasks",
                    tasks.stream()
                            .map(
                                    task -> {
                                        final Map<String, Object> row = new LinkedHashMap<>();
                                        if (task instanceof Map<?, ?> fields) {
                                            fields.forEach(
                                                    (key, value) ->
                                                            row.put(String.valueOf(key), value));
                                        }
                                        return WireRows.withoutAge(row);
                                    })
                            .toList());
        }
        return org.fuin.porelo.wire.Json.write(settled);
    }

    /**
     * Returns replies that keep, of a list of projects, the caller's own alone.
     *
     * @param project The caller's project.
     * @param replies Where the cut replies go.
     * @return The replies to answer through.
     */
    static VarlinkServer.Replies ownProjectRows(
            final String project, final VarlinkServer.Replies replies) {
        return new VarlinkServer.Replies() {
            private @Nullable Map<String, Object> sent;

            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                // A change of another project leaves the caller's row as it was: sent again, it
                // would tell the task that something changed where it may not look.
                final Map<String, Object> answer = cut(parameters);
                if (!answer.equals(sent)) {
                    sent = answer;
                    replies.more(answer);
                }
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                replies.last(cut(parameters));
            }

            @Override
            public boolean streaming() {
                return replies.streaming();
            }

            @Override
            public boolean open() {
                return replies.open();
            }

            private Map<String, Object> cut(final Map<String, Object> parameters) {
                final Map<String, Object> answer = new LinkedHashMap<>(parameters);
                if (parameters.get("projects") instanceof List<?> projects) {
                    answer.put(
                            "projects",
                            projects.stream()
                                    .filter(
                                            row ->
                                                    row instanceof Map<?, ?> each
                                                            && project.equals(each.get("name")))
                                    .toList());
                }
                return answer;
            }
        };
    }

    /**
     * Returns replies that keep only the rows one test allows: each streamed row, and each row of
     * the list a last answer carries under {@code events}.
     *
     * @param kept Whether a row stays.
     * @param replies Where the cut replies go.
     * @return The replies to answer through.
     */
    static VarlinkServer.Replies ownRows(
            final java.util.function.Predicate<Map<?, ?>> kept,
            final VarlinkServer.Replies replies) {
        return new VarlinkServer.Replies() {
            @Override
            public void more(final Map<String, Object> parameters) throws IOException {
                if (kept.test(parameters)) {
                    replies.more(parameters);
                }
            }

            @Override
            public void last(final Map<String, Object> parameters) throws IOException {
                if (parameters.get("events") instanceof List<?> rows) {
                    final Map<String, Object> answer = new LinkedHashMap<>(parameters);
                    answer.put(
                            "events",
                            rows.stream()
                                    .filter(row -> row instanceof Map<?, ?> each && kept.test(each))
                                    .toList());
                    replies.last(answer);
                } else {
                    replies.last(kept.test(parameters) ? parameters : Map.of());
                }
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
     * Returns whether a row names a task of one project, by the task's identity, not its name. A
     * task found to be the project's stays so, a container's project never changing, so it is not
     * looked up again for each row of a stream; one not found is looked up again, as it may be a
     * task just made.
     *
     * @param context The machine.
     * @param project The caller's project.
     * @return The test.
     */
    static java.util.function.Predicate<Map<?, ?>> ofItsTasks(
            final PoreloContext context, final String project) {
        final TaskIdentities identities = new TaskIdentities(context);
        final Set<String> its = java.util.concurrent.ConcurrentHashMap.newKeySet();
        return row -> {
            if (!(row.get("task") instanceof String task)) {
                return false;
            }
            if (its.contains(task)) {
                return true;
            }
            if (identities.lookup(task, project) instanceof TaskIdentities.Found) {
                its.add(task);
                return true;
            }
            return false;
        };
    }

    static VarlinkException heldFromATask(final String project) {
        return new VarlinkException(
                INTERFACE + ".ProjectNotItsOwn", Map.of("project", "", "own", project));
    }
}
