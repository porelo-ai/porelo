package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What a task that reads another task's work is answered on its own endpoint: itself and its place,
 * never another task of its project; and that a task working on its own is answered as before.
 */
class ReaderCutsTest {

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
                        "/dns",
                        "/porelo",
                        state.toString(),
                        null,
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT)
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
    private static final class Sent implements VarlinkServer.Replies {
        final List<Map<String, Object>> more = new ArrayList<>();
        final List<Map<String, Object>> last = new ArrayList<>();

        @Override
        public void more(final Map<String, Object> parameters) {
            more.add(parameters);
        }

        @Override
        public void last(final Map<String, Object> parameters) {
            last.add(parameters);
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

    private static Map<String, Object> task(final String name, final String prompt) {
        return Map.of("project", "uc", "name", name, "prompt", prompt, "commit", ELSE);
    }

    private static Map<String, Object> threeTasks() {
        return Map.of(
                "tasks",
                List.of(
                        task(READER, "review it"),
                        task(OWN, "secret prompt"),
                        task(OTHER, "another prompt")),
                "unrecognized",
                List.of("porelo-uc-x"));
    }

    @Test
    void aListToAReaderAnswersItsOwnRowAlone() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY));
        final Sent sent = new Sent();

        ReaderCuts.of(context, Callers.task(READER), "List", sent).last(threeTasks());

        assertThat(sent.last).hasSize(1);
        assertThat(rows(sent.last.getFirst().get("tasks")))
                .containsExactly(task(READER, "review it"));
        assertThat(sent.last.getFirst().get("unrecognized")).isEqualTo(List.of());
    }

    @Test
    void aWatchToAReaderSendsNothingForAChangeOfAnotherTask() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY));
        final Sent sent = new Sent();
        // As the daemon chains them: the reader's cut first, the project's cut and de-duplication
        // behind it.
        final VarlinkServer.Replies replies =
                ReaderCuts.of(
                        context,
                        Callers.task(READER),
                        "Watch",
                        ReplyFilters.ownProject(context, "uc", true, sent));

        replies.more(threeTasks());
        replies.more(
                Map.of(
                        "tasks",
                        List.of(
                                task(READER, "review it"),
                                task(OWN, "a changed prompt"),
                                task(OTHER, "another prompt")),
                        "unrecognized",
                        List.of()));

        assertThat(sent.more).as("only the first reply, the change was another task's").hasSize(1);
    }

    @Test
    void anEventsAnswerToAReaderKeepsItsOwnRowsAndItsPlaceWithNothingOfOthers() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY));
        final Sent sent = new Sent();
        final VarlinkServer.Replies replies =
                ReaderCuts.of(context, Callers.task(READER), "Events", sent);
        final Map<String, Object> own =
                Map.of("kind", "clearance", "project", "uc", "task", READER, "detail", "allowed");
        final Map<String, Object> others =
                Map.of("kind", "clearance", "project", "uc", "task", OWN, "detail", "denied");
        final Map<String, Object> place =
                Map.of(
                        "kind",
                        "arrived",
                        "project",
                        "uc",
                        "task",
                        PUSH,
                        "detail",
                        ELSE + ".." + HEAD + " arrived");
        final Map<String, Object> startedByAnother =
                Map.of("kind", "started", "project", "uc", "task", READER, "detail", OWN);

        replies.more(own);
        replies.more(others);
        replies.more(place);
        replies.more(startedByAnother);
        replies.last(Map.of("events", List.of(own, others, place)));

        assertThat(sent.more)
                .containsExactly(
                        own,
                        Map.of("kind", "arrived", "project", "uc", "task", "", "detail", ""),
                        Map.of("kind", "started", "project", "uc", "task", READER, "detail", ""));
        assertThat(rows(sent.last.getFirst().get("events")))
                .containsExactly(
                        own, Map.of("kind", "arrived", "project", "uc", "task", "", "detail", ""));
        assertThat(sent.more.toString() + sent.last).doesNotContain(OWN).doesNotContain(ELSE);
    }

    @Test
    void anArrivalsAnswerToAReaderKeepsTheEntriesOfItsPinAlone() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY));
        final Sent sent = new Sent();
        final Map<String, Object> pinned = Map.of("verdict", "accepted", "commit", HEAD);
        final Map<String, Object> based = Map.of("verdict", "migrated", "commit", BASE);

        ReaderCuts.of(context, Callers.task(READER), "Arrivals", sent)
                .last(
                        Map.of(
                                "state",
                                "read",
                                "entries",
                                List.of(
                                        Map.of("verdict", "armed"),
                                        pinned,
                                        Map.of("verdict", "accepted", "commit", ELSE),
                                        based)));

        assertThat(sent.last.getFirst())
                .isEqualTo(Map.of("state", "read", "entries", List.of(pinned, based)));
    }

    @Test
    void anArrivalsAnswerToAReaderWithNoPinOrAPullRequestHasNoEntries() throws IOException {
        final PoreloContext context = context();
        new RunPlace(TaskParts.anothersWork(Set.of(Right.REPLY)), null, PUSH)
                .writeTo(state(context, READER));
        final Sent unpinned = new Sent();
        final Map<String, Object> answer =
                Map.of(
                        "state",
                        "read",
                        "entries",
                        List.of(Map.of("verdict", "accepted", "commit", HEAD)));

        ReaderCuts.of(context, Callers.task(READER), "Arrivals", unpinned).last(answer);

        assertThat(unpinned.last.getFirst())
                .isEqualTo(Map.of("state", "read", "entries", List.of()));

        final Sent cannotSay = new Sent();
        ReaderCuts.of(context, Callers.task(READER), "Arrivals", cannotSay)
                .last(
                        Map.of(
                                "state",
                                "cannot-say",
                                "why",
                                "host-file-unavailable",
                                "entries",
                                List.of()));
        assertThat(cannotSay.last.getFirst().get("state")).isEqualTo("cannot-say");
    }

    @Test
    void promptsTalkAndAuthorizationsOfAReaderCarryItsOwnTaskAlone() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY));
        for (final String method : List.of("Prompts", "Talk", "Authorizations")) {
            final Sent sent = new Sent();
            final VarlinkServer.Replies replies =
                    ReaderCuts.of(context, Callers.task(READER), method, sent);

            replies.more(Map.of("task", READER, "project", "uc", "key", "mine"));
            replies.more(Map.of("task", OWN, "project", "uc", "key", "theirs"));

            assertThat(sent.more)
                    .as(method)
                    .containsExactly(Map.of("task", READER, "project", "uc", "key", "mine"));
        }
    }

    @Test
    void aTaskWorkingOnItsOwnIsAnsweredAsBefore() throws IOException {
        final PoreloContext context = context();
        own(context);
        final Sent sent = new Sent();

        ReaderCuts.of(context, Callers.task(OWN), "List", sent).last(threeTasks());
        ReaderCuts.of(context, Callers.task(OWN), "Events", sent)
                .more(Map.of("kind", "clearance", "project", "uc", "task", OTHER, "detail", "x"));

        assertThat(sent.last).containsExactly(threeTasks());
        assertThat(sent.more)
                .containsExactly(
                        Map.of("kind", "clearance", "project", "uc", "task", OTHER, "detail", "x"));
    }

    @Test
    void aRecordThatCannotBeReadGivesTheNarrowAnswer() throws IOException {
        final PoreloContext context = context();
        Files.writeString(
                state(context, READER).resolve("run-place"), "{ not json", StandardCharsets.UTF_8);
        final Sent sent = new Sent();

        ReaderCuts.of(context, Callers.task(READER), "List", sent).last(threeTasks());

        assertThat(rows(sent.last.getFirst().get("tasks")))
                .containsExactly(task(READER, "review it"));
    }

    @Test
    void theCutIsAskedAtEachReplyNotOnceAtOpen() throws IOException {
        final PoreloContext context = context();
        own(context);
        final Sent sent = new Sent();
        final VarlinkServer.Replies replies =
                ReaderCuts.of(context, Callers.task(OWN), "Watch", sent);

        replies.more(threeTasks());
        reader(context, new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY));
        // The record now reads, as for a task made over the same name.
        Files.move(
                context.paths().tasks().containerState(READER).resolve("run-place"),
                context.paths().tasks().containerState(OWN).resolve("run-place"),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        replies.more(threeTasks());

        assertThat((List<?>) sent.more.get(0).get("tasks")).hasSize(3);
        assertThat(rows(sent.more.get(1).get("tasks")))
                .as("a record that now reads another's work")
                .containsExactly(task(OWN, "secret prompt"));
    }

    @Test
    void aTaskWithNoRecordAnywhereAndNoMarkIsAnsweredTheNarrowAnswer() throws IOException {
        final PoreloContext context = context();
        final Sent sent = new Sent();

        ReaderCuts.of(context, Callers.task(READER), "List", sent).last(threeTasks());

        assertThat(sent.last).hasSize(1);
        assertThat(rows(sent.last.getFirst().get("tasks")))
                .containsExactly(task(READER, "review it"));
        assertThat(sent.last.getFirst().get("unrecognized")).isEqualTo(List.of());
    }

    @Test
    void aListAnswersTheKnownKeysAlone() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY));
        final Sent sent = new Sent();
        final Map<String, Object> reply = new java.util.HashMap<>(threeTasks());
        reply.put("other", "names " + OWN);

        ReaderCuts.of(context, Callers.task(READER), "List", sent).last(reply);
        ReaderCuts.of(context, Callers.task(READER), "Watch", sent)
                .last(Map.of("tasks", "not a list"));

        assertThat(sent.last.getFirst().keySet())
                .containsExactlyInAnyOrder("tasks", "unrecognized");
        assertThat(sent.last.get(1))
                .isEqualTo(Map.of("tasks", List.of(), "unrecognized", List.of()));
    }

    @Test
    void anArrivalsAnswerHasTheKnownKeysAndAnEmptyListWhereItsListIsMissing() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY));
        final Sent sent = new Sent();

        ReaderCuts.of(context, Callers.task(READER), "Arrivals", sent)
                .last(Map.of("state", "read", "other", "names " + OWN, "entries", "not a list"));

        assertThat(sent.last.getFirst()).isEqualTo(Map.of("state", "read", "entries", List.of()));
    }

    @Test
    void theEventsATaskReadsCarryNoHashChain() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY));
        final Sent sent = new Sent();
        final Map<String, Object> started =
                Map.of(
                        "kind",
                        "started",
                        "project",
                        "uc",
                        "task",
                        READER,
                        "detail",
                        OWN,
                        "hash",
                        "h1",
                        "previous",
                        "h0");
        final Map<String, Object> clearance =
                Map.of(
                        "kind",
                        "clearance",
                        "project",
                        "uc",
                        "task",
                        READER,
                        "detail",
                        "allowed",
                        "hash",
                        "h2",
                        "previous",
                        "h1");
        final Map<String, Object> place =
                Map.of(
                        "kind",
                        "arrived",
                        "project",
                        "uc",
                        "task",
                        PUSH,
                        "detail",
                        "x",
                        "hash",
                        "h3",
                        "previous",
                        "h2");

        final VarlinkServer.Replies replies =
                ReaderCuts.of(context, Callers.task(READER), "Events", sent);
        replies.more(started);
        replies.more(clearance);
        replies.more(place);

        assertThat(sent.more)
                .allSatisfy(
                        row ->
                                assertThat(row)
                                        .containsEntry("hash", "")
                                        .containsEntry("previous", ""));
        assertThat(sent.more).hasSize(3);
    }

    @Test
    void aRejectedPushOfItsPlaceIsToldWithNothingOfWhoRejectedIt() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY));
        final Sent sent = new Sent();

        ReaderCuts.of(context, Callers.task(READER), "Events", sent)
                .more(Map.of("kind", "rejected", "project", "uc", "task", PUSH, "detail", OWN));

        assertThat(sent.more)
                .containsExactly(
                        Map.of("kind", "rejected", "project", "uc", "task", "", "detail", ""));
    }

    @Test
    void anUnreadableRecordGivesNoEntriesAndNoPlaceRows() throws IOException {
        final PoreloContext context = context();
        Files.writeString(
                state(context, READER).resolve("run-place"), "{ not json", StandardCharsets.UTF_8);
        final Sent sent = new Sent();

        ReaderCuts.of(context, Callers.task(READER), "Arrivals", sent)
                .last(
                        Map.of(
                                "state",
                                "read",
                                "entries",
                                List.of(Map.of("verdict", "accepted", "commit", HEAD))));
        ReaderCuts.of(context, Callers.task(READER), "Events", sent)
                .more(Map.of("kind", "arrived", "project", "uc", "task", PUSH, "detail", "x"));

        assertThat(sent.last.getFirst()).isEqualTo(Map.of("state", "read", "entries", List.of()));
        assertThat(sent.more).isEmpty();
    }

    @Test
    void aPullRequestPinGivesNoEntries() throws IOException {
        final PoreloContext context = context();
        identity(context, READER);
        RunPlace.atPullRequest(
                        TaskParts.anothersWork(Set.of(Right.REPLY)),
                        READER,
                        "https://forge.example/o/r/pull/1")
                .pinnedTo(new RunPlace.Pin(HEAD, BASE, "https://forge.example/o/r"))
                .writeTo(state(context, READER));
        final Sent sent = new Sent();

        ReaderCuts.of(context, Callers.task(READER), "Arrivals", sent)
                .last(
                        Map.of(
                                "state",
                                "read",
                                "entries",
                                List.of(Map.of("verdict", "accepted", "commit", HEAD))));

        assertThat(sent.last.getFirst()).isEqualTo(Map.of("state", "read", "entries", List.of()));
    }

    @Test
    void theBaseCommitsEntryNamesNeitherItsRefNorItsSigner() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, BASE, null, PUSHED_BY));
        final Sent sent = new Sent();
        final Map<String, Object> head =
                Map.of(
                        "verdict",
                        "accepted",
                        "commit",
                        HEAD,
                        "ref",
                        "refs/heads/feature",
                        "signer",
                        Map.of("principal", "pushed@example.org"));

        ReaderCuts.of(context, Callers.task(READER), "Arrivals", sent)
                .last(
                        Map.of(
                                "state",
                                "read",
                                "entries",
                                List.of(
                                        head,
                                        Map.of(
                                                "verdict",
                                                "accepted",
                                                "commit",
                                                BASE,
                                                "ref",
                                                "refs/heads/main",
                                                "signer",
                                                Map.of("principal", "base@example.org")))));

        assertThat(sent.last.getFirst())
                .isEqualTo(
                        Map.of(
                                "state",
                                "read",
                                "entries",
                                List.of(head, Map.of("verdict", "accepted", "commit", BASE))));
    }

    @Test
    void aReaderPinnedAgainBetweenTwoAnswersIsCutByTheNewPin() throws IOException {
        final PoreloContext context = context();
        reader(context, new RunPlace.Pin(HEAD, null, null, PUSHED_BY));
        final Sent sent = new Sent();
        final VarlinkServer.Replies replies =
                ReaderCuts.of(context, Callers.task(READER), "Arrivals", sent);
        final Map<String, Object> answer =
                Map.of(
                        "state",
                        "read",
                        "entries",
                        List.of(
                                Map.of("verdict", "accepted", "commit", HEAD),
                                Map.of("verdict", "accepted", "commit", ELSE)));

        replies.more(answer);
        new RunPlace(
                        TaskParts.anothersWork(Set.of(Right.REPLY)),
                        null,
                        PUSH,
                        new RunPlace.Pin(ELSE, null, null, PUSHED_BY))
                .writeTo(state(context, READER));
        replies.more(answer);

        assertThat(rows(sent.more.get(0).get("entries")))
                .containsExactly(Map.of("verdict", "accepted", "commit", HEAD));
        assertThat(rows(sent.more.get(1).get("entries")))
                .containsExactly(Map.of("verdict", "accepted", "commit", ELSE));
    }

    @Test
    void theCutMethodsAreTheSevenWhoseAnswersNameOtherTasks() {
        assertThat(ReaderCuts.METHODS)
                .containsExactlyInAnyOrder(
                        "List", "Watch", "Events", "Arrivals", "Prompts", "Talk", "Authorizations");
        for (final String offered : List.of("List", "Watch", "Events", "Arrivals")) {
            assertThat(McpMarkers.offered(offered)).as(offered).isTrue();
        }
        for (final String withheld : List.of("Prompts", "Talk", "Authorizations")) {
            assertThat(McpMarkers.withheld(withheld)).as(withheld).isPresent();
        }
    }

    /** The rows under a key of a reply, as a list of their own. */
    private static List<Object> rows(final Object value) {
        return new ArrayList<>((List<?>) value);
    }
}
