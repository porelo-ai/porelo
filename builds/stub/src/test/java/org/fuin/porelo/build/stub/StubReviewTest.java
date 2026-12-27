package org.fuin.porelo.build.stub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.InputFormat;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.fuin.porelo.build.api.BuildServer;
import org.fuin.porelo.build.api.Catalogs;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.FoundPullRequest;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.ReviewProtocol;
import org.fuin.porelo.contracts.adapter.build.BuildClient;
import org.fuin.porelo.contracts.adapter.build.HeadRequest;
import org.fuin.porelo.contracts.adapter.review.CommentsRequest;
import org.fuin.porelo.contracts.adapter.review.ReviewClient;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StubReviewTest {

    private static final String TOKEN = "vault-token-7f3a";

    private static final ForgeAccess ACCESS = new ForgeAccess("https://forge.example/", TOKEN);

    private static final String PR = "https://forge.example/shop/app/pull/42";

    private static final String HEAD = "4e1d2c3b4a5f6e7d8c9b0a1f2e3d4c5b6a7f8e9d";

    private static final String BASE = "9f8e7d6c5b4a39281706f5e4d3c2b1a098765432";

    private static final String THREAD = "1834527690";

    private static final String ORIGINAL = "7c6b5a49382716f5e4d3c2b1a09f8e7d6c5b4a39";

    private static final String ANSWERS =
            """
            {"token": "%s",
             "heads": {"porelo/fix-login": "%s"},
             "openPullRequests": {"porelo/fix-login": "%s"},
             "reviews": {"%s": {
               "facts": {"repository": "https://forge.example/shop/app", "head": "%s", "base": "%s",
                         "mergeBase": "%s", "state": "open", "approved": false},
               "pages": [%s]%s}}}
            """;

    private static final String PAGE =
            """
            {"version": "2.1.0", "$schema": "https://json.schemastore.org/sarif-2.1.0.json",
             "properties": {"porelo/profileVersion": "2", "porelo/documentKind": "page"},
             "runs": [{"tool": {"driver": {"name": "Porelo"}},
               "versionControlProvenance": [{"repositoryUri": "https://forge.example/shop/app", "revisionId": "%s"}],
               "columnKind": "unicodeCodePoints",
               "properties": {"porelo/pullRequest": "%s", "porelo/baseRevisionId": "%s",
                              "porelo/completeness": "complete"},
               "results": [%s]}]}
            """;

    private static final String RESULT =
            """
            {"guid": "%s", "kind": "review", "level": "none",
             "message": {"text": "%s"},
             "locations": [{"physicalLocation": {"artifactLocation": {"uri": "src/Login.java"},
                                                 "region": {"startLine": 41, "endLine": 43}}}],
             "properties": {"porelo/anchorKind": "line", "porelo/diffSide": "new",
                            "porelo/threadId": "%s", "porelo/threadState": "resolved",
                            "porelo/sourceKind": "forge-account", "porelo/forgeAccountId": "583231",
                            "porelo/forgeAccountName": "octocat"}}
            """;

    private static final JsonSchema PROFILE_2 = profile2();

    @TempDir Path directory;

    @Test
    void aPageAndAPostRoundTripThroughTheStubOverItsSocket() throws IOException {
        final Path answers = answers();
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        StubReader.FORGE,
                        Catalogs.of(stub(answers), StubReader.FORGE),
                        socket(),
                        address -> () -> {})) {

            assertThat(reader.pullRequest(ACCESS, PR))
                    .as("the facts the answers hold")
                    .isEqualTo(
                            new ReviewFacts(
                                    "https://forge.example/shop/app",
                                    HEAD,
                                    BASE,
                                    BASE,
                                    ReviewFacts.State.OPEN,
                                    false,
                                    null,
                                    null,
                                    null,
                                    new ReviewFacts.Account(
                                            StubReader.ACCOUNT_ID, StubReader.ACCOUNT_NAME),
                                    org.fuin.porelo.build.api.PullRequestOpening.UNKNOWN,
                                    42L));
            assertThat(
                            reader.pullRequestOf(
                                    ACCESS,
                                    "git@forge.example:shop/app.git",
                                    "porelo/fix-login",
                                    null))
                    .as("the open pull request from the branch")
                    .isEqualTo(new FoundPullRequest(PR, 42L));
            assertThat(valid(reader.comments(ACCESS, PR, null)))
                    .as("the conversation as the answers hold it")
                    .hasSize(1);

            assertThat(reader.post(ACCESS, PR, submission(THREAD, "Moved the check up."), false))
                    .as("a reply answers its thread")
                    .isEqualTo(THREAD);
            final String opened =
                    reader.post(ACCESS, PR, submission(null, "Refuse a blank one."), true);
            assertThat(opened).as("a new comment opens a thread of its own").isNotEqualTo(THREAD);

            final ConversationPage page = reader.comments(ACCESS, PR, null);
            assertThat(page.cursor()).as("one page, the last").isNull();
            final List<?> results = valid(page);
            assertThat(results).as("each post joined the conversation").hasSize(3);
            assertThat(properties(results.get(1)))
                    .as("the reply, in its thread and its thread's state, as the stub's account")
                    .containsEntry("porelo/threadId", THREAD)
                    .containsEntry("porelo/replyTo", THREAD)
                    .containsEntry("porelo/threadState", "resolved")
                    .containsEntry("porelo/sourceKind", "forge-account")
                    .containsEntry("porelo/forgeAccountId", StubReader.ACCOUNT_ID)
                    .containsEntry("porelo/forgeAccountName", StubReader.ACCOUNT_NAME);
            assertThat(properties(results.get(2)))
                    .as("the new comment, in the thread it opened")
                    .containsEntry("porelo/threadId", opened)
                    .containsEntry("porelo/threadState", "open");
            assertThat(((Map<?, ?>) results.get(2)).get("guid"))
                    .as("a page result carries a guid")
                    .isNotNull();
        }
    }

    @Test
    void resolvesAThreadOnceAsTheTokensAccountAndEveryPageAfterwardsShowsItResolved()
            throws IOException {
        // The forge stand-in a test reads the resolve from: one line beside the posts, the thread
        // resolved on the pages, and a second resolve of it done without a second line.
        final StubReader stub =
                new StubReader(
                        answers(
                                "",
                                page(
                                        result(THREAD, "Check the expiry first.")
                                                .replace("\"resolved\"", "\"open\""))));

        stub.resolve(ACCESS, PR, THREAD);
        stub.resolve(ACCESS, PR, THREAD);

        final List<String> lines = Files.readAllLines(stub.posts(), StandardCharsets.UTF_8);
        assertThat(lines).as("one resolve recorded").hasSize(1);
        final Map<?, ?> logged = (Map<?, ?>) Json.parse(lines.getFirst());
        assertThat(List.of(logged.get("url"), logged.get("resolve"), logged.get("account")))
                .as("its address, its thread and the account it was resolved as")
                .containsExactly(PR, THREAD, StubReader.ACCOUNT_NAME);
        assertThat(logged.containsKey("document")).as("no document, no post").isFalse();
        assertThat(lines.getFirst()).as("never the token").doesNotContain(TOKEN);
        assertThat(properties(valid(stub.comments(ACCESS, PR, null)).getFirst()))
                .as("the thread as the conversation shows it now")
                .containsEntry("porelo/threadState", "resolved");
        assertThatThrownBy(() -> stub.resolve(ACCESS, PR, "77"))
                .as("a thread the conversation does not hold")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .as("reason")
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_THREAD));
    }

    @Test
    void anOutdatedThreadIsAnsweredAsMarkedAndAReplyAddedToItCarriesTheMarkToo()
            throws IOException {
        final String mark =
                "\"porelo/outdated\": true, \"porelo/originalRevisionId\": \"" + ORIGINAL + "\"";
        final StubReader stub =
                new StubReader(
                        answers(
                                "",
                                page(
                                        result(THREAD, "Check the expiry first.")
                                                .replace(
                                                        "\"porelo/anchorKind\"",
                                                        mark + ", \"porelo/anchorKind\""))));
        final Object marked = valid(stub.comments(ACCESS, PR, null)).getFirst();
        assertThat(properties(marked))
                .as("the marked result as the answers hold it")
                .containsEntry("porelo/outdated", true)
                .containsEntry("porelo/originalRevisionId", ORIGINAL);

        stub.post(ACCESS, PR, text(submission(THREAD, "Moved the check up.")), false);
        stub.post(ACCESS, PR, text(submission(null, "Refuse a blank one.")), true);

        final List<?> results = valid(stub.comments(ACCESS, PR, null));
        assertThat(results).as("each post joined the conversation").hasSize(3);
        assertThat(results.getFirst()).as("the marked result, unchanged").isEqualTo(marked);
        assertThat(properties(results.get(1)))
                .as("the reply, marked as its thread")
                .containsEntry("porelo/threadId", THREAD)
                .containsEntry("porelo/outdated", true)
                .containsEntry("porelo/originalRevisionId", ORIGINAL);
        assertThat(properties(results.get(2)))
                .as("a comment that opens its own thread")
                .doesNotContainKeys("porelo/outdated", "porelo/originalRevisionId");
    }

    @Test
    void aSignInIsAnsweredFromTheAnswersWithTheClientThePersonSetUnlessTheyNameOne()
            throws IOException {
        final Path file = answers();
        final Map<String, Object> read = mutable(Json.parseExact(Files.readString(file)));
        read.put(
                "signIn",
                Map.of(
                        "https://forge.example/",
                        Map.of(
                                "kind", "device",
                                "authorizationUrl", "https://auth.example/device",
                                "tokenUrl", "https://auth.example/token",
                                "scopes", "repo"),
                        "https://own.example/",
                        Map.of(
                                "kind", "browser",
                                "authorizationUrl", "https://own.example/authorize",
                                "tokenUrl", "https://own.example/token",
                                "clientId", "its-own-client",
                                "scopes", "")));
        Files.writeString(file, Json.write(read));
        final StubReader stub = new StubReader(file);

        assertThat(stub.signIn("https://forge.example/", "the-persons-client"))
                .as("the client the person set, where the answers name none")
                .satisfies(
                        grant -> {
                            assertThat(grant.clientId()).isEqualTo("the-persons-client");
                            assertThat(grant.tokenUrl()).isEqualTo("https://auth.example/token");
                        });
        assertThat(stub.signIn("https://forge.example/", null).clientId())
                .as("none, where nobody set one")
                .isNull();
        assertThat(stub.signIn("https://own.example/", "ignored").clientId())
                .as("the client the answers ship, as an adapter with an app of its own")
                .isEqualTo("its-own-client");
        assertThatThrownBy(() -> stub.signIn("https://nowhere.example/", null))
                .as("an instance the answers do not name is not reached")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.UNREACHABLE));
    }

    // That a left-out function is answered NotSupported over the socket is
    // StubDescribeContractTest's, and that the reader never calls it InstalledReviewReaderTest's.
    @Test
    void aFunctionItsAnswersLeaveOutIsMissingFromItsDescribe() throws IOException {
        final StubReader stub =
                new StubReader(
                        leavingOut(
                                answers("", page(result(THREAD, "Check the expiry first."))),
                                "thread-resolve"));

        assertThat(stub.describe().service("review").orElseThrow().functions())
                .as("every review function but the one left out")
                .containsExactly(
                        "account",
                        "sign-in",
                        "read",
                        "open",
                        "comment",
                        "thread-open",
                        "list",
                        "close",
                        "fork");
        assertThat(stub.describe().service("build").orElseThrow().functions())
                .as("the build service untouched")
                .containsExactly("read-status", "read-log");
    }

    @Test
    void opensAPullRequestAsFoundWhenOneIsOpenAndAsOpenedWhenTheAnswersNameIt() throws IOException {
        final String fresh = "https://forge.example/shop/app/pull/43";
        final StubReader stub =
                new StubReader(
                        withOpens(
                                answers("", page(result(THREAD, "Check the expiry first."))),
                                "porelo/new-work",
                                fresh));

        assertThat(
                        stub.open(
                                ACCESS,
                                "git@forge.example:shop/app.git",
                                "porelo/fix-login",
                                null,
                                null,
                                null))
                .as("one already open from the branch is found, nothing opened")
                .isEqualTo(new PullRequest(PR, 42L, false));
        assertThat(
                        stub.open(
                                ACCESS,
                                "git@forge.example:shop/app.git",
                                "porelo/new-work",
                                "T",
                                null,
                                null))
                .as("one the answers name for the branch is opened")
                .isEqualTo(new PullRequest(fresh, 43L, true));
        assertThatThrownBy(
                        () ->
                                stub.open(
                                        ACCESS,
                                        "git@forge.example:shop/app.git",
                                        "porelo/none",
                                        null,
                                        null,
                                        null))
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST));
    }

    @Test
    void writesEachPostToItsLogUnderItsOwnAccountWhereTheTokenStandsForNoneAndNeverTheToken()
            throws IOException {
        final StubReader stub = new StubReader(answers());

        stub.post(ACCESS, PR, text(submission(THREAD, "Moved the check up.")), false);

        final String log = Files.readString(stub.posts(), StandardCharsets.UTF_8);
        assertThat(log)
                .as("the post is logged with its address and thread")
                .contains(PR)
                .contains(THREAD)
                .contains("Moved the check up.");
        assertThat(log).as("never the token").doesNotContain(TOKEN);
        assertThat(((Map<?, ?>) Json.parseExact(log.strip())).get("account"))
                .as("the stub's own account, the token standing for none")
                .isEqualTo(StubReader.ACCOUNT_NAME);
    }

    @Test
    void refusesAReplyToAThreadTheConversationDoesNotHoldAndASubmissionOfTwoResults()
            throws IOException {
        final StubReader stub = new StubReader(answers());

        assertThatThrownBy(() -> stub.post(ACCESS, PR, text(submission("77", "Lost.")), true))
                .as("a reply to no thread of the conversation")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .as("reason")
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_THREAD));
        assertThatThrownBy(
                        () ->
                                stub.post(
                                        ACCESS,
                                        PR,
                                        "{\"runs\": [{\"results\": [{\"kind\": \"review\"},"
                                                + " {\"kind\": \"review\"}]}]}",
                                        true))
                .as("a submission of two results")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .as("reason")
                                        .isEqualTo(ForgeReviewRefused.Reason.NOT_IN_PROFILE));
        assertThat(stub.posts()).as("nothing refused was logged").doesNotExist();
    }

    @Test
    void refusesAsItsFileSaysAndOnlyTheTokenItNames() throws IOException {
        final StubReader stub = new StubReader(answers());

        assertThatThrownBy(() -> stub.comments(new ForgeAccess("", "another"), PR, null))
                .as("another token")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .as("reason")
                                        .isEqualTo(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED));
        assertThatThrownBy(() -> stub.pullRequest(ACCESS, PR + "0"))
                .as("a pull request the answers do not hold")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .as("reason")
                                        .isEqualTo(ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST));
        Files.writeString(
                directory.resolve("answers.json"),
                "{\"reviewRefuse\": {\"reason\": \"RATE_LIMITED\", \"retryAfter\": 7}}");
        assertThatThrownBy(() -> stub.comments(ACCESS, PR, null))
                .as("a rate limit the file names, read again on this call")
                .isInstanceOfSatisfying(
                        ForgeReviewRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .as("reason")
                                    .isEqualTo(ForgeReviewRefused.Reason.RATE_LIMITED);
                            assertThat(refused.retryAfterSeconds()).as("retry after").isEqualTo(7);
                        });
    }

    @Test
    void aPostedResultKeepsItsGuidOnEveryPageAndItsNumbersStayWhole() throws IOException {
        final StubReader stub = new StubReader(answers());
        stub.post(ACCESS, PR, text(submission(null, "Refuse a blank one.")), true);

        final ConversationPage first = stub.comments(ACCESS, PR, null);
        final ConversationPage again = stub.comments(ACCESS, PR, null);

        assertThat(((Map<?, ?>) valid(again).get(1)).get("guid"))
                .as("the same guid on every page written")
                .isEqualTo(((Map<?, ?>) valid(first).get(1)).get("guid"));
        assertThat(text(again.document()))
                .as("a line number written as the whole number it is")
                .contains("\"startLine\":41,")
                .doesNotContain("41.0");
    }

    @Test
    void eachForgeAccountsResultCarriesTheTimeTheAnswersGiveElseAFixedOneOfItsOwn()
            throws IOException {
        final String timed =
                result(THREAD, "Check the expiry first.")
                        .replace(
                                "\"porelo/forgeAccountName\": \"octocat\"",
                                "\"porelo/forgeAccountName\": \"octocat\","
                                        + " \"porelo/createdAt\": \"2026-11-20T09:12:05Z\"");
        assertThat(timed).as("the scenario's result with its time").contains("porelo/createdAt");
        final StubReader stub =
                new StubReader(answers("", page(timed + "," + result("77", "Why here?"))));
        stub.post(ACCESS, PR, text(submission(THREAD, "Moved the check up.")), false);

        final List<?> results = valid(stub.comments(ACCESS, PR, null));

        assertThat(results.stream().map(each -> properties(each).get("porelo/createdAt")).toList())
                .as("the time the answers give, else the stub's own, one second apart per comment")
                .containsExactly(
                        "2026-11-20T09:12:05Z",
                        StubReader.FIRST_CREATED_AT.plusSeconds(1).toString(),
                        StubReader.FIRST_CREATED_AT.plusSeconds(2).toString());
    }

    @Test
    void aPostedResultIsWrittenAsTheAccountTheAnswersName() throws IOException {
        final StubReader stub =
                new StubReader(
                        answers(
                                ", \"postedAs\": {\"porelo/sourceKind\": \"forge-account\","
                                        + " \"porelo/forgeAccountId\": \"77\","
                                        + " \"porelo/forgeAccountName\": \"reviewer\"}",
                                page(result(THREAD, "Check the expiry first."))));
        stub.post(ACCESS, PR, text(submission(THREAD, "Moved the check up.")), false);

        assertThat(properties(valid(stub.comments(ACCESS, PR, null)).get(1)))
                .as("the account postedAs names")
                .containsEntry("porelo/forgeAccountId", "77")
                .containsEntry("porelo/forgeAccountName", "reviewer");
    }

    @Test
    void eachPostIsLoggedAndShownUnderTheAccountItsTokenStandsForAndNeverTheToken()
            throws IOException {
        final Path file = answers();
        final Map<String, Object> read = mutable(Json.parseExact(Files.readString(file)));
        read.put(
                StubReader.ACCOUNTS,
                Map.of(
                        StubReader.tokenKey(TOKEN),
                        Map.of(
                                "porelo/forgeAccountId", "77",
                                "porelo/forgeAccountName", "porelo-author")));
        Files.writeString(file, Json.write(read), StandardCharsets.UTF_8);
        final StubReader stub = new StubReader(file);

        stub.post(ACCESS, PR, text(submission(THREAD, "Moved the check up.")), false);

        final String log = Files.readString(stub.posts(), StandardCharsets.UTF_8);
        assertThat(((Map<?, ?>) Json.parseExact(log.strip())).get("account"))
                .as("the account the post went out under")
                .isEqualTo("porelo-author");
        assertThat(log)
                .as("never the token, nor what it is looked up by")
                .doesNotContain(TOKEN)
                .doesNotContain(StubReader.tokenKey(TOKEN));
        assertThat(properties(valid(stub.comments(ACCESS, PR, null)).get(1)))
                .as("the posted result, as that account")
                .containsEntry("porelo/forgeAccountId", "77")
                .containsEntry("porelo/forgeAccountName", "porelo-author");
    }

    private static Map<String, Object> mutable(final Object json) {
        final Map<String, Object> copy = new java.util.LinkedHashMap<>();
        ((Map<?, ?>) json).forEach((key, value) -> copy.put(String.valueOf(key), value));
        return copy;
    }

    @Test
    void answersPageByPageAndRefusesACursorItDidNotGive() throws IOException {
        final StubReader stub =
                new StubReader(
                        answers(
                                "",
                                page(result(THREAD, "First page.")),
                                page(result("1834527691", "Second page."))));
        stub.post(ACCESS, PR, text(submission(THREAD, "A reply.")), false);

        final ConversationPage first = stub.comments(ACCESS, PR, null);
        assertThat(first.cursor()).as("the next page's cursor").isEqualTo("1");
        assertThat(valid(first)).as("the first page as written").hasSize(1);
        final ConversationPage last = stub.comments(ACCESS, PR, first.cursor());
        assertThat(last.cursor()).as("the last page").isNull();
        assertThat(valid(last)).as("the post joined the last page").hasSize(2);
        for (final String cursor : new String[] {"x", "9", "-1"}) {
            assertThatThrownBy(() -> stub.comments(ACCESS, PR, cursor))
                    .as("cursor %s", cursor)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void aPostPastAHundredResultsSpillsOntoAPageOfItsOwn() throws IOException {
        final List<String> hundred = new ArrayList<>();
        for (int i = 0; i < ReviewProtocol.MOST_PAGE_RESULTS; i++) {
            hundred.add(result(Integer.toString(1_000 + i), "Comment " + i + "."));
        }
        final StubReader stub = new StubReader(answers("", page(String.join(",", hundred))));
        stub.post(ACCESS, PR, text(submission(null, "One more.")), true);

        final ConversationPage first = stub.comments(ACCESS, PR, null);
        assertThat(valid(first)).as("a full page").hasSize(ReviewProtocol.MOST_PAGE_RESULTS);
        assertThat(first.cursor()).as("and another after it").isEqualTo("1");
        assertThat(valid(stub.comments(ACCESS, PR, first.cursor())))
                .as("the post on its own page")
                .hasSize(1);
    }

    @Test
    void aPagePastOneMebibyteSpillsOntoTheNext() throws IOException {
        final List<String> large = new ArrayList<>();
        for (int i = 0; i < 90; i++) {
            large.add(result(Integer.toString(1_000 + i), "w".repeat(12_000)));
        }
        final StubReader stub = new StubReader(answers("", page(String.join(",", large))));
        stub.post(ACCESS, PR, text(submission(null, "One more.")), true);

        int results = 0;
        String cursor = null;
        do {
            final ConversationPage page = stub.comments(ACCESS, PR, cursor);
            assertThat(page.document().length)
                    .as("each page within the bound")
                    .isLessThanOrEqualTo(ReviewProtocol.MOST_PAGE_BYTES);
            results += valid(page).size();
            cursor = page.cursor();
        } while (cursor != null);
        assertThat(results).as("every result on one page or another").isEqualTo(91);
    }

    @Test
    void theBuildServiceStillAnswersBesideTheReviewOnTheSameSocket() throws Exception {
        try (BuildServer server = new BuildServer(new StubReader(answers()), socket())) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (HttpClient client =
                    AdapterHttp.client(server.socketPath(), Duration.ofSeconds(10))) {
                final Limits limits = AdapterHttp.within(Duration.ofSeconds(10));
                assertThat(
                                new BuildClient(client)
                                        .head(
                                                new HeadRequest(
                                                        "git@forge.example:shop/app.git",
                                                        "",
                                                        TOKEN,
                                                        "porelo/fix-login"),
                                                limits)
                                        .commit())
                        .as("the build contract")
                        .isEqualTo(HEAD);
                assertThat(
                                new ReviewClient(client)
                                        .comments(new CommentsRequest("", TOKEN, PR, null), limits)
                                        .document())
                        .as("the review contract, on the same connection")
                        .contains(THREAD);
            }
        }
    }

    @Test
    void theFactsAndTheAccountOfALentTokenNameTheAccountTheAnswersGiveForIt() throws IOException {
        final Path answers = answers();
        Files.writeString(
                answers,
                Files.readString(answers, StandardCharsets.UTF_8)
                        .replaceFirst(
                                "\\{",
                                "{\"accounts\": {\""
                                        + StubReader.tokenKey(TOKEN)
                                        + "\": {\"porelo/forgeAccountId\": \"583231\","
                                        + " \"porelo/forgeAccountName\": \"octocat\"}},"),
                StandardCharsets.UTF_8);
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        StubReader.FORGE,
                        Catalogs.of(stub(answers), StubReader.FORGE),
                        socket(),
                        address -> () -> {})) {

            assertThat(reader.pullRequest(ACCESS, PR).account())
                    .as("the account the answers name for the token the call lent, as a post's")
                    .isEqualTo(new ReviewFacts.Account("583231", "octocat"));
            assertThat(reader.account(ACCESS))
                    .as("whose the lent token is, as the answers say")
                    .isEqualTo(new org.fuin.porelo.build.api.ReviewAccount("583231", "octocat"));
        }
    }

    @Test
    void aTokenTheForgeTakesWithoutShowingAnAccountForItIsNoAccount() throws IOException {
        final Path answers = answers();
        Files.writeString(
                answers,
                Files.readString(answers, StandardCharsets.UTF_8)
                        .replaceFirst(
                                "\\{",
                                "{\"accounts\": {\""
                                        + StubReader.tokenKey(TOKEN)
                                        + "\": {\"noAccount\": true}},"),
                StandardCharsets.UTF_8);
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        StubReader.FORGE,
                        Catalogs.of(stub(answers), StubReader.FORGE),
                        socket(),
                        address -> () -> {})) {
            assertThatThrownBy(() -> reader.account(ACCESS))
                    .isInstanceOfSatisfying(
                            ForgeReviewRefused.class,
                            refused ->
                                    assertThat(refused.reason())
                                            .isEqualTo(ForgeReviewRefused.Reason.NO_ACCOUNT));
        }
    }

    @Test
    void aDescribeLeavingOutAccountIsNeverAskedWhoseATokenIs() throws IOException {
        final Path answers = leavingOut(answers(), "account");
        assertThat(new StubReader(answers).describe().service("review").orElseThrow().functions())
                .as("account is not described")
                .doesNotContain("account");
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        StubReader.FORGE,
                        Catalogs.of(stub(answers), StubReader.FORGE),
                        socket(),
                        address -> () -> {})) {
            assertThatThrownBy(() -> reader.account(ACCESS))
                    .as("the reader refuses before any call is made")
                    .isInstanceOf(RuntimeException.class);
        }
    }

    @Test
    void aMergedPullRequestsFactsCarryWhenTheForgeMergedItAndItsApproval() throws IOException {
        final Path answers = answers();
        Files.writeString(
                answers,
                Files.readString(answers, StandardCharsets.UTF_8)
                        .replace(
                                "\"state\": \"open\", \"approved\": false",
                                "\"state\": \"merged\", \"approved\": true, \"mergeCommit\": \""
                                        + HEAD
                                        + "\", \"mergedHead\": \"main\","
                                        + " \"decidedAt\": \"2026-11-20T10:15:30Z\""),
                StandardCharsets.UTF_8);
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        StubReader.FORGE,
                        Catalogs.of(stub(answers), StubReader.FORGE),
                        socket(),
                        address -> () -> {})) {

            final ReviewFacts facts = reader.pullRequest(ACCESS, PR);

            assertThat(facts.decidedAt())
                    .as("the time the answers give for the merge")
                    .isEqualTo(java.time.Instant.parse("2026-11-20T10:15:30Z"));
            assertThat(facts.approved()).as("the approval the answers give").isTrue();
        }
    }

    private Path answers() throws IOException {
        return answers("", page(result(THREAD, "Check the expiry first.")));
    }

    private Path answers(final String more, final String... pages) throws IOException {
        return Files.writeString(
                directory.resolve("answers.json"),
                ANSWERS.formatted(
                        TOKEN, HEAD, PR, PR, HEAD, BASE, BASE, String.join(",", pages), more),
                StandardCharsets.UTF_8);
    }

    /** Adds the functions an adapter's answers leave out of its describe. */
    private static Path leavingOut(final Path answers, final String... functions)
            throws IOException {
        final String listed =
                java.util.Arrays.stream(functions)
                        .map(function -> "\"" + function + "\"")
                        .collect(java.util.stream.Collectors.joining(", "));
        return Files.writeString(
                answers,
                Files.readString(answers, StandardCharsets.UTF_8)
                        .replaceFirst("\\{", "{\"leaveOut\": [" + listed + "],"),
                StandardCharsets.UTF_8);
    }

    /** Adds a pull request the answers open for a branch. */
    private static Path withOpens(final Path answers, final String branch, final String url)
            throws IOException {
        return Files.writeString(
                answers,
                Files.readString(answers, StandardCharsets.UTF_8)
                        .replaceFirst("\\{", "{\"opens\": {\"" + branch + "\": \"" + url + "\"},"),
                StandardCharsets.UTF_8);
    }

    private static String page(final String results) {
        return PAGE.formatted(HEAD, PR, BASE, results);
    }

    private static String result(final String thread, final String text) {
        return RESULT.formatted(UUID.randomUUID(), text, thread);
    }

    private static byte[] submission(final String replyTo, final String text) {
        final String reply = replyTo == null ? "" : ", \"porelo/replyTo\": \"" + replyTo + "\"";
        return ("""
        {"version": "2.1.0", "$schema": "https://json.schemastore.org/sarif-2.1.0.json",
         "properties": {"porelo/profileVersion": "2", "porelo/documentKind": "submission"},
         "runs": [{"tool": {"driver": {"name": "Porelo"}},
           "versionControlProvenance": [{"repositoryUri": "https://forge.example/shop/app",
                                         "revisionId": "%s"}],
           "columnKind": "unicodeCodePoints",
           "properties": {"porelo/pullRequest": "%s", "porelo/baseRevisionId": "%s"},
           "results": [{"kind": "review", "level": "none", "message": {"text": "%s"},
           "locations": [{"physicalLocation": {"artifactLocation": {"uri": "src/Login.java"},
                                               "region": {"startLine": 41, "endLine": 43}}}],
           "properties": {"porelo/anchorKind": "line", "porelo/diffSide": "new"%s}}]}]}
        """
                        .formatted(HEAD, PR, BASE, text, reply))
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String text(final byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** Holds a page to profile 2 and returns its results. */
    private static List<?> valid(final ConversationPage page) {
        assertThat(PROFILE_2.validate(text(page.document()), InputFormat.JSON))
                .as("the page holds to profile 2")
                .isEmpty();
        final Map<?, ?> document = (Map<?, ?>) Json.parse(text(page.document()));
        final Map<?, ?> run = (Map<?, ?>) ((List<?>) document.get("runs")).getFirst();
        return (List<?>) run.get("results");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> properties(final Object result) {
        return (Map<String, Object>) ((Map<?, ?>) result).get("properties");
    }

    private static JsonSchema profile2() {
        try (InputStream in =
                StubReviewTest.class.getResourceAsStream(
                        "/porelo-contracts/json-schema/review/review-profile-2.schema.json")) {
            return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
                    .getSchema(Objects.requireNonNull(in, "profile 2's schema"));
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private Path socket() {
        return directory.resolve("r.sock");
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
