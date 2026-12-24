package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.adapter.agent.AgentClient;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.contracts.http.ClientCall;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.TraceContext;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link InstalledAgent}. */
class InstalledAgentTest {

    @TempDir Path directory;

    private static final Contract LATER_AGENT =
            new Contract(
                    "agent",
                    "Agent",
                    AgentProtocol.VERSION,
                    2,
                    List.of(
                            new Function("definition", true, 0, List.of("Definition")),
                            new Function("build-command", true, 0, List.of("BuildCommand")),
                            new Function(
                                    "extract-credential", false, 2, List.of("ExtractCredential"))));

    private static Map<String, Object> agentAtMinor(final int minor) {
        return AdapterDescription.of(
                        "example",
                        List.of(),
                        new AdapterDescription.Service(
                                "agent",
                                "Agent",
                                AgentProtocol.VERSION,
                                minor,
                                List.of("definition", "build-command"),
                                List.of("api-key")))
                .asMap();
    }

    @Test
    void anOlderMinorStartsAndItsMissingFunctionIsNeverCalled() throws Exception {
        final Path executable =
                speaking(
                        directory,
                        "example",
                        agentAtMinor(1),
                        definition(),
                        Map.of("BuildCommand", Map.of("command", List.of("echo", "marker"))));

        try (var agent =
                new InstalledAgent(
                        executable,
                        directory.resolve("run"),
                        LimitFactors.DEFAULT,
                        List.of(LATER_AGENT))) {
            assertThat(agent.name()).isEqualTo("example");
            assertThat(agent.buildCommand(RunRequest.of("show a marker")))
                    .containsExactly("echo", "marker");
            assertThat(agent.description().service("agent").orElseThrow().minor()).isEqualTo(1);
            assertThat(agent.description().serves("agent", "extract-credential")).isFalse();
            assertThatThrownBy(() -> agent.extractCredential(directory))
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            refused -> {
                                assertThat(refused.function()).isEqualTo("extract-credential");
                                assertThat(refused.getMessage())
                                        .contains("example", "extract-credential", "agent");
                            });
        }

        assertThat(Files.readAllLines(directory.resolve("example.calls")))
                .as("the fake received the handshake and BuildCommand, no ExtractCredential")
                .containsExactly("Describe", "Definition", "BuildCommand");
    }

    @Test
    void aTracedAgentGetsTheTraceOfEachCall() throws Exception {
        final String trace = "00-" + "a".repeat(32) + "-" + "b".repeat(16) + "-01";
        final List<String> ended = new java.util.concurrent.CopyOnWriteArrayList<>();
        final Path executable =
                speaking(
                        directory,
                        "example",
                        agentAtMinor(0),
                        definition(),
                        Map.of("BuildCommand", Map.of("command", List.of("echo", "marker"))));
        final ClientTracer tracer =
                operation ->
                        new ClientCall() {
                            @Override
                            public TraceContext trace() {
                                return new TraceContext(trace, null);
                            }

                            @Override
                            public void ended(final String error) {
                                ended.add(operation.call() + " " + error);
                            }
                        };

        try (var agent =
                new InstalledAgent(
                        executable, directory.resolve("run"), LimitFactors.DEFAULT, tracer)) {
            agent.buildCommand(RunRequest.of("show a marker"));
        }

        assertThat(Files.readAllLines(directory.resolve("example.traces")))
                .as("the header each call arrived with")
                .containsExactly(
                        "Describe " + trace, "Definition " + trace, "BuildCommand " + trace);
        assertThat(ended).containsExactly("Describe null", "Definition null", "BuildCommand null");
    }

    @Test
    void aHigherMinorIsRefusedBeforeTheDefinitionIsAsked() throws Exception {
        final Map<String, Object> answer = agentAtMinor(3);
        final Path executable = speaking(directory, "example", answer, definition());

        assertThatThrownBy(
                        () ->
                                AdapterDescription.parse(answer, "example")
                                        .checkedFor("agent", List.of(LATER_AGENT)))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.TOO_NEW))
                .hasMessage(
                        "The adapter example describes Agent 8.3; this Porelo serves Agent 8.0 to"
                                + " 8.2");
        assertThatThrownBy(
                        () ->
                                new InstalledAgent(
                                        executable,
                                        directory.resolve("run"),
                                        LimitFactors.DEFAULT,
                                        List.of(LATER_AGENT)))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining(
                        "The adapter example describes Agent 8.3; this Porelo serves Agent 8.0 to"
                                + " 8.2");
        assertThat(Files.readAllLines(directory.resolve("example.calls")))
                .containsExactly("Describe");
    }

    @Test
    void anAgentIsStartedWithTheFactorsItsStarterHolds() throws IOException {
        final Path agent = directory.resolve("porelo-agent-fake");
        Files.writeString(agent, "#!/bin/sh\necho \"$@\"; exit 3\n");
        Files.setPosixFilePermissions(agent, PosixFilePermissions.fromString("rwx------"));
        final Path sockets = directory.resolve("run");

        assertThatThrownBy(
                        () ->
                                new InstalledAgent(
                                        agent,
                                        sockets,
                                        org.fuin.porelo.wire.LimitFactors.parse("services=2")))
                .as("the line comes before the mode, every factor written")
                .hasMessageContaining(
                        "--limits services=2.0,machines=1.0,polling=1.0,retries=1.0 serve ");
        assertThatThrownBy(() -> new InstalledAgent(agent, sockets))
                .as("at 1.0 the line is still written whole")
                .hasMessageContaining(
                        "--limits services=1.0,machines=1.0,polling=1.0,retries=1.0 serve ");
    }

    @Test
    void twoLookupsAtOnceNeverShareASocket() {

        // Named after the daemon's pid alone, two lookups at once - a task starting while another
        // start is checked - shared one path: the second adapter found the first one's socket live
        // and exited, and the lookup listed no agent at all.
        final Path executable = Path.of("/usr/libexec/porelo/adapters/claude/adapter");
        final Path directory = Path.of("/run/user/1000/porelo");

        assertThat(InstalledAgent.socketFor(executable, directory))
                .isNotEqualTo(InstalledAgent.socketFor(executable, directory));
        assertThat(InstalledAgent.socketFor(executable, directory).getParent())
                .isEqualTo(directory);
        assertThat(InstalledAgent.socketFor(executable, directory).getFileName().toString())
                .startsWith("porelo-agent-claude-")
                .endsWith(".sock");
    }

    @Test
    void aLookupsSocketNamesTheProcessThatMadeItAndNoOtherNameDoes() {

        // A lookup that is killed leaves its socket; whoever clears it must know whose it was,
        // and must never take a task's runtime directory for one.
        final Path socket =
                InstalledAgent.socketFor(
                        Path.of("/usr/libexec/porelo/adapters/claude/adapter"),
                        Path.of("/run/user/1000/porelo"));

        assertThat(InstalledAgent.lookupOf(socket.getFileName().toString()))
                .as("the pid read back is this process's, which made the name")
                .hasValue(ProcessHandle.current().pid());
        assertThat(InstalledAgent.lookupOf("porelo-agent-pi-1951100-5.sock")).hasValue(1951100L);
        // An agent's file is always named "adapter"; its directory names it.
        assertThat(
                        InstalledAgent.lookupOf(
                                InstalledAgent.socketFor(
                                                Path.of(
                                                        "/usr/libexec/porelo/adapters/stub/adapter"),
                                                Path.of("/run/user/1000/porelo"))
                                        .getFileName()
                                        .toString()))
                .as("a described agent's lookup socket is read back too")
                .hasValue(ProcessHandle.current().pid());
        for (final String other :
                java.util.List.of(
                        "porelo-web-app-x",
                        "porelo-agent-pi-1951100-5",
                        "porelo-agent-pi.sock",
                        "porelo-agent--1-2.sock",
                        "porelo-agent-pi-x-5.sock",
                        "porelo-agent-pi-0-5.sock",
                        "porelo-agent-pi-12-05.sock",
                        "porelod.sock",
                        "mcp")) {
            assertThat(InstalledAgent.lookupOf(other))
                    .as("%s is not a lookup's socket", other)
                    .isEmpty();
        }
    }

    private static Path adapter(Path dir, String name, String script) throws java.io.IOException {
        final Path folder =
                java.nio.file.Files.createDirectories(dir.resolve("agents").resolve(name));
        java.nio.file.Files.setPosixFilePermissions(
                folder, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Path file = folder.resolve("adapter");
        java.nio.file.Files.writeString(file, "#!/bin/sh\n" + script + "\n");
        java.nio.file.Files.setPosixFilePermissions(
                file, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    @org.junit.jupiter.api.Test
    void anAdapterThatSaysHalfALineAndHangsIsGivenUpOnAtTheLimit(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {

        // The line was read whole once anything was ready: an adapter that printed a word with no
        // line end and hung held every task start for ever.
        final Path executable = adapter(dir, "half", "printf starting; sleep 600");
        final java.time.Instant started = java.time.Instant.now();

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new InstalledAgent(executable, dir.resolve("run")))
                .isInstanceOf(AgentException.class);
        assertThat(java.time.Duration.between(started, java.time.Instant.now()))
                .isLessThan(java.time.Duration.ofSeconds(InstalledAgent.READY_TIMEOUT_SECONDS + 5));
    }

    @Test
    void itsTimeLimitsFollowTheServicesAndMachinesFactors() {
        final org.fuin.porelo.wire.LimitFactors doubled =
                org.fuin.porelo.wire.LimitFactors.parse("services=2,machines=2");
        final org.fuin.porelo.wire.LimitFactors plain = org.fuin.porelo.wire.LimitFactors.DEFAULT;

        assertThat(InstalledAgent.slowDeadline(doubled))
                .isEqualTo(java.time.Duration.ofSeconds(240));
        assertThat(InstalledAgent.endGrace(doubled)).isEqualTo(java.time.Duration.ofSeconds(4));
        assertThat(InstalledAgent.readyDeadline(plain)).isEqualTo(java.time.Duration.ofSeconds(10));
        assertThat(InstalledAgent.slowDeadline(plain)).isEqualTo(java.time.Duration.ofSeconds(120));
        assertThat(InstalledAgent.endGrace(plain)).isEqualTo(java.time.Duration.ofSeconds(2));
    }

    @Test
    void aProgramBecomingReadyFollowsTheMachinesFactorAndNotTheServicesOne() {
        final org.fuin.porelo.wire.LimitFactors services =
                org.fuin.porelo.wire.LimitFactors.parse("services=2");
        final org.fuin.porelo.wire.LimitFactors machines =
                org.fuin.porelo.wire.LimitFactors.parse("machines=2");

        assertThat(InstalledAgent.readyDeadline(services))
                .isEqualTo(java.time.Duration.ofSeconds(10));
        assertThat(InstalledAgent.readyDeadline(machines))
                .isEqualTo(java.time.Duration.ofSeconds(20));
    }

    @org.junit.jupiter.api.Test
    void anAdapterThatNeverSaysItIsReadyIsGivenUpOnAtTheLimitUnderTheMachinesFactor(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        final Path executable = adapter(dir, "silent", "sleep 600");
        final java.time.Instant started = java.time.Instant.now();

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                new InstalledAgent(
                                        executable,
                                        dir.resolve("run"),
                                        org.fuin.porelo.wire.LimitFactors.parse("machines=0.1")))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("did not become ready within 1 seconds")
                // What tells a refusal that may pass from one that lasts.
                .hasCauseInstanceOf(java.util.concurrent.TimeoutException.class);
        assertThat(java.time.Duration.between(started, java.time.Instant.now()))
                .isLessThan(java.time.Duration.ofSeconds(6));
    }

    @org.junit.jupiter.api.Test
    void anAdapterThatFailsAfterSayingItIsReadyIsOneFailureAmongTheOthers(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {

        // Its connection failed as an exception, which the list did not catch: one broken
        // adapter threw the whole lookup away and left the ones started before it running.
        adapter(dir, "broken", "printf 'ready now\\n'; sleep 30");

        final InstalledAgents agents =
                new InstalledAgents(
                        new AgentDirectory(java.util.List.of(dir.resolve("agents"))),
                        dir.resolve("run"));

        assertThat(agents.failures()).containsKey("broken");
        assertThat(
                        java.nio.file.Files.list(
                                java.nio.file.Files.createDirectories(dir.resolve("run"))))
                .as("no socket left")
                .isEmpty();
        agents.close();
    }

    @Test
    void aDescriptionThatDidNotComeSaysWhetherTheAgentStillRunsAndWhatItLastSaid() {

        // "did not describe itself within 10 seconds" was all there was, three times, and never
        // reproduced: whether the agent was alive, and what it had written after it said it was
        // ready, is what tells the cause apart.
        assertThat(InstalledAgent.diagnosis(true, "serving on /run/x.sock\nslow\n"))
                .contains("still running")
                .contains("slow");
        assertThat(InstalledAgent.diagnosis(false, "")).contains("had exited").contains("nothing");
    }

    @Test
    void aCallTheAgentHasIsAnswered() {
        assertThat(InstalledAgent.ifThere(() -> "yes")).contains("yes");
    }

    @Test
    void aCallTheAgentLacksCannotSayAndIsNotNothingFound() {
        assertThat(
                        InstalledAgent.ifThere(
                                () -> {
                                    throw new AgentCallFailed("MethodNotFound", "no such call");
                                }))
                .isEmpty();
    }

    @Test
    void anyOtherErrorIsAnErrorAndNotAnOldAgent() {
        for (final AgentCallFailed broken :
                List.of(
                        new AgentCallFailed("Failed", "it broke"),
                        new AgentCallFailed("no whole answer"))) {
            assertThatThrownBy(
                            () ->
                                    InstalledAgent.ifThere(
                                            () -> {
                                                throw broken;
                                            }))
                    .isSameAs(broken);
        }
    }

    private static java.util.Map<String, Object> description(Object version) {
        return described(version, "definition", "build-command");
    }

    private static java.util.Map<String, Object> described(
            final Object version, final String... functions) {
        return java.util.Map.of(
                "adapter",
                "example",
                "services",
                java.util.List.of(
                        java.util.Map.of(
                                "name",
                                "agent",
                                "contract",
                                "Agent",
                                "version",
                                version,
                                "functions",
                                java.util.List.of(functions),
                                "credentialKinds",
                                java.util.List.of("api-key"))));
    }

    private static java.util.Map<String, Object> definition() {
        return DefinitionDocuments.write(
                AgentDefinitionReader.read(
                        new java.io.StringReader(
                                """
                                name: example
                                binary: example-cli
                                git_identity:
                                  name: Example
                                  email: noreply@example.com
                                headless:
                                  prompt_flag: "-p"
                                """),
                        "test"));
    }

    /**
     * Writes an agent program that answers {@code Describe} and {@code Definition} with the given
     * text, so a start goes the way production does: through the constructor.
     */
    private static Path speaking(
            final Path dir, final String name, final Object describe, final Object definition)
            throws java.io.IOException {
        return speaking(dir, name, describe, definition, java.util.Map.of());
    }

    private static Path speaking(
            final Path dir,
            final String name,
            final Object describe,
            final Object definition,
            final java.util.Map<String, Object> more)
            throws java.io.IOException {
        final java.util.Map<String, Object> said = new java.util.HashMap<>(more);
        said.put("Describe", describe);
        said.put("Definition", java.util.Map.of("definition", definition));
        final Path answers = dir.resolve(name + ".json");
        java.nio.file.Files.writeString(answers, org.fuin.porelo.contracts.base.Json.write(said));
        final Path folder =
                java.nio.file.Files.createDirectories(dir.resolve("agents").resolve(name));
        java.nio.file.Files.setPosixFilePermissions(
                folder, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Path file = folder.resolve("adapter");
        java.nio.file.Files.writeString(
                file,
                """
                #!/usr/bin/python3
                import http.server, json, os, socketserver, sys, time
                answers = json.load(open("%s"))
                if len(sys.argv) > 1 and sys.argv[1] == "describe":
                    print(json.dumps(answers["Describe"]))
                    sys.exit(0)
                path = sys.argv[-1]
                if os.path.exists(path):
                    os.unlink(path)
                class Calls(http.server.BaseHTTPRequestHandler):
                    protocol_version = "HTTP/1.1"
                    def log_message(self, *said):
                        pass
                    def do_POST(self):
                        self.rfile.read(int(self.headers.get("Content-Length", "0")))
                        m = self.path.rsplit("/", 1)[1]
                        with open("%s", "a") as calls:
                            calls.write(m + "\\n")
                        with open("%s", "a") as traces:
                            traces.write(m + " " + str(self.headers.get("traceparent")) + "\\n")
                        status, answer = 200, answers.get(m)
                        if answer is None:
                            status, answer = 404, {"error": "MethodNotFound", "parameters": {"method": m}}
                        elif "failed" in answer:
                            status, answer = 500, {"error": "Failed", "parameters": {"message": answer["failed"]}}
                        elif "after" in answer:
                            time.sleep(answer["after"])
                            answer = answer["answer"]
                        body = json.dumps(answer).encode()
                        self.send_response(status)
                        self.send_header("Content-Type", "application/json")
                        self.send_header("Content-Length", str(len(body)))
                        self.end_headers()
                        self.wfile.write(body)
                class Server(socketserver.ThreadingMixIn, socketserver.UnixStreamServer):
                    daemon_threads = True
                    def handle_error(self, request, client):
                        pass
                server = Server(path, Calls)
                os.chmod(path, 0o600)
                print("ready now", flush=True)
                server.serve_forever()
                """
                        .formatted(
                                answers,
                                dir.resolve(name + ".calls"),
                                dir.resolve(name + ".traces")));
        java.nio.file.Files.setPosixFilePermissions(
                file, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return file;
    }

    private static Throwable startRefusal(final Path dir, final Path executable) throws Exception {
        return org.assertj.core.api.Assertions.catchThrowable(
                () -> new InstalledAgent(executable, dir.resolve("run")).close());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {-1, 0, 1})
    void theStartAcceptsOnlyTheExactServiceVersion(
            final int offset, @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        final int version = AgentProtocol.VERSION + offset;
        final Path executable = speaking(dir, "example", description(version + ".0"), definition());

        final Throwable refusal = startRefusal(dir, executable);

        if (offset == 0) {
            assertThat(refusal).as("the exact version starts").isNull();
        } else {
            assertThat(refusal)
                    .as("a version other than the one served is refused")
                    .isInstanceOf(AgentException.class)
                    .hasMessageContaining("Agent " + version + ".0; this Porelo serves Agent 8.0");
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(longs = {4_294_967_304L})
    void aVersionBeyondAnIntIsRefusedAndNotWrappedAroundToTheOneServed(
            final long version, @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // 2^32 + 8 read as an int by its low bits is 8, the version served: it would start.
        final Path executable = speaking(dir, "example", description(version + ".0"), definition());

        assertThat(startRefusal(dir, executable))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("version");
    }

    @Test
    void aFractionalVersionIsRefused(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        final Path executable = speaking(dir, "example", description(7.5), definition());

        assertThat(startRefusal(dir, executable))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("version");
    }

    @Test
    void anAgentNamingNoVersionIsNotToldToUpgrade(@org.junit.jupiter.api.io.TempDir Path dir)
            throws Exception {
        // A broken agent read as an old one sends the person to a package that does not help.
        final Path executable = speaking(dir, "example", description("3"), definition());

        assertThat(startRefusal(dir, executable))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("version")
                .hasMessageNotContaining("Upgrade");
    }

    @Test
    void whatAnAgentCallsItselfIsBoundedAndPrintableInTheRefusalOfItsStart(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // Harm: a program's own words steer the terminal or fill a log through the refusal.
        final java.util.Map<String, Object> hostile =
                new java.util.HashMap<>(description(AgentProtocol.VERSION + ".0"));
        hostile.put("adapter", "\u001b]0;pwned\u0007" + "x".repeat(3000));
        final Path executable = speaking(dir, "example", hostile, definition());

        final Throwable refusal = startRefusal(dir, executable);

        assertThat(refusal).isInstanceOf(AgentException.class);
        assertThat(refusal.getMessage())
                .doesNotContain("\u001b")
                .doesNotContain("\u0007")
                .hasSizeLessThan(executable.toString().length() + 700);
    }

    @Test
    void aDefinitionNamingAnotherAgentThanTheDescribeIsRefusedWithBoundedText(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        final java.util.Map<String, Object> other = new java.util.HashMap<>(definition());
        other.put("name", "\u001b[31m" + "y".repeat(3000));
        final Path executable =
                speaking(dir, "example", description(AgentProtocol.VERSION + ".0"), other);

        final Throwable refusal = startRefusal(dir, executable);

        assertThat(refusal).isInstanceOf(AgentException.class);
        assertThat(refusal.getMessage())
                .doesNotContain("\u001b")
                .hasSizeLessThan(executable.toString().length() * 2 + 1200);
    }

    @Test
    void anAgentThatDoesNotServeFormatLogGivesItsLinesAsTheyAre(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // Harm: FunctionNotSupported reached the task log, the follower and the launch for an
        // agent that never formatted anything.
        final Path executable = speaking(dir, "example", description("8.0"), definition());
        final Path log = dir.resolve("raw.log");
        java.nio.file.Files.writeString(log, "one\ntwo\n");
        final java.util.List<String> shown = new java.util.ArrayList<>();

        try (var agent = new InstalledAgent(executable, dir.resolve("run"))) {
            assertThat(agent.format(java.util.List.of("one", "two"))).containsExactly("one", "two");
            agent.formatLog(log, shown::add);
        }

        assertThat(shown).containsExactly("one", "two");
    }

    @Test
    void anAgentThatDoesNotServeContainerSetupGetsNoFilesAndStarts(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        final Path executable = speaking(dir, "example", description("8.0"), definition());

        try (var agent = new InstalledAgent(executable, dir.resolve("run"))) {
            assertThat(agent.containerSetup(new SetupContext("t", "api-key", "/w", "", "p", 0)))
                    .isEmpty();
        }
    }

    @Test
    void aCredentialOfAKindTheAgentDoesNotNameIsRefusedByNameBeforeAnyCall(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // Harm: a secret of a kind the agent never said it takes was handed to it.
        final Path executable =
                speaking(
                        dir,
                        "example",
                        described("8.0", "definition", "build-command", "container-setup"),
                        definition());

        try (var agent = new InstalledAgent(executable, dir.resolve("run"))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    agent.containerSetup(
                                            new SetupContext("t", "oauth", "/w", "", "p", 0)))
                    .isInstanceOf(org.fuin.porelo.wire.adapter.AdapterRefused.class)
                    .hasMessageContaining("oauth");
        }
    }

    @Test
    void aCredentialItReadsOfAKindTheAgentDoesNotNameIsRefused(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        final Path executable =
                speaking(
                        dir,
                        "example",
                        described("8.0", "definition", "build-command", "extract-credential"),
                        definition(),
                        java.util.Map.of(
                                "ExtractCredential",
                                java.util.Map.of("found", true, "type", "oauth", "secret", "s")));

        try (var agent = new InstalledAgent(executable, dir.resolve("run"))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> agent.extractCredential(dir))
                    .isInstanceOf(org.fuin.porelo.wire.adapter.AdapterRefused.class)
                    .hasMessageContaining("oauth");
        }
    }

    private static java.util.Map<String, Object> answering(
            final double afterSeconds, final java.util.Map<String, Object> answer) {
        return java.util.Map.of("after", afterSeconds, "answer", answer);
    }

    private static java.util.Map<String, Object> failing(final String message) {
        return java.util.Map.of("failed", message);
    }

    @Test
    void anAgentWithoutACallItsDescribeNamesCannotSay(@org.junit.jupiter.api.io.TempDir Path dir)
            throws Exception {
        final Path executable =
                speaking(
                        dir,
                        "example",
                        described(
                                "8.0",
                                "definition",
                                "build-command",
                                "format-log",
                                "ended",
                                "find",
                                "tool-events"),
                        definition());

        try (var agent = new InstalledAgent(executable, dir.resolve("run"))) {
            assertThat(agent.format(List.of("one", "two"))).containsExactly("one", "two");
            assertThat(agent.ended("a line")).isNull();
            assertThat(agent.toolEvents(List.of("run 1 ls")))
                    .as("cannot say, never 'no tool ran'")
                    .isEmpty();
            assertThat(agent.find(dir)).containsExactly(Finding.cannotSay());
        }
    }

    @Test
    void aFailingFormatOrEndedIsAFailureAndNotAnOldAgent(@org.junit.jupiter.api.io.TempDir Path dir)
            throws Exception {
        // Both caught every error once, so a broken agent read exactly like an old one.
        final Path executable =
                speaking(
                        dir,
                        "example",
                        described("8.0", "definition", "build-command", "format-log", "ended"),
                        definition(),
                        Map.of("Format", failing("it broke"), "Ended", failing("it broke")));

        try (var agent = new InstalledAgent(executable, dir.resolve("run"))) {
            assertThatThrownBy(() -> agent.format(List.of("one")))
                    .isInstanceOfSatisfying(
                            AgentCallFailed.class,
                            failed -> assertThat(failed.errorName()).isEqualTo("Failed"))
                    .hasMessage("it broke");
            assertThatThrownBy(() -> agent.ended("a line"))
                    .isInstanceOf(AgentCallFailed.class)
                    .hasMessage("it broke");
        }
    }

    /** Asks an agent of its own, started under the factors. */
    private static <T> java.util.concurrent.CompletableFuture<T> asking(
            final Path executable,
            final Path sockets,
            final LimitFactors limits,
            final java.util.function.Function<InstalledAgent, T> question) {
        return java.util.concurrent.CompletableFuture.supplyAsync(
                () -> {
                    try (var agent = new InstalledAgent(executable, sockets, limits)) {
                        return question.apply(agent);
                    }
                },
                task -> Thread.ofVirtual().start(task));
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    void whatMayTakeLongIsWaitedForPastTheLimitOfAnOrdinaryCall(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // Harm: a large batch, or a setup, answered rightly but slowly fails the task. The factor
        // makes an ordinary call's 30 s 3 s, and the 120 s of these two 12 s.
        final Map<String, Object> files =
                Map.of(
                        "files",
                        List.of(
                                Map.of(
                                        "path", "/home/agent/.config",
                                        "content", "set",
                                        "ownerOnly", false)));
        final Path executable =
                speaking(
                        dir,
                        "example",
                        described(
                                "8.0",
                                "definition",
                                "build-command",
                                "format-log",
                                "ended",
                                "container-setup"),
                        definition(),
                        Map.of(
                                "Format", answering(3.5, Map.of("lines", List.of("shown"))),
                                "ContainerSetup", answering(3.5, files),
                                "Ended", answering(3.5, Map.of())));
        final Path run = dir.resolve("run");
        final LimitFactors fast = LimitFactors.parse("services=0.1");

        final var formatted = asking(executable, run, fast, agent -> agent.format(List.of("raw")));
        final var setUp =
                asking(
                        executable,
                        run,
                        fast,
                        agent ->
                                agent.containerSetup(
                                        new SetupContext("t", "api-key", "/w", "", "p", 0)));
        final var ended = asking(executable, run, fast, agent -> agent.ended("a line"));

        assertThat(formatted.get()).containsExactly("shown");
        assertThat(setUp.get()).extracting(ContainerFile::content).containsExactly("set");
        assertThatThrownBy(ended::get)
                .cause()
                .isInstanceOf(AgentCallFailed.class)
                .hasMessageContaining("Ended")
                .hasCauseInstanceOf(java.util.concurrent.TimeoutException.class);
    }

    @Test
    @org.junit.jupiter.api.Timeout(10)
    void anAgentThatHangsInContainerSetupIsGivenUpOnAtTheDeadlineNamingTheCall(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // Harm: an agent that accepts the question and never answers holds the task's start for
        // ever, with no word of why.
        final java.util.concurrent.CountDownLatch released =
                new java.util.concurrent.CountDownLatch(1);
        final Agent hangs =
                new TestAgent() {
                    @Override
                    public AgentDefinition definition() {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public ContainerSetup containerSetup() {
                        return context -> {
                            try {
                                released.await();
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            return List.of();
                        };
                    }
                };
        final java.time.Duration deadline = java.time.Duration.ofMillis(300);
        try (var server = new AgentServer(hangs, dir.resolve("s.sock"));
                var http = AdapterHttp.client(server.socketPath(), deadline)) {
            Thread.ofPlatform().daemon().start(server::serve);
            final long started = System.nanoTime();

            assertThatThrownBy(
                            () ->
                                    AgentCalls.asked(
                                            Path.of("agent"),
                                            "ContainerSetup",
                                            deadline,
                                            () ->
                                                    new AgentClient(http)
                                                            .containerSetup(
                                                                    AgentRecords.request(
                                                                            new SetupContext(
                                                                                    "t", "api-key",
                                                                                    "/w", "", "p",
                                                                                    0)),
                                                                    AdapterHttp.within(deadline))))
                    .isInstanceOf(AgentCallFailed.class)
                    .hasMessageContaining("ContainerSetup")
                    .hasCauseInstanceOf(java.util.concurrent.TimeoutException.class);
            assertThat(java.time.Duration.ofNanos(System.nanoTime() - started))
                    .as("given up on at its deadline")
                    .isLessThan(java.time.Duration.ofSeconds(2));
        } finally {
            released.countDown();
        }
    }

    @Test
    void aDefinitionWithAMemberOfAWrongTypeStopsTheStartByThatMembersName(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // Harm: the start says only that the answer is out of shape, and nobody finds the member.
        final Map<String, Object> wrong = definition();
        wrong.put("allowedDomains", 4711);
        final Path executable = speaking(dir, "example", description("8.0"), wrong);

        assertThat(startRefusal(dir, executable))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("description: allowedDomains has a value of a wrong type")
                .hasMessageNotContaining("4711");
    }

    @Test
    void anAgentOfTheOlderFormIsRefusedByItsContractAndBothVersions(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        final Path executable = speaking(dir, "example", description(7), definition());

        assertThat(startRefusal(dir, executable))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining("Agent 7.0 in the older form")
                .hasMessageContaining("this Porelo serves Agent 8.0");
        assertThat(Files.readAllLines(dir.resolve("example.calls")))
                .as("before its first call")
                .containsExactly("Describe");
    }

    // Harm: an agent's program takes the machine's memory, or one that met its bound fails mutely.
    @Test
    void anAgentRunsUnderABoundOfMemoryAndIsNamedWithItWhenItMeetsIt() throws Exception {
        final Path held =
                adapter(directory, "held", "grep 'Max data size' /proc/self/limits; exit 1");
        final Path met =
                adapter(directory, "met", "echo 'java.lang.OutOfMemoryError: heap'; exit 1");

        assertThatThrownBy(() -> new InstalledAgent(held, directory.resolve("run")))
                .hasMessageContaining("1073741824");
        assertThatThrownBy(() -> new InstalledAgent(met, directory.resolve("run")))
                .hasMessageContaining(met + " reached its memory bound of 1 GiB");
    }
}
