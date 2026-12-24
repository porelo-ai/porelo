package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.StringReader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.adapter.adapter.AdapterClient;
import org.fuin.porelo.contracts.adapter.adapter.DescribeRequest;
import org.fuin.porelo.contracts.adapter.agent.AgentClient;
import org.fuin.porelo.contracts.adapter.agent.BuildCommandRequest;
import org.fuin.porelo.contracts.adapter.agent.ContainerSetupRequest;
import org.fuin.porelo.contracts.adapter.agent.ExtractCredentialAnswer;
import org.fuin.porelo.contracts.adapter.agent.ExtractCredentialRequest;
import org.fuin.porelo.contracts.adapter.agent.FindAnswer;
import org.fuin.porelo.contracts.adapter.agent.FindRequest;
import org.fuin.porelo.contracts.adapter.agent.FormatLogAnswer;
import org.fuin.porelo.contracts.adapter.agent.FormatLogRequest;
import org.fuin.porelo.contracts.adapter.common.Failed;
import org.fuin.porelo.contracts.base.Fault;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.fuin.porelo.wire.adapter.AdapterRecords;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the agent protocol by running both halves against each other over a real socket.
 *
 * <p>Not by calling the server's methods directly: the wire is where the two sides can disagree,
 * and a test that skips it would pass while a released Porelo and a released agent failed to talk.
 */
class AgentProtocolTest {

    private static final Duration LONG = Duration.ofSeconds(10);

    private static final Limits LIMITS = AdapterHttp.within(LONG);

    private static final String DEFINITION =
            """
            name: example
            label: Example
            binary: example-cli
            git_identity:
              name: Example
              email: noreply@example.com
            headless:
              prompt_flag: "-p"
              model_flag: "--model"
            session:
              supports_resume: true
              resume_flag: "--resume"
            provider:
              token_env:
                oauth: EXAMPLE_OAUTH
                _default: EXAMPLE_KEY
            allowed_domains:
              - api.example.com
            """;

    private static Agent agent() {
        final AgentDefinition definition =
                AgentDefinitionReader.read(new StringReader(DEFINITION), "test.yaml");
        return new TestAgent() {
            @Override
            public AgentDefinition definition() {
                return definition;
            }

            @Override
            public CredentialExtractor credentialExtractor() {
                return new EnvFileExtractor(".env", "EXAMPLE_KEY", "api-key");
            }

            @Override
            public LogFormatter logFormatter() {
                return line -> line.startsWith("noise") ? null : line.toUpperCase();
            }
        };
    }

    private static Agent holding(final CredentialExtractor extractor) {
        final Agent plain = agent();
        return new TestAgent() {
            @Override
            public AgentDefinition definition() {
                return plain.definition();
            }

            @Override
            public CredentialExtractor credentialExtractor() {
                return extractor;
            }
        };
    }

    private static java.util.Optional<Credential> asked(
            final Agent agent, final Path dir, final @Nullable String provider) throws Exception {
        try (AgentServer server = new AgentServer(agent, dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);
            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                return InstalledAgent.credentialOf(
                        new AgentClient(http)
                                .extractCredential(
                                        new ExtractCredentialRequest(dir.toString(), provider),
                                        LIMITS));
            }
        }
    }

    @Test
    void theProviderAskedForReachesTheExtractorAndTheAnswerNamesIt(@TempDir Path dir)
            throws Exception {

        final Agent agent =
                holding(
                        new CredentialExtractor() {
                            @Override
                            public java.util.Optional<Credential> extract(Path directory) {
                                throw new AssertionError("the one asking for a provider was lost");
                            }

                            @Override
                            public java.util.Optional<Credential> extract(
                                    Path directory, @Nullable String provider) {
                                return java.util.Optional.of(
                                        Credential.of("api-key", "value of " + provider)
                                                .forProvider(String.valueOf(provider)));
                            }
                        });

        final Credential answer = asked(agent, dir, "second").orElseThrow();

        assertThat(answer.provider()).as("a store holding several says which").isEqualTo("second");
        assertThat(answer.secret()).as("that one's value").isEqualTo("value of second");
    }

    @Test
    void anExtractorWrittenBeforeTheParameterIgnoresItAndNamesNone(@TempDir Path dir)
            throws Exception {

        final Agent agent =
                holding(directory -> java.util.Optional.of(Credential.of("api-key", "value")));

        final Credential answer = asked(agent, dir, "second").orElseThrow();

        assertThat(answer.provider())
                .as("Porelo refuses this answer because it names none, so none may be made up")
                .isNull();
    }

    @Test
    void noProviderIsSentWhenNoneIsAsked(@TempDir Path dir) {

        assertThat(new ExtractCredentialRequest(dir.toString(), null).toDocument())
                .as("an agent's own parameter check must see the call it has always seen")
                .containsOnlyKeys("configDirectory");
    }

    @Test
    void anAgentThatDoesNotOverrideItsFinderCannotSay(@TempDir Path dir) throws Exception {

        try (AgentServer server = new AgentServer(agent(), dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);
            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                assertThat(
                                AgentRecords.findings(
                                        new AgentClient(http)
                                                .find(new FindRequest(dir.toString()), LIMITS)))
                        .as("cannot say, never not signed in")
                        .containsExactly(Finding.cannotSay());
            }
        }
    }

    @Test
    void findingsSurviveTheWireInTheToolsOrder(@TempDir Path dir) throws Exception {

        final List<Finding> sent =
                List.of(
                        new Finding(
                                Finding.What.SIGN_IN,
                                "/home/x/settings.json",
                                Finding.SignedIn.SIGNED_IN,
                                Boolean.FALSE,
                                "alpha",
                                Finding.Kind.API_KEY),
                        new Finding(Finding.What.CONFIGURATION, "/home/x", null, null, null, null));
        final Agent plain = agent();
        final Agent finding =
                new TestAgent() {
                    @Override
                    public AgentDefinition definition() {
                        return plain.definition();
                    }

                    @Override
                    public Finder finder() {
                        return directory -> sent;
                    }
                };

        try (AgentServer server = new AgentServer(finding, dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);
            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                assertThat(
                                AgentRecords.findings(
                                        new AgentClient(http)
                                                .find(new FindRequest(dir.toString()), LIMITS)))
                        .isEqualTo(sent);
            }
        }
    }

    @Test
    void aFinderThatFailsLeavesTheConnectionForTheRestOfTheStart(@TempDir Path dir)
            throws Exception {

        // One connection serves a whole start: closed here, a failed Find would stop a start the
        // flags could still decide.
        final Agent plain = agent();
        final Agent failing =
                new TestAgent() {
                    @Override
                    public AgentDefinition definition() {
                        return plain.definition();
                    }

                    @Override
                    public Finder finder() {
                        return directory -> {
                            throw new java.io.IOException("cannot read the-value-in-a-path");
                        };
                    }
                };

        try (AgentServer server = new AgentServer(failing, dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);
            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                assertThatThrownBy(
                                () ->
                                        new AgentClient(http)
                                                .find(new FindRequest(dir.toString()), LIMITS))
                        .as("a failure, never an empty answer read as nothing found")
                        .isInstanceOfSatisfying(
                                Failed.class,
                                failed ->
                                        assertThat(failed.parameters().toString())
                                                .contains("Find could not read")
                                                .doesNotContain("the-value-in-a-path"));

                assertThat(
                                new AdapterClient(http)
                                        .describe(new DescribeRequest(), LIMITS)
                                        .services())
                        .as("the same connection still answers")
                        .isNotEmpty();
            }
        }
    }

    private static List<Finding> found(final Map<String, Object> answer) {
        return AgentRecords.findings(FindAnswer.read(answer).orThrow());
    }

    private static Map<String, Object> answering(final Map<String, Object> finding) {
        return Map.of("findings", List.of(finding));
    }

    @Test
    void theReaderKeepsNoFieldBeyondTheContractSoNoValueTravels() {

        final List<Finding> kept =
                found(
                        answering(
                                Map.of(
                                        "what",
                                        "sign-in",
                                        "signedIn",
                                        "SIGNED_IN",
                                        "secret",
                                        "a-credential-value",
                                        "token",
                                        "a-credential-value")));

        assertThat(kept).hasSize(1);
        assertThat(kept.toString())
                .as("nothing the contract does not name is kept")
                .doesNotContain("a-credential-value");
    }

    @Test
    void theReaderRefusesAPathThatIsNotOne() {

        for (final String path :
                List.of(
                        "relative/path",
                        "/with\nline",
                        "/home/u/../../etc/x",
                        "/" + "x".repeat(Finding.LONGEST_PATH))) {
            assertThat(
                            found(
                                    answering(
                                            Map.of(
                                                    "what",
                                                    "sign-in",
                                                    "signedIn",
                                                    "SIGNED_IN",
                                                    "path",
                                                    path))))
                    .as("refused: a value could pass as a path otherwise")
                    .isEmpty();
        }
    }

    @Test
    void anUnknownStateCountsAsCannotSayAndAnUnknownKindDecidesNothing() {

        final Finding read =
                found(
                                answering(
                                        Map.of(
                                                "what",
                                                "sign-in",
                                                "signedIn",
                                                "SIGNED_IN_SOMEHOW",
                                                "kind",
                                                "A_NEW_KIND")))
                        .getFirst();

        assertThat(read.signedIn()).isEqualTo(Finding.SignedIn.CANNOT_SAY);
        assertThat(read.kind()).isNull();
    }

    @Test
    void aCommandFromAnAdapterIsIgnoredSinceOnlyPoreloCanSayThat() {

        assertThat(found(answering(Map.of("what", "command", "path", "/usr/bin/tool")))).isEmpty();
    }

    @Test
    void oneFindingOutOfShapeIsLeftOutAlone() {
        // Harm: one finding an adapter got wrong hides a sign-in the others report.
        final List<Finding> kept =
                found(
                        Map.of(
                                "findings",
                                List.of(
                                        Map.of("path", "/home/x"),
                                        Map.of("what", "sign-in", "path", "relative"),
                                        Map.of("what", "configuration", "path", "/home/x"),
                                        Map.of("what", "sign-in", "importable", "maybe"))));

        assertThat(kept)
                .containsExactly(
                        new Finding(Finding.What.CONFIGURATION, "/home/x", null, null, null, null),
                        new Finding(
                                Finding.What.SIGN_IN,
                                null,
                                Finding.SignedIn.CANNOT_SAY,
                                null,
                                null,
                                null));
    }

    @Test
    void aDefinitionWithAMemberOfAWrongTypeIsRefusedByThatMembersName() {
        // Harm: a member of a wrong type is passed over, and a task starts under a rule its agent
        // never declared.
        for (final String member :
                List.of(
                        "name",
                        "supportsResume",
                        "tokenEnvironment",
                        "allowedDomains",
                        "models",
                        "waiting",
                        "readyWithinSeconds",
                        "artifacts",
                        "usage")) {
            final Map<String, Object> sent = DefinitionDocuments.write(agent().definition());
            sent.put(member, new java.math.BigDecimal("4711.5"));
            assertThatThrownBy(() -> DefinitionDocuments.read(sent))
                    .as(member)
                    .isInstanceOf(AgentException.class)
                    .hasMessageContaining(member)
                    .hasMessageNotContaining("4711");
        }
        final Map<String, Object> sent = DefinitionDocuments.write(agent().definition());
        sent.remove("binary");
        assertThatThrownBy(() -> DefinitionDocuments.read(sent))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("binary is missing");
        final Map<String, Object> nested = DefinitionDocuments.write(agent().definition());
        nested.put("gitIdentity", Map.of("name", "Example", "email", true));
        assertThatThrownBy(() -> DefinitionDocuments.read(nested))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("gitIdentity.email");
    }

    @Test
    void aDefinitionSurvivesTheWire(@TempDir Path dir) throws Exception {

        try (AgentServer server = new AgentServer(agent(), dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);

            final AgentDefinition sent = agent().definition();
            final AgentDefinition received =
                    DefinitionDocuments.read(DefinitionDocuments.write(sent));

            // Every field, not just the ones a caller happens to read first: a field lost in
            // translation is behavior nobody declared.
            assertThat(received).isEqualTo(sent);
        }
    }

    @Test
    void anArtifactsDigestAndLicenseSurviveTheWire() {
        final AgentDefinition pinned =
                AgentDefinitionReader.read(
                        new StringReader(
                                """
                name: example
                binary: example-cli
                git_identity:
                  name: Example
                  email: noreply@example.com
                headless:
                  prompt_flag: "-p"
                install:
                  version: "2.1.267"
                  artifacts:
                    - url: https://downloads.example/cli/2.1.267/cli
                      sha256: "%s"
                      license: "SEE LICENSE IN README.md"
                      target: /usr/local/bin/example-cli
                """
                                        .formatted("a".repeat(64))),
                        "t.yaml");

        final AgentDefinition round = DefinitionDocuments.read(DefinitionDocuments.write(pinned));

        assertThat(round.artifacts())
                .singleElement()
                .satisfies(
                        artifact -> {
                            assertThat(artifact.license()).isEqualTo("SEE LICENSE IN README.md");
                            assertThat(artifact.sha256()).isEqualTo("a".repeat(64));
                        });
        assertThat(round).isEqualTo(pinned);
    }

    @Test
    void anArtifactWithoutALicenseSurvivesWithoutOne() {
        final AgentDefinition pinned =
                AgentDefinitionReader.read(
                        new StringReader(
                                """
                name: example
                binary: example-cli
                git_identity:
                  name: Example
                  email: noreply@example.com
                headless:
                  prompt_flag: "-p"
                install:
                  version: "1.0.0"
                  artifacts:
                    - url: https://downloads.example/cli
                      sha256: "%s"
                      target: /usr/local/bin/example-cli
                """
                                        .formatted("b".repeat(64))),
                        "t.yaml");

        assertThat(DefinitionDocuments.read(DefinitionDocuments.write(pinned)).artifacts())
                .singleElement()
                .extracting(InstallArtifact::license)
                .isNull();
    }

    @Test
    void nullFieldsSurviveAsNull() {

        final AgentDefinition minimal =
                AgentDefinitionReader.read(
                        new StringReader(
                                """
                name: example
                binary: example-cli
                git_identity:
                  name: Example
                  email: noreply@example.com
                headless:
                  prompt_flag: "-p"
                """),
                        "t.yaml");

        final AgentDefinition round = DefinitionDocuments.read(DefinitionDocuments.write(minimal));

        assertThat(round.headless().modelFlag()).isNull();
        assertThat(round.resumeFlag()).isNull();
        assertThat(round.provider()).isNull();
        assertThat(round).isEqualTo(minimal);
    }

    @Test
    void describeCarriesTheProtocolVersion(@TempDir Path dir) throws Exception {

        try (AgentServer server = new AgentServer(agent(), dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);

            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                assertThat(
                                AdapterRecords.description(
                                        new AdapterClient(http)
                                                .describe(new DescribeRequest(), LIMITS),
                                        "example"))
                        .isEqualTo(agent().describe());
            }
        }
    }

    @Test
    void buildsACommandAcrossTheWire(@TempDir Path dir) throws Exception {

        try (AgentServer server = new AgentServer(agent(), dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);

            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                assertThat(
                                new AgentClient(http)
                                        .buildCommand(
                                                new BuildCommandRequest(
                                                        "go", "big", null, null, null, null, null),
                                                LIMITS)
                                        .command())
                        .containsExactly("example-cli", "--model", "big", "-p", "go");
            }
        }
    }

    /** An adapter that answers with what it was told, as the command it would run. */
    private static Agent echoingSubagents() {
        final AgentDefinition definition =
                AgentDefinitionReader.read(new StringReader(DEFINITION), "test.yaml");
        return new TestAgent() {
            @Override
            public AgentDefinition definition() {
                return definition;
            }

            @Override
            public List<String> headlessCommand(RunRequest request) {
                return List.of(request.prompt(), "subagents=" + request.subagents());
            }

            @Override
            public ContainerSetup containerSetup() {
                return context ->
                        List.of(
                                new ContainerFile(
                                        "/subagents", String.valueOf(context.subagents()), false));
            }
        };
    }

    @Test
    void aRunThatSaysNothingOfSubagentsReachesTheAdapterAsNone(@TempDir Path dir) throws Exception {

        // The default is none, and it has to arrive as a number: an adapter told nothing would
        // leave its agent's own default in place, which is to start as many as it likes.
        try (AgentServer server = new AgentServer(echoingSubagents(), dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);

            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                assertThat(AgentRecords.request(RunRequest.of("go")).toDocument())
                        .as("the client sends none as a number")
                        .containsEntry("subagents", 0L);
                assertThat(command(http, AgentRecords.request(RunRequest.of("go"))))
                        .as("the adapter is told none")
                        .containsExactly("go", "subagents=0");
                assertThat(
                                command(
                                        http,
                                        AgentRecords.request(
                                                new RunRequest(
                                                        "go", null, null, null, false, false, 3))))
                        .as("the adapter is told the task's number")
                        .containsExactly("go", "subagents=3");
                assertThat(command(http, running(null)))
                        .as("a caller that sends nothing is read as none")
                        .containsExactly("go", "subagents=0");
            }
        }
    }

    private static List<String> command(final HttpClient http, final BuildCommandRequest request)
            throws Exception {
        return new AgentClient(http).buildCommand(request, LIMITS).command();
    }

    private static BuildCommandRequest running(final @Nullable Long subagents) {
        return new BuildCommandRequest("go", null, null, null, null, null, subagents);
    }

    @Test
    void anAttendedTasksSetupTellsTheAdapterItsSubagents(@TempDir Path dir) throws Exception {

        // An attended agent is started without a run request, so its setup is where an adapter
        // hears the number, and none when the task says nothing.
        try (AgentServer server = new AgentServer(echoingSubagents(), dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);

            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                for (final var told :
                        Map.of(
                                        new SetupContext("t", "api-key", "/workspace", "", "p"),
                                        "0",
                                        new SetupContext("t", "api-key", "/workspace", "", "p", 2),
                                        "2")
                                .entrySet()) {
                    assertThat(
                                    new AgentClient(http)
                                            .containerSetup(
                                                    AgentRecords.request(told.getKey()), LIMITS)
                                            .files())
                            .as("the adapter is told %s", told.getValue())
                            .singleElement()
                            .extracting(file -> file.content())
                            .isEqualTo(told.getValue());
                }
            }
        }
    }

    @Test
    void aNumberOfSubagentsThatIsNoWholeNumberFromNoneUpIsRefusedNotRounded(@TempDir Path dir)
            throws Exception {

        // Rounded or dropped, the adapter would bound its agent to a number nobody asked for.
        try (AgentServer server = new AgentServer(echoingSubagents(), dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);

            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                for (final long given : new long[] {-1, 100_000_000_000L}) {
                    assertThatThrownBy(() -> command(http, running(given)))
                            .as("a run asking %s is refused", given)
                            .isInstanceOfSatisfying(
                                    Failed.class, AgentProtocolTest::saysWhatSubagentsTakes);
                    assertThatThrownBy(
                                    () ->
                                            new AgentClient(http)
                                                    .containerSetup(
                                                            new ContainerSetupRequest(
                                                                    "t",
                                                                    "api-key",
                                                                    "/workspace",
                                                                    null,
                                                                    null,
                                                                    given,
                                                                    null),
                                                            LIMITS))
                            .as("a setup asking %s is refused", given)
                            .isInstanceOfSatisfying(
                                    Failed.class, AgentProtocolTest::saysWhatSubagentsTakes);
                }
                assertThat(command(http, running(4L)))
                        .as("a whole number is taken as it is")
                        .containsExactly("go", "subagents=4");
            }
        }
    }

    private static void saysWhatSubagentsTakes(final Failed failed) {
        assertThat(failed.parameters().toString())
                .contains("subagents takes a whole number from 0");
    }

    @Test
    void subagentsThatAreNoWholeNumberAreAFaultOfTheRequestAndNeverRounded() {
        for (final Object given : List.<Object>of(-0.5, 2.7, "2", true)) {
            assertThat(
                            BuildCommandRequest.read(Map.of("prompt", "go", "subagents", given))
                                    .faults())
                    .as("a run asking %s", given)
                    .extracting(Fault::place)
                    .containsExactly("subagents");
        }
    }

    @Test
    void theClientSendsEveryFieldOfARunRequest() {

        // As for the setup context: a field added to the request and never sent is an adapter that
        // is quietly told nothing.
        final RunRequest request = new RunRequest("go", "big", 5, "abc", true, true, 2);

        assertThat(AgentRecords.request(request).toDocument().keySet())
                .containsExactlyInAnyOrderElementsOf(
                        java.util.Arrays.stream(RunRequest.class.getRecordComponents())
                                .map(java.lang.reflect.RecordComponent::getName)
                                .toList());
    }

    @Test
    void aNegativeNumberOfSubagentsIsNoRequest() {
        assertThatThrownBy(() -> new RunRequest("go", null, null, null, false, false, -1))
                .as("below none is a mistake, never a bound")
                .isInstanceOf(AgentException.class);
        assertThatThrownBy(() -> new SetupContext("t", "api-key", "/workspace", "", "p", -1))
                .as("below none is a mistake in a setup too")
                .isInstanceOf(AgentException.class);
    }

    @Test
    void theClientSendsEveryFieldOfTheSetupContext() {

        // The failure this guards against is silent on both sides: a field added to the record,
        // read by the agent, never sent by the client. Comparing against the record's own
        // components means a new field breaks this test rather than a task.
        final SetupContext context =
                new SetupContext(
                        "porelo_pt_x",
                        "api-key",
                        "/workspace",
                        "http://127.0.0.1:9419/api/v1",
                        "openrouter");

        assertThat(context.parameters().keySet())
                .containsExactlyInAnyOrderElementsOf(
                        java.util.Arrays.stream(SetupContext.class.getRecordComponents())
                                .map(java.lang.reflect.RecordComponent::getName)
                                .toList());
        assertThat(context.parameters().values()).doesNotContainNull();
        assertThat(AgentRecords.request(context).toDocument().keySet())
                .as("what is sent")
                .isEqualTo(context.parameters().keySet());
    }

    @Test
    void everyPartOfTheSetupContextSurvivesTheWire(@TempDir Path dir) throws Exception {

        // A regression test with a cause: the provider name was added to the context, the agent
        // read it, and the client never sent it - so a task got registerProvider("") and failed to
        // authenticate. Nothing below the wire could see that, because both sides compiled.
        final Agent echoing =
                new TestAgent() {
                    @Override
                    public AgentDefinition definition() {
                        return AgentDefinitionReader.read(
                                new StringReader(DEFINITION), "test.yaml");
                    }

                    @Override
                    public ContainerSetup containerSetup() {
                        return context ->
                                List.of(
                                        new ContainerFile(
                                                "/echo",
                                                String.join(
                                                        "|",
                                                        context.token(),
                                                        context.credentialType(),
                                                        context.workspace(),
                                                        context.endpoint(),
                                                        context.provider(),
                                                        context.mcpServers().stream()
                                                                .map(
                                                                        each ->
                                                                                each.name()
                                                                                        + "@"
                                                                                        + each
                                                                                                .address()
                                                                                        + "#"
                                                                                        + each
                                                                                                .token())
                                                                .toList()
                                                                .toString()),
                                                false));
                    }
                };

        try (AgentServer server = new AgentServer(echoing, dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);

            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                assertThat(
                                new AgentClient(http)
                                        .containerSetup(
                                                new ContainerSetupRequest(
                                                        "porelo_pt_x",
                                                        "api-key",
                                                        "/workspace",
                                                        "http://127.0.0.1:9419/api/v1",
                                                        "openrouter",
                                                        null,
                                                        List.of(
                                                                new org.fuin.porelo.contracts
                                                                        .adapter.agent.McpServer(
                                                                        "search",
                                                                        "http://127.0.0.1:9419",
                                                                        "porelo_pt_y"))),
                                                LIMITS)
                                        .files())
                        .singleElement()
                        .extracting(file -> file.content())
                        .isEqualTo(
                                "porelo_pt_x|api-key|/workspace|"
                                        + "http://127.0.0.1:9419/api/v1|openrouter"
                                        + "|[search@http://127.0.0.1:9419#porelo_pt_y]");
            }
        }
    }

    @Test
    void extractsACredentialAcrossTheWire(@TempDir Path dir) throws Exception {

        java.nio.file.Files.writeString(dir.resolve(".env"), "EXAMPLE_KEY=\"sk-example\"\n");

        try (AgentServer server = new AgentServer(agent(), dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);

            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                final ExtractCredentialAnswer answer =
                        new AgentClient(http)
                                .extractCredential(
                                        new ExtractCredentialRequest(dir.toString(), null), LIMITS);

                assertThat(answer.found()).isTrue();
                assertThat(answer.secret()).isEqualTo("sk-example");
                assertThat(answer.type()).isEqualTo("api-key");
            }
        }
    }

    @Test
    void reportsNotLoggedInWithoutInventingACredential(@TempDir Path dir) throws Exception {

        try (AgentServer server = new AgentServer(agent(), dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);

            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                final ExtractCredentialAnswer answer =
                        new AgentClient(http)
                                .extractCredential(
                                        new ExtractCredentialRequest(
                                                dir.resolve("nowhere").toString(), null),
                                        LIMITS);

                assertThat(answer.found()).isFalse();
                assertThat(answer.secret()).isNull();
            }
        }
    }

    @Test
    void streamsFormattedLogLinesAndDropsTheOnesTheAgentSuppresses(@TempDir Path dir)
            throws Exception {

        java.nio.file.Files.writeString(dir.resolve("raw.log"), "one\nnoise here\ntwo\nthree\n");

        try (AgentServer server = new AgentServer(agent(), dir.resolve("a.sock"))) {
            Thread.ofVirtual().start(server::serve);

            final List<String> lines = new java.util.ArrayList<>();
            try (HttpClient http = AdapterHttp.client(server.socketPath(), LONG)) {
                final FormatLogAnswer last =
                        new AgentClient(http)
                                .formatLog(
                                        new FormatLogRequest(dir.resolve("raw.log").toString()),
                                        AdapterHttp.stream(),
                                        each -> {
                                            lines.add(each.value().line());
                                            return true;
                                        });
                lines.add(last.line());
            }
            assertThat(lines).containsExactly("ONE", "TWO", "THREE");
        }
    }

    @Test
    void aRunWithoutAPromptIsAFaultOfTheRequest() {
        assertThat(BuildCommandRequest.read(Map.of()).faults())
                .extracting(Fault::place)
                .containsExactly("prompt");
    }
}
