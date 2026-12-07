package org.fuin.porelo.build.stub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.build.api.BoardChange;
import org.fuin.porelo.build.api.BoardField;
import org.fuin.porelo.build.api.BoardOutcome;
import org.fuin.porelo.build.api.BoardSide;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeIssuesRefused;
import org.fuin.porelo.build.api.InstalledIssuesReader;
import org.fuin.porelo.build.api.IssueChanges;
import org.fuin.porelo.build.api.IssueComment;
import org.fuin.porelo.build.api.IssueLabel;
import org.fuin.porelo.build.api.IssuePage;
import org.fuin.porelo.build.api.LabelChanges;
import org.fuin.porelo.build.api.NewIssue;
import org.fuin.porelo.build.api.TrackerComment;
import org.fuin.porelo.build.api.TrackerIssue;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The stub's issues answers, asked through the real client. */
class StubIssuesTest {

    private static final String API = "https://forge.example/";

    private static final ForgeAccess ACCESS = new ForgeAccess(API, "marker");

    private static final String REPOSITORY = "https://forge.example/acme/app";

    private static final String BOARD = "https://forge.example/orgs/acme/projects/1";

    private static final String ISSUE =
            """
            {"reference": "T-1", "url": "https://forge.example/acme/app/issues/1", "title": "Read an issue",
             "body": "The body.", "state": "open", "transitions": ["completed", "not planned"], "type": "Feature",
             "labels": ["core"], "assignees": ["alice"], "fields": {"Size": "L"}, "parent": "T-0",
             "children": ["T-2"], "blockedBy": [], "version": "v1", "updated": "2026-01-01T00:00:00Z",
             "author": "alice", "authorStanding": "member", "archived": false,
             "fieldsSet": {"Size": "2026-01-01T00:00:00Z"}, "scope": "https://forge.example/acme/app", "number": 1}
            """;

    private static final String ANSWERS =
            """
            {"token": "marker",
             "issues": {"T-1": %s,
                        "T-2": {"reference": "T-2", "url": "https://forge.example/acme/app/issues/2", "title": "Two",
                                "body": "", "state": "open", "transitions": [], "labels": [], "assignees": [],
                                "fields": {}, "children": [], "blockedBy": [], "version": "v1",
                                "updated": "2026-01-01T00:00:00Z", "fieldsSet": {}, "scope": "https://forge.example/acme/app"}},
             "issueComments": {"T-1": [{"id": "c1", "body": "First.", "author": "alice", "created": "2026-01-01T00:00:00Z"}]},
             "boards": {"https://forge.example/orgs/acme/projects/1": ["T-1"]},
             "unlisted": {"https://forge.example/acme/app": ["T-2"]},
             "boardFields": {"https://forge.example/orgs/acme/projects/1": [
               {"name": "Size", "kind": "select", "options": ["S", "L"]}]},
             "labels": {"https://forge.example/acme/app": [{"name": "bug", "color": "d73a4a", "description": "Wrong"}]},
             "issuesRefuseMembers": ["type", "Priority", "parent"]
             %s}
            """;

    @TempDir Path directory;

    @Test
    void anIssueIsReadAsTheAnswersSpellItAndAnUnknownOneIsNoSuchIssue() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final TrackerIssue issue = reader.issue(ACCESS, "T-1");
            assertThat(issue.title()).isEqualTo("Read an issue");
            assertThat(issue.fields()).isEqualTo(Map.of("Size", "L"));
            assertThat(issue.authorStanding()).isEqualTo(TrackerIssue.Standing.MEMBER);
            assertThat(issue.number()).isEqualTo(1L);
            assertThat(reader.issue(ACCESS, "T-2").type()).isNull();
            assertRefused(
                    () -> reader.issue(ACCESS, "T-99"), ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
            assertRefused(
                    () -> reader.issue(new ForgeAccess(API, "other"), "T-1"),
                    ForgeIssuesRefused.Reason.CREDENTIAL_REFUSED);
        }
        assertThat(directory.resolve(StubIssues.WRITES)).as("a read writes nothing").doesNotExist();
    }

    @Test
    void aCreatedIssueIsAnsweredWrittenOnceAndReadBackOnItsBoard() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final TrackerIssue made =
                    reader.create(
                            ACCESS,
                            REPOSITORY,
                            new NewIssue(
                                    "New",
                                    "A body.",
                                    null,
                                    List.of("bug"),
                                    List.of(),
                                    Map.of("Size", "S"),
                                    null,
                                    List.of(),
                                    BOARD));
            assertThat(made.reference()).isEqualTo("STUB-1001");
            assertThat(made.version()).isNotBlank();
            assertThat(made.state()).isEqualTo("open");
            assertThat(made.fields()).isEqualTo(Map.of("Size", "S"));
            assertThat(reader.issue(ACCESS, "STUB-1001")).isEqualTo(made);
            assertThat(reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, null).issues())
                    .extracting(TrackerIssue::reference)
                    .containsExactly("T-1", "STUB-1001");
            assertRefused(
                    () -> reader.create(ACCESS, "https://forge.example/nowhere", minimal()),
                    ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        final List<String> lines = Files.readAllLines(directory.resolve(StubIssues.WRITES));
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst()).contains("\"op\":\"create\"").doesNotContain("marker");
    }

    @Test
    void aCreateWhoseStepIsRefusedNamesTheStepAndTheReferenceMade() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThatThrownBy(
                            () ->
                                    reader.create(
                                            ACCESS,
                                            REPOSITORY,
                                            new NewIssue(
                                                    "Child", "", null, List.of(), List.of(),
                                                    Map.of(), "T-1", List.of(), null)))
                    .isInstanceOfSatisfying(
                            ForgeIssuesRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
                                assertThat(refused.field()).isEqualTo("parent");
                                assertThat(refused.reference()).isEqualTo("STUB-1001");
                            });
            assertThat(reader.issue(ACCESS, "STUB-1001").title())
                    .as("the issue made is there, to be finished rather than made again")
                    .isEqualTo("Child");
        }
    }

    @Test
    void anEditAtTheVersionReadIsWrittenAndAtAStaleOneIsAConflictThatWritesNothing()
            throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final TrackerIssue edited =
                    reader.edit(
                            ACCESS,
                            "T-1",
                            new IssueChanges(
                                    "Renamed",
                                    null,
                                    "completed",
                                    null,
                                    null,
                                    List.of(),
                                    Map.of("Size", "", "Estimate", "3"),
                                    null,
                                    null,
                                    List.of("T-2")),
                            "v1");
            assertThat(edited.title()).isEqualTo("Renamed");
            assertThat(edited.state()).isEqualTo("completed");
            assertThat(edited.assignees()).isEmpty();
            assertThat(edited.fields()).isEqualTo(Map.of("Estimate", "3"));
            assertThat(edited.blockedBy()).containsExactly("T-2");
            assertThat(edited.body()).as("a member left out stays").isEqualTo("The body.");
            assertThat(edited.version()).isNotEqualTo("v1");
            assertThat(reader.issue(ACCESS, "T-1")).isEqualTo(edited);
            assertThatThrownBy(() -> reader.edit(ACCESS, "T-1", title("Again"), "v1"))
                    .isInstanceOfSatisfying(
                            ForgeIssuesRefused.class,
                            refused -> {
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeIssuesRefused.Reason.CONFLICT);
                                assertThat(refused.version()).isEqualTo(edited.version());
                            });
            assertThat(reader.issue(ACCESS, "T-1").title()).isEqualTo("Renamed");
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES)))
                .as("the conflict wrote nothing")
                .hasSize(1);
    }

    @Test
    void anEditOfAMemberTheTrackerCannotHoldIsRefusedByNameAndWritesNothing() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertRefusedField(
                    () ->
                            reader.edit(
                                    ACCESS,
                                    "T-1",
                                    new IssueChanges(
                                            null, null, null, "Bug", null, null, null, null, null,
                                            null),
                                    "v1"),
                    "type");
            assertRefusedField(
                    () ->
                            reader.edit(
                                    ACCESS,
                                    "T-1",
                                    new IssueChanges(
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            Map.of("Priority", "High"),
                                            null,
                                            null,
                                            null),
                                    "v1"),
                    "Priority");
            assertRefusedField(
                    () ->
                            reader.edit(
                                    ACCESS,
                                    "T-1",
                                    new IssueChanges(
                                            null, null, "done", null, null, null, null, null, null,
                                            null),
                                    "v1"),
                    "state");
            assertRefused(
                    () -> reader.edit(ACCESS, "T-99", title("x"), "v1"),
                    ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        }
        assertThat(directory.resolve(StubIssues.WRITES)).doesNotExist();
    }

    @Test
    void aCommentIsWrittenAndJoinsTheIssuesComments() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final IssueComment posted = reader.comment(ACCESS, "T-1", "Done.");
            assertThat(posted.url()).startsWith("https://forge.example/acme/app/issues/1#");
            assertThat(reader.issueComments(ACCESS, "T-1", null).comments())
                    .extracting(TrackerComment::id, TrackerComment::body)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("c1", "First."),
                            org.assertj.core.groups.Tuple.tuple(posted.id(), "Done."));
            assertThat(reader.issueComments(ACCESS, "T-2", null).comments()).isEmpty();
            assertRefused(
                    () -> reader.comment(ACCESS, "T-99", "x"),
                    ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES))).hasSize(1);
    }

    @Test
    void theBoardAnswersItsIssuesFieldsAndChangeTokenAndABoardWriteShowsInTheNextRead()
            throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            final IssuePage first = reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, null);
            assertThat(first.issues()).extracting(TrackerIssue::reference).containsExactly("T-1");
            assertThat(first.fields())
                    .containsExactly(
                            new BoardField("Size", BoardField.Kind.SELECT, List.of("S", "L")));
            assertThat(first.cursor()).isNull();
            assertThat(first.changes()).isNotNull();
            assertThat(reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, first.changes()))
                    .as("unchanged since its change token")
                    .isEqualTo(new IssuePage(List.of(), null, true, first.changes(), null));
            assertThat(
                            reader.board(ACCESS, REPOSITORY, BoardSide.UNLISTED, BOARD, null, null)
                                    .issues())
                    .extracting(TrackerIssue::reference)
                    .containsExactly("T-2");
            assertThat(
                            reader.boardWrite(
                                    ACCESS,
                                    BOARD,
                                    List.of(
                                            new BoardChange("T-2", BoardChange.Place.ADD, Map.of()),
                                            new BoardChange(
                                                    "T-1", BoardChange.Place.REMOVE, Map.of()),
                                            new BoardChange(
                                                    "T-99", BoardChange.Place.ADD, Map.of()),
                                            new BoardChange(
                                                    "T-2",
                                                    BoardChange.Place.KEEP,
                                                    Map.of("Priority", "High")))))
                    .containsExactly(
                            new BoardOutcome("T-2", BoardOutcome.Outcome.DONE, null),
                            new BoardOutcome("T-1", BoardOutcome.Outcome.DONE, null),
                            new BoardOutcome("T-99", BoardOutcome.Outcome.NO_SUCH_ISSUE, null),
                            new BoardOutcome("T-2", BoardOutcome.Outcome.REFUSED, "Priority"));
            final IssuePage after =
                    reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, first.changes());
            assertThat(after.unchanged()).isFalse();
            assertThat(after.issues()).extracting(TrackerIssue::reference).containsExactly("T-2");
            assertRefused(
                    () ->
                            reader.board(
                                    ACCESS,
                                    "https://forge.example/nowhere",
                                    BoardSide.BOARD,
                                    null,
                                    null,
                                    null),
                    ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES))).hasSize(1);
    }

    @Test
    void aBoardWritesFieldsShowOnTheIssueAndAWriteWithNothingDoneWritesNoLine() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThat(
                            reader.boardWrite(
                                    ACCESS,
                                    BOARD,
                                    List.of(
                                            new BoardChange(
                                                    "T-99", BoardChange.Place.ADD, Map.of()),
                                            new BoardChange(
                                                    "T-1",
                                                    BoardChange.Place.KEEP,
                                                    Map.of("Priority", "High")))))
                    .extracting(BoardOutcome::outcome)
                    .containsExactly(
                            BoardOutcome.Outcome.NO_SUCH_ISSUE, BoardOutcome.Outcome.REFUSED);
            assertThat(directory.resolve(StubIssues.WRITES))
                    .as("nothing done, nothing written")
                    .doesNotExist();
            final TrackerIssue before = reader.issue(ACCESS, "T-1");
            reader.boardWrite(
                    ACCESS,
                    BOARD,
                    List.of(
                            new BoardChange(
                                    "T-1",
                                    BoardChange.Place.KEEP,
                                    Map.of("Size", "", "Estimate", "5"))));
            final TrackerIssue after = reader.issue(ACCESS, "T-1");
            assertThat(after.fields()).isEqualTo(Map.of("Estimate", "5"));
            assertThat(after.fieldsSet()).containsOnlyKeys("Estimate");
            assertThat(after.version()).isNotEqualTo(before.version());
            assertThat(reader.board(ACCESS, BOARD, BoardSide.BOARD, null, null, null).issues())
                    .containsExactly(after);
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES))).hasSize(1);
    }

    @Test
    void aLabelIsAddedOnceAndOneAlreadyThereIsNotAddedAgain() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThat(reader.labels(ACCESS, REPOSITORY))
                    .containsExactly(new IssueLabel("bug", "d73a4a", "Wrong"));
            assertThat(reader.addLabel(ACCESS, REPOSITORY, new IssueLabel("bug", null, null)))
                    .isFalse();
            assertThat(reader.addLabel(ACCESS, REPOSITORY, new IssueLabel("fresh", null, null)))
                    .isTrue();
            assertThat(reader.labels(ACCESS, REPOSITORY))
                    .containsExactly(
                            new IssueLabel("bug", "d73a4a", "Wrong"),
                            new IssueLabel("fresh", null, null));
            assertRefused(
                    () -> reader.labels(ACCESS, "https://forge.example/nowhere"),
                    ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES))).hasSize(1);
    }

    @Test
    void anUpdatedLabelStaysOnItsIssuesAndADeletedOneLeavesThem() throws IOException {
        try (InstalledIssuesReader reader = reader(answers(""))) {
            assertThat(reader.serves("label-edit")).isTrue();
            final String made =
                    reader.create(
                                    ACCESS,
                                    REPOSITORY,
                                    new NewIssue(
                                            "New",
                                            "",
                                            null,
                                            List.of("bug", "core"),
                                            List.of(),
                                            Map.of(),
                                            null,
                                            List.of(),
                                            null))
                            .reference();
            assertThat(reader.addLabel(ACCESS, REPOSITORY, new IssueLabel("fresh", null, null)))
                    .isTrue();
            assertRefusedField(
                    () ->
                            reader.updateLabel(
                                    ACCESS,
                                    REPOSITORY,
                                    "bug",
                                    new LabelChanges("fresh", null, null)),
                    "name");
            assertThat(
                            reader.updateLabel(
                                    ACCESS,
                                    REPOSITORY,
                                    "missing",
                                    new LabelChanges("other", null, null)))
                    .isNull();
            assertThat(
                            reader.updateLabel(
                                    ACCESS,
                                    REPOSITORY,
                                    "bug",
                                    new LabelChanges("defect", "00ff00", "")))
                    .isEqualTo(new IssueLabel("defect", "00ff00", null));
            assertThat(reader.labels(ACCESS, REPOSITORY))
                    .containsExactly(
                            new IssueLabel("defect", "00ff00", null),
                            new IssueLabel("fresh", null, null));
            assertThat(reader.issue(ACCESS, made).labels()).containsExactly("defect", "core");
            assertThat(reader.deleteLabel(ACCESS, REPOSITORY, "defect")).isTrue();
            assertThat(reader.deleteLabel(ACCESS, REPOSITORY, "defect")).isFalse();
            assertThat(reader.labels(ACCESS, REPOSITORY))
                    .containsExactly(new IssueLabel("fresh", null, null));
            assertThat(reader.issue(ACCESS, made).labels()).containsExactly("core");
            assertThat(reader.issue(ACCESS, "T-1").labels())
                    .as("an issue without the label keeps its own")
                    .containsExactly("core");
            assertThat(reader.addLabel(ACCESS, REPOSITORY, new IssueLabel("defect", null, null)))
                    .as("a deleted label can be added again")
                    .isTrue();
            assertRefused(
                    () -> reader.deleteLabel(ACCESS, "https://forge.example/nowhere", "bug"),
                    ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        assertThat(Files.readAllLines(directory.resolve(StubIssues.WRITES)))
                .as("create, two labels added, one updated, one deleted; nothing for a miss")
                .hasSize(5);
    }

    @Test
    void issuesRefuseRefusesEveryCallWithWhatItCarries() throws IOException {
        try (InstalledIssuesReader reader =
                reader(
                        answers(
                                ", \"issuesRefuse\": {\"reason\": \"RATE_LIMITED\", \"retryAfter\": 30}"))) {
            assertRefused(
                    () -> reader.issue(ACCESS, "T-1"),
                    refused -> assertThat(refused.retryAfterSeconds()).isEqualTo(30));
        }
        try (InstalledIssuesReader reader =
                reader(
                        answers(
                                ", \"issuesRefuse\": {\"reason\": \"REFUSED\", \"field\": \"board\","
                                        + " \"reference\": \"T-7\"}"))) {
            assertRefused(
                    () -> reader.create(ACCESS, REPOSITORY, minimal()),
                    refused -> {
                        assertThat(refused.field()).isEqualTo("board");
                        assertThat(refused.reference()).isEqualTo("T-7");
                    });
        }
        try (InstalledIssuesReader reader =
                reader(
                        answers(
                                ", \"issuesRefuse\": {\"reason\": \"CONFLICT\", \"version\": \"v9\"}"))) {
            assertRefused(
                    () -> reader.edit(ACCESS, "T-1", title("x"), "v1"),
                    refused -> assertThat(refused.version()).isEqualTo("v9"));
        }
        assertThat(directory.resolve(StubIssues.WRITES)).doesNotExist();
    }

    @Test
    void theStubDescribesEveryIssuesFunctionButThoseLeftOut() throws IOException {
        assertThat(
                        new StubReader(answers(""))
                                .describe()
                                .service("issues")
                                .orElseThrow()
                                .functions())
                .containsExactlyElementsOf(StubIssues.FUNCTIONS);
        try (InstalledIssuesReader reader =
                reader(answers(", \"leaveOut\": [\"edit\", \"board\"]"))) {
            assertThat(reader.serves("edit")).isFalse();
            assertThatThrownBy(() -> reader.edit(ACCESS, "T-1", title("x"), "v1"))
                    .isInstanceOf(FunctionNotSupported.class);
            assertThat(reader.issue(ACCESS, "T-1").reference()).isEqualTo("T-1");
        }
        assertThat(
                        new StubReader(answers(", \"leaveOut\": [\"read\"]"))
                                .describe()
                                .service("issues"))
                .as("read is mandatory: without it the stub serves no issues")
                .isEmpty();
    }

    private static IssueChanges title(final String title) {
        return new IssueChanges(title, null, null, null, null, null, null, null, null, null);
    }

    private static NewIssue minimal() {
        return new NewIssue("New", "", null, List.of(), List.of(), Map.of(), null, List.of(), null);
    }

    private static void assertRefused(final Runnable call, final ForgeIssuesRefused.Reason reason) {
        assertRefused(call, refused -> assertThat(refused.reason()).isEqualTo(reason));
    }

    private static void assertRefused(
            final Runnable call, final Consumer<ForgeIssuesRefused> check) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(ForgeIssuesRefused.class, check::accept);
    }

    private static void assertRefusedField(final Runnable call, final String field) {
        assertRefused(
                call,
                refused -> {
                    assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
                    assertThat(refused.field()).isEqualTo(field);
                    assertThat(refused.reference()).isNull();
                });
    }

    private Path answers(final String more) throws IOException {
        return Files.writeString(
                directory.resolve("answers.json"),
                ANSWERS.formatted(ISSUE, more),
                StandardCharsets.UTF_8);
    }

    private InstalledIssuesReader reader(final Path answers) throws IOException {
        final Path file = directory.resolve(StubReader.FORGE);
        Files.writeString(
                file,
                "#!/bin/sh\n"
                        + StubReader.ANSWERS
                        + "='"
                        + answers
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + StubReader.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return new InstalledIssuesReader(file, StubReader.FORGE, directory.resolve("i.sock"));
    }
}
