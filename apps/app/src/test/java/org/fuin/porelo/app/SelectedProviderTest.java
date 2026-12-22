package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.AgentException;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.agent.api.ProviderDirectory;
import org.fuin.porelo.app.kernel.Offer;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.junit.jupiter.api.Test;

/** Tests for {@link SelectedProvider}, over neutral provider fixtures. */
class SelectedProviderTest {

    /** Neutral provider declarations, invented for these tests. */
    private static final Path FIXTURES = Path.of("src", "test", "resources", "providers");

    private static Map<String, ProviderDefinition> fixtures() {
        return new ProviderDirectory(java.util.List.of(FIXTURES)).all();
    }

    private static AgentDefinition agent(String providerBlock) {
        return AgentDefinitionReader.read(
                new java.io.StringReader(
                        """
                name: example
                binary: example-cli
                git_identity:
                  name: Example
                  email: noreply@example.com
                headless:
                  prompt_flag: "-p"
                """
                                + providerBlock),
                "test.yaml");
    }

    @Test
    void aCredentialIsKeyedByTheProviderThatIssuedIt() {

        // The point of the change: two agents reaching one provider find one entry, rather than
        // each storing its own copy of the same secret under its own name.
        assertThat(SelectedProvider.credentialKey("one-agent", "provider-a"))
                .isEqualTo("provider-a");
        assertThat(SelectedProvider.credentialKey("other-agent", "provider-a"))
                .isEqualTo("provider-a");
    }

    @Test
    void theAgentsNameAnswersNothingForAProvider() {

        // An entry stored under the agent's own name is no provider's credential: the key is the
        // provider's whatever else the vault holds, so a start says where one belongs.
        assertThat(SelectedProvider.credentialKey("one-agent", "provider-a"))
                .as("the agent's name is not a key of a brokered provider")
                .isNotEqualTo("one-agent")
                .isEqualTo("provider-a");
    }

    @Test
    void anAgentWithNoProviderKeepsItsOwnName() {

        assertThat(SelectedProvider.credentialKey("direct", null)).isEqualTo("direct");
    }

    @Test
    void providerBIsReachedWithItsApiKeyAndRefusesASignIn() {

        // A key sent to the wrong host or header leaks it or fails like a wrong key; a sign-in
        // of provider C sent here would fail inside the task instead of being refused before the
        // start.
        final ProviderDefinition providerB = fixtures().get("provider-b");
        final AgentDefinition native_ =
                agent(
                        """
                provider:
                  default: provider-b
                  dialect: native
                  endpoint: url
                """);
        final AgentDefinition dialectB =
                agent(
                        """
                provider:
                  default: provider-b
                  dialect: dialect-b
                  endpoint: url
                """);

        assertThat(providerB).as("provider-b is declared").isNotNull();
        assertThat(providerB.upstreamHost()).isEqualTo("api.provider-b.example");
        assertThat(providerB.authHeaderFor("api-key")).isEqualTo("Authorization");
        assertThat(providerB.authPrefixFor("api-key")).isEqualTo("Bearer ");
        assertThat(providerB.tokenVariable("api-key")).isEqualTo("PROVIDER_B_API_KEY");
        assertThat(providerB.unbrokerableReason("api-key")).as("the key is brokered").isNull();
        assertThat(providerB.unbrokerableReason("oauth"))
                .as("a sign-in is refused before a start")
                .isNotBlank();
        for (final AgentDefinition agent : java.util.List.of(native_, dialectB)) {
            assertThat(
                            SelectedProvider.choose(fixtures(), agent, null)
                                    .route()
                                    .endpointFor("http://127.0.0.1:9419"))
                    .as("dialect %s", agent.provider().dialect())
                    .isEqualTo("http://127.0.0.1:9419/v1");
        }
    }

    @Test
    void providerCIsReachedWithASignInAndItsAccountAndRefusesAnApiKey() {

        // The subscription's backend answers a request without the account as a wrong sign-in, and
        // an API key sent there fails inside the task instead of being refused before the start.
        final ProviderDefinition providerC = fixtures().get("provider-c");
        final AgentDefinition agent =
                agent(
                        """
                provider:
                  default: provider-c
                  dialect: dialect-b
                  endpoint: url
                """);

        assertThat(providerC).as("provider-c is declared").isNotNull();
        assertThat(providerC.upstreamHost()).isEqualTo("sub.provider-c.example");
        assertThat(providerC.authHeaderFor("oauth")).isEqualTo("Authorization");
        assertThat(providerC.authPrefixFor("oauth")).isEqualTo("Bearer ");
        assertThat(providerC.unbrokerableReason("oauth")).as("a sign-in is brokered").isNull();
        assertThat(providerC.unbrokerableReason("api-key"))
                .as("an API key is refused, naming where it belongs")
                .contains("'provider-b'");
        assertThat(providerC.credentialHeaders())
                .as("the account beside the token")
                .containsExactly(java.util.Map.entry("Account-Id-C", "account_id"));
        assertThat(fixtures().get("provider-b").unbrokerableReason("oauth"))
                .as("a sign-in stored for provider-b names provider-c")
                .contains("'provider-c'");
        assertThat(
                        SelectedProvider.choose(fixtures(), agent, null)
                                .route()
                                .endpointFor("http://127.0.0.1:9419"))
                .isEqualTo("http://127.0.0.1:9419/backend");
    }

    @Test
    void providerDIsReachedWithItsApiKeyAndRefusesASignIn() {

        // Its own wire format comes first so a 'native' agent gets '/v1beta'; a sign-in sent here
        // would fail in the task.
        final ProviderDefinition providerD = fixtures().get("provider-d");
        final AgentDefinition native_ =
                agent(
                        """
                provider:
                  default: provider-d
                  dialect: native
                  endpoint: url
                """);
        final AgentDefinition dialectD =
                agent(
                        """
                provider:
                  default: provider-d
                  dialect: dialect-d
                  endpoint: url
                """);

        assertThat(providerD).as("provider-d is declared").isNotNull();
        assertThat(providerD.upstreamHost())
                .as("upstream host")
                .isEqualTo("api.provider-d.example");
        assertThat(providerD.nativeDialect())
                .as("its own format is first so native gets it")
                .isEqualTo("dialect-d");
        assertThat(providerD.authHeaderFor("api-key")).as("key header").isEqualTo("x-key-d");
        assertThat(providerD.authPrefixFor("api-key")).as("no prefix on x-key-d").isEmpty();
        assertThat(providerD.tokenVariable("api-key"))
                .as("token variable")
                .isEqualTo("PROVIDER_D_API_KEY");
        assertThat(providerD.unbrokerableReason("api-key")).as("the key is brokered").isNull();
        assertThat(providerD.unbrokerableReason("oauth"))
                .as("a sign-in is refused before a start")
                .contains("porelo vault put provider-d");
        for (final AgentDefinition agent : java.util.List.of(native_, dialectD)) {
            assertThat(
                            SelectedProvider.choose(fixtures(), agent, null)
                                    .route()
                                    .endpointFor("http://127.0.0.1:9419"))
                    .as("dialect %s", agent.provider().dialect())
                    .isEqualTo("http://127.0.0.1:9419/v1beta");
        }
        assertThat(providerD.dialects())
                .as("its dialect-b path answers 404 to x-key-d, so it is not served")
                .doesNotContainKey("dialect-b");
    }

    @Test
    void providerESignInRoutesThroughItsDialectAndPairsWithProviderD() {

        // The provider-e sign-in reaches cloud.provider-e.example in the dialect-e dialect,
        // while an API key reaches api.provider-d.example under provider-d; each
        // refuses the other's credential kind before a start, naming the other provider.
        final ProviderDefinition signIn = fixtures().get("provider-e");
        final ProviderDefinition providerD = fixtures().get("provider-d");
        final AgentDefinition agent =
                agent(
                        """
                provider:
                  default: provider-d
                  dialect: dialect-d
                  endpoint: url
                  base_url_env: PROVIDER_D_BASE_URL
                  adds_path: false
                  dialects:
                    dialect-e:
                      base_url_env: CLOUDCODE_URL
                      adds_path: true
                """);

        assertThat(signIn).as("provider-e is declared").isNotNull();
        assertThat(signIn.upstreamHost())
                .as("sign-in upstream host")
                .isEqualTo("cloud.provider-e.example");
        assertThat(signIn.authHeaderFor("oauth"))
                .as("sign-in auth header")
                .isEqualTo("Authorization");
        assertThat(signIn.authPrefixFor("oauth")).as("sign-in auth prefix").isEqualTo("Bearer ");
        assertThat(signIn.unbrokerableReason("oauth")).as("a sign-in is brokered").isNull();
        assertThat(signIn.unbrokerableReason("api-key"))
                .as(
                        "an API key stored for provider-e is refused before the start, naming provider-d")
                .contains("'provider-d'")
                .contains("porelo vault put provider-d");
        assertThat(providerD.unbrokerableReason("oauth"))
                .as(
                        "a sign-in stored for provider-d is refused before the start, naming provider-e")
                .contains("'provider-e'")
                .contains("porelo vault login");

        final SelectedProvider toSignIn = SelectedProvider.choose(fixtures(), agent, "provider-e");
        assertThat(toSignIn.route().baseUrlEnvironment())
                .as("routed to provider-e under its dialect-e variable")
                .isEqualTo("CLOUDCODE_URL");
        assertThat(toSignIn.route().addsPath())
                .as("takes the dialect-e dialect's adds_path")
                .isTrue();
        assertThat(toSignIn.route().endpointPath())
                .as("dialect-e dialect has an empty path")
                .isEmpty();

        final SelectedProvider toProviderD =
                SelectedProvider.choose(fixtures(), agent, "provider-d");
        assertThat(toProviderD.route().baseUrlEnvironment())
                .as("routed to provider-d under the block's own variable")
                .isEqualTo("PROVIDER_D_BASE_URL");
        assertThat(toProviderD.route().addsPath()).as("takes the block's own adds_path").isFalse();
        assertThat(toProviderD.route().endpointFor("http://127.0.0.1:9419"))
                .as("provider-d route appends /v1beta")
                .isEqualTo("http://127.0.0.1:9419/v1beta");
        assertThatThrownBy(() -> SelectedProvider.choose(fixtures(), agent, "provider-a"))
                .as("refuses as today when no dialect the agent speaks fits the provider")
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("does not serve");

        final AgentDefinition orderedDialects =
                agent(
                        """
                provider:
                  default: provider-f
                  dialect: dialect-e
                  endpoint: url
                  base_url_env: CLOUDCODE_URL
                  dialects:
                    dialect-a:
                      base_url_env: PROVIDER_A_BASE_URL
                    dialect-b:
                      base_url_env: PROVIDER_B_BASE_URL
                """);
        assertThat(
                        SelectedProvider.choose(fixtures(), orderedDialects, "provider-f")
                                .route()
                                .baseUrlEnvironment())
                .as("takes the first listed dialect in order when the block's own does not fit")
                .isEqualTo("PROVIDER_A_BASE_URL");
    }

    @Test
    void twoAgentsReachTheSameProviderWithoutEitherDescribingIt() {

        // The whole point. Provider A is declared once; an agent speaking its dialect and an agent
        // speaking whatever its provider speaks both reach it, and neither restates a header, a
        // prefix or a host.
        final AgentDefinition fixed =
                agent(
                        """
                provider:
                  default: provider-a
                  dialect: dialect-a
                  socket_env: EXAMPLE_SOCKET
                """);
        final AgentDefinition agnostic =
                agent(
                        """
                provider:
                  default: provider-a
                  dialect: native
                  endpoint: url
                """);

        final SelectedProvider one = SelectedProvider.choose(fixtures(), fixed, null);
        final SelectedProvider two = SelectedProvider.choose(fixtures(), agnostic, null);

        assertThat(one.route().upstreamHost()).isEqualTo("api.provider-a.example");
        assertThat(two.route().upstreamHost()).isEqualTo("api.provider-a.example");
        assertThat(one.route().authHeaderFor("api-key")).isEqualTo("x-key-a");
        assertThat(two.route().authHeaderFor("api-key")).isEqualTo("x-key-a");
    }

    @Test
    void theOperatorCanChooseADifferentProviderWithoutRebuildingAnything() {

        // What the same switch cost before this existed: five values in a definition and two
        // constants in Java, and a 15 MB binary rebuilt.
        final AgentDefinition agnostic =
                agent(
                        """
                provider:
                  default: provider-f
                  dialect: native
                  endpoint: url
                """);

        assertThat(SelectedProvider.choose(fixtures(), agnostic, null).name())
                .isEqualTo("provider-f");
        assertThat(SelectedProvider.choose(fixtures(), agnostic, "provider-a").name())
                .isEqualTo("provider-a");
    }

    @Test
    void anAgentWithNoDefaultIsOfferedTheProvidersItCanDriveByNumber() {

        // It was refused with "one has to be chosen with --provider", and the person typed the
        // start again.
        final AgentDefinition providerAOnly =
                agent(
                        """
                provider:
                  dialect: dialect-a
                  endpoint: url
                """);
        final java.io.StringWriter said = new java.io.StringWriter();
        final java.util.List<String> drivable =
                SelectedProvider.drivable(fixtures(), providerAOnly);

        assertThat(drivable)
                .isNotEmpty()
                .allSatisfy(
                        name ->
                                assertThat(providerAOnly.provider().canDrive(fixtures().get(name)))
                                        .isTrue())
                .isSorted();
        assertThat(
                        SelectedProvider.pick(
                                fixtures(),
                                providerAOnly,
                                new Offer(
                                        question -> "1",
                                        false,
                                        false,
                                        new java.io.PrintWriter(said, true))))
                .isEqualTo(drivable.get(0));
        assertThat(said.toString()).contains("1  " + drivable.get(0));
        assertThat(SelectedProvider.pick(fixtures(), providerAOnly, Offer.NOBODY)).isNull();
    }

    @Test
    void theDialectDecidesThePathTheAgentIsGiven() {

        final AgentDefinition dialectBAgent =
                agent(
                        """
                provider:
                  default: provider-f
                  dialect: dialect-b
                  endpoint: url
                """);
        final AgentDefinition providerADialect =
                agent(
                        """
                provider:
                  default: provider-f
                  dialect: dialect-a
                  endpoint: url
                """);

        assertThat(
                        SelectedProvider.choose(fixtures(), dialectBAgent, null)
                                .route()
                                .endpointFor("http://127.0.0.1:9419"))
                .isEqualTo("http://127.0.0.1:9419/api/v1");
        assertThat(
                        SelectedProvider.choose(fixtures(), providerADialect, null)
                                .route()
                                .endpointFor("http://127.0.0.1:9419/"))
                .isEqualTo("http://127.0.0.1:9419/api");
    }

    @Test
    void refusesAPairingTheProviderCannotServe() {

        // Provider A serves its own dialect only. An agent speaking dialect-b would otherwise
        // send a request that comes back as a confusing model error.
        final AgentDefinition dialectBAgent =
                agent(
                        """
                provider:
                  default: provider-a
                  dialect: dialect-b
                  endpoint: url
                """);

        assertThatThrownBy(() -> SelectedProvider.choose(fixtures(), dialectBAgent, null))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("does not serve");
    }

    @Test
    void namesAProviderThatIsNotDeclared() {

        final AgentDefinition agnostic =
                agent(
                        """
                provider:
                  default: provider-f
                  dialect: native
                  endpoint: url
                """);

        assertThatThrownBy(() -> SelectedProvider.choose(fixtures(), agnostic, "nowhere"))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("No provider 'nowhere' is declared");
    }

    @Test
    void aNativeAgentIsRefusedAProviderItDoesNotKnow(@org.junit.jupiter.api.io.TempDir Path own)
            throws Exception {

        // The harm: a native agent is told only a provider's name and endpoint, so one it does
        // not know starts and then fails inside the task. Refused before the start instead,
        // naming what it does know, and still given a provider in its list.
        Files.writeString(
                own.resolve("example-unknown.yaml"),
                """
                name: example-unknown
                upstream: https://api.example-unknown.test
                dialects:
                  dialect-b: /v1
                """);
        final Map<String, ProviderDefinition> declared =
                new ProviderDirectory(java.util.List.of(own, FIXTURES)).all();
        final AgentDefinition knowing =
                agent(
                        """
                provider:
                  default: provider-b
                  dialect: native
                  endpoint: url
                  base_url_env: EXAMPLE_BASE_URL
                  knows: [provider-b, provider-a]
                """);

        final SelectedProvider.Choice refused =
                SelectedProvider.consider(declared, knowing, "example-unknown");

        assertThat(refused.refusal()).isEqualTo(SelectedProvider.Refusal.UNKNOWN_TO_AGENT);
        assertThat(refused.wanted()).isEqualTo("example-unknown");
        assertThat(refused.detail())
                .contains("'example'", "'example-unknown'", "provider-b, provider-a");
        assertThatThrownBy(() -> SelectedProvider.choose(declared, knowing, "example-unknown"))
                .isInstanceOf(AgentException.class)
                .hasMessage(refused.detail());
        assertThat(SelectedProvider.drivable(declared, knowing))
                .containsExactly("provider-a", "provider-b");
        assertThat(SelectedProvider.choose(declared, knowing, "provider-a").name())
                .isEqualTo("provider-a");
    }

    @Test
    void aNativeAgentThatListsNothingIsGivenEveryProvider() {

        // An agent that has not taken the list keeps today's behaviour rather than being broken.
        final AgentDefinition listless =
                agent(
                        """
                provider:
                  default: provider-f
                  dialect: native
                  endpoint: url
                """);

        assertThat(SelectedProvider.drivable(fixtures(), listless))
                .containsExactlyElementsOf(fixtures().keySet().stream().sorted().toList());
        assertThat(SelectedProvider.consider(fixtures(), listless, "provider-d").refusal())
                .isNull();
    }

    @Test
    void anAgentThatIsNotBrokeredSelectsNothing() {

        // Not an error: it takes its credential directly, and there is nothing to stand in for.
        assertThat(SelectedProvider.choose(fixtures(), agent(""), null)).isNull();
    }

    @Test
    void anOperatorsOwnDeclarationWinsOverAPackagedOne(@org.junit.jupiter.api.io.TempDir Path own)
            throws Exception {

        Files.writeString(
                own.resolve("providerA.yaml"),
                """
                name: provider-a
                upstream: https://api.provider-a.test
                dialects:
                  dialect-a: ""
                """);

        final var directory = new ProviderDirectory(java.util.List.of(own, FIXTURES));

        assertThat(directory.all().get("provider-a").upstreamHost())
                .isEqualTo("api.provider-a.test");
        assertThat(directory.all()).containsKey("provider-f");
    }

    @Test
    void oneBrokenDeclarationDoesNotHideTheRest(@org.junit.jupiter.api.io.TempDir Path own)
            throws Exception {

        Files.writeString(own.resolve("broken.yaml"), "name: [this is not a provider\n");

        final var directory = new ProviderDirectory(java.util.List.of(own, FIXTURES));

        assertThat(directory.all()).containsKeys("provider-a", "provider-f");
        assertThat(directory.unreadable()).hasSize(1);
    }

    @Test
    void aBrokenOperatorFileDoesNotMaskThePackagedOneOfTheSameName(
            @org.junit.jupiter.api.io.TempDir Path own) throws Exception {

        // The bug this test exists for: skipping a file must not also claim its name.
        Files.writeString(own.resolve("providerA.yaml"), "name: [broken\n");

        final var directory = new ProviderDirectory(java.util.List.of(own, FIXTURES));

        assertThat(directory.all().get("provider-a")).isNotNull();
        assertThat(directory.all().get("provider-a").upstreamHost())
                .isEqualTo("api.provider-a.example");
    }

    @Test
    void considerSaysWhyRatherThanOnlyThat() {

        // The same three refusals choose() throws for, as values. Anything answering "could this
        // start" has to tell them apart, and reading them out of an exception's message would be
        // parsing prose for a decision - which is the one thing this contract refuses everywhere.
        final AgentDefinition noDefault =
                agent(
                        """
                provider:
                  dialect: dialect-a
                  endpoint: socket
                  socket_env: EXAMPLE_SOCKET
                """);

        assertThat(SelectedProvider.consider(fixtures(), noDefault, null).refusal())
                .isEqualTo(SelectedProvider.Refusal.NO_PROVIDER_CHOSEN);
        assertThat(SelectedProvider.consider(fixtures(), noDefault, "nowhere").refusal())
                .isEqualTo(SelectedProvider.Refusal.UNKNOWN_PROVIDER);
    }

    @Test
    void considerNamesTheProviderItLookedFor() {

        // Which provider was wanted is what a person acts on, and it is not recoverable from the
        // refusal alone once several are declared.
        final AgentDefinition noDefault =
                agent(
                        """
                provider:
                  dialect: dialect-a
                  endpoint: socket
                  socket_env: EXAMPLE_SOCKET
                """);

        assertThat(SelectedProvider.consider(fixtures(), noDefault, "nowhere").wanted())
                .isEqualTo("nowhere");
    }

    @Test
    void considerAndChooseNeverDisagree() {

        // Two renderings of one decision. choose() throws where consider() refuses and returns
        // where it does not - if they ever drift, a preflight would pass and the run would fail.
        final AgentDefinition noDefault =
                agent(
                        """
                provider:
                  dialect: dialect-a
                  endpoint: socket
                  socket_env: EXAMPLE_SOCKET
                """);
        for (final String requested : new String[] {null, "nowhere", "provider-a"}) {
            final SelectedProvider.Choice choice =
                    SelectedProvider.consider(fixtures(), noDefault, requested);
            if (choice.refusal() == null) {
                assertThat(SelectedProvider.choose(fixtures(), noDefault, requested))
                        .as("requested %s", requested)
                        .isNotNull();
            } else {
                assertThatThrownBy(() -> SelectedProvider.choose(fixtures(), noDefault, requested))
                        .as("requested %s", requested)
                        .isInstanceOf(org.fuin.porelo.agent.api.AgentException.class)
                        .hasMessage(choice.detail());
            }
        }
    }

    /** Harm: the person looks for a missing file while the refused one keeps the password. */
    @Test
    void aProviderWhoseFileIsRefusedIsSaidAsThatAndNotAsUndeclared(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path own) throws java.io.IOException {
        java.nio.file.Files.writeString(
                own.resolve("mine.yaml"),
                "name: provider-a\nupstream: https://walnut:plumtree@host.example\n");
        final var found = new ProviderDirectory(java.util.List.of(own, FIXTURES)).found();

        final SelectedProvider.Choice choice =
                SelectedProvider.consider(
                        found.providers(),
                        found::refusal,
                        agent(
                                """
                provider:
                  default: provider-f
                  dialect: native
                  endpoint: url
                """),
                        "provider-a");

        assertThat(choice.refusal()).isEqualTo(SelectedProvider.Refusal.UNKNOWN_PROVIDER);
        assertThat(choice.detail())
                .contains("'provider-a' is refused", "porelo doctor")
                .doesNotContain("is declared", "plumtree");
    }
}
