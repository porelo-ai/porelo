package org.fuin.porelo.organization.forge;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.build.api.DirectoryProtocol;
import org.fuin.porelo.build.api.RawForgeAdapter;
import org.fuin.porelo.build.api.ReviewProtocol;
import org.fuin.porelo.organization.ForgeDirectory;
import org.fuin.porelo.organization.ForgeDirectory.TokenState;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The directory over the stub adapter: what each of its answers becomes. */
class AdapterForgeDirectoryTest {

    private static final String API = StubForgeFixture.FORGE.toString();

    @TempDir Path directory;

    private ForgeDirectory directory(final String more, final String token) throws IOException {
        return new AdapterForgeDirectory(new StubForgeFixture(directory).adapter(more), API, token);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {77, 75, 69})
    void aWithheldReviewLoanAnswersNoAccountAndNotReached(final int code) throws IOException {
        new StubForgeFixture(directory).adapter("");
        final java.util.concurrent.atomic.AtomicInteger holds =
                new java.util.concurrent.atomic.AtomicInteger();
        final ForgeAdapter adapter =
                new InstalledForgeAdapter(
                        org.fuin.porelo.testing.Adapters.catalogOf(
                                directory.resolve(org.fuin.porelo.build.stub.StubReader.FORGE),
                                org.fuin.porelo.build.stub.StubReader.FORGE),
                        org.fuin.porelo.build.stub.StubReader.FORGE,
                        directory.resolve("sockets"),
                        LimitFactors.DEFAULT,
                        address -> {
                            holds.incrementAndGet();
                            throw new org.fuin.porelo.build.api.LendingRefused(
                                    "the forge loan is withheld", code);
                        });
        final ForgeDirectory forge =
                new AdapterForgeDirectory(
                        adapter, "http://127.0.0.1:32123", StubForgeFixture.TOKEN);
        assertThat(forge.account()).isEmpty();
        assertThat(forge.tokenAccount())
                .isEqualTo(new ForgeDirectory.TokenAccount(TokenState.NOT_REACHED, null));
        assertThat(holds).hasValue(2);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"http://[::1]:3000", "http://localhost:3000", "http://other.example:3000"})
    void anAddressTheReviewReaderRefusesAnswersNoAccountAndNotReached(final String api)
            throws IOException {
        final ForgeDirectory forge =
                new AdapterForgeDirectory(
                        new StubForgeFixture(directory).adapter(""), api, StubForgeFixture.TOKEN);
        assertThat(forge.account()).isEmpty();
        assertThat(forge.tokenAccount())
                .isEqualTo(new ForgeDirectory.TokenAccount(TokenState.NOT_REACHED, null));
    }

    /** What each question answers when no token may go to the forge's address. */
    private static void saysNothing(final ForgeDirectory forge) {
        assertThat(forge.keys("alice")).as("keys").isEmpty();
        assertThat(forge.cannotSay()).as("why no keys").contains("no answer");
        assertThat(forge.owns("acme", "alice")).as("owner").isEmpty();
        assertThat(forge.cannotSay()).as("why no owner").contains("no answer");
        assertThat(forge.profile("alice")).as("profile").isEmpty();
        assertThat(forge.authenticationKeys("alice")).as("authentication keys").isEmpty();
        assertThat(forge.signingKeys("alice")).as("signing keys").isEmpty();
        assertThat(forge.tokenReach("acme", "app"))
                .as("reach")
                .hasSize(4)
                .extracting(ForgeDirectory.Reach::state)
                .containsOnly(ForgeDirectory.ReachState.CANNOT_TELL);
    }

    private ForgeDirectory lent(
            final String api, final org.fuin.porelo.build.api.Lending lending, final String token)
            throws IOException {
        new StubForgeFixture(directory).adapter("");
        return new AdapterForgeDirectory(
                new InstalledForgeAdapter(
                        org.fuin.porelo.testing.Adapters.catalogOf(
                                directory.resolve(org.fuin.porelo.build.stub.StubReader.FORGE),
                                org.fuin.porelo.build.stub.StubReader.FORGE),
                        org.fuin.porelo.build.stub.StubReader.FORGE,
                        directory.resolve("sockets"),
                        LimitFactors.DEFAULT,
                        lending),
                api,
                token);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {77, 75, 69})
    void aWithheldLoanIsNoAnswerToAnyQuestionOfTheDirectory(final int code) throws IOException {
        saysNothing(
                lent(
                        "http://127.0.0.1:32123",
                        address -> {
                            throw new org.fuin.porelo.build.api.LendingRefused(
                                    "the forge loan is withheld", code);
                        },
                        StubForgeFixture.TOKEN));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"http://[::1]:3000", "http://localhost:3000", "http://other.example:3000"})
    void anAddressNoTokenIsLentToIsNoAnswerToAnyQuestionOfTheDirectory(final String api)
            throws IOException {
        saysNothing(lent(api, address -> () -> {}, StubForgeFixture.TOKEN));
    }

    @Test
    void aLoanWithheldBetweenTheTwoKeyListsLeavesTheListIncomplete() throws IOException {
        final java.util.concurrent.atomic.AtomicInteger holds =
                new java.util.concurrent.atomic.AtomicInteger();
        final ForgeDirectory forge =
                lent(
                        API,
                        address -> {
                            if (holds.incrementAndGet() > 1) {
                                throw new org.fuin.porelo.build.api.LendingRefused(
                                        "the forge is being taken out", 75);
                            }
                            return () -> {};
                        },
                        StubForgeFixture.TOKEN);

        assertThat(forge.keys("alice"))
                .as("the keys read before, never called complete")
                .contains(new IdentitySource.Keys(List.of("ssh-ed25519 AAAAone"), false));
    }

    @Test
    void anAdaptersOwnIllegalArgumentStillSurfaces() {
        final IllegalArgumentException own = new IllegalArgumentException("the adapter's marker");
        final ForgeDirectory forge =
                new AdapterForgeDirectory(
                        new ForgeAdapter() {
                            @Override
                            public <T> T directory(
                                    final java.util.function.Function<
                                                    org.fuin.porelo.build.api
                                                            .InstalledDirectoryReader,
                                                    T>
                                            ask) {
                                throw new AssertionError("only the review service is asked");
                            }

                            @Override
                            public <T> T review(
                                    final java.util.function.Function<
                                                    org.fuin.porelo.build.api.InstalledReviewReader,
                                                    T>
                                            ask) {
                                throw own;
                            }

                            @Override
                            public <T> T admin(
                                    final java.util.function.Function<
                                                    org.fuin.porelo.build.api.InstalledAdminWriter,
                                                    T>
                                            ask) {
                                throw new AssertionError("only the review service is asked");
                            }
                        },
                        API,
                        StubForgeFixture.TOKEN);
        org.assertj.core.api.Assertions.assertThatThrownBy(forge::account).isSameAs(own);
        org.assertj.core.api.Assertions.assertThatThrownBy(forge::tokenAccount).isSameAs(own);
    }

    @Test
    void aLoginsAuthenticationAndSigningKeysAreOneCompleteList() throws IOException {
        assertThat(directory("", null).keys("alice"))
                .contains(
                        new IdentitySource.Keys(
                                List.of("ssh-ed25519 AAAAone", "ssh-ed25519 AAAAtwo"), true));
    }

    @Test
    void aForgeThatListsNoSigningKeysKeepsOnlyTheAuthenticationKeysAndIsComplete()
            throws IOException {
        assertThat(directory("", null).keys("bob"))
                .contains(new IdentitySource.Keys(List.of("ssh-ed25519 AAAAthree"), true));
    }

    @Test
    void anAccountTheForgeDoesNotKnowListsNoKeysAndThatIsAnAnswerNotAFailure() throws IOException {
        final ForgeDirectory forge = directory("", null);
        assertThat(forge.keys("nobody")).contains(new IdentitySource.Keys(List.of(), true));
        assertThat(forge.cannotSay()).isEmpty();
    }

    @Test
    void aRateLimitedListSaysSoAndIsNeverANo() throws IOException {
        final ForgeDirectory forge =
                directory(", \"directoryRefuse\": {\"reason\": \"RATE_LIMITED\"}", null);
        assertThat(forge.keys("alice")).isEmpty();
        assertThat(forge.cannotSay()).contains("rate limited");
    }

    @Test
    void anOwnerOwnsAMemberDoesNotAndWithoutATokenNothingIsSaid() throws IOException {
        final ForgeDirectory forge = directory("", StubForgeFixture.TOKEN);
        assertThat(forge.owns("acme", "alice")).contains(true);
        assertThat(forge.owns("acme", "bob")).contains(false);
        assertThat(forge.owns("other", "alice")).isEqualTo(Optional.empty());
        assertThat(forge.cannotSay()).contains("the token cannot see the organisation's members");
        final ForgeDirectory anonymous = directory("", null);
        assertThat(anonymous.owns("acme", "alice")).isEmpty();
        assertThat(anonymous.cannotSay()).contains("no token for the organisation's members");
        assertThat(ForgeDirectory.KINDS).contains(anonymous.cannotSay().orElseThrow());
    }

    @Test
    void theTokensAccountIsWhatTheReviewServiceNamesForIt() throws IOException {
        final ForgeDirectory forge = directory("", StubForgeFixture.TOKEN);
        assertThat(forge.tokenAccount())
                .isEqualTo(new ForgeDirectory.TokenAccount(TokenState.ACCEPTED, "alice"));
        assertThat(forge.account()).map(ForgeDirectory.Profile::login).contains("alice");
    }

    @Test
    void noTokenIsNone() throws IOException {
        assertThat(directory("", null).tokenAccount().state()).isEqualTo(TokenState.NONE);
    }

    @Test
    void aTokenTheForgeTakesWithoutShowingAnAccountForItCannotBeSaid() throws IOException {
        final ForgeDirectory forge =
                new AdapterForgeDirectory(
                        new StubForgeFixture(directory)
                                .adapter(
                                        "",
                                        "\""
                                                + org.fuin.porelo.build.stub.StubReader.tokenKey(
                                                        StubForgeFixture.TOKEN)
                                                + "\": {\"noAccount\": true}"),
                        API,
                        StubForgeFixture.TOKEN);
        assertThat(forge.tokenAccount())
                .as("NoAccount says the token is taken: cannot say, not refused")
                .isEqualTo(new ForgeDirectory.TokenAccount(TokenState.CANNOT_SAY, null));
    }

    @Test
    void aRefusedTokenIsRefusedAndAnUnreachableOrRateLimitedForgeIsNotReached() throws IOException {
        assertThat(
                        directory(
                                        ", \"reviewRefuse\": {\"reason\": \"CREDENTIAL_REFUSED\"}",
                                        StubForgeFixture.TOKEN)
                                .tokenAccount()
                                .state())
                .isEqualTo(TokenState.REFUSED);
        assertThat(
                        directory(
                                        ", \"reviewRefuse\": {\"reason\": \"UNREACHABLE\"}",
                                        StubForgeFixture.TOKEN)
                                .tokenAccount()
                                .state())
                .isEqualTo(TokenState.NOT_REACHED);
        assertThat(
                        directory(
                                        ", \"reviewRefuse\": {\"reason\": \"RATE_LIMITED\","
                                                + " \"retryAfter\": 30}",
                                        StubForgeFixture.TOKEN)
                                .tokenAccount()
                                .state())
                .isEqualTo(TokenState.NOT_REACHED);
    }

    @Test
    void anAdapterThatDoesNotDescribeAccountLeavesItUnsaidNeverNone() throws IOException {
        assertThat(
                        directory(", \"leaveOut\": [\"account\"]", StubForgeFixture.TOKEN)
                                .tokenAccount()
                                .state())
                .isEqualTo(TokenState.CANNOT_SAY);
    }

    @Test
    void anAnswerWithoutIdOrLoginIsAnAdapterFailureAndIsNotReached() throws IOException {
        final String key = org.fuin.porelo.build.stub.StubReader.tokenKey(StubForgeFixture.TOKEN);
        final ForgeDirectory forge =
                new AdapterForgeDirectory(
                        new StubForgeFixture(directory)
                                .adapter(
                                        "",
                                        "\""
                                                + key
                                                + "\": {\"porelo/forgeAccountId\": \"\","
                                                + " \"porelo/forgeAccountName\": \"\"}"),
                        API,
                        StubForgeFixture.TOKEN);
        assertThat(forge.tokenAccount().state()).isEqualTo(TokenState.NOT_REACHED);
    }

    @Test
    void reachIsTheAdaptersAndFailsToCannotTellForEveryNeed() throws IOException {
        assertThat(directory("", StubForgeFixture.TOKEN).tokenReach("acme", "app"))
                .extracting(ForgeDirectory.Reach::state)
                .containsOnly(ForgeDirectory.ReachState.READY)
                .hasSize(4);
        assertThat(directory("", null).tokenReach("acme", "app")).isEmpty();
        assertThat(
                        directory(
                                        ", \"directoryRefuse\": {\"reason\": \"UNREACHABLE\"}",
                                        StubForgeFixture.TOKEN)
                                .tokenReach("acme", "app"))
                .extracting(ForgeDirectory.Reach::state)
                .containsOnly(ForgeDirectory.ReachState.CANNOT_TELL)
                .hasSize(4);
    }

    @Test
    void aProfileAndTheKeysByKind() throws IOException {
        final ForgeDirectory forge = directory("", null);
        assertThat(forge.profile("alice"))
                .contains(new ForgeDirectory.Profile("alice", "Alice", "alice@example.org"));
        assertThat(forge.profile("nobody")).isEmpty();
        assertThat(forge.authenticationKeys("alice")).contains(List.of("ssh-ed25519 AAAAone"));
        assertThat(forge.signingKeys("bob")).contains(List.of());
        assertThat(forge.foundingSigningKeys("alice")).contains(List.of("ssh-ed25519 AAAAtwo"));
    }

    private ForgeDirectory raw(final Map<String, List<Object>> answers, final String token)
            throws IOException {
        return new AdapterForgeDirectory(
                new InstalledForgeAdapter(
                        org.fuin.porelo.testing.Adapters.catalogOf(
                                RawForgeAdapter.install(directory, answers), RawForgeAdapter.NAME),
                        RawForgeAdapter.NAME,
                        Files.createDirectories(directory.resolve("sockets")),
                        LimitFactors.DEFAULT,
                        address -> () -> {}),
                API,
                token);
    }

    @Test
    void anAccountTheTokenCannotFindIsUnknownNeverACompleteListOfNoKeys() throws IOException {
        final ForgeDirectory forge = directory("", StubForgeFixture.TOKEN);

        assertThat(forge.keys("nobody"))
                .as("with the token lent, no such account may be only what the token cannot see")
                .isEmpty();
        assertThat(forge.cannotSay()).contains("another status");
        assertThat(forge.authenticationKeys("nobody")).isEmpty();
        assertThat(forge.signingKeys("nobody")).isEmpty();
        assertThat(directory("", null).authenticationKeys("nobody")).contains(List.of());
    }

    @Test
    void anAdapterThatFailsToAnswerAccountIsNotReachedWhateverTheFailure() throws IOException {
        final Map<String, List<Object>> failed =
                Map.of(
                        ReviewProtocol.ACCOUNT,
                        List.of(Map.of("error", "Broken", "parameters", Map.of("why", "boom"))));
        assertThat(raw(failed, StubForgeFixture.TOKEN).tokenAccount().state())
                .isEqualTo(TokenState.NOT_REACHED);
        assertThat(
                        raw(
                                        Map.of(ReviewProtocol.ACCOUNT, List.of("not-json")),
                                        StubForgeFixture.TOKEN)
                                .tokenAccount()
                                .state())
                .isEqualTo(TokenState.NOT_REACHED);
        final ForgeDirectory missing =
                new AdapterForgeDirectory(
                        new InstalledForgeAdapter(
                                new org.fuin.porelo.wire.adapter.AdapterDirectory(
                                        List.of(directory.resolve("no-adapters"))),
                                RawForgeAdapter.NAME,
                                Files.createDirectories(directory.resolve("sockets")),
                                LimitFactors.DEFAULT,
                                address -> () -> {}),
                        API,
                        StubForgeFixture.TOKEN);
        assertThat(missing.tokenAccount().state()).isEqualTo(TokenState.NOT_REACHED);
    }

    @Test
    void aReachThatHoldsTheTokenOrLacksANeedIsUnknownForEveryNeed() throws IOException {
        final String token = "ghp_sentinel123";
        final Map<String, Object> wrong =
                Map.of(
                        "need", "workflows",
                        "permission", "workflow " + token,
                        "state", "missing");
        final List<Object> leaking =
                List.of(
                        Map.of(
                                "parameters",
                                Map.of(
                                        "reach",
                                        List.of(
                                                Map.of(
                                                        "need",
                                                        "members",
                                                        "permission",
                                                        "a",
                                                        "state",
                                                        "ready"),
                                                Map.of(
                                                        "need",
                                                        "administration",
                                                        "permission",
                                                        "b",
                                                        "state",
                                                        "ready"),
                                                Map.of(
                                                        "need",
                                                        "contents",
                                                        "permission",
                                                        "c",
                                                        "state",
                                                        "ready"),
                                                wrong))));
        final List<Object> partial =
                List.of(
                        Map.of(
                                "parameters",
                                Map.of(
                                        "reach",
                                        List.of(
                                                Map.of(
                                                        "need",
                                                        "members",
                                                        "permission",
                                                        "a",
                                                        "state",
                                                        "ready")))));
        for (final List<Object> frames : List.of(leaking, partial)) {
            final List<ForgeDirectory.Reach> reach =
                    raw(Map.of(DirectoryProtocol.REACH, frames), token).tokenReach("acme", "app");
            assertThat(reach)
                    .extracting(ForgeDirectory.Reach::state)
                    .containsOnly(ForgeDirectory.ReachState.CANNOT_TELL)
                    .hasSize(4);
            assertThat(reach.toString()).doesNotContain(token);
        }
    }
}
