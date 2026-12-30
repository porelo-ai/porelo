package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.daemon.egress.PromptsAnswer;
import org.fuin.porelo.contracts.daemon.events.Event;
import org.fuin.porelo.contracts.daemon.events.EventsAnswer;
import org.fuin.porelo.contracts.daemon.gate.Arrival;
import org.fuin.porelo.contracts.daemon.gate.ArrivalsAnswer;
import org.fuin.porelo.contracts.daemon.gate.NoSuchPush;
import org.fuin.porelo.contracts.daemon.gate.PendingAnswer;
import org.fuin.porelo.contracts.daemon.gate.ReviewAnswer;
import org.fuin.porelo.contracts.daemon.messaging.TalkAnswer;
import org.fuin.porelo.contracts.daemon.projects.WatchProjectsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ListAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.Task;
import org.fuin.porelo.contracts.daemon.taskcontrol.WatchAnswer;
import org.fuin.porelo.contracts.daemon.vault.AuthorizationsAnswer;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * Cuts what a call on a task's socket answers to what the task may see: its own project's rows, and
 * for a task that reads another's work only what concerns itself and its place.
 *
 * <p>What the task's records say is read again at every answer. A record that is missing, as a
 * removal leaves it, or cannot be read takes the narrower cut. An answer cut to nothing is not sent
 * in a stream, and is the smallest one the contract allows as the last.
 *
 * <p>A stream that lists sends an answer only when it differs from the one before it after every
 * cut, so that a change the task may not see is not told by an answer that looks the same.
 */
final class TaskAnswerCuts {

    /** The kinds of event that tell of the push a task reads. */
    private static final Set<String> PLACE_KINDS = Set.of("rejected", "arrived");

    /** The kinds of event whose detail names another task or a commit. */
    private static final Set<String> NAMING_KINDS = Set.of("rejected", "started", "arrived");

    private final PoreloContext context;

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    TaskAnswerCuts(final PoreloContext context) {
        this.context = context;
    }

    /**
     * Returns the cuts, by the name of the call each belongs to.
     *
     * @return They.
     */
    Map<String, TaskGuard.Cut> byCall() {
        return Map.of(
                "List", this::lists,
                "Watch", this::lists,
                "Projects", (task, answers) -> projects(task, answers),
                "WatchProjects", (task, answers) -> projects(task, answers),
                "Events", (task, answers) -> each(answers, answer -> events(task, answer)),
                "Arrivals", (task, answers) -> each(answers, answer -> arrivals(task, answer)),
                "Prompts", this::prompts,
                "Talk", this::talk,
                "Authorizations", this::authorizations);
    }

    /** Sends each answer as a function makes it. */
    private static Answers<WireRecord> each(
            final Answers<? super WireRecord> to, final UnaryOperator<WireRecord> cut) {
        return rows(to, cut::apply, cut);
    }

    /** Sends each answer a function keeps, and the last one as another makes it. */
    private static Answers<WireRecord> rows(
            final Answers<? super WireRecord> to,
            final Function<WireRecord, @Nullable WireRecord> more,
            final UnaryOperator<WireRecord> last) {
        return new Answers<>() {
            @Override
            public boolean streaming() {
                return to.streaming();
            }

            @Override
            public void more(final WireRecord answer) throws IOException {
                final WireRecord kept = more.apply(answer);
                if (kept != null) {
                    to.more(kept);
                }
            }

            @Override
            public void last(final WireRecord answer) throws IOException {
                to.last(last.apply(answer));
            }

            @Override
            public boolean open() {
                return to.open();
            }
        };
    }

    /** Leaves out an answer that reads as the one sent before it. */
    private static Function<WireRecord, @Nullable WireRecord> changed(
            final UnaryOperator<WireRecord> cut,
            final Function<Map<String, @Nullable Object>, Object> settled) {
        // Held by the one stream it is made for, whose answers come one after another.
        final String[] sent = {""};
        return answer -> {
            final WireRecord made = cut.apply(answer);
            // As the task is sent it: an address hidden from it changes nothing it reads.
            final String now = Json.write(settled.apply(SourceAddresses.hidden(made.toDocument())));
            if (now.equals(sent[0])) {
                return null;
            }
            sent[0] = now;
            return made;
        };
    }

    private Answers<WireRecord> lists(
            final Caller.Task task, final Answers<? super WireRecord> answers) {
        // Read on the handler's thread, where the call's section is bound; a stream may answer from
        // another.
        final boolean readsTheRun = TaskRightsPolicy.readsTheRun(TaskGuard.ALLOWED.get());
        final UnaryOperator<WireRecord> cut = answer -> tasks(task, readsTheRun, answer);
        return rows(answers, changed(cut, TaskAnswerCuts::withoutAges), cut);
    }

    private WireRecord tasks(
            final Caller.Task caller, final boolean readsTheRun, final WireRecord answer) {
        final boolean reads = reads(caller.task());
        return switch (answer) {
            case ListAnswer list when reads ->
                    ListAnswer.builder()
                            .tasks(itself(caller, readsTheRun, list.tasks()))
                            .unrecognized(List.of())
                            .build();
            case ListAnswer list ->
                    list.toBuilder()
                            .tasks(ofTheProject(caller, readsTheRun, list.tasks()))
                            // Whose they are is not known, so no task is told of them.
                            .unrecognized(List.of())
                            // One may be another project's.
                            .starts(null)
                            .build();
            case WatchAnswer watch when reads ->
                    WatchAnswer.builder()
                            .tasks(itself(caller, readsTheRun, watch.tasks()))
                            .unrecognized(List.of())
                            .build();
            case WatchAnswer watch ->
                    watch.toBuilder()
                            .tasks(ofTheProject(caller, readsTheRun, watch.tasks()))
                            .unrecognized(List.of())
                            .starts(null)
                            .build();
            default -> throw unexpected(answer);
        };
    }

    private List<Task> itself(
            final Caller.Task caller, final boolean readsTheRun, final List<Task> tasks) {
        return ofTheProject(caller, readsTheRun, tasks).stream()
                .filter(task -> caller.task().equals(task.name()))
                .toList();
    }

    private List<Task> ofTheProject(
            final Caller.Task caller, final boolean readsTheRun, final List<Task> tasks) {
        final TaskIdentities identities = new TaskIdentities(context);
        return tasks.stream()
                .filter(
                        task ->
                                caller.project().equals(task.project())
                                        && isOf(identities, task.name(), caller.project()))
                .map(task -> readsTheRun ? task : withoutWhatItSaid(task))
                .map(task -> caller.task().equals(task.name()) ? task : withoutAddresses(task))
                .toList();
    }

    private static boolean isOf(
            final TaskIdentities identities, final String task, final String project) {
        return identities.lookup(task, project) instanceof TaskIdentities.Found;
    }

    /** What a task's agent wrote, for a section that offers neither Logs nor Tail. */
    private static Task withoutWhatItSaid(final Task task) {
        return task.toBuilder()
                .lastMessage("")
                .agentEnded(null)
                .ended(null)
                .result(null)
                .reports(0L)
                .build();
    }

    /** Another task's files, without the addresses its porelo-mcp fetched them from. */
    private static Task withoutAddresses(final Task task) {
        return task.toBuilder()
                .files(
                        task.files().stream()
                                .map(file -> file.toBuilder().from(null).build())
                                .toList())
                .build();
    }

    private static Object withoutAges(final Map<String, @Nullable Object> answer) {
        final Map<String, @Nullable Object> settled = new LinkedHashMap<>(answer);
        if (answer.get("tasks") instanceof List<?> tasks) {
            final List<Object> rows = new ArrayList<>();
            for (final Object task : tasks) {
                final Map<String, Object> row = new LinkedHashMap<>();
                if (task instanceof Map<?, ?> fields) {
                    fields.forEach((key, value) -> row.put(String.valueOf(key), value));
                }
                rows.add(WireRows.withoutAge(row));
            }
            settled.put("tasks", rows);
        }
        return settled;
    }

    private static Answers<WireRecord> projects(
            final Caller.Task caller, final Answers<? super WireRecord> answers) {
        final UnaryOperator<WireRecord> cut =
                answer ->
                        switch (answer) {
                            case ProjectsAnswer all ->
                                    all.toBuilder()
                                            .projects(
                                                    all.projects().stream()
                                                            .filter(
                                                                    row ->
                                                                            caller.project()
                                                                                    .equals(
                                                                                            row
                                                                                                    .name()))
                                                            .toList())
                                            .build();
                            case WatchProjectsAnswer all ->
                                    all.toBuilder()
                                            .projects(
                                                    all.projects().stream()
                                                            .filter(
                                                                    row ->
                                                                            caller.project()
                                                                                    .equals(
                                                                                            row
                                                                                                    .name()))
                                                            .toList())
                                            .build();
                            default -> throw unexpected(answer);
                        };
        return rows(answers, changed(cut, answer -> answer), cut);
    }

    private WireRecord events(final Caller.Task caller, final WireRecord answer) {
        if (!(answer instanceof EventsAnswer all)) {
            throw unexpected(answer);
        }
        final boolean reads = reads(caller.task());
        final RunPlace place = reads ? placeOf(caller.task()) : null;
        final List<Event> kept = new ArrayList<>();
        for (final Event event : all.events()) {
            if (caller.project().equals(event.project())) {
                final Event shown = reads ? shown(caller.task(), place, event) : event;
                if (shown != null) {
                    kept.add(shown);
                }
            }
        }
        return EventsAnswer.builder().events(kept).build();
    }

    /** An event as a reader of another's work sees it, or {@code null} for one it may not see. */
    private static @Nullable Event shown(
            final String caller, final @Nullable RunPlace place, final Event event) {
        // The chain's hashes would tell that lines lie between two it sees.
        final Event.Builder unchained = event.toBuilder().hash("").previous("");
        // An event's task is a container's name, as the caller is; the push's name below is the
        // name inside the project, which is not the container's.
        if (caller.equals(event.task())) {
            return NAMING_KINDS.contains(event.kind())
                    ? unchained.detail("").build()
                    : unchained.build();
        }
        if (PLACE_KINDS.contains(event.kind())
                && place != null
                && place.pullRequest() == null
                && event.task().equals(place.name())) {
            // The push it reads: told, but with no other task's name and no commit.
            return unchained.detail("").task("").build();
        }
        return null;
    }

    private WireRecord arrivals(final Caller.Task caller, final WireRecord answer) {
        if (!(answer instanceof ArrivalsAnswer all)) {
            throw unexpected(answer);
        }
        if (!reads(caller.task())) {
            return all;
        }
        final RunPlace place = placeOf(caller.task());
        final RunPlace.Pin pin =
                place == null || place.pullRequest() != null ? null : place.pinned();
        final List<Arrival> kept = new ArrayList<>();
        if (pin != null) {
            for (final Arrival entry : all.entries()) {
                if (pin.head().equals(entry.commit())) {
                    kept.add(entry);
                } else if (entry.commit() != null && entry.commit().equals(pin.base())) {
                    // Its base is told, but neither the branch it came on nor who signed it.
                    kept.add(entry.toBuilder().ref(null).signer(null).build());
                }
            }
        }
        return ArrivalsAnswer.builder().state(all.state()).why(all.why()).entries(kept).build();
    }

    private Answers<WireRecord> prompts(
            final Caller.Task caller, final Answers<? super WireRecord> answers) {
        final TaskIdentities identities = new TaskIdentities(context);
        final Function<WireRecord, @Nullable WireRecord> kept =
                answer -> {
                    if (!(answer instanceof PromptsAnswer prompt)) {
                        throw unexpected(answer);
                    }
                    // By the task's own record, not the project the question says: the watcher
                    // writes that from what its start was told.
                    return isOf(identities, prompt.task(), caller.project())
                                    && mayRead(caller, prompt.task())
                            ? prompt
                            : null;
                };
        return rows(answers, kept, orEmpty(kept, TaskAnswerCuts::noPrompt));
    }

    private Answers<WireRecord> talk(
            final Caller.Task caller, final Answers<? super WireRecord> answers) {
        final Predicate<String> its = ofItsTasks(caller.project());
        final Function<WireRecord, @Nullable WireRecord> kept =
                answer -> {
                    if (!(answer instanceof TalkAnswer line)) {
                        throw unexpected(answer);
                    }
                    return its.test(line.task()) && mayRead(caller, line.task()) ? line : null;
                };
        return rows(answers, kept, orEmpty(kept, TaskAnswerCuts::noTalk));
    }

    private Answers<WireRecord> authorizations(
            final Caller.Task caller, final Answers<? super WireRecord> answers) {
        final Function<WireRecord, @Nullable WireRecord> kept =
                answer -> {
                    if (!(answer instanceof AuthorizationsAnswer row)) {
                        throw unexpected(answer);
                    }
                    return caller.project().equals(row.project()) && mayRead(caller, row.task())
                            ? row
                            : null;
                };
        return rows(answers, kept, orEmpty(kept, TaskAnswerCuts::noAuthorization));
    }

    private static UnaryOperator<WireRecord> orEmpty(
            final Function<WireRecord, @Nullable WireRecord> kept,
            final java.util.function.Supplier<WireRecord> empty) {
        return answer -> {
            final WireRecord row = kept.apply(answer);
            return row == null ? empty.get() : row;
        };
    }

    private static WireRecord noPrompt() {
        return PromptsAnswer.builder()
                .task("")
                .key("")
                .destination("")
                .protocol("")
                .port(0L)
                .at("")
                .prefix("")
                .deadline("")
                .build();
    }

    private static WireRecord noTalk() {
        return TalkAnswer.builder()
                .task("")
                .at("")
                .event("")
                .message("")
                .id("")
                .peer("")
                .detail("")
                .build();
    }

    private static WireRecord noAuthorization() {
        return AuthorizationsAnswer.builder()
                .credential("")
                .task("")
                .project("")
                .state("")
                .at("")
                .build();
    }

    /** Whether a caller may read a row of a task: its own, and any when it works on its own. */
    private boolean mayRead(final Caller.Task caller, final String task) {
        return caller.task().equals(task) || !reads(caller.task());
    }

    /**
     * Whether a name is one of a project's tasks. One found is remembered: a task keeps its project
     * for its life, and a stream asks at every line.
     */
    private Predicate<String> ofItsTasks(final String project) {
        final TaskIdentities identities = new TaskIdentities(context);
        final Set<String> its = ConcurrentHashMap.newKeySet();
        return task -> {
            if (its.contains(task)) {
                return true;
            }
            if (isOf(identities, task, project)) {
                its.add(task);
                return true;
            }
            return false;
        };
    }

    /**
     * Whether the caller reads another's work. Only a record that is read and says the task works
     * on its own lets an answer pass whole; a record that is missing, as a removal leaves it, or
     * cannot be read counts as a reader.
     */
    private boolean reads(final String caller) {
        try {
            final TaskParts parts = RunPlace.recordedParts(context, caller);
            return parts == null || parts.readsAnothersWork();
        } catch (RuntimeException unreadable) {
            return true;
        }
    }

    /** The place the caller's start recorded; {@code null} when none reads. */
    private @Nullable RunPlace placeOf(final String caller) {
        try {
            return RunPlace.recordedPlace(context, caller);
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    /**
     * Cuts what waits at the gate to the one push a task's place names.
     *
     * @param place The place, or {@code null} for none, which leaves no push.
     * @param answers Where the answers go.
     * @return The answers to run the call with.
     */
    static Answers<WireRecord> onlyAt(
            final @Nullable RunPlace place, final Answers<? super WireRecord> answers) {
        return each(
                answers,
                answer -> {
                    if (!(answer instanceof PendingAnswer all)) {
                        throw unexpected(answer);
                    }
                    return all.toBuilder()
                            .pending(
                                    all.pending().stream()
                                            .filter(push -> at(place, push.name(), push.commit()))
                                            .toList())
                            .build();
                });
    }

    private static boolean at(
            final @Nullable RunPlace place, final String name, final String commit) {
        if (place == null) {
            return false;
        }
        final RunPlace.Pin pin = place.pinned();
        return place.name().equals(name) && (pin == null || pin.head().equals(commit));
    }

    /**
     * Passes a review on only when it is of the commit the call was admitted for: the push may have
     * moved since.
     *
     * @param head The commit.
     * @param answers Where the answers go.
     * @return The answers to run the call with.
     */
    static Answers<WireRecord> ofCommit(
            final String head, final Answers<? super WireRecord> answers) {
        return each(
                answers,
                answer -> {
                    if (answer instanceof ReviewAnswer review
                            && review.commit() != null
                            && !head.equals(review.commit())) {
                        throw new NoSuchPush();
                    }
                    return answer;
                });
    }

    /**
     * Leaves a child's run out of its start's answers, for a section that offers neither Logs nor
     * Tail.
     *
     * @param answers Where the answers go.
     * @return The answers to run the start with.
     */
    static Answers<WireRecord> withoutTheRun(final Answers<? super WireRecord> answers) {
        final UnaryOperator<WireRecord> cut =
                answer -> {
                    if (!(answer instanceof StartAnswer start)) {
                        throw unexpected(answer);
                    }
                    return start.toBuilder()
                            .runLine(null)
                            .result(null)
                            .resultKind(null)
                            .resultCut(null)
                            .build();
                };
        return rows(
                answers,
                answer ->
                        answer instanceof StartAnswer start && start.runLine() != null
                                ? null
                                : cut.apply(answer),
                cut);
    }

    /** A cut handed another call's answer: nothing is sent, since nothing would be cut. */
    private static IllegalStateException unexpected(final WireRecord answer) {
        return new IllegalStateException(
                "No cut is written for " + answer.getClass().getSimpleName());
    }
}
