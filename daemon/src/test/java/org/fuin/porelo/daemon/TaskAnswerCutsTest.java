package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.daemon.common.AgentEnded;
import org.fuin.porelo.contracts.daemon.egress.PromptsAnswer;
import org.fuin.porelo.contracts.daemon.events.Event;
import org.fuin.porelo.contracts.daemon.events.EventsAnswer;
import org.fuin.porelo.contracts.daemon.gate.Arrival;
import org.fuin.porelo.contracts.daemon.gate.ArrivalSigner;
import org.fuin.porelo.contracts.daemon.gate.ArrivalsAnswer;
import org.fuin.porelo.contracts.daemon.gate.NoSuchPush;
import org.fuin.porelo.contracts.daemon.gate.PendingAnswer;
import org.fuin.porelo.contracts.daemon.gate.PendingPush;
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
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a task that reads another task's work is answered on its own endpoint: itself and its place,
 * never another task of its project; and that a task working on its own is answered as before.
 */
class TaskAnswerCutsTest {

    private static final String READER = "porelo-uc-review";

    private static final String OWN = "porelo-uc-own";

    private static final String OTHER = "porelo-uc-other";

    private static final String PUSH = "feature";

    private static final String HEAD = "a".repeat(40);

    private static final String BASE = "b".repeat(40);

    private static final String ELSE = "c".repeat(40);

    /** The recorded container id of the task whose push waits, as a gate push's pin names it. */
    private static final String PUSHED_BY = "a".repeat(64);

    @TempDir Path dir;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        args -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    private static Path state(final PoreloContext context, final String container)
            throws IOException {
        return Files.createDirectories(context.paths().tasks().containerState(container));
    }

    /** Records a task of project uc as the daemon knows it by its identity. */
    private static void identity(final PoreloContext context, final String task)
            throws IOException {
        final Path state = state(context, task);
        org.fuin.porelo.wire.Sidecar.recordId(state, "a".repeat(64));
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        "uc",
                        "guarded",
                        "/rules",
                        "/porelo",
                        state.toString(),
                        null,
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        org.fuin.porelo.wire.Sidecar.NETWORK)
                .writeTo(state.resolve("sidecar.json"));
    }

    /** A reader of the push, pinned as its start pins it, among two other tasks of its project. */
    private static void reader(final PoreloContext context, final RunPlace.Pin pin)
            throws IOException {
        identity(context, READER);
        identity(context, OWN);
        identity(context, OTHER);
        final RunPlace place =
                new RunPlace(TaskParts.anothersWork(Set.of(Right.REPLY)), null, PUSH, pin);
        place.writeTo(state(context, READER));
    }

    private static void own(final PoreloContext context) throws IOException {
        identity(context, OWN);
        RunPlace.ownPush("uc", null, OWN).writeTo(state(context, OWN));
    }

    /** Collects what is answered. */
    private static final class Sent implements Answers<WireRecord> {
        final List<WireRecord> more = new ArrayList<>();
        final List<WireRecord> last = new ArrayList<>();

        @Override
        public void more(final WireRecord answer) {
            more.add(answer);
        }

        @Override
        public void last(final WireRecord answer) {
            last.add(answer);
        }

        @Override
        public boolean streaming() {
            return true;
        }

        @Override
        public boolean open() {
            return true;
        }
    }

    /** The answers of a call as a task's socket cuts them, its section offering these calls. */
    private static Answers<? super WireRecord> cut(
            final PoreloContext context,
            final String task,
            final String call,
            final Sent sent,
            final String... offered) {
        final TaskGuard.Cut cut = new TaskAnswerCuts(context).byCall().get(call);
        return ScopedValue.where(
                        TaskGuard.ALLOWED,
                        new McpEndpoint(List.of(offered), Map.of(), 2, 60, List.of()))
                .call(() -> cut.of(Callers.task(task), sent));
    }

    private static Task task(final String name, final String prompt) {
        return RecordOf.of(
                Task.class,
                Map.of("project", "uc", "name", name, "prompt", prompt, "commit", ELSE));
    }

    private static List<Task> threeTasks() {
        return List.of(
                task(READER, "review it"),
                task(OWN, "secret prompt"),
                task(OTHER, "another prompt"));
    }

    private static ListAnswer list(final List<Task> tasks) {
        return answered(tasks).toBuilder().unrecognized(List.of("porelo-uc-x")).build();
    }

    private static ListAnswer answered(final List<Task> tasks) {
        return RecordOf.of(ListAnswer.class, Map.of("tasks", tasks));
    }

    private static WatchAnswer watch(final List<Task> tasks) {
        return RecordOf.of(
                WatchAnswer.class, Map.of("tasks", tasks, "unrecognized", List.of("porelo-uc-x")));
    }

    private static Event event(final String kind, final String task, final String detail) {
        return RecordOf.of(
                Event.class,
                Map.of(
                        "kind",
                        kind,
                        "project",
                        "uc",
                        "task",
                        task,
                        "detail",
                        detail,
                        "hash",
                        "h1",
                        "previous",
                        "h0"));
    }

    private static Arrival arrival(final String commit) {
        return RecordOf.of(Arrival.class, Map.of("verdict", "accepted", "commit", commit));
    }

    private static ArrivalsAnswer arrivals(final Arrival... entries) {
        return new ArrivalsAnswer("read", null, List.of(entries));
    }

    private static final RunPlace.Pin PIN = new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY);

    @Test
    void aListToAReaderAnswersItsOwnRowAlone() throws IOException {
        final PoreloContext context = context();
        reader(context, PIN);
        final Sent sent = new Sent();

        cut(context, READER, "List", sent, "Logs").last(list(threeTasks()));

        assertThat(sent.last).containsExactly(answered(List.of(task(READER, "review it"))));
    }

    @Test
    void aWatchToAReaderSendsNothingForAChangeOfAnotherTask() throws IOException {
        final PoreloContext context = context();
        reader(context, PIN);
        final Sent sent = new Sent();
        final Answers<? super WireRecord> answers = cut(context, READER, "Watch", sent, "Logs");

        answers.more(watch(threeTasks()));
        answers.more(watch(List.of(task(READER, "review it"), task(OWN, "a changed prompt"))));

        assertThat(sent.more).as("only the first, the change was another task's").hasSize(1);
    }

    // Harm: a task is told what the account starts elsewhere, or woken at each step of it.
    @Test
    void aTaskIsToldNoStartAndNothingOfItsChange() throws IOException {
        final PoreloContext context = context();
        own(context);
        final Sent listed = new Sent();
        final Sent watched = new Sent();

        cut(context, OWN, "List", listed, "List", "Logs")
                .last(
                        list(List.of(task(OWN, "work"))).toBuilder()
                                .starts(List.of(WatchedStartsTest.row("a", "STARTING", 0)))
                                .build());
        final Answers<? super WireRecord> watch = cut(context, OWN, "Watch", watched, "Watch");
        for (final double share : List.of(0.1, 0.2)) {
            watch.more(
                    watch(List.of(task(OWN, "work"))).toBuilder()
                            .starts(List.of(WatchedStartsTest.row("a", "STARTING", share)))
                            .build());
        }

        assertThat(listed.last)
                .singleElement()
                .satisfies(answer -> assertThat(answer.toDocument()).doesNotContainKey("starts"));
        assertThat(watched.more)
                .singleElement()
                .satisfies(answer -> assertThat(answer.toDocument()).doesNotContainKey("starts"));
    }

    @Test
    void aWatchSendsNothingForAChangeTheSectionHides() throws IOException {
        final PoreloContext context = context();
        own(context);
        final Sent sent = new Sent();
        final Answers<? super WireRecord> answers = cut(context, OWN, "Watch", sent, "Watch");

        answers.more(watch(List.of(task(OWN, "work"))));
        answers.more(
                watch(List.of(task(OWN, "work").toBuilder().lastMessage("a new line").build())));

        assertThat(sent.more).as("that a run said something new is not told either").hasSize(1);
    }

    @Test
    void anotherProjectsTasksAreInNoAnswerWhateverProjectTheRowNames() throws IOException {
        final PoreloContext context = context();
        own(context);
        // A row that says it is of the caller's project, of a task no record knows there.
        final Task forged = task("porelo-other-x", "theirs");
        final Task theirs = task(OWN, "x").toBuilder().project("other").build();
        final Sent sent = new Sent();
        final List<Task> all = List.of(task(OWN, "mine"), forged, theirs);

        cut(context, OWN, "List", sent, "Logs").last(list(all));
        cut(context, OWN, "Watch", sent, "Logs").more(watch(all));

        assertThat(sent.last).containsExactly(answered(List.of(task(OWN, "mine"))));
        assertThat(sent.more)
                .containsExactly(
                        RecordOf.of(
                                WatchAnswer.class, Map.of("tasks", List.of(task(OWN, "mine")))));
    }

    @Test
    void aListWithoutLogsOrTailCarriesNothingOfWhatARunSaid() throws IOException {
        final PoreloContext context = context();
        own(context);
        final Task said =
                task(OWN, "mine").toBuilder()
                        .lastMessage("the answer")
                        .agentEnded(
                                RecordOf.of(AgentEnded.class, Map.of("error", "what it printed")))
                        .reports(3L)
                        .build();
        final Sent sent = new Sent();

        cut(context, OWN, "List", sent, "List").last(list(List.of(said)));
        cut(context, OWN, "List", sent, "List", "Tail").last(list(List.of(said)));

        assertThat(sent.last)
                .containsExactly(answered(List.of(task(OWN, "mine"))), answered(List.of(said)));
    }

    @Test
    void theProjectsATaskIsToldAreItsOwnAlone() throws IOException {
        final PoreloContext context = context();
        final var mine = project("uc", "");
        final Sent sent = new Sent();
        final Answers<? super WireRecord> watched = cut(context, OWN, "WatchProjects", sent);

        watched.more(new WatchProjectsAnswer(List.of(project("other", ""), mine)));
        watched.more(new WatchProjectsAnswer(List.of(project("other", "now"), mine)));
        cut(context, OWN, "Projects", sent)
                .last(new ProjectsAnswer(List.of(project("other", ""), mine)));

        assertThat(sent.more)
                .as("nothing is sent for another project's change")
                .containsExactly(new WatchProjectsAnswer(List.of(mine)));
        assertThat(sent.last).containsExactly(new ProjectsAnswer(List.of(mine)));
    }

    private static org.fuin.porelo.contracts.daemon.common.Project project(
            final String name, final String lastUsed) {
        return RecordOf.of(
                org.fuin.porelo.contracts.daemon.common.Project.class,
                Map.of("name", name, "lastUsed", lastUsed));
    }

    @Test
    void anEventsAnswerToAReaderKeepsItsOwnRowsAndItsPlaceWithNothingOfOthers() throws IOException {
        final PoreloContext context = context();
        reader(context, PIN);
        final Sent sent = new Sent();

        cut(context, READER, "Events", sent)
                .last(
                        new EventsAnswer(
                                List.of(
                                        event("clearance", READER, "allowed"),
                                        event("clearance", OWN, "denied"),
                                        event("arrived", PUSH, ELSE + ".." + HEAD + " arrived"),
                                        event("rejected", PUSH, OWN),
                                        event("started", READER, OWN),
                                        event("approved", PUSH, OWN))));

        assertThat(sent.last)
                .as("no other task's name, no commit, and no hash that tells of lines between")
                .containsExactly(
                        new EventsAnswer(
                                List.of(
                                        unchained("clearance", READER, "allowed"),
                                        unchained("arrived", "", ""),
                                        unchained("rejected", "", ""),
                                        unchained("started", READER, ""))));
    }

    private static Event unchained(final String kind, final String task, final String detail) {
        return event(kind, task, detail).toBuilder().hash("").previous("").build();
    }

    @Test
    void theEventsOfATaskWorkingOnItsOwnAreItsProjectsWhole() throws IOException {
        final PoreloContext context = context();
        own(context);
        final Sent sent = new Sent();
        final Event others = event("clearance", OTHER, "x");

        cut(context, OWN, "Events", sent)
                .last(
                        new EventsAnswer(
                                List.of(others, others.toBuilder().project("other").build())));

        assertThat(sent.last).containsExactly(new EventsAnswer(List.of(others)));
    }

    @Test
    void anArrivalsAnswerToAReaderKeepsTheEntriesOfItsPinAlone() throws IOException {
        final PoreloContext context = context();
        reader(context, PIN);
        final Sent sent = new Sent();
        final ArrivalSigner signer =
                RecordOf.of(ArrivalSigner.class, Map.of("principal", "base@example.org"));
        final Arrival head =
                arrival(HEAD).toBuilder().ref("refs/heads/feature").signer(signer).build();
        final Arrival base =
                arrival(BASE).toBuilder().ref("refs/heads/main").signer(signer).build();

        cut(context, READER, "Arrivals", sent)
                .last(
                        arrivals(
                                RecordOf.of(Arrival.class, Map.of("verdict", "armed")),
                                head,
                                arrival(ELSE),
                                base));

        assertThat(sent.last)
                .as("the base names neither its branch nor its signer")
                .containsExactly(arrivals(head, arrival(BASE)));
    }

    @Test
    void anArrivalsAnswerWithoutAPushPinnedHasNoEntries() throws IOException {
        final PoreloContext context = context();
        final Sent sent = new Sent();
        new RunPlace(TaskParts.anothersWork(Set.of(Right.REPLY)), null, PUSH)
                .writeTo(state(context, READER));
        cut(context, READER, "Arrivals", sent).last(arrivals(arrival(HEAD)));

        RunPlace.atPullRequest(
                        TaskParts.anothersWork(Set.of(Right.REPLY)),
                        READER,
                        "https://forge.example/o/r/pull/1")
                .pinnedTo(new RunPlace.Pin(HEAD, BASE, "https://forge.example/o/r"))
                .writeTo(state(context, READER));
        cut(context, READER, "Arrivals", sent).last(arrivals(arrival(HEAD)));

        Files.writeString(
                state(context, READER).resolve("run-place"), "{ not json", StandardCharsets.UTF_8);
        cut(context, READER, "Arrivals", sent).last(arrivals(arrival(HEAD)));
        cut(context, READER, "Arrivals", sent)
                .last(new ArrivalsAnswer("cannot-say", "host-file-unavailable", List.of()));

        assertThat(sent.last)
                .as("no pin, a pull request, a record that cannot be read, and the reason kept")
                .containsExactly(
                        arrivals(),
                        arrivals(),
                        arrivals(),
                        new ArrivalsAnswer("cannot-say", "host-file-unavailable", List.of()));
    }

    @Test
    void aReaderPinnedAgainBetweenTwoAnswersIsCutByTheNewPin() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, null, null, PUSHED_BY));
        final Sent sent = new Sent();
        final Answers<? super WireRecord> answers = cut(context, READER, "Arrivals", sent);

        answers.more(arrivals(arrival(HEAD), arrival(ELSE)));
        reader(context, new RunPlace.Pin(ELSE, null, null, PUSHED_BY));
        answers.more(arrivals(arrival(HEAD), arrival(ELSE)));

        assertThat(sent.more).containsExactly(arrivals(arrival(HEAD)), arrivals(arrival(ELSE)));
    }

    @Test
    void promptsTalkAndAuthorizationsOfAReaderCarryItsOwnTaskAlone() throws IOException {
        final PoreloContext context = context();
        reader(context, PIN);

        assertThat(streamed(context, READER, OWN, READER))
                .as("one row of each stream, the reader's own")
                .containsExactly(READER, READER, READER);
    }

    @Test
    void promptsTalkAndAuthorizationsCarryTheRowsOfTheCallersProjectAlone() throws IOException {
        final PoreloContext context = context();
        reader(context, PIN);
        own(context);

        assertThat(streamed(context, OWN, "porelo-other-x", "", OTHER))
                .as("neither a task no record knows in the project nor a row naming none")
                .containsExactly(OTHER, OTHER, OTHER);
    }

    /** The tasks named by what each of the three streams sends of a row for each of these tasks. */
    private static List<String> streamed(
            final PoreloContext context, final String caller, final String... tasks)
            throws IOException {
        final Sent sent = new Sent();
        for (final String task : tasks) {
            // What a row says of its project is the caller's only where the row itself is.
            final String project = task.equals("porelo-other-x") || task.isEmpty() ? "" : "uc";
            cut(context, caller, "Prompts", sent)
                    .more(RecordOf.of(PromptsAnswer.class, Map.of("task", task)));
            cut(context, caller, "Talk", sent)
                    .more(RecordOf.of(TalkAnswer.class, Map.of("task", task)));
            cut(context, caller, "Authorizations", sent)
                    .more(
                            RecordOf.of(
                                    AuthorizationsAnswer.class,
                                    Map.of("task", task, "project", project)));
        }
        return sent.more.stream().map(row -> String.valueOf(row.toDocument().get("task"))).toList();
    }

    @Test
    void aRecordThatIsMissingOrCannotBeReadGivesTheNarrowAnswer() throws IOException {
        final PoreloContext context = context();
        identity(context, READER);
        identity(context, OWN);
        final Sent sent = new Sent();

        cut(context, READER, "List", sent, "Logs").last(list(threeTasks()));
        Files.writeString(
                state(context, READER).resolve("run-place"), "{ not json", StandardCharsets.UTF_8);
        cut(context, READER, "List", sent, "Logs").last(list(threeTasks()));
        cut(context, READER, "Events", sent)
                .more(new EventsAnswer(List.of(event("arrived", PUSH, "x"))));

        final ListAnswer narrow = answered(List.of(task(READER, "review it")));
        assertThat(sent.last).containsExactly(narrow, narrow);
        assertThat(sent.more).containsExactly(new EventsAnswer(List.of()));
    }

    @Test
    void theCutIsAskedAtEachAnswerNotOnceAtOpen() throws IOException {
        final PoreloContext context = context();
        reader(context, PIN);
        own(context);
        final Sent sent = new Sent();
        final Answers<? super WireRecord> answers = cut(context, OWN, "Watch", sent, "Logs");

        answers.more(watch(threeTasks()));
        // The record now reads another's work, as for a task made over the same name.
        Files.move(
                context.paths().tasks().containerState(READER).resolve("run-place"),
                context.paths().tasks().containerState(OWN).resolve("run-place"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        answers.more(watch(threeTasks()));

        assertThat(sent.more)
                .containsExactly(
                        RecordOf.of(WatchAnswer.class, Map.of("tasks", threeTasks())),
                        RecordOf.of(
                                WatchAnswer.class,
                                Map.of("tasks", List.of(task(OWN, "secret prompt")))));
    }

    @Test
    void whatWaitsAtTheGateIsCutToThePushOfThePlace() throws IOException {
        final PendingPush pinned =
                RecordOf.of(PendingPush.class, Map.of("name", PUSH, "commit", HEAD));
        final PendingPush moved = pinned.toBuilder().commit(ELSE).build();
        final PendingPush others = pinned.toBuilder().name("others").build();
        final PendingAnswer all =
                RecordOf.of(PendingAnswer.class, Map.of("pending", List.of(pinned, moved, others)));
        final Set<Right> rights = Set.of(Right.REPLY);
        final Sent sent = new Sent();

        TaskAnswerCuts.onlyAt(new RunPlace(TaskParts.anothersWork(rights), null, PUSH, PIN), sent)
                .last(all);
        TaskAnswerCuts.onlyAt(new RunPlace(TaskParts.anothersWork(rights), null, PUSH), sent)
                .last(all);
        TaskAnswerCuts.onlyAt(null, sent).last(all);

        assertThat(sent.last)
                .as("the commit pinned, every one of the name without a pin, none without a place")
                .containsExactly(
                        all.toBuilder().pending(List.of(pinned)).build(),
                        all.toBuilder().pending(List.of(pinned, moved)).build(),
                        all.toBuilder().pending(List.of()).build());
    }

    @Test
    void aReviewOfAnotherCommitThanTheOneAdmittedIsNotAnswered() throws IOException {
        final Sent sent = new Sent();
        final ReviewAnswer admitted = RecordOf.of(ReviewAnswer.class, Map.of("commit", HEAD));

        TaskAnswerCuts.ofCommit(HEAD, sent).last(admitted);
        assertThatThrownBy(
                        () ->
                                TaskAnswerCuts.ofCommit(HEAD, sent)
                                        .last(admitted.toBuilder().commit(ELSE).build()))
                .isInstanceOf(NoSuchPush.class);

        assertThat(sent.last).containsExactly(admitted);
    }

    @Test
    void aStartThroughASectionWithoutLogsOrTailCarriesNothingOfItsRun() throws IOException {
        final Sent sent = new Sent();
        final Answers<WireRecord> answers = TaskAnswerCuts.withoutTheRun(sent);
        final StartAnswer line = StartAnswer.builder().line("running").build();

        answers.more(line);
        answers.more(StartAnswer.builder().runLine("the child's own output").build());
        answers.last(
                StartAnswer.builder()
                        .container("porelo-uc-child")
                        .exitCode(0L)
                        .result("the child's answer")
                        .resultKind("ANSWER")
                        .resultCut(false)
                        .build());

        assertThat(sent.more).containsExactly(line);
        assertThat(sent.last)
                .containsExactly(
                        StartAnswer.builder().container("porelo-uc-child").exitCode(0L).build());
    }

    @Test
    void anAnswerOfAnotherCallIsNeverPassedUncut() throws IOException {
        final PoreloContext context = context();
        own(context);
        final Sent sent = new Sent();
        final WireRecord strange = StartAnswer.builder().line("x").build();

        for (final String call : new TaskAnswerCuts(context).byCall().keySet()) {
            final Answers<? super WireRecord> answers = cut(context, OWN, call, sent);
            assertThatThrownBy(() -> answers.more(strange))
                    .as(call)
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> answers.last(strange))
                    .as(call)
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThat(sent.more).isEmpty();
        assertThat(sent.last).isEmpty();
    }

    @Test
    void theCallsWithACutAreThoseWhoseAnswersNameOtherTasksOrProjects() {
        assertThat(new TaskAnswerCuts(context()).byCall().keySet())
                .containsExactlyInAnyOrder(
                        "List",
                        "Watch",
                        "Projects",
                        "WatchProjects",
                        "Events",
                        "Arrivals",
                        "Prompts",
                        "Talk",
                        "Authorizations");
    }
}
