package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The issues client against an adapter started as an executable: every method round-trips through
 * the adapter's server and back, each refusal arrives as the contract names it, and an answer past
 * the contract's bounds is the adapter's fault.
 */
class InstalledIssuesReaderTest {

    private static final String API = "https://tracker.example/";

    private static final ForgeAccess ACCESS = new ForgeAccess(API, "marker");

    @TempDir Path directory;

    @Test
    void everyMethodRoundTripsAndTheTrackerGetsWhatWasSent() throws IOException {
        final Path log = directory.resolve("calls.log");
        final NewIssue fresh =
                new NewIssue(
                        "New",
                        "A *body*.",
                        "Task",
                        List.of("core"),
                        List.of("octo"),
                        Map.of("Size", "S"),
                        "T-0",
                        List.of("T-4"),
                        "https://tracker.example/orgs/o/projects/1");
        final IssueChanges changes =
                new IssueChanges(
                        "Renamed",
                        "Body.",
                        "completed",
                        "Bug",
                        List.of("bug"),
                        List.of(),
                        Map.of("Priority", ""),
                        "",
                        List.of("T-2"),
                        List.of());
        final BoardChange change =
                new BoardChange("T-1", BoardChange.Place.ADD, Map.of("Status", "Todo"));
        final IssueLabel label = new IssueLabel("fresh", "00ff00", "New");
        try (InstalledIssuesReader reader = reader(FakeIssuesReader.class, log)) {
            assertThat(reader.issue(ACCESS, "T-1")).isEqualTo(FakeIssuesReader.ISSUE);
            assertThat(reader.issue(ACCESS, "PROJ-12")).isEqualTo(FakeIssuesReader.BARE);
            assertThat(reader.create(ACCESS, "o/r", fresh)).isEqualTo(FakeIssuesReader.ISSUE);
            assertThat(reader.edit(ACCESS, "T-1", changes, "v1")).isEqualTo(FakeIssuesReader.BARE);
            assertThat(reader.edit(ACCESS, "T-1", emptyChanges(), "v1"))
                    .isEqualTo(FakeIssuesReader.BARE);
            assertThat(reader.comment(ACCESS, "T-1", "Done."))
                    .isEqualTo(new IssueComment("c3", "https://tracker.example/T-1#c3"));
            assertThat(reader.comment(ACCESS, "PROJ-12", "Done."))
                    .isEqualTo(new IssueComment("c3", null));
            assertThat(reader.issueComments(ACCESS, "T-1", null))
                    .isEqualTo(FakeIssuesReader.COMMENTS);
            assertThat(reader.issueComments(ACCESS, "T-1", "comments-2"))
                    .isEqualTo(new CommentPage(List.of(), null));
            assertThat(reader.board(ACCESS, "o/r", BoardSide.BOARD, null, null, null))
                    .isEqualTo(FakeIssuesReader.FIRST);
            assertThat(reader.board(ACCESS, "o/r", BoardSide.BOARD, null, "page-2", null))
                    .isEqualTo(FakeIssuesReader.LAST);
            assertThat(reader.board(ACCESS, "o/r", BoardSide.BOARD, null, null, "changes-1"))
                    .isEqualTo(FakeIssuesReader.UNCHANGED);
            assertThat(
                            reader.board(
                                    ACCESS,
                                    "https://tracker.example/o/r",
                                    BoardSide.UNLISTED,
                                    "https://tracker.example/orgs/o/projects/1",
                                    null,
                                    null))
                    .isEqualTo(FakeIssuesReader.FIRST);
            assertThat(
                            reader.boardWrite(
                                    ACCESS,
                                    "o/r",
                                    List.of(
                                            change,
                                            new BoardChange(
                                                    "gone", BoardChange.Place.REMOVE, Map.of()),
                                            new BoardChange(
                                                    "refused", BoardChange.Place.KEEP, Map.of()),
                                            new BoardChange(
                                                    "lost", BoardChange.Place.KEEP, Map.of()))))
                    .containsExactly(
                            new BoardOutcome("T-1", BoardOutcome.Outcome.DONE, null),
                            new BoardOutcome("gone", BoardOutcome.Outcome.NO_SUCH_ISSUE, null),
                            new BoardOutcome("refused", BoardOutcome.Outcome.REFUSED, "Size"),
                            new BoardOutcome("lost", BoardOutcome.Outcome.UNKNOWN, null));
            assertThat(reader.labels(ACCESS, "o/r")).isEqualTo(FakeIssuesReader.LABELS);
            assertThat(reader.addLabel(ACCESS, "o/r", label)).isTrue();
            assertThat(reader.addLabel(ACCESS, "o/r", new IssueLabel("bug", null, null))).isFalse();
            assertThat(reader.account(ACCESS)).isEqualTo(new ReviewAccount("77", "octo"));
            assertThat(reader.signIn(API, "client"))
                    .isEqualTo(
                            new SignInGrant(
                                    SignInGrant.Kind.DEVICE,
                                    "https://tracker.example/device",
                                    "https://tracker.example/token",
                                    "client",
                                    "issues"));
        }
        assertThat(Files.readAllLines(log))
                .as("what reached the tracker, each record as it was sent")
                .containsExactly(
                        "issue T-1",
                        "issue PROJ-12",
                        "create o/r " + fresh,
                        "edit T-1 v1 " + changes,
                        "edit T-1 v1 " + emptyChanges(),
                        "comment T-1 Done.",
                        "comment PROJ-12 Done.",
                        "comments T-1 null",
                        "comments T-1 comments-2",
                        "board o/r BOARD null null null",
                        "board o/r BOARD null page-2 null",
                        "board o/r BOARD null null changes-1",
                        "board https://tracker.example/o/r UNLISTED"
                                + " https://tracker.example/orgs/o/projects/1 null null",
                        "boardWrite o/r ["
                                + change
                                + ", "
                                + new BoardChange("gone", BoardChange.Place.REMOVE, Map.of())
                                + ", "
                                + new BoardChange("refused", BoardChange.Place.KEEP, Map.of())
                                + ", "
                                + new BoardChange("lost", BoardChange.Place.KEEP, Map.of())
                                + "]",
                        "labels o/r",
                        "addLabel o/r " + label,
                        "addLabel o/r " + new IssueLabel("bug", null, null),
                        "account",
                        "signIn " + API + " client");
    }

    @Test
    void eachRefusalArrivesWithWhatItCarries() throws IOException {
        try (InstalledIssuesReader reader = reader(FakeIssuesReader.class, null)) {
            assertRefused(
                    () -> reader.edit(ACCESS, "conflict", emptyChanges(), "v1"),
                    refused -> {
                        assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.CONFLICT);
                        assertThat(refused.version()).isEqualTo("v9");
                    });
            assertRefused(
                    () -> reader.create(ACCESS, "refused", minimal()),
                    refused -> {
                        assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
                        assertThat(refused.field()).isEqualTo("board");
                        assertThat(refused.reference()).isEqualTo("T-7");
                    });
            assertRefused(
                    () -> reader.issue(ACCESS, "limited"),
                    refused -> {
                        assertThat(refused.reason())
                                .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
                        assertThat(refused.retryAfterSeconds()).isEqualTo(30);
                    });
            assertRefused(
                    () -> reader.edit(ACCESS, "lost", emptyChanges(), "v1"),
                    refused ->
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN));
            assertRefused(
                    () -> reader.issue(ACCESS, "gone"),
                    refused ->
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE));
            assertThatThrownBy(() -> reader.issue(ACCESS, "lost"))
                    .as("a read cannot have an unknown outcome: it is the adapter's failure")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("WriteOutcomeUnknown");
        }
    }

    @Test
    void aFunctionTheAdapterDoesNotServeIsRefusedBeforeAnythingIsSent() throws IOException {
        final Path log = directory.resolve("calls.log");
        try (InstalledIssuesReader reader = reader(ReadOnly.class, log)) {
            assertThat(reader.serves("read")).isTrue();
            assertThat(reader.serves("edit")).isFalse();
            assertThatThrownBy(() -> reader.edit(ACCESS, "T-1", emptyChanges(), "v1"))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> assertThat(refused.function()).isEqualTo("edit"));
            assertThatThrownBy(() -> reader.create(ACCESS, "o/r", minimal()))
                    .isInstanceOf(FunctionNotSupported.class);
            assertThat(reader.issue(ACCESS, "T-1")).isEqualTo(FakeIssuesReader.ISSUE);
            assertThat(reader.serves("label-edit")).isFalse();
            assertThatThrownBy(() -> reader.deleteLabel(ACCESS, "o/r", "bug"))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> assertThat(refused.function()).isEqualTo("label-edit"));
            assertThatThrownBy(
                            () ->
                                    reader.updateLabel(
                                            ACCESS,
                                            "o/r",
                                            "bug",
                                            new LabelChanges("defect", null, null)))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> assertThat(refused.function()).isEqualTo("label-edit"));
        }
        assertThat(Files.readAllLines(log)).containsExactly("issue T-1");
    }

    @Test
    void aLabelIsDeletedOrUpdatedAndTheTrackerGetsWhatWasSent() throws IOException {
        final Path log = directory.resolve("calls.log");
        final LabelChanges recolor = new LabelChanges(null, "00ff00", "");
        final LabelChanges rename = new LabelChanges("defect", null, null);
        final LabelChanges taken = new LabelChanges("plain", null, null);
        try (InstalledIssuesReader reader = reader(FakeIssuesReader.class, log)) {
            assertThat(reader.serves("label-edit")).isTrue();
            assertThat(reader.deleteLabel(ACCESS, "o/r", "bug")).isTrue();
            assertThat(reader.deleteLabel(ACCESS, "o/r", "missing")).isFalse();
            assertThat(reader.updateLabel(ACCESS, "o/r", "bug", recolor))
                    .isEqualTo(new IssueLabel("bug", "00ff00", null));
            assertThat(reader.updateLabel(ACCESS, "o/r", "bug", rename))
                    .isEqualTo(new IssueLabel("defect", "d73a4a", "Something is wrong"));
            assertThat(reader.updateLabel(ACCESS, "o/r", "missing", rename)).isNull();
            assertRefused(
                    () -> reader.updateLabel(ACCESS, "o/r", "bug", taken),
                    refused -> {
                        assertThat(refused.reason()).isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
                        assertThat(refused.field()).isEqualTo("name");
                        assertThat(refused.reference()).isNull();
                    });
            assertRefused(
                    () -> reader.deleteLabel(ACCESS, "lost", "bug"),
                    refused ->
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        }
        assertThat(Files.readAllLines(log))
                .as("what reached the tracker, each record as it was sent")
                .containsExactly(
                        "deleteLabel o/r bug",
                        "deleteLabel o/r missing",
                        "updateLabel o/r bug " + recolor,
                        "updateLabel o/r bug " + rename,
                        "updateLabel o/r missing " + rename,
                        "updateLabel o/r bug " + taken,
                        "deleteLabel lost bug");
    }

    @Test
    void aPageOrTextPastTheContractsBoundsIsTheAdaptersFault() throws IOException {
        try (InstalledIssuesReader reader = reader(FakeIssuesReader.class, null)) {
            assertBeyond(() -> reader.issue(ACCESS, "huge"), "beyond 1 MiB");
            assertBeyond(
                    () -> reader.board(ACCESS, "huge", BoardSide.BOARD, null, null, null),
                    "page beyond 1 MiB");
            assertBeyond(
                    () -> reader.board(ACCESS, "long", BoardSide.BOARD, null, null, null),
                    "cursor beyond its bound");
            assertBeyond(
                    () -> reader.issueComments(ACCESS, "long", null), "cursor beyond its bound");
        }
        final List<Object> issues = new ArrayList<>();
        for (int at = 0; at <= IssuePage.MAX_ISSUES; at++) {
            issues.add(FakeIssuesReader.BARE.asMap());
        }
        try (InstalledIssuesReader reader =
                raw(
                        Map.of(
                                IssuesProtocol.BOARD,
                                List.of(
                                        Map.of(
                                                "parameters",
                                                Map.of(
                                                        "issues",
                                                        issues,
                                                        "unchanged",
                                                        Boolean.FALSE)))))) {
            assertBeyond(
                    () -> reader.board(ACCESS, "o/r", BoardSide.BOARD, null, null, null),
                    "not a page of issues");
        }
    }

    @Test
    void aWriteWhoseAnswerNeverCameIsWriteOutcomeUnknownAndAReadIsTheAdaptersFault()
            throws IOException {
        try (InstalledIssuesReader reader = raw(Map.of())) {
            assertRefused(
                    () -> reader.create(ACCESS, "o/r", minimal()),
                    refused ->
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN));
            assertRefused(
                    () -> reader.comment(ACCESS, "T-1", "Done."),
                    refused ->
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN));
        }
        try (InstalledIssuesReader reader = raw(Map.of())) {
            assertThatThrownBy(() -> reader.issue(ACCESS, "T-1"))
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void theLentTokenIsInNoMessageAndNoLogLine() throws IOException {
        final Path log = directory.resolve("calls.log");
        try (InstalledIssuesReader reader = reader(FakeIssuesReader.class, log)) {
            for (final Runnable call :
                    List.<Runnable>of(
                            () -> reader.issue(ACCESS, "leak"),
                            () -> reader.edit(ACCESS, "leak", emptyChanges(), "v1"),
                            () -> reader.labels(ACCESS, "leak"))) {
                assertThatThrownBy(call::run)
                        .isInstanceOf(BuildReaderException.class)
                        .satisfies(
                                ex ->
                                        assertThat(String.valueOf(ex.getMessage()))
                                                .contains("is no good")
                                                .doesNotContain(ACCESS.token()));
            }
        }
        assertThat(Files.readString(log)).doesNotContain(ACCESS.token());
    }

    @Test
    void aRefusalHoldingTheLentTokenArrivesWithoutItOrIsTheAdaptersFault() throws IOException {
        final String secret = "ghp_sentinel123";
        final ForgeAccess lent = new ForgeAccess(API, secret);
        try (InstalledIssuesReader reader =
                raw(
                        Map.of(
                                IssuesProtocol.EDIT,
                                List.of(
                                        refusal("Conflict", Map.of("version", "v-" + secret)),
                                        refusal("Refused", Map.of("field", "denied " + secret)),
                                        refusal(
                                                "Refused",
                                                Map.of("field", "board", "reference", secret)),
                                        refusal("Refused", Map.of("field", "f".repeat(129))),
                                        refusal(
                                                "Refused",
                                                Map.of("field", "board", "reference", "bad ref")),
                                        refusal("Conflict", Map.of("version", "v\n1")))))) {
            for (int at = 0; at < 6; at++) {
                assertThatThrownBy(() -> reader.edit(lent, "T-1", emptyChanges(), "v1"))
                        .as("answer %d", at)
                        .satisfies(
                                thrown -> {
                                    assertThat(String.valueOf(thrown.getMessage()))
                                            .doesNotContain(secret);
                                    if (thrown instanceof ForgeIssuesRefused refused) {
                                        assertThat(
                                                        String.valueOf(refused.version())
                                                                + refused.field()
                                                                + refused.reference())
                                                .doesNotContain(secret)
                                                .doesNotContain("\n");
                                        assertThat(String.valueOf(refused.field()).length())
                                                .isLessThanOrEqualTo(128);
                                    } else {
                                        assertThat(thrown).isInstanceOf(BuildReaderException.class);
                                    }
                                });
            }
        }
    }

    @Test
    void aReferenceTextOrCursorOutsideTheBoundsIsNeverSent() throws IOException {
        final Path log = directory.resolve("calls.log");
        final String over = "x".repeat(IssuesProtocol.MAX_TEXT_BYTES + 1);
        try (InstalledIssuesReader reader = reader(FakeIssuesReader.class, log)) {
            for (final Runnable call :
                    List.<Runnable>of(
                            () -> reader.issue(ACCESS, "bad ref"),
                            () ->
                                    reader.create(
                                            ACCESS,
                                            "o/r",
                                            new NewIssue(
                                                    "New", over, null, List.of(), List.of(),
                                                    Map.of(), null, List.of(), null)),
                            () ->
                                    reader.create(
                                            ACCESS,
                                            "o/r",
                                            new NewIssue(
                                                    "New", "", null, List.of(), List.of(), Map.of(),
                                                    "bad ref", List.of(), null)),
                            () ->
                                    reader.edit(
                                            ACCESS,
                                            "T-1",
                                            new IssueChanges(
                                                    null, over, null, null, null, null, null, null,
                                                    null, null),
                                            "v1"),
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
                                                    null,
                                                    null,
                                                    List.of("bad ref"),
                                                    null),
                                            "v1"),
                            () ->
                                    reader.boardWrite(
                                            ACCESS,
                                            "o/r",
                                            List.of(
                                                    new BoardChange(
                                                            "bad ref",
                                                            BoardChange.Place.ADD,
                                                            Map.of()))),
                            () -> reader.issueComments(ACCESS, "T-1", " "),
                            () -> reader.issueComments(ACCESS, "T-1", "c".repeat(257)),
                            () ->
                                    reader.board(
                                            ACCESS,
                                            "o/r",
                                            BoardSide.BOARD,
                                            null,
                                            null,
                                            "c".repeat(257)))) {
                assertThatThrownBy(call::run).isInstanceOf(IllegalArgumentException.class);
            }
        }
        assertThat(log).as("nothing reached the tracker").doesNotExist();
    }

    @Test
    void anAnswerWithAReferenceOrNumberOrFlagOfAnotherShapeIsTheAdaptersFault() throws IOException {
        final Map<String, Object> badReference =
                new java.util.LinkedHashMap<>(FakeIssuesReader.BARE.asMap());
        badReference.put("reference", "bad ref");
        final Map<String, Object> badBlocker =
                new java.util.LinkedHashMap<>(FakeIssuesReader.BARE.asMap());
        badBlocker.put("blockedBy", List.of("bad ref"));
        final Map<String, Object> fraction =
                new java.util.LinkedHashMap<>(FakeIssuesReader.BARE.asMap());
        fraction.put("number", Double.valueOf(2.5));
        try (InstalledIssuesReader reader =
                raw(
                        Map.of(
                                IssuesProtocol.ISSUE,
                                List.of(
                                        answer(Map.of("issue", badReference)),
                                        answer(Map.of("issue", badBlocker)),
                                        answer(Map.of("issue", fraction))),
                                IssuesProtocol.BOARD,
                                List.of(
                                        answer(Map.of("issues", List.of(), "unchanged", "yes")),
                                        answer(Map.of("issues", List.of())),
                                        answer(
                                                Map.of(
                                                        "issues",
                                                        List.of(),
                                                        "unchanged",
                                                        Boolean.FALSE,
                                                        "cursor",
                                                        "a\tb")))))) {
            for (int at = 0; at < 3; at++) {
                assertThatThrownBy(() -> reader.issue(ACCESS, "T-1"))
                        .as("issue answer %d", at)
                        .isInstanceOf(BuildReaderException.class);
            }
            for (int at = 0; at < 3; at++) {
                assertThatThrownBy(
                                () ->
                                        reader.board(
                                                ACCESS, "o/r", BoardSide.BOARD, null, null, null))
                        .as("board answer %d", at)
                        .isInstanceOf(BuildReaderException.class);
            }
        }
    }

    private static Map<String, Object> answer(final Map<String, Object> parameters) {
        return Map.of("parameters", parameters);
    }

    private static Map<String, Object> refusal(
            final String error, final Map<String, Object> parameters) {
        return Map.of("error", IssuesProtocol.INTERFACE + "." + error, "parameters", parameters);
    }

    /** An issue tracker adapter serving read alone. */
    public static final class ReadOnly {

        private ReadOnly() {}

        /**
         * Serves.
         *
         * @param arguments As every adapter takes them.
         */
        public static void main(final String[] arguments) {
            BuildMain.run(new FakeIssuesReader(List.of("read")), arguments);
        }
    }

    private static IssueChanges emptyChanges() {
        return new IssueChanges(null, null, null, null, null, null, null, null, null, null);
    }

    private static NewIssue minimal() {
        return new NewIssue("New", "", null, List.of(), List.of(), Map.of(), null, List.of(), null);
    }

    private static void assertRefused(
            final Runnable call, final Consumer<ForgeIssuesRefused> check) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(ForgeIssuesRefused.class, check::accept);
    }

    private static void assertBeyond(final Runnable call, final String message) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining(message);
    }

    private InstalledIssuesReader raw(final Map<String, List<Object>> answers) throws IOException {
        return new InstalledIssuesReader(
                RawForgeAdapter.install(directory, answers),
                RawForgeAdapter.NAME,
                directory.resolve("r.sock"));
    }

    private InstalledIssuesReader reader(final Class<?> main, final Path log) throws IOException {
        final Path file = directory.resolve("adapter-" + System.nanoTime());
        Files.writeString(
                file,
                "#!/bin/sh\n"
                        + (log == null ? "" : FakeIssuesReader.LOG + "='" + log + "' ")
                        + "exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + main.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return new InstalledIssuesReader(file, "tracker", directory.resolve("i.sock"));
    }
}
