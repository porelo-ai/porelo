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
                        LimitFactors.DEFAULT),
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
                        List.of(
                                Map.of(
                                        "error",
                                        "org.example.Failed",
                                        "parameters",
                                        Map.of("why", "boom"))));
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
                                LimitFactors.DEFAULT),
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
