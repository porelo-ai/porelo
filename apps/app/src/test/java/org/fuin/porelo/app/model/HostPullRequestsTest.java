package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.gate.GateException;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;

/**
 * Tests how {@link HostPullRequests} opens a pull request on the host forge, through its adapter.
 */
class HostPullRequestsTest {
    private static final String TOKEN = "b".repeat(40);

    private static final int PORT = 3456;

    private static final String UPSTREAM = "http://127.0.0.1:" + PORT + "/owner/repo.git";

    private final List<String> asked = new ArrayList<>();

    /** What the stand-in adapter answers to an open: an address, or a refusal. */
    private interface Opening {
        String open(ForgeAccess access, String upstream, String branch, String title, String body);
    }

    @Test
    void aPullRequestIsOpenedWithTheTasksTokenTheSubjectAndTheTaskNamedBody() {
        final var pulls =
                pulls(
                        (access, upstream, branch, title, body) -> {
                            asked.add(
                                    String.join(
                                            "|",
                                            access.api(),
                                            upstream,
                                            branch,
                                            title,
                                            body,
                                            access.token().equals(TOKEN) ? "token" : "other"));
                            return "http://127.0.0.1:" + PORT + "/owner/repo/pulls/12";
                        });

        assertThat(pulls.open("task", "branch-new", "Subject"))
                .as("the address the adapter answered")
                .isEqualTo("http://127.0.0.1:" + PORT + "/owner/repo/pulls/12");
        assertThat(asked)
                .as("the loopback instance, the copy's git address, the branch, title and body")
                .containsExactly(
                        "http://127.0.0.1:3456/|http://127.0.0.1:3456/owner/repo.git|branch-new|Subject|Reviewed"
                                + " work from Porelo task task.|token");
    }

    @Test
    void anAddressOfAnotherPortRepositoryOrSchemeOrHoldingTheTokenIsRefused() {
        for (final String url :
                List.of(
                        "http://127.0.0.1:3457/owner/repo/pulls/12",
                        "http://127.0.0.1:" + PORT + "/other/repo/pulls/12",
                        "https://127.0.0.1:" + PORT + "/owner/repo/pulls/12",
                        "http://user@127.0.0.1:" + PORT + "/owner/repo/pulls/12",
                        "http://127.0.0.1:" + PORT + "/owner/repo/pulls/12?t=" + TOKEN,
                        "http://127.0.0.1:" + PORT + "/owner/repo/../../other/repo/pulls/12",
                        "http://127.0.0.1:" + PORT + "/owner/repo/%2e%2e/other/pulls/12",
                        "http://127.0.0.1:" + PORT + "/owner/repo//pulls/12",
                        "http://127.0.0.1:" + PORT + "/owner/repo")) {
            final var pulls = pulls((access, upstream, branch, title, body) -> url);

            assertThatThrownBy(() -> pulls.open("task", "branch-new", "Subject"))
                    .as(url)
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("pushed to branch-new, but the pull request failed")
                    .hasMessageContaining("retry gate approve")
                    .hasMessageNotContaining(TOKEN);
        }
    }

    @Test
    void eachRefusalOfTheAdapterIsSaidInFixedWordsNeverItsOwn() {
        for (final ForgeReviewRefused.Reason reason :
                List.of(
                        ForgeReviewRefused.Reason.CREDENTIAL_REFUSED,
                        ForgeReviewRefused.Reason.NO_SUCH_REPOSITORY,
                        ForgeReviewRefused.Reason.UNREACHABLE,
                        ForgeReviewRefused.Reason.RATE_LIMITED)) {
            final var pulls =
                    pulls(
                            (access, upstream, branch, title, body) -> {
                                throw new ForgeReviewRefused(reason);
                            });

            assertThatThrownBy(() -> pulls.open("task", "branch-new", "Subject"))
                    .as(reason.name())
                    .isInstanceOf(GateException.class)
                    .hasMessageStartingWith("pushed to branch-new, but the pull request failed: ")
                    .hasMessageEndingWith("; the approval remains pending; retry gate approve")
                    .hasMessageNotContaining(TOKEN);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {77, 75, 69})
    void aWithheldLoanKeepsItsWordsAndExitCode(final int code) {
        final var pulls =
                pulls(
                        (access, upstream, branch, title, body) -> {
                            throw new org.fuin.porelo.build.api.LendingRefused(
                                    "the forge loan is withheld", code);
                        });
        assertThatThrownBy(() -> pulls.open("task", "branch-new", "Subject"))
                .isInstanceOfSatisfying(
                        GateException.class, ex -> assertThat(ex.exitCode()).isEqualTo(code))
                .hasMessageContaining("the forge loan is withheld")
                .hasMessageEndingWith("; the approval remains pending; retry gate approve");
    }

    @Test
    void aTaskWithoutAUsableTokenIsRefusedBeforeAnyCall() {
        for (final String token : List.of("", " ", "with space", "tab\t")) {
            final var pulls =
                    new HostPullRequests(
                            UPSTREAM,
                            task -> Optional.of(token),
                            () -> {
                                throw new AssertionError("no call without a usable token");
                            });

            assertThatThrownBy(() -> pulls.open("task", "branch-new", "Subject"))
                    .isInstanceOf(GateException.class)
                    .hasMessageContaining("no usable forge token is kept for this task");
        }
    }

    @Test
    void forgeSettingsThatNameNoAdapterAreSaidAsTheyAre() {
        final var pulls =
                new HostPullRequests(
                        UPSTREAM,
                        task -> Optional.of(TOKEN),
                        () -> {
                            throw new CredentialRefusal(
                                    "INSTANCE_UNKNOWN", "forge.conf names no valid adapter");
                        });

        assertThatThrownBy(() -> pulls.open("task", "branch-new", "Subject"))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("forge.conf names no valid adapter")
                .hasMessageEndingWith("; the approval remains pending; retry gate approve");
    }

    @Test
    void anUpstreamThatNamesNoOwnerAndRepositoryIsRefused() {
        assertThatThrownBy(
                        () ->
                                new HostPullRequests(
                                        "http://127.0.0.1:" + PORT + "/repo.git",
                                        task -> Optional.of(TOKEN),
                                        () -> {
                                            throw new AssertionError("nothing is asked");
                                        }))
                .isInstanceOf(GateException.class)
                .hasMessageContaining("<owner>/<repo>.git");
    }

    @Test
    void anAdapterThatDoesNotSayTheNumberIsRefusedByItsName() {
        number = null;
        final var pulls =
                pulls(
                        (access, upstream, branch, title, body) ->
                                "http://127.0.0.1:" + PORT + "/owner/repo/pulls/12");

        assertThatThrownBy(() -> pulls.open("task", "branch-new", "Subject"))
                .isInstanceOf(GateException.class)
                .hasMessageContaining(
                        "the forge adapter stand-in does not say the pull request's number;"
                                + " install one that does");
    }

    @Test
    void anAddressIsTakenHoweverTheForgeWritesIt() {
        final String url = "http://127.0.0.1:" + PORT + "/Owner/repo/-/changes/twelve";

        assertThat(
                        pulls((access, upstream, branch, title, body) -> url)
                                .open("task", "branch-new", "Subject"))
                .isEqualTo(url);
    }

    /** The number the stand-in says, or {@code null} for one that says none. */
    private @org.jspecify.annotations.Nullable Long number = 12L;

    private HostPullRequests pulls(final Opening opening) {
        final Supplier<HostReview> review =
                () ->
                        new HostReview() {
                            @Override
                            public PullRequestPage page(
                                    ForgeAccess access,
                                    String upstream,
                                    ReviewFacts.State state,
                                    String cursor) {
                                throw new AssertionError("opening lists nothing");
                            }

                            @Override
                            public PullRequest open(
                                    ForgeAccess access,
                                    String upstream,
                                    String branch,
                                    String title,
                                    String body) {
                                return new PullRequest(
                                        opening.open(access, upstream, branch, title, body),
                                        number,
                                        true);
                            }

                            @Override
                            public AdapterDescription description() {
                                return new AdapterDescription("stand-in", List.of(), List.of());
                            }

                            @Override
                            public void close() {}
                        };
        return new HostPullRequests(UPSTREAM, task -> Optional.of(TOKEN), review);
    }
}
