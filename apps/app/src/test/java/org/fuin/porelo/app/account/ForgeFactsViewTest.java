package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.project.ServiceInstance;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.junit.jupiter.api.Test;

/** Tests for {@link ForgeFactsView}: what the installed adapters declare, and nothing else. */
class ForgeFactsViewTest {

    private static final ForgeFacts FACTS =
            new ForgeFacts(
                    List.of("ci/", "pipeline.yml"),
                    List.of(new ForgeFacts.ApiAlias("forge.example", "api.forge.example")),
                    new ForgeFacts.RevocationHints(Map.of("Iv", "under Apps"), "under Settings"),
                    "settings/keys",
                    List.of(new ForgeFacts.KnownHost("content.example", "Forge content")),
                    null,
                    null,
                    null,
                    null,
                    null);

    private static final ForgeFactsView DECLARED =
            ForgeFactsView.of(
                    List.of(
                            new AdapterDescription(
                                            "acme", List.of(), List.of("https://forge.example/"))
                                    .withFacts(FACTS),
                            new AdapterDescription(
                                    "anyhost", List.of(), List.of("https://<host>/"))));

    @Test
    void declaresNothingWithoutAnAdapter() {
        final ForgeFactsView none = ForgeFactsView.NONE;

        assertThat(none.ciPaths()).isEmpty();
        assertThat(none.isForgeHost("forge.example")).isFalse();
        assertThat(none.label("content.example")).isEmpty();
        assertThat(none.revocation("forge.example", "Iv1")).isEmpty();
        assertThat(none.keyPage("https://forge.example/")).isEmpty();
        assertThat(
                        none.apiElsewhere(
                                "https://forge.example/", "https://api.forge.example/", "acme"))
                .contains("another host");
    }

    // Harm: a stranger's forge is shown under a known forge's name.
    @Test
    void namesAForgeOnlyWhereItsAdapterNamesThatVeryHost() {
        final ForgeFacts named =
                new ForgeFacts(
                        List.of(), List.of(), null, null, List.of(), null, null, null, null,
                        "Acme");
        final ForgeFactsView view =
                ForgeFactsView.of(
                        List.of(
                                new AdapterDescription(
                                                "acme",
                                                List.of(),
                                                List.of(
                                                        "https://forge.example/",
                                                        "https://<host>/",
                                                        "http://127.0.0.1:<port>/"))
                                        .withFacts(named)));

        assertThat(view.displayName("https://forge.example/")).isEqualTo("Acme");
        assertThat(view.displayName("https://forge.example")).isEqualTo("Acme");
        for (final String other :
                List.of(
                        "https://git.stranger.example/",
                        "https://forge.example.stranger.example/",
                        "https://sub.forge.example/",
                        "https://forge.example:8443/",
                        "http://127.0.0.1:3000/",
                        "no address")) {
            assertThat(view.displayName(other)).as(other).isNull();
        }
        assertThat(DECLARED.displayName("https://forge.example/")).as("no name given").isNull();
        assertThat(ForgeFactsView.NONE.displayName("https://forge.example/")).isNull();
    }

    @Test
    void joinsTheAdaptersCiPathsWithTheProjectsEachOnce() {
        final ServiceInstance reviews =
                new ServiceInstance(
                        "acme",
                        "https://forge.example/",
                        null,
                        ServiceInstance.Comments.EXTENDED,
                        List.of("Jenkinsfile", "ci/"));

        assertThat(DECLARED.ciPaths(reviews)).containsExactly("ci/", "pipeline.yml", "Jenkinsfile");
        assertThat(DECLARED.ciPaths(null)).containsExactly("ci/", "pipeline.yml");
        assertThat(ForgeFactsView.NONE.ciPaths(reviews)).containsExactly("Jenkinsfile", "ci/");
    }

    @Test
    void takesAnApiHostOnlyAsTheExactPairAnAdapterDeclares() {
        assertThat(
                        DECLARED.apiElsewhere(
                                "https://forge.example/", "https://api.forge.example/x", "acme"))
                .isNull();
        assertThat(
                        DECLARED.apiElsewhere(
                                "https://forge.example/", "https://other.example/", "acme"))
                .isNotNull();
        assertThat(
                        DECLARED.apiElsewhere(
                                "https://other.example/", "https://api.forge.example/", "acme"))
                .isNotNull();
    }

    @Test
    void takesAHostForAForgesWhenItEqualsOrLiesBelowAnAddressOrKnownHost() {
        assertThat(DECLARED.isForgeHost("forge.example")).isTrue();
        assertThat(DECLARED.isForgeHost("raw.forge.example")).isTrue();
        assertThat(DECLARED.isForgeHost("content.example")).isTrue();
        assertThat(DECLARED.isForgeHost("notforge.example")).isFalse();
        assertThat(DECLARED.label("content.example")).contains("Forge content");
        assertThat(DECLARED.label("forge.example")).isEmpty();
    }

    @Test
    void choosesTheRevocationPhraseAndTheKeyPageOfTheForgeThatOwnsTheHost() {
        assertThat(DECLARED.revocation("forge.example", "Iv1.x")).contains("under Apps");
        assertThat(DECLARED.revocation("forge.example", "Ov1")).contains("under Settings");
        assertThat(DECLARED.revocation("other.example", "Iv1.x")).isEmpty();
        assertThat(DECLARED.keyPage("https://forge.example"))
                .contains("https://forge.example/settings/keys");
        assertThat(DECLARED.keyPage("https://forge.example/"))
                .contains("https://forge.example/settings/keys");
        assertThat(DECLARED.keyPage("https://other.example/")).isEmpty();
    }

    @Test
    void namesTheKeyPagesAndTheTokensUserOfTheForgeAndNothingWhereNoneIsDeclared() {
        // Harm: a person is sent to an address another forge has, which this one does not.
        final ForgeFactsView view =
                ForgeFactsView.of(
                        List.of(
                                new AdapterDescription(
                                                "acme",
                                                List.of(),
                                                List.of("https://forge.example/"))
                                        .withFacts(
                                                new ForgeFacts(
                                                        List.of(),
                                                        List.of(),
                                                        null,
                                                        null,
                                                        List.of(),
                                                        "people/<login>/keys",
                                                        "<owner>/<repository>/access",
                                                        null,
                                                        "acme-user",
                                                        null))));

        assertThat(view.accountKeysPage("https://forge.example", "alice"))
                .contains("https://forge.example/people/alice/keys");
        assertThat(view.accountKeysPage("https://forge.example", "alice/../bob"))
                .as("a login that cannot stand in a path")
                .isEmpty();
        assertThat(view.deployKeysPage("https://forge.example/", "team", "app"))
                .contains("https://forge.example/team/app/access");
        assertThat(view.gitUserName("acme")).contains("acme-user");
        assertThat(view.gitUserName("other")).isEmpty();
        assertThat(view.accountKeysPage("https://other.example", "alice")).isEmpty();
        assertThat(DECLARED.accountKeysPage("https://forge.example", "alice")).isEmpty();
        assertThat(DECLARED.deployKeysPage("https://forge.example", "team", "app")).isEmpty();
        assertThat(DECLARED.gitUserName("acme")).isEmpty();
    }

    @Test
    void anAliasOfAnotherAdapterDoesNotLetTheBuildTokenReachItsApiHost() {
        assertThat(
                        DECLARED.apiElsewhere(
                                "https://forge.example/", "https://api.forge.example/", "other"))
                .as("only the builds adapter's own describe declares an alias")
                .isNotNull();
    }

    @Test
    void anAdapterThatServesNoForgeContributesNoFact() {
        final AdapterDescription mail =
                new AdapterDescription("mailer", List.of(), List.of("https://mail.example/"))
                        .withFacts(FACTS);
        assertThat(new ForgeAdapters.Described("mailer", false, mail, null).servesForge())
                .isFalse();
    }

    @Test
    void anAnyHostAdaptersHintsAndKeyPageApplyToAnAddressNoOneNames() {
        final ForgeFactsView view =
                ForgeFactsView.of(
                        List.of(
                                new AdapterDescription(
                                                "anyhost", List.of(), List.of("https://<host>/"))
                                        .withFacts(FACTS),
                                new AdapterDescription(
                                                "named",
                                                List.of(),
                                                List.of("https://named.example/"))
                                        .withFacts(
                                                new ForgeFacts(
                                                        List.of(),
                                                        List.of(),
                                                        new ForgeFacts.RevocationHints(
                                                                Map.of(), "named phrase"),
                                                        "named/keys",
                                                        List.of(),
                                                        null,
                                                        null,
                                                        null,
                                                        null,
                                                        null))));

        assertThat(view.revocation("self.example", "Iv1")).contains("under Apps");
        assertThat(view.keyPage("https://self.example/"))
                .contains("https://self.example/settings/keys");
        assertThat(view.revocation("named.example", "Iv1"))
                .as("named first")
                .contains("named phrase");
        assertThat(view.keyPage("https://named.example/"))
                .contains("https://named.example/named/keys");
        assertThat(view.isForgeHost("self.example")).as("not every host is a forge's").isFalse();
        assertThat(view.label("content.example")).contains("Forge content");
    }

    @Test
    void namesTheForgeAdaptersWhoseDescribeWasRefusedSoNoPlaceDropsTheirFactsSilently(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) throws Exception {
        final PoreloContext context =
                new PoreloContext(
                        new org.fuin.porelo.testing.FakeCommandRunner(),
                        new PoreloPaths(
                                org.fuin.porelo.core.config.XdgPaths.of(
                                        name ->
                                                "XDG_DATA_HOME".equals(name)
                                                        ? dir.resolve("data").toString()
                                                        : null,
                                        dir),
                                dir.resolve("bin")),
                        arguments -> 0);
        org.fuin.porelo.app.ForgeKeyPageFixture.installBroken(
                context.paths().adapterRoots().getFirst(), "broken");

        assertThat(ForgeFactsView.of(context).unavailable()).containsExactly("broken");
        assertThat(ForgeFactsView.of(context).warnings())
                .singleElement()
                .asString()
                .contains("broken")
                .contains("not ranked");
        assertThat(ForgeFactsView.reused(context))
                .as("read once, then kept, so no adapter is started again for each call")
                .isSameAs(ForgeFactsView.reused(context));
    }

    // Harm: a loopback forge's facts would be read from the first adapter for any host.
    @Test
    void aFormForAnyPortOfItsHostNamesThatHost() {
        final ForgeFactsView loopback =
                ForgeFactsView.of(
                        List.of(
                                new AdapterDescription(
                                        "anyhost", List.of(), List.of("https://<host>/")),
                                new AdapterDescription(
                                                "loop",
                                                List.of(),
                                                List.of("http://127.0.0.1:<port>/"))
                                        .withFacts(FACTS)));

        assertThat(ForgeFactsView.hostOf("http://127.0.0.1:<port>/")).isEqualTo("127.0.0.1");
        assertThat(loopback.keyPage("http://127.0.0.1:3001/"))
                .contains("http://127.0.0.1:3001/settings/keys");
    }
}
