package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.access.Proposals.Pull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Card proposals through the organization forge's adapter, the stub adapter standing in for it.
 * Harm guarded: a card proposed or a proposal closed somewhere else than the organization's
 * repository, a pull request judged on facts the forge did not give, a stranger's pull request
 * stopping everyone's proposals, a second pull request or a second comment after a lost answer, the
 * token or what steers a terminal in a message, and a refusal whose reason nobody is told.
 */
class ForgeCardProposalsTest {

    private static final String UPSTREAM = "git@forge.example:acme/people.git";

    private static final String PR = "https://forge.example/acme/people/pull/7";

    private static final String HEAD = "4e1d2c3b4a5f6e7d8c9b0a1f2e3d4c5b6a7f8e9d";

    private static final String ROW_HEAD = "9f8e7d6c5b4a39281706f5e4d3c2b1a098765432";

    /** Mia's pull request as the stub's facts give it. */
    private static final Pull MIAS =
            new Pull(
                    7,
                    PR,
                    "mia",
                    "porelo-card-mia",
                    "main",
                    HEAD,
                    "2026-11-01T09:00:00Z",
                    true,
                    false,
                    "mia");

    @TempDir Path directory;

    private StubAdapter stub;

    private Map<String, Object> answers;

    private Map<String, Object> facts;

    private final AtomicInteger started = new AtomicInteger();

    @BeforeEach
    void answering() throws IOException {
        stub = new StubAdapter(directory);
        facts = facts("open");
        answers = new LinkedHashMap<>();
        answers.put("token", StubAdapter.TOKEN);
        answers.put(
                "accounts",
                Map.of(
                        StubReader.tokenKey(StubAdapter.TOKEN),
                        Map.of("porelo/forgeAccountId", "77", "porelo/forgeAccountName", "mia")));
        answers.put("opens", Map.of("mia:porelo-card-mia", PR));
        answers.put("pullRequests", Map.of(UPSTREAM, new ArrayList<>(List.of(row(PR, 7)))));
        answers.put("reviews", Map.of(PR, review(facts)));
        stub.answers(answers);
    }

    private static Map<String, Object> facts(final String state) {
        final Map<String, Object> facts = new LinkedHashMap<>();
        // Mia's pull request comes from her fork: its head lies there.
        facts.put("repository", "https://forge.example/mia/people");
        facts.put("head", HEAD);
        facts.put("base", HEAD);
        facts.put("mergeBase", HEAD);
        facts.put("state", state);
        facts.put("approved", Boolean.FALSE);
        if (state.equals("merged")) {
            facts.put("mergeCommit", HEAD);
            facts.put("mergedHead", "main");
            facts.put("decidedAt", "2026-11-02T09:00:00Z");
        }
        facts.putAll(opening());
        return facts;
    }

    private static Map<String, Object> review(final Map<String, Object> facts) {
        return Map.of("facts", facts, "pages", List.of(Map.of()));
    }

    private static Map<String, Object> row(final String url, final long number) {
        final Map<String, Object> row = new LinkedHashMap<>(opening());
        row.put("url", url);
        row.put("number", number);
        row.put("title", "Proposed card for mia");
        row.put("head", ROW_HEAD);
        row.put("state", "open");
        return row;
    }

    private static Map<String, Object> opening() {
        final Map<String, Object> opening = new LinkedHashMap<>();
        opening.put("author", "mia");
        opening.put("authorId", "77");
        opening.put("branch", "porelo-card-mia");
        opening.put("sourceOwner", "mia");
        opening.put("baseBranch", "main");
        opening.put("openedAt", "2026-11-01T09:00:00Z");
        return opening;
    }

    private ForgeCardProposals forge() {
        return forge(UPSTREAM);
    }

    /** The forge of an organization's address, counting each start of the adapter. */
    private ForgeCardProposals forge(final String upstream) {
        final Supplier<InstalledReviewReader> reviews = stub.reviews();
        return new ForgeCardProposals(
                ForgeAddress.of(upstream),
                StubReader.FORGE,
                StubAdapter.ACCESS,
                () -> {
                    started.incrementAndGet();
                    return reviews.get();
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {77, 75, 69})
    void aCloseWhoseLoanIsWithheldKeepsTheWordsAndExitCodeAndIsNeverRetried(final int code)
            throws IOException {
        stub.answers(answers);
        final var refusal =
                new org.fuin.porelo.build.api.LendingRefused("the forge loan is withheld", code);
        final ForgeCardProposals proposals =
                new ForgeCardProposals(
                        ForgeAddress.of(UPSTREAM),
                        StubReader.FORGE,
                        StubAdapter.ACCESS,
                        stub.reviews(
                                address -> {
                                    throw refusal;
                                }));
        assertThatThrownBy(() -> proposals.close(MIAS, "Declined."))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
                            assertThat(refused.getCause()).isSameAs(refusal);
                            final var command =
                                    new picocli.CommandLine(
                                            picocli.CommandLine.Model.CommandSpec.create()
                                                    .name("test"));
                            final java.io.StringWriter output = new java.io.StringWriter();
                            final java.io.StringWriter error = new java.io.StringWriter();
                            command.setOut(new java.io.PrintWriter(output));
                            command.setErr(new java.io.PrintWriter(error));
                            assertThat(OrgOutput.refuse(command.getCommandSpec(), true, refused))
                                    .isEqualTo(code);
                            assertThat(output.toString()).contains("the forge loan is withheld");
                            assertThat(error.toString()).contains("the forge loan is withheld");
                        })
                .hasMessage("the forge loan is withheld");
        assertThat(stub.calls()).isEmpty();
    }

    private static void cannotSay(final Refused refused) {
        assertThat(refused.reason()).isEqualTo(Refused.CANNOT_SAY);
    }

    @Test
    void theCardsForkAndPullRequestGoToTheAdapter() throws IOException {
        final ForgeCardProposals forge = forge();
        assertThat(forge.login()).as("the token's own account").isEqualTo("mia");

        assertThat(forge.fork("mia"))
                .as("the fork's git address, in the organization's own form")
                .isEqualTo("git@forge.example:mia/people.git");
        final Pull opened = forge.open("mia", true);

        assertThat(opened).isEqualTo(MIAS);
        assertThat(stub.calls())
                .as("the adapter forked the organization's repository and opened from mia's fork")
                .extracting(call -> call.get("call"))
                .containsExactly("Fork", "OpenPullRequest");
        assertThat(stub.calls().get(0)).containsEntry("upstream", UPSTREAM);
        assertThat(stub.calls().get(1))
                .containsEntry("upstream", UPSTREAM)
                .containsEntry("branch", "porelo-card-mia")
                .containsEntry("from", "mia")
                .containsEntry("title", "Proposed card for mia")
                .containsKey("body");
        assertThat(stub.recorded()).as("never the token").doesNotContain(StubAdapter.TOKEN);
    }

    @Test
    void aPullRequestOfTheOrganizationsOwnBranchIsOpenedFromNoFork() throws IOException {
        answers.put("opens", Map.of("porelo-card-mia", PR));
        // Its head lies in the organization's own repository.
        facts.put("sourceOwner", "acme");
        facts.put("repository", "https://forge.example/acme/people");
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        forge.login();

        assertThat(forge.open("mia", false))
                .extracting(Pull::url, Pull::sourceOwner)
                .containsExactly(PR, "acme");
        assertThat(stub.calls().getFirst()).doesNotContainKey("from");
    }

    @Test
    void aPullRequestAnEarlierAskOpenedIsFoundNotOpenedAgain() throws IOException {
        // The first open's answer was lost; the forge holds it open, and opens would make another.
        answers.put("openPullRequests", Map.of("mia:porelo-card-mia", PR));
        answers.put(
                "opens", Map.of("mia:porelo-card-mia", "https://forge.example/acme/people/pull/9"));
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        forge.login();

        assertThat(forge.open("mia", true)).isEqualTo(MIAS);
        assertThat(stub.calls()).as("no second pull request is opened").isEmpty();
    }

    @Test
    void aListedPullRequestIsReadAfreshAndItsCommitIsTheOneItsFactsGive() {
        final List<Pull> listed = forge().list();

        assertThat(listed)
                .as("the fresh read's head, never the listed row's")
                .containsExactly(MIAS);
        assertThat(forge().read(listed.getFirst())).isEqualTo(MIAS);
    }

    @Test
    void anAcceptedPullRequestIsReadAtItsAddressWithoutListingAgain() throws IOException {
        // However many merged pull requests stand before it, it is not looked for among them.
        answers.put("reviews", Map.of(PR, review(facts("merged"))));
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        started.set(0);

        assertThat(forge.read(MIAS).merged()).isTrue();
        assertThat(started).as("one read, no list").hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"author", "branch", "sourceOwner", "baseBranch", "openedAt", "head"})
    void aCandidateWhoseReadDoesNotSayAFieldIsRefused(final String field) throws IOException {
        facts.remove(field);
        stub.answers(answers);

        assertThatThrownBy(() -> forge().read(MIAS))
                .as("read without %s", field)
                .isInstanceOfSatisfying(Refused.class, ForgeCardProposalsTest::cannotSay);
        assertThatThrownBy(() -> forge().list())
                .as("a candidate listed is not passed over")
                .isInstanceOfSatisfying(Refused.class, ForgeCardProposalsTest::cannotSay);
    }

    @ParameterizedTest
    @CsvSource(
            nullValues = "ABSENT",
            value = {
                // A deleted Forge-a account: its row has neither author nor authorId.
                "author, ABSENT",
                "branch, ABSENT",
                "sourceOwner, ABSENT",
                "baseBranch, ABSENT",
                "author, Ghost User",
                "branch, refs/pull/8/head",
                "branch, porelo-card-mia",
                "sourceOwner, mallory",
                "baseBranch, develop"
            })
    void aRowThatCannotBeAProposalIsPassedOverUnread(final String field, final String value)
            throws IOException {
        final Map<String, Object> stranger = row("https://forge.example/acme/people/pull/8", 8);
        stranger.put("author", "eve");
        stranger.put("authorId", "88");
        stranger.put("branch", "porelo-card-eve");
        stranger.put("sourceOwner", "eve");
        if (value == null) {
            stranger.remove(field);
            if (field.equals("author")) {
                stranger.remove("authorId");
            }
        } else {
            stranger.put(field, value);
        }
        // The stub knows no facts of it: reading it would fail.
        answers.put("pullRequests", Map.of(UPSTREAM, List.of(stranger, row(PR, 7))));
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        forge.login();
        started.set(0);

        assertThat(forge.list()).as("mia's proposal stands").containsExactly(MIAS);
        assertThat(started).as("one page and mia's read").hasValue(2);
        assertThat(forge.open("mia", true)).as("mia can still propose").isEqualTo(MIAS);
    }

    @Test
    void manyRowsThatCannotBeProposalsCostOnePageNotAReadEach() throws IOException {
        final List<Map<String, Object>> rows = new ArrayList<>();
        for (int number = 10; number < 40; number++) {
            final Map<String, Object> stranger =
                    row("https://forge.example/acme/people/pull/" + number, number);
            stranger.remove("author");
            stranger.remove("authorId");
            rows.add(stranger);
        }
        rows.add(row(PR, 7));
        answers.put("pullRequests", Map.of(UPSTREAM, rows));
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        started.set(0);

        assertThat(forge.list()).containsExactly(MIAS);
        assertThat(started).as("one page and the one candidate's read").hasValue(2);
    }

    @Test
    void aRowUnderTheTokensLoginByAnotherAccountIsNotItsPersons() throws IOException {
        // The account once named mia was renamed, and another took the name: its id differs.
        final Map<String, Object> renamed = row(PR, 7);
        renamed.put("authorId", "99");
        answers.put("pullRequests", Map.of(UPSTREAM, List.of(renamed)));
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        forge.login();

        assertThat(forge.list()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://forge.example/ben/people",
                "https://forge.example/mia/other",
                "https://other.example/mia/people",
                "http://forge.example/mia/people"
            })
    void aForkOutsideTheLoginsAccountIsRefused(final String fork) throws IOException {
        answers.put("forks", Map.of(UPSTREAM, fork));
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        forge.login();

        assertThatThrownBy(() -> forge.fork("mia"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            cannotSay(refused);
                            assertThat(refused.getMessage()).doesNotContain(fork);
                        });
    }

    @Test
    void aForkMayDifferInCaseAsTheForgeComparesNames() throws IOException {
        answers.put("forks", Map.of(UPSTREAM, "https://FORGE.example/Mia/People.git"));
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        forge.login();

        assertThat(forge.fork("mia")).isEqualTo("git@forge.example:mia/people.git");
    }

    @Test
    void aForkOrAPullRequestIsMadeOnlyForTheLoginTheTokenStandsFor() throws IOException {
        final ForgeCardProposals forge = forge();
        assertThatThrownBy(() -> forge.fork("mia"))
                .as("before the token's login is known")
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Refused.USAGE));
        forge.login();
        assertThatThrownBy(() -> forge.fork("ben"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Refused.USAGE));
        assertThatThrownBy(() -> forge.open("ben", true))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> assertThat(refused.reason()).isEqualTo(Refused.USAGE));
        assertThat(stub.calls()).as("nothing was asked of the forge").isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://forge.example/evil/people/pull/7",
                "https://other.example/acme/people/pull/7",
                "https://forge.example:8443/acme/people/pull/7",
                "https://forge.example/acme/peoplex/pull/7",
                "https://forge.example/acme/people/../../evil/people/pull/7",
                "https://forge.example/acme/people/%2e%2e/%2e%2e/evil/people/pull/7",
                "https://forge.example/acme/people//pull/7",
                "https://forge.example/acme/people/marker/7"
            })
    void aPullRequestOutsideTheOrganizationsRepositoryIsRefusedAndNotShown(final String url)
            throws IOException {
        answers.put("opens", Map.of("mia:porelo-card-mia", url));
        // The forge lists and reads it as it would its own, so only the address refuses it.
        answers.put("pullRequests", Map.of(UPSTREAM, List.of(row(url, 7))));
        answers.put("reviews", Map.of(url, review(facts)));
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        forge.login();

        assertThatThrownBy(() -> forge.open("mia", true))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            cannotSay(refused);
                            assertThat(refused.getMessage())
                                    .doesNotContain(url)
                                    .doesNotContain(StubAdapter.TOKEN);
                        });
        assertThatThrownBy(() -> forge.list())
                .isInstanceOfSatisfying(Refused.class, ForgeCardProposalsTest::cannotSay);

        answers.put("openPullRequests", Map.of("mia:porelo-card-mia", url));
        stub.answers(answers);
        assertThatThrownBy(() -> forge.open("mia", true))
                .as("one an earlier ask opened, found again")
                .isInstanceOfSatisfying(Refused.class, ForgeCardProposalsTest::cannotSay);
        assertThatThrownBy(
                        () ->
                                forge.close(
                                        new Pull(
                                                7,
                                                url,
                                                "mia",
                                                "porelo-card-mia",
                                                "main",
                                                HEAD,
                                                "",
                                                true,
                                                false,
                                                "mia"),
                                        "Declined."))
                .isInstanceOfSatisfying(Refused.class, ForgeCardProposalsTest::cannotSay);
        assertThat(stub.calls())
                .as("nothing is closed there")
                .extracting(call -> call.get("call"))
                .doesNotContain("Close", "Comment");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://forge.example/acme/people/-/changes/7",
                "https://FORGE.example/Acme/People/items/7"
            })
    void aPullRequestIsTakenHoweverTheForgeWritesItsAddress(final String url) throws IOException {
        // Harm: a forge whose addresses Porelo does not know the form of has no proposals at all.
        answers.put("opens", Map.of("mia:porelo-card-mia", url));
        answers.put("pullRequests", Map.of(UPSTREAM, List.of(row(url, 7))));
        answers.put("reviews", Map.of(url, review(facts)));
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        forge.login();

        assertThat(forge.open("mia", true))
                .extracting(Pull::number, Pull::url)
                .containsExactly(7L, url);
        assertThat(forge.list()).extracting(Pull::url).containsExactly(url);
    }

    @ParameterizedTest
    @ValueSource(strings = {"opens", "openPullRequests"})
    void anAdapterThatDoesNotSayThePullRequestsNumberIsRefusedByItsName(final String answered)
            throws IOException {
        // The address ends in one all the same, which Porelo reads nothing out of.
        answers.put(answered, Map.of("mia:porelo-card-mia", PR));
        answers.put("leaveOut", List.of("number"));
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        forge.login();

        assertThatThrownBy(() -> forge.open("mia", true))
                .isInstanceOfSatisfying(Refused.class, ForgeCardProposalsTest::cannotSay)
                .hasMessage(
                        "the forge adapter stub-forge does not say the pull request's number;"
                                + " install one that does");
    }

    @Test
    void theRefOfAPullRequestsHeadIsTheOneTheAdapterNamesAskedOnce() {
        // Harm: a forge that keeps heads elsewhere has another commit judged, or none.
        final ForgeCardProposals forge = forge();

        assertThat(forge.pullRequestRef(7)).isEqualTo("refs/proposed/7/tip");
        assertThat(forge.pullRequestRef(8)).isEqualTo("refs/proposed/8/tip");
        assertThat(started).hasValue(1);
    }

    @Test
    void anAdapterThatNamesNoRefOfAHeadIsRefusedByItsName() throws IOException {
        answers.put("leaveOut", List.of("pullRequestRef"));
        stub.answers(answers);

        assertThatThrownBy(() -> forge().pullRequestRef(7))
                .isInstanceOfSatisfying(Refused.class, ForgeCardProposalsTest::cannotSay)
                .hasMessage(
                        "the forge adapter stub-forge does not name the ref of a pull request's"
                                + " head; install one that does");
    }

    @Test
    void aNumberListedTwiceOrNotPositiveRefusesTheList() throws IOException {
        final String other = "https://forge.example/acme/people/pull/8";
        answers.put("reviews", Map.of(PR, review(facts), other, review(facts)));
        for (final List<Map<String, Object>> rows :
                List.of(List.of(row(PR, 7), row(other, 7)), List.of(row(PR, 0)))) {
            answers.put("pullRequests", Map.of(UPSTREAM, rows));
            stub.answers(answers);

            assertThatThrownBy(() -> forge().list())
                    .isInstanceOfSatisfying(Refused.class, ForgeCardProposalsTest::cannotSay);
        }
    }

    @Test
    void anAddressHoldingTheTokenIsRefusedAndNotShown() throws IOException {
        // An organization whose name is the token: its pull requests' addresses hold it.
        final String upstream = "git@forge.example:" + StubAdapter.TOKEN + "/people.git";
        final String url = "https://forge.example/" + StubAdapter.TOKEN + "/people/pull/7";
        answers.put("opens", Map.of("mia:porelo-card-mia", url));
        // Readable as any other, so only the token in its address refuses it.
        answers.put("reviews", Map.of(url, review(facts)));
        stub.answers(answers);
        final ForgeCardProposals forge = forge(upstream);
        forge.login();

        assertThatThrownBy(() -> forge.open("mia", true))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            cannotSay(refused);
                            assertThat(refused.getMessage()).doesNotContain(StubAdapter.TOKEN);
                        });
    }

    @Test
    void aListedPullRequestOutsideTheRepositoryRefusesTheWholeList() throws IOException {
        final String evil = "https://forge.example/evil/people/pull/8";
        answers.put("pullRequests", Map.of(UPSTREAM, List.of(row(PR, 7), row(evil, 8))));
        answers.put("reviews", Map.of(PR, review(facts), evil, review(facts)));
        stub.answers(answers);

        assertThatThrownBy(() -> forge().list())
                .isInstanceOfSatisfying(Refused.class, ForgeCardProposalsTest::cannotSay);
    }

    @Test
    void aRowWhoseReadSaysAnotherNumberIsRefused() throws IOException {
        answers.put("pullRequests", Map.of(UPSTREAM, List.of(row(PR, 8))));
        stub.answers(answers);

        assertThatThrownBy(() -> forge().list())
                .isInstanceOfSatisfying(Refused.class, ForgeCardProposalsTest::cannotSay);
    }

    @Test
    void aRowInAnotherStateThanAskedIsRefused() throws IOException {
        final String other = "https://forge.example/acme/people/pull/8";
        final Map<String, Object> merged = row(other, 8);
        merged.put("state", "merged");
        answers.put("pullRequests", Map.of(UPSTREAM, List.of(row(PR, 7), merged)));
        // Readable as any other, so only its state refuses it.
        answers.put("reviews", Map.of(PR, review(facts), other, review(facts)));
        answers.put("everyState", Boolean.TRUE);
        stub.answers(answers);

        assertThatThrownBy(() -> forge().list())
                .isInstanceOfSatisfying(Refused.class, ForgeCardProposalsTest::cannotSay);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://FORGE.example/Mia/People",
                "https://forge.example:443/mia/people.git"
            })
    void aForksPullRequestHasItsHeadInTheSourceOwnersRepository(final String repository)
            throws IOException {
        facts.put("repository", repository);
        stub.answers(answers);

        assertThat(forge().read(MIAS)).isEqualTo(MIAS);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://forge.example/mallory/people",
                "https://forge.example/mia/other",
                "https://other.example/mia/people",
                "https://forge.example:8443/mia/people"
            })
    void aHeadRepositoryTheSourceOwnerDoesNotHoldIsRefused(final String repository)
            throws IOException {
        facts.put("repository", repository);
        stub.answers(answers);

        assertThatThrownBy(() -> forge().read(MIAS))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            cannotSay(refused);
                            assertThat(refused.getMessage()).doesNotContain(repository);
                        });
    }

    @Test
    void anOrganizationNamingHttpsDefaultPortIsTheForgeWithoutIt() throws IOException {
        final String upstream = "https://forge.example:443/acme/people";
        answers.put("pullRequests", Map.of(upstream, List.of(row(PR, 7))));
        stub.answers(answers);

        assertThat(forge(upstream).list()).extracting(Pull::url).containsExactly(PR);
    }

    @Test
    void aCloseCommentsAndClosesAtTheAddressItWasRead() throws IOException {
        forge().close(MIAS, "Declined.");

        assertThat(stub.calls())
                .extracting(call -> call.get("call"))
                .containsExactly("Comment", "Close");
        assertThat(stub.calls()).allSatisfy(call -> assertThat(call).containsEntry("url", PR));
        assertThat(stub.calls().getFirst()).containsEntry("comment", "Declined.");
    }

    @Test
    void aCloseWhoseAnswerWasLostIsReadThenAskedAgainWithoutTheComment() throws IOException {
        // The adapter would post the comment again: only Porelo leaving it out keeps it single.
        answers.put("loseClose", List.of(PR));
        answers.put("repeatComments", List.of(PR));
        stub.answers(answers);

        forge().close(MIAS, "Declined.");

        assertThat(stub.calls())
                .as("one comment; the second ask closed it")
                .extracting(call -> call.get("call"))
                .containsExactly("Comment", "Close");
    }

    @Test
    void aSecondLostCloseOfAPullRequestStillOpenCannotSay() throws IOException {
        answers.put("loseCloses", List.of(PR));
        stub.answers(answers);

        assertThatThrownBy(() -> forge().close(MIAS, "Declined."))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            cannotSay(refused);
                            assertThat(refused.getMessage())
                                    .contains("did not say whether it closed");
                        });
        assertThat(stub.calls()).extracting(call -> call.get("call")).containsExactly("Comment");
    }

    @Test
    void aFunctionTheAdapterDoesNotServeIsNamedByWhatPoreloAsked() throws IOException {
        answers.put("leaveOut", List.of("fork"));
        stub.answers(answers);
        final ForgeCardProposals forge = forge();
        forge.login();

        assertThatThrownBy(() -> forge.fork("mia"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused ->
                                assertThat(refused.getMessage())
                                        .contains("the forge adapter " + StubReader.FORGE)
                                        .contains("does not serve fork"));
    }

    @Test
    void aRefusedTokenIsSaidWithoutTheToken() throws IOException {
        answers.put("token", "another");
        stub.answers(answers);

        assertThatThrownBy(() -> forge().login())
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            cannotSay(refused);
                            assertThat(refused.getMessage())
                                    .contains("refused the lent token")
                                    .doesNotContain(StubAdapter.TOKEN);
                        });
    }

    @ParameterizedTest
    @CsvSource({
        "NO_SUCH_REPOSITORY, , , NoSuchRepository",
        "RATE_LIMITED, 90, , RateLimited for 90 seconds",
        "NOT_IN_PROFILE, , draft marker, NotInProfile: draft [token]",
    })
    void aRefusalSaysWhatTheAdapterAnswered(
            final String reason, final Long retryAfter, final String field, final String said)
            throws IOException {
        final Map<String, Object> refuse = new LinkedHashMap<>(Map.of("reason", reason));
        if (retryAfter != null) {
            refuse.put("retryAfter", retryAfter);
        }
        if (field != null) {
            refuse.put("field", field);
        }
        answers.put("reviewRefuse", refuse);
        stub.answers(answers);

        assertThatThrownBy(() -> forge().login())
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            cannotSay(refused);
                            assertThat(refused.getMessage())
                                    .contains("the forge adapter " + StubReader.FORGE)
                                    .contains(said);
                        });
    }

    @Test
    void whatAFailedAdapterSaidIsToldPrintableBoundedAndWithoutTheToken() {
        final ForgeCardProposals proposals =
                new ForgeCardProposals(
                        ForgeAddress.of(UPSTREAM),
                        StubReader.FORGE,
                        StubAdapter.ACCESS,
                        () -> {
                            throw new org.fuin.porelo.build.api.BuildReaderException(
                                    "forks are off for acme, asked with "
                                            + StubAdapter.TOKEN
                                            + "\u001b[2J\n\u202eeno\u200b"
                                            + "x".repeat(5000));
                        });

        assertThatThrownBy(proposals::login)
                .isInstanceOfSatisfying(
                        Refused.class,
                        refused -> {
                            cannotSay(refused);
                            assertThat(refused.getMessage())
                                    .contains("forks are off for acme")
                                    .doesNotContain(StubAdapter.TOKEN)
                                    .doesNotContainPattern("[\\p{Cc}\\p{Cf}]")
                                    .hasSizeLessThan(700);
                        });
    }

    @ParameterizedTest
    @CsvSource({
        "https://acme/acme/org.git, https://acme/alice/org.git",
        "https://forge.example/acme/org.git, https://forge.example/alice/org.git",
        "https://forge.example:3000/git/acme/org.git, https://forge.example:3000/git/alice/org.git",
        "git@acme:acme/org.git, git@acme:alice/org.git"
    })
    void aForkIsNamedByTheOwnerBeforeTheRepositoryNotByAHostOfTheSameName(
            final String organization, final String fork) {
        assertThat(ForgeCardProposals.forkUrl(organization, "acme", "alice"))
                .as("only the owner segment changes")
                .isEqualTo(fork);
    }
}
