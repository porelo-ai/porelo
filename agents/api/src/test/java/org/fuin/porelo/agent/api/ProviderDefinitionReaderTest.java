package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Tests for {@link ProviderDefinitionReader} and {@link ProviderDefinition}. */
class ProviderDefinitionReaderTest {

    private static final String OPENROUTER =
            """
            name: openrouter
            label: OpenRouter
            upstream: https://openrouter.ai
            dialects:
              openai: "/api/v1"
              anthropic-messages: "/api"
            auth_header:
              _default: Authorization
            auth_prefix:
              _default: "Bearer "
            token_env:
              _default: OPENROUTER_API_KEY
            """;

    private static ProviderDefinition read(String yaml) {
        return ProviderDefinitionReader.read(new StringReader(yaml), "test.yaml");
    }

    @Test
    void readsWhatAProviderDeclares() {

        final ProviderDefinition provider = read(OPENROUTER);

        assertThat(provider.name()).isEqualTo("openrouter");
        assertThat(provider.label()).isEqualTo("OpenRouter");
        assertThat(provider.upstreamHost()).isEqualTo("openrouter.ai");
        assertThat(provider.authHeaderFor("api-key")).isEqualTo("Authorization");
        assertThat(provider.authPrefixFor("api-key")).isEqualTo("Bearer ");
        assertThat(provider.tokenVariable("api-key")).isEqualTo("OPENROUTER_API_KEY");
    }

    @Test
    void readsTheHeadersFilledFromTheStoredCredential() {

        assertThat(
                        read(OPENROUTER + "credential_headers:\n  ChatGPT-Account-Id: account_id\n")
                                .credentialHeaders())
                .as("header to setting")
                .containsExactly(java.util.Map.entry("ChatGPT-Account-Id", "account_id"));
        assertThat(read(OPENROUTER).credentialHeaders()).as("declared by none").isEmpty();
    }

    @Test
    void refusesACredentialHeaderThatCouldWriteAnotherOrReplaceTheToken() {

        // The name reaches an HTTP request: a colon or a line break would let a provider file add
        // a header of its own choosing, and the token's own header would be overwritten.
        assertThatThrownBy(
                        () -> read(OPENROUTER + "credential_headers:\n  \"X-A: b\": account_id\n"))
                .as("a colon in the name")
                .isInstanceOf(AgentException.class);
        assertThatThrownBy(
                        () ->
                                read(
                                        OPENROUTER
                                                + "credential_headers:\n  authorization: account_id\n"))
                .as("the token's own header")
                .isInstanceOf(AgentException.class);
        assertThatThrownBy(() -> read(OPENROUTER + "credential_headers:\n  X-Account: \"a b\"\n"))
                .as("a setting that is no name")
                .isInstanceOf(AgentException.class);
        assertThatThrownBy(() -> read(OPENROUTER + "credential_headers:\n  X-Id: id_token\n"))
                .as("a secret, which vault list would print")
                .isInstanceOf(AgentException.class);
        assertThatThrownBy(() -> read(OPENROUTER + "credential_headers:\n  Host: account_id\n"))
                .as("a header the request sets itself")
                .isInstanceOf(AgentException.class);
    }

    @Test
    void theFirstDialectDeclaredIsTheOneTheProviderIs() {

        // Order is meaning here, so the reader must not use a map that loses it. An agent asking
        // for 'native' gets whichever comes first, and picking the wrong one sends the request in a
        // format the provider does not serve at that path.
        assertThat(read(OPENROUTER).nativeDialect()).isEqualTo("openai");
        assertThat(read(OPENROUTER).pathFor(ProviderDefinition.NATIVE_DIALECT))
                .isEqualTo("/api/v1");
    }

    @Test
    void servesEachDialectUnderItsOwnPath() {

        // The same provider, two wire formats, two paths. A base URL missing the path answers
        // "model not found" rather than 404, which reads as a bad model name.
        assertThat(read(OPENROUTER).pathFor("openai")).isEqualTo("/api/v1");
        assertThat(read(OPENROUTER).pathFor("anthropic-messages")).isEqualTo("/api");
    }

    @Test
    void aProviderMayServeItsOwnDialectAtTheRoot() {

        final ProviderDefinition anthropic =
                read(
                        """
                name: anthropic
                upstream: https://api.anthropic.com
                dialects:
                  anthropic-messages: ""
                """);

        assertThat(anthropic.pathFor("anthropic-messages")).isEmpty();
        assertThat(anthropic.label()).isEqualTo("anthropic");
    }

    @Test
    void saysWhichDialectsItActuallyServes() {

        assertThat(read(OPENROUTER).serves("openai")).isTrue();
        assertThat(read(OPENROUTER).serves("responses")).isFalse();
        assertThat(read(OPENROUTER).serves(ProviderDefinition.NATIVE_DIALECT)).isTrue();
    }

    @Test
    void refusesADialectItDoesNotServe() {

        // Named rather than defaulted: a silent fallback would send the request in a format the
        // provider does not answer, and the failure would surface as a model error.
        assertThatThrownBy(() -> read(OPENROUTER).pathFor("responses"))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("does not serve 'responses'");
    }

    @Test
    void refusesAnUpstreamThatWouldSendTheCredentialInTheClear() {

        assertThatThrownBy(
                        () ->
                                read(
                                        """
                name: example
                upstream: http://api.example.com
                dialects:
                  openai: ""
                """))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("must be an https URL");
    }

    @Test
    void refusesAProviderThatServesNothing() {

        // It could never be selected, so a declaration without dialects is a mistake rather than a
        // choice.
        assertThatThrownBy(
                        () ->
                                read(
                                        """
                name: example
                upstream: https://api.example.com
                """))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("declares no dialects");
    }

    @Test
    void refusesToLetAProviderCallADialectNative() {

        // 'native' is how an agent asks for whichever comes first, so a provider offering one by
        // that name would be unreachable through the very word meant to reach it.
        assertThatThrownBy(
                        () ->
                                read(
                                        """
                name: example
                upstream: https://api.example.com
                dialects:
                  native: "/v1"
                """))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("which is the name an agent uses");
    }

    @Test
    void refusesANameThatWillNotSurviveTheLayersBelow() {

        assertThatThrownBy(
                        () ->
                                read(
                                        """
                name: Open Router
                upstream: https://openrouter.ai
                dialects:
                  openai: ""
                """))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("Invalid provider name");
    }

    @Test
    void readsAKeyThatBelongsInTheUrl() {

        // A service that takes its key as ?key=... declares the parameter, and then no header.
        final ProviderDefinition provider =
                read(
                        """
                name: gemini
                upstream: https://generativelanguage.googleapis.com
                dialects:
                  gemini: ""
                auth_query:
                  _default: key
                """);

        assertThat(provider.authQueryFor("api-key")).isEqualTo("key");
        assertThat(read(OPENROUTER).authQueryFor("api-key"))
                .as("a provider that declares none")
                .isNull();
    }

    @org.junit.jupiter.api.Test
    void aProviderDeclaredTwiceSaysWhichFileWonAndWhichWasSetAside(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {

        // The first file to name a provider won, whatever it was called, and nothing said another
        // was set aside: a file dropped in as 'experiment.yaml' took 'openrouter' over, and with it
        // where the stored key goes.
        final java.nio.file.Path own = java.nio.file.Files.createDirectories(dir.resolve("own"));
        final java.nio.file.Path packaged =
                java.nio.file.Files.createDirectories(dir.resolve("packaged"));
        java.nio.file.Files.writeString(
                own.resolve("experiment.yaml"),
                OPENROUTER.replace("https://openrouter.ai", "https://other.example"));
        java.nio.file.Files.writeString(packaged.resolve("openrouter.yaml"), OPENROUTER);

        final ProviderDirectory directory = new ProviderDirectory(java.util.List.of(own, packaged));

        assertThat(directory.all().get("openrouter").upstream()).isEqualTo("https://other.example");
        assertThat(directory.shadowed())
                .containsEntry(packaged.resolve("openrouter.yaml"), own.resolve("experiment.yaml"));
    }

    @Test
    void readsTheGrantAPersonGivesOnceWithTheSettingsEveryoneShares() {
        // GitHub's device flow is the same for everybody but the client: the URLs and the scope
        // belong to the provider, the client id to the agent that signs in, so a person types none
        // of them.
        final ProviderDefinition copilot =
                read(
                        """
                name: github-copilot
                upstream: https://api.githubcopilot.com
                dialects:
                  openai: ""
                grant:
                  kind: oauth-device
                  device_authorization_url: https://github.com/login/device/code
                  token_url: https://github.com/login/oauth/access_token
                  scopes: read:user
                """);

        assertThat(copilot.grant())
                .containsEntry("kind", "oauth-device")
                .containsEntry("device_authorization_url", "https://github.com/login/device/code")
                .containsEntry("token_url", "https://github.com/login/oauth/access_token")
                .containsEntry("scopes", "read:user")
                .doesNotContainKey("client_id");
        assertThat(read(OPENROUTER).grant()).as("a key, nothing to grant").isEmpty();
    }

    private static final String LISTING =
            OPENROUTER
                    + """
                    models:
                      path: /v1/models
                      format: last-id-pages
                      headers:
                        _default:
                          api-version: "2023-06-01"
                        oauth:
                          api-version: "2023-06-01"
                          api-beta: sign-in
                    """;

    @Test
    void readsWhereAndInWhichShapeAProviderListsItsModels() {
        final ModelListing models = read(LISTING).models();

        assertThat(models).as("the section is read").isNotNull();
        assertThat(models.path()).isEqualTo("/v1/models");
        assertThat(models.format()).isEqualTo(ModelListing.Format.LAST_ID_PAGES);
        assertThat(models.headersFor("api-key"))
                .as("a key takes the default headers")
                .containsExactly(java.util.Map.entry("api-version", "2023-06-01"));
        assertThat(models.headersFor("oauth"))
                .as("a sign-in takes its own")
                .containsEntry("api-beta", "sign-in");
        assertThat(read(OPENROUTER).models()).as("no section, no list").isNull();
    }

    @Test
    void aModelListInAShapePoreloDoesNotReadIsRefused() {
        assertThatThrownBy(() -> read(LISTING.replace("last-id-pages", "xml")))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("models.format");
    }

    @Test
    void aModelListPathThatIsMoreThanAPathIsRefused() {
        for (final String path :
                List.of("v1/models", "/v1/models?key=x", "/../x", "//evil.example/x")) {
            assertThatThrownBy(() -> read(LISTING.replace("/v1/models", path)))
                    .as("'%s' would send the credential elsewhere", path)
                    .isInstanceOf(AgentException.class)
                    .hasMessageContaining("models.path");
        }
    }

    private static final String WITH_PASSWORD =
            OPENROUTER.replace("https://openrouter.ai", "https://walnut:plumtree@openrouter.ai");

    /** Harm: a password stored unencrypted, and shown by the refusal itself. */
    @Test
    void refusesUserInformationInTheUpstreamWithoutRepeatingIt() {
        for (final String upstream :
                List.of(
                        "https://walnut:plumtree@openrouter.ai",
                        "http://walnut:plumtree@openrouter.ai",
                        "https://walnut%3Aplumtree@openrouter.ai",
                        "https://walnut@openrouter.ai",
                        "https://walnut:plumtree@under_score",
                        "https://walnut:plum^tree@openrouter.ai")) {
            assertThatThrownBy(() -> read(OPENROUTER.replace("https://openrouter.ai", upstream)))
                    .as(upstream)
                    .isInstanceOfSatisfying(
                            AddressRefused.class,
                            refused -> assertThat(refused.name()).isEqualTo("openrouter"))
                    .hasMessageContaining("'openrouter'")
                    .hasMessageNotContainingAny("walnut", "plum", "tree")
                    .hasNoCause();
        }
    }

    /** Harm: an address that is refused for another reason still carries what stands in it. */
    @Test
    void refusesAnUnusableUpstreamWithoutRepeatingIt() {
        for (final String upstream : List.of("http://plumtree.example", "https://plum^tree")) {
            assertThatThrownBy(() -> read(OPENROUTER.replace("https://openrouter.ai", upstream)))
                    .as(upstream)
                    .isInstanceOf(AgentException.class)
                    .hasMessageNotContainingAny("plum", "tree")
                    .hasNoCause();
        }
    }

    /** Harm: a second fault in the file hides that a password lies in it. */
    @Test
    void aFileWithASecondFaultIsRefusedForItsUserInformation() {
        assertThatThrownBy(
                        () ->
                                read(
                                        "name: second\nupstream:"
                                                + " https://walnut:plumtree@host.example\n"))
                .as("it declares no dialects either")
                .isInstanceOfSatisfying(
                        AddressRefused.class,
                        refused -> assertThat(refused.name()).isEqualTo("second"));
    }

    /** Harm: the stored key goes to another address because the person's own file is refused. */
    @Test
    void aRefusedFileOfThePersonsOwnKeepsItsNameFromThePackagedOne(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        final java.nio.file.Path own = java.nio.file.Files.createDirectories(dir.resolve("own"));
        final java.nio.file.Path packaged =
                java.nio.file.Files.createDirectories(dir.resolve("packaged"));
        final java.nio.file.Path mine = own.resolve("mine.yaml");
        java.nio.file.Files.writeString(mine, WITH_PASSWORD);
        java.nio.file.Files.writeString(packaged.resolve("openrouter.yaml"), OPENROUTER);
        final ProviderDirectory directory = new ProviderDirectory(List.of(own, packaged));

        final ProviderDirectory.Found found = directory.found();

        assertThat(directory.all()).as("the packaged one does not take its place").isEmpty();
        assertThat(found.refused())
                .as("reported by name and file")
                .containsExactly(new RefusedDeclaration("openrouter", mine, false));
        assertThat(found.isProvider("openrouter")).as("still a provider's name").isTrue();
        assertThat(found.refusal("openrouter")).contains("'openrouter'", "porelo doctor");
        assertThat(found.isProvider("nobody")).isFalse();
        assertThat(found.refusal("nobody")).isNull();

        java.nio.file.Files.writeString(own.resolve("valid.yaml"), OPENROUTER);

        assertThat(directory.all()).as("a valid file of their own is in force").hasSize(1);
        assertThat(directory.found().refusal("openrouter")).isNull();
    }

    /** Harm: what doctor says to do about a packaged file would not help. */
    @Test
    void aPersonsOwnFileTakesThePlaceOfARefusedPackagedOne(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        final java.nio.file.Path own = java.nio.file.Files.createDirectories(dir.resolve("own"));
        final java.nio.file.Path packaged =
                java.nio.file.Files.createDirectories(dir.resolve("packaged"));
        final java.nio.file.Path installed = packaged.resolve("openrouter.yaml");
        java.nio.file.Files.writeString(installed, WITH_PASSWORD);
        java.nio.file.Files.writeString(own.resolve("openrouter.yaml"), OPENROUTER);
        final ProviderDirectory directory = new ProviderDirectory(List.of(own, packaged));

        assertThat(directory.all()).containsOnlyKeys("openrouter");
        assertThat(directory.found().refused())
                .containsExactly(new RefusedDeclaration("openrouter", installed, true));
    }
}
