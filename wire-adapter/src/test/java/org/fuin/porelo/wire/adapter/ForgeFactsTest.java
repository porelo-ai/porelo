package org.fuin.porelo.wire.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.wire.adapter.AdapterDescription.Service;
import org.fuin.porelo.wire.adapter.AdapterRefused.Reason;
import org.fuin.porelo.wire.adapter.ForgeFacts.ApiAlias;
import org.fuin.porelo.wire.adapter.ForgeFacts.KnownHost;
import org.fuin.porelo.wire.adapter.ForgeFacts.RevocationHints;
import org.junit.jupiter.api.Test;

/** Tests for the forge facts of an {@link AdapterDescription}. */
class ForgeFactsTest {

    private static final Contract REVIEW =
            new Contract(
                    "review",
                    "Review",
                    2,
                    0,
                    List.of(new Function("read", true, 0, List.of("PullRequest"))));

    private static Map<String, Object> answerWith(final String member, final Object value) {
        final Map<String, Object> answer =
                new LinkedHashMap<>(
                        AdapterDescription.of(
                                        "acme",
                                        List.of(),
                                        Service.of(REVIEW, List.of("token"), "read"))
                                .asMap());
        answer.put(member, value);
        return answer;
    }

    private static void refused(final String member, final Object value, final String mention) {
        assertThatThrownBy(() -> AdapterDescription.parse(answerWith(member, value), "/bin/acme"))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused -> {
                            assertThat(refused.reason()).isEqualTo(Reason.DESCRIBE_MALFORMED);
                            assertThat(refused.getMessage()).contains("acme").contains(member);
                            assertThat(refused.getMessage()).doesNotContain(mention);
                        });
    }

    @Test
    void declaresNothingWhenNoMemberIsGiven() {
        final AdapterDescription read =
                AdapterDescription.parse(
                        AdapterDescription.of(
                                        "acme",
                                        List.of(),
                                        Service.of(REVIEW, List.of("token"), "read"))
                                .asMap(),
                        "acme");

        assertThat(read.facts()).isEqualTo(ForgeFacts.NONE);
        assertThat(read.facts().isNone()).isTrue();
        assertThat(read.asMap()).doesNotContainKeys("ciPaths", "apiAliases", "knownHosts");
    }

    @Test
    void readsBackEveryFactItWroteAsAMap() {
        final ForgeFacts facts =
                new ForgeFacts(
                        List.of("ci/", "build.yml"),
                        List.of(new ApiAlias("forge.example", "api.forge.example")),
                        new RevocationHints(Map.of("Iv", "in the app list"), "in the settings"),
                        "settings/keys",
                        List.of(new KnownHost("raw.forge.example", "Forge raw")),
                        "<login>.keys",
                        "<owner>/<repository>/settings/keys",
                        "refs/pull/<number>/head",
                        "acme-token",
                        "Acme Forge");
        final AdapterDescription description =
                AdapterDescription.of(
                                "acme", List.of(), Service.of(REVIEW, List.of("token"), "read"))
                        .withFacts(facts);

        final AdapterDescription read = AdapterDescription.parse(description.asMap(), "acme");

        assertThat(read).isEqualTo(description);
        assertThat(read.checked(List.of(REVIEW))).isSameAs(read);
        assertThat(description.asMap().get("revocationHints"))
                .isEqualTo(
                        Map.of(
                                "byClientPrefix",
                                Map.of("Iv", "in the app list"),
                                "default",
                                "in the settings"));
    }

    @Test
    void ignoresAMemberGivenAsNullAndAnUnknownMember() {
        final Map<String, Object> answer = answerWith("ciPaths", null);
        answer.put("someLaterMember", List.of("x"));

        assertThat(AdapterDescription.parse(answer, "acme").facts().isNone()).isTrue();
    }

    @Test
    void choosesTheLongestMatchingPrefixThenTheFallbackThenNothing() {
        final RevocationHints hints =
                new RevocationHints(Map.of("I", "short", "Iv", "long"), "other");

        assertThat(hints.phrase("Iv1.abc")).contains("long");
        assertThat(hints.phrase("Ix")).contains("short");
        assertThat(hints.phrase("Zed")).contains("other");
        assertThat(hints.phrase(null)).contains("other");
        assertThat(new RevocationHints(Map.of("Iv", "p"), null).phrase("Zed")).isEmpty();
    }

    @Test
    void refusesACiPathWithADotSegmentAnAbsoluteOneOrAFileNameWithADirectory() {
        refused("ciPaths", List.of("a/../b/"), "..");
        refused("ciPaths", List.of("./ci/"), "./ci");
        refused("ciPaths", List.of("/ci/"), "/ci");
        refused("ciPaths", List.of("ci/run.yml"), "run.yml");
        refused("ciPaths", List.of("a b"), "a b");
        refused("ciPaths", List.of("a\\b"), "a\\b");
        refused("ciPaths", List.of("ci/", "ci/"), "ci/");
        refused("ciPaths", List.of("x".repeat(257)), "xxxxxxxxxx");
        refused("ciPaths", "ci/", "ci/");
        refused("ciPaths", List.of(7), "7");
    }

    @Test
    void refusesMoreThanSixtyFourCiPaths() {
        final List<String> many = new ArrayList<>();
        for (int i = 0; i < 65; i++) {
            many.add("d" + i + "/");
        }

        refused("ciPaths", many, "d64");
    }

    @Test
    void refusesAnApiAliasThatIsNoPairOfLowerCaseDnsNamesOrIsGivenTwice() {
        refused("apiAliases", List.of(Map.of("web", "Forge.example", "api", "a.example")), "Forge");
        refused("apiAliases", List.of(Map.of("web", "forge", "api", "a.example")), "forge\"");
        refused("apiAliases", List.of(Map.of("web", "a.example", "api", "a.example")), "a.example");
        refused("apiAliases", List.of(Map.of("web", "a.example")), "a.example");
        refused(
                "apiAliases",
                List.of(
                        Map.of("web", "a.example", "api", "b.example"),
                        Map.of("web", "a.example", "api", "c.example")),
                "b.example");
    }

    @Test
    void refusesRevocationHintsThatGiveNothingOrABadPrefixOrPhrase() {
        refused("revocationHints", Map.of(), "none");
        refused("revocationHints", Map.of("byClientPrefix", Map.of("a b", "x")), "a b");
        refused("revocationHints", Map.of("default", ""), "none");
        refused("revocationHints", Map.of("default", "bad\u0007bell"), "bad");
        refused("revocationHints", Map.of("default", "x".repeat(201)), "xxxxxxxxxx");
        refused("revocationHints", List.of("x"), "x");
    }

    @Test
    void refusesUnicodeControlAndFormatCharactersInEveryTextMember() {
        // Harm: a next-line or a right-to-left override in a phrase or label reorders or hides what
        // a person is shown beside a revocation page.
        for (final String bad : List.of("a\u0085b", "a\u202Eb", "a\u2028b", "a\u2029b")) {
            refused("revocationHints", Map.of("default", bad), bad);
            refused("knownHosts", List.of(Map.of("host", "raw.example", "label", bad)), bad);
            refused("keySettingsPage", bad, bad);
        }
    }

    @Test
    void refusesKeySettingsPagesThatAreNotRelativePaths() {
        refused("keySettingsPage", "https://forge.example/keys", "forge.example");
        refused("keySettingsPage", "/settings/keys", "/settings");
        refused("keySettingsPage", "a/../keys", "..");
        refused("keySettingsPage", "keys?x=1", "x=1");
        refused("keySettingsPage", "keys#top", "top");
        refused("keySettingsPage", "my keys", "my keys");
        refused("keySettingsPage", "", "none");
        refused("keySettingsPage", 5, "5");
    }

    @Test
    void acceptsAKeySettingsPagePathOnly() {
        final AdapterDescription read =
                AdapterDescription.parse(
                        answerWith("keySettingsPage", "user/settings/keys"), "acme");

        assertThat(read.facts().keySettingsPage()).isEqualTo("user/settings/keys");
    }

    @Test
    void refusesAKnownHostThatIsNoDnsNameHasABadLabelOrIsGivenTwice() {
        refused("knownHosts", List.of(Map.of("host", "Raw.example", "label", "x")), "Raw");
        refused("knownHosts", List.of(Map.of("host", "raw.example", "label", "")), "raw.example");
        refused(
                "knownHosts",
                List.of(Map.of("host", "raw.example", "label", "x".repeat(65))),
                "xxxxxxxxxx");
        refused(
                "knownHosts",
                List.of(
                        Map.of("host", "raw.example", "label", "a"),
                        Map.of("host", "raw.example", "label", "b")),
                "raw.example");
        refused("knownHosts", List.of(Map.of("host", "raw.example")), "raw.example");
    }

    @Test
    void refusesAPageWithoutItsPlaceholdersWithAnUnknownOneOrAtAnotherHost() {
        // Harm: a link in the window, or a request, to a place the adapter chose.
        refused("accountKeysPage", "someone.keys", "someone");
        refused("accountKeysPage", "<login>/<login>.keys", "<login>");
        refused("accountKeysPage", "<user>/<login>.keys", "<user>");
        refused("accountKeysPage", "https://evil.example/<login>", "evil");
        refused("accountKeysPage", "//evil.example/<login>", "evil");
        refused("accountKeysPage", "<login>?next=x", "next");
        refused("deployKeysPage", "<owner>/settings/keys", "settings");
        refused("deployKeysPage", "<owner>/<repository>/../keys", "..");
        refused("deployKeysPage", "<owner>/<repository>/<number>", "<number>");
    }

    @Test
    void refusesARefThatIsNoneOrThatGitWouldReadAsSomethingElse() {
        // Harm: a git argument or a refspec the adapter chose, so another commit is reviewed.
        for (final String ref :
                List.of(
                        "refs/pull/head",
                        "refs/pull/<number>/<number>",
                        "refs/pull/<id>/<number>",
                        "pull/<number>/head",
                        "--upload-pack=x<number>",
                        "+refs/pull/<number>/head",
                        "refs/pull/<number>/head:refs/heads/main",
                        "refs/pull/<number>/*",
                        "refs/pull/<number>/../head",
                        "refs/pull//<number>",
                        "refs/pull/<number>/",
                        "refs/pull/<number>/.head",
                        "refs/pull/<number>/head.",
                        "refs/pull/<number>/head.lock",
                        "refs/pull/<number>/-head",
                        "refs/pull/<number> /head")) {
            refused("pullRequestRef", ref, ref);
        }
    }

    @Test
    void refusesAUserNameThatEndsEarlyInABasicCredentialAndANameOfSeveralLines() {
        // Harm: part of the user name is sent as the password, or a line of the adapter's own.
        refused("gitUserName", "acme:x", "acme:x");
        refused("gitUserName", "ac me", "ac me");
        refused("gitUserName", "acme\n", "acme\n");
        refused("gitUserName", "", "none");
        refused("gitUserName", "x".repeat(257), "xxxxxxxxxx");
        refused("displayName", "Forge\nX", "Forge");
        refused("displayName", " ", "none");
        refused("displayName", "x".repeat(65), "xxxxxxxxxx");
    }

    @Test
    void fillsInOnlyWhatStaysOneNameInAPath() {
        final ForgeFacts facts =
                new ForgeFacts(
                        List.of(),
                        List.of(),
                        null,
                        null,
                        List.of(),
                        "<login>.keys",
                        "<owner>/<repository>/settings/keys",
                        "refs/pull/<number>/head",
                        "acme-token",
                        "Acme Forge");

        assertThat(facts.accountKeysPage("mia")).contains("mia.keys");
        assertThat(facts.deployKeysPage("acme", "a.b_c")).contains("acme/a.b_c/settings/keys");
        assertThat(facts.pullRequestRef(7)).contains("refs/pull/7/head");
        assertThat(ForgeFacts.NONE.accountKeysPage("mia")).isEmpty();
        assertThat(ForgeFacts.NONE.pullRequestRef(7)).isEmpty();
        for (final String bad : List.of("a/b", "..", "", "a?b", "a#b", "<owner>")) {
            assertThatThrownBy(() -> facts.accountKeysPage(bad))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> facts.deployKeysPage("acme", bad))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> facts.pullRequestRef(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void checksTheFactsOfADescriptionBuiltInCodeToo() {
        final AdapterDescription description =
                AdapterDescription.of(
                                "acme", List.of(), Service.of(REVIEW, List.of("token"), "read"))
                        .withFacts(
                                new ForgeFacts(
                                        List.of("../ci/"),
                                        List.of(),
                                        null,
                                        null,
                                        List.of(),
                                        null,
                                        null,
                                        null,
                                        null,
                                        null));

        assertThatThrownBy(() -> description.checked(List.of(REVIEW)))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason()).isEqualTo(Reason.DESCRIBE_MALFORMED));
    }
}
