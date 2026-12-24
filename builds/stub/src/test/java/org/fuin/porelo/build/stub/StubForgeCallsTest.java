package org.fuin.porelo.build.stub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.api.Catalogs;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ForkedRepository;
import org.fuin.porelo.build.api.InstalledAdminWriter;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.api.PullRequestRow;
import org.fuin.porelo.build.api.RepositoryCreated;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The review contract's list, open from a fork, close with a comment and fork, and the
 * administration contract's repository made, from Porelo's clients through the stub's socket.
 */
class StubForgeCallsTest {

    private static final String TOKEN = "marker";

    private static final ForgeAccess ACCESS = new ForgeAccess("https://forge.example/", TOKEN);

    private static final String UPSTREAM = "git@forge.example:acme/people.git";

    private static final String PR = "https://forge.example/acme/people/pull/7";

    private static final String HEAD = "4e1d2c3b4a5f6e7d8c9b0a1f2e3d4c5b6a7f8e9d";

    private static final String ANSWERS =
            """
            {"token": "marker",
             "accounts": {"%s": {"porelo/forgeAccountId": "77", "porelo/forgeAccountName": "mia"}},
             "opens": {"mia:porelo-card-mia": "%s"},
             "pullRequests": {"%s": [
               {"url": "%s", "number": 7, "title": "Proposed card for mia", "head": "%s",
                "state": "open", "author": "mia", "authorId": "77", "branch": "porelo-card-mia",
                "sourceOwner": "mia", "baseBranch": "main", "openedAt": "2026-11-01T09:00:00Z"},
               {"url": "https://forge.example/acme/people/pull/8", "number": 8, "title": "Other",
                "head": "%s", "state": "open", "author": "ben"}]},
             "reviews": {"%s": {
               "facts": {"repository": "https://forge.example/mia/people", "head": "%s", "base": "%s",
                         "mergeBase": "%s", "state": "open", "approved": false, "author": "mia",
                         "authorId": "77", "branch": "porelo-card-mia", "sourceOwner": "mia",
                         "baseBranch": "main", "openedAt": "2026-11-01T09:00:00Z"},
               "pages": [{}]}}%s}
            """;

    @TempDir Path directory;

    @Test
    void aRowAndAPullRequestCarryTheirOpening() throws IOException {
        try (InstalledReviewReader reader = reader(answers(""))) {
            final List<PullRequestRow> rows =
                    reader.pullRequests(ACCESS, UPSTREAM, ReviewFacts.State.OPEN, null, null)
                            .pullRequests();
            assertThat(rows).hasSize(2);
            final PullRequestOpening mia =
                    new PullRequestOpening(
                            "mia",
                            "77",
                            "porelo-card-mia",
                            "mia",
                            "main",
                            Instant.parse("2026-11-01T09:00:00Z"));
            assertThat(rows.getFirst().opening()).isEqualTo(mia);
            assertThat(rows.get(1).opening())
                    .as("what the forge does not say stays absent")
                    .isEqualTo(new PullRequestOpening("ben", null, null, null, null, null));
            assertThat(
                            reader.pullRequests(
                                            ACCESS, UPSTREAM, ReviewFacts.State.OPEN, "ben", null)
                                    .pullRequests())
                    .extracting(PullRequestRow::number)
                    .containsExactly(8L);
            assertThat(reader.pullRequest(ACCESS, PR).opening()).isEqualTo(mia);
        }
    }

    @Test
    void aPullRequestFromAForkIsMatchedByItsOwnerAndBranchAndRecordedWithItsBody()
            throws IOException {
        final Path answers = answers("");
        try (InstalledReviewReader reader = reader(answers)) {
            assertThat(
                            reader.open(
                                    ACCESS,
                                    UPSTREAM,
                                    "porelo-card-mia",
                                    "Proposed card for mia",
                                    "mia",
                                    "Grants nothing until accepted."))
                    .isEqualTo(new PullRequest(PR, 7L, true));
            assertThatThrownBy(
                            () ->
                                    reader.open(
                                            ACCESS, UPSTREAM, "porelo-card-mia", null, null, null))
                    .as("the branch alone, from upstream itself, is another branch")
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    ForgeReviewRefused.Reason
                                                            .NO_SUCH_PULL_REQUEST));
            assertThat(reader.pullRequestOf(ACCESS, UPSTREAM, "porelo-card-mia", "ben")).isNull();
        }
        assertThat(calls(answers))
                .containsExactly(
                        Map.of(
                                "call", "OpenPullRequest",
                                "account", "mia",
                                "upstream", UPSTREAM,
                                "branch", "porelo-card-mia",
                                "from", "mia",
                                "title", "Proposed card for mia",
                                "body", "Grants nothing until accepted.",
                                "url", PR,
                                "opened", Boolean.TRUE));
        assertThat(Files.readString(answers.resolveSibling(StubReader.CALLS)))
                .as("never the token")
                .doesNotContain(TOKEN);
    }

    @Test
    void aCloseCommentsOnceThenClosesAndAClosedOneIsDoneWithoutAComment() throws IOException {
        final Path answers = answers("");
        try (InstalledReviewReader reader = reader(answers)) {
            reader.close(ACCESS, PR, "Declined.");
            assertThat(reader.pullRequest(ACCESS, PR).state())
                    .as("closed from then on")
                    .isEqualTo(ReviewFacts.State.CLOSED);
            reader.close(ACCESS, PR, "Declined.");
        }
        assertThat(calls(answers))
                .extracting(each -> String.valueOf(each.get("call")))
                .as("the comment before the close, and nothing for one already closed")
                .containsExactly("Comment", "Close");
    }

    @Test
    void aCloseWhoseAnswerIsLostIsUnknownAndAskedAgainPostsNoSecondComment() throws IOException {
        final Path answers = answers(", \"loseClose\": [\"" + PR + "\"]");
        try (InstalledReviewReader reader = reader(answers)) {
            assertThatThrownBy(() -> reader.close(ACCESS, PR, "Declined."))
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    ForgeReviewRefused.Reason
                                                            .WRITE_OUTCOME_UNKNOWN));
            assertThat(reader.pullRequest(ACCESS, PR).state())
                    .as("read before it is closed again: still open")
                    .isEqualTo(ReviewFacts.State.OPEN);
            reader.close(ACCESS, PR, "Declined.");
        }
        assertThat(calls(answers))
                .extracting(each -> String.valueOf(each.get("call")))
                .containsExactly("Comment", "Close");
    }

    @Test
    void aForkIsMadeIntoTheTokensAccountOnce() throws IOException {
        final Path answers = answers("");
        try (InstalledReviewReader reader = reader(answers)) {
            assertThat(reader.fork(ACCESS, UPSTREAM))
                    .isEqualTo(new ForkedRepository("https://forge.example/mia/people", true));
            assertThat(reader.fork(ACCESS, UPSTREAM))
                    .as("the fork already there")
                    .isEqualTo(new ForkedRepository("https://forge.example/mia/people", false));
        }
    }

    @Test
    void aBodyOrACommentPastAPostsBoundIsRefusedBeforeAnythingIsSent() throws IOException {
        final Path answers = answers("");
        final String past =
                "x".repeat(org.fuin.porelo.build.api.ReviewProtocol.MOST_PAGE_BYTES + 1);
        try (InstalledReviewReader reader = reader(answers)) {
            assertThatThrownBy(() -> reader.close(ACCESS, PR, past))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(
                            () ->
                                    reader.open(
                                            ACCESS, UPSTREAM, "porelo-card-mia", null, "mia", past))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(answers.resolveSibling(StubReader.CALLS)).doesNotExist();
    }

    @Test
    void aRepositoryIsMadeOnceAndOneAlreadyThereIsAnsweredNotCreated() throws IOException {
        final Path answers = answers(", \"repositories\": [\"acme/there\"]");
        try (InstalledAdminWriter writer = writer(answers)) {
            assertThat(writer.createRepository(ACCESS, "acme", "fresh", true))
                    .isEqualTo(new RepositoryCreated("https://forge.example/acme/fresh", true));
            assertThat(writer.createRepository(ACCESS, "acme", "fresh", true))
                    .as("asked again")
                    .isEqualTo(new RepositoryCreated("https://forge.example/acme/fresh", false));
            assertThat(writer.createRepository(ACCESS, "acme", "there", true))
                    .isEqualTo(new RepositoryCreated("https://forge.example/acme/there", false));
            assertThatThrownBy(
                            () ->
                                    writer.createRepository(
                                            new ForgeAccess("https://forge.example/", "other"),
                                            "acme",
                                            "fresh",
                                            true))
                    .isInstanceOfSatisfying(
                            ForgeAdminRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    ForgeAdminRefused.Reason.CREDENTIAL_REFUSED));
        }
        assertThat(calls(answers))
                .first()
                .isEqualTo(
                        Map.of(
                                "call",
                                "CreateRepository",
                                "repository",
                                "acme/fresh",
                                "private",
                                Boolean.TRUE,
                                "created",
                                Boolean.TRUE));
    }

    @Test
    void aRefusalTheAnswersNameIsTheAdminContractsRefusal() throws IOException {
        try (InstalledAdminWriter writer =
                writer(answers(", \"adminRefuse\": {\"reason\": \"WRITE_OUTCOME_UNKNOWN\"}"))) {
            assertThatThrownBy(() -> writer.createRepository(ACCESS, "acme", "fresh", true))
                    .isInstanceOfSatisfying(
                            ForgeAdminRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(
                                                    ForgeAdminRefused.Reason
                                                            .WRITE_OUTCOME_UNKNOWN));
        }
    }

    private InstalledReviewReader reader(final Path answers) throws IOException {
        return new InstalledReviewReader(
                StubReader.FORGE,
                Catalogs.of(stub(answers), StubReader.FORGE),
                directory.resolve("r.sock"),
                address -> () -> {});
    }

    private InstalledAdminWriter writer(final Path answers) throws IOException {
        return new InstalledAdminWriter(
                StubReader.FORGE,
                Catalogs.of(stub(answers), StubReader.FORGE),
                directory.resolve("a.sock"),
                LimitFactors.DEFAULT);
    }

    private Path answers(final String more) throws IOException {
        final Path answers = directory.resolve("answers.json");
        Files.writeString(
                answers,
                ANSWERS.formatted(
                        StubReader.tokenKey(TOKEN),
                        PR,
                        UPSTREAM,
                        PR,
                        HEAD,
                        HEAD,
                        PR,
                        HEAD,
                        HEAD,
                        HEAD,
                        more),
                StandardCharsets.UTF_8);
        return answers;
    }

    private static List<Map<String, Object>> calls(final Path answers) throws IOException {
        return Files.readAllLines(answers.resolveSibling(StubReader.CALLS), StandardCharsets.UTF_8)
                .stream()
                .filter(line -> !line.isBlank())
                .map(
                        line -> {
                            final Map<String, Object> each = new java.util.LinkedHashMap<>();
                            ((Map<?, ?>) Json.parseExact(line))
                                    .forEach((key, value) -> each.put(String.valueOf(key), value));
                            return each;
                        })
                .toList();
    }

    private Path stub(final Path answers) throws IOException {
        final Path file = directory.resolve(StubReader.FORGE);
        Files.writeString(
                file,
                "#!/bin/sh\n"
                        + StubReader.ANSWERS
                        + "='"
                        + answers
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + StubReader.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file;
    }
}
