package org.fuin.porelo.agent.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;
import org.fuin.porelo.wire.varlink.Allowed;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link InstalledAgent}. */
class InstalledAgentTest {

    @TempDir Path directory;

    private static final ServiceContract LATER_AGENT =
            new ServiceContract(
                    "agent",
                    "Agent",
                    AgentProtocol.VERSION,
                    2,
                    List.of(
                            Function.mandatory("definition", "Definition"),
                            Function.mandatory("build-command", "BuildCommand"),
                            Function.optionalSince(2, "extract-credential", "ExtractCredential")));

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
    void aHigherMinorIsRefusedBeforeTheDefinitionIsAsked() throws Exception {
        final Map<String, Object> answer = agentAtMinor(3);
        final Path executable = speaking(directory, "example", answer, definition());

        assertThatThrownBy(
                        () ->
                                InstalledAgent.checkedDescription(
                                        executable, answer, List.of(LATER_AGENT)))
                .isInstanceOfSatisfying(
                        AdapterRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(AdapterRefused.Reason.TOO_NEW))
                .hasMessage(
                        "The adapter example describes Agent 7.3; this Porelo serves Agent 7.0 to"
                                + " 7.2");
        assertThatThrownBy(
                        () ->
                                new InstalledAgent(
                                        executable,
                                        directory.resolve("run"),
                                        LimitFactors.DEFAULT,
                                        List.of(LATER_AGENT)))
                .isInstanceOf(AgentException.class)
                .hasMessageContaining(
                        "The adapter example describes Agent 7.3; this Porelo serves Agent 7.0 to"
                                + " 7.2");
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

        // Its connection failed as a VarlinkException, which the list did not catch: one broken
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

    private static org.fuin.porelo.wire.varlink.VarlinkServer serving(final Path socket) {
        final org.fuin.porelo.wire.varlink.VarlinkServer server =
                new org.fuin.porelo.wire.varlink.VarlinkServer(socket, AgentProtocol.INTERFACE);
        server.method(
                "Known",
                Allowed.OWNER,
                (caller, parameters, replies) -> replies.last(java.util.Map.of("said", "yes")));
        server.method(
                "Broken",
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    throw new AgentException("it broke");
                });
        Thread.ofPlatform().daemon().start(server);
        return server;
    }

    @Test
    void aMethodTheAgentHasIsAnswered(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        final Path socket = dir.resolve("s.sock");
        try (var server = serving(socket);
                var client = new org.fuin.porelo.wire.varlink.VarlinkClient(socket)) {
            assertThat(
                            InstalledAgent.optional(
                                    client, AgentProtocol.INTERFACE + ".Known", java.util.Map.of()))
                    .isEqualTo(new InstalledAgent.Answer.Answered(java.util.Map.of("said", "yes")));
        }
    }

    @Test
    void aMethodTheAgentLacksCannotSayAndIsNotNothingFound(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        final Path socket = dir.resolve("s.sock");
        final String method = AgentProtocol.INTERFACE + ".NotThere";
        try (var server = serving(socket);
                var client = new org.fuin.porelo.wire.varlink.VarlinkClient(socket)) {
            assertThat(InstalledAgent.optional(client, method, java.util.Map.of()))
                    .isEqualTo(new InstalledAgent.Answer.CannotSay(method));
        }
    }

    @Test
    void anyOtherErrorIsAnErrorAndNotAnOldAgent(@org.junit.jupiter.api.io.TempDir Path dir)
            throws Exception {
        final Path socket = dir.resolve("s.sock");
        try (var server = serving(socket);
                var client = new org.fuin.porelo.wire.varlink.VarlinkClient(socket)) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    InstalledAgent.optional(
                                            client,
                                            AgentProtocol.INTERFACE + ".Broken",
                                            java.util.Map.of()))
                    .isInstanceOf(org.fuin.porelo.wire.varlink.VarlinkException.class);
        }
    }

    /** An agent's server answering what a test gives it; a name not given is a method it lacks. */
    private static org.fuin.porelo.wire.varlink.VarlinkServer agent(
            final Path socket,
            final java.util.Map<String, org.fuin.porelo.wire.varlink.VarlinkServer.Method>
                    methods) {
        final org.fuin.porelo.wire.varlink.VarlinkServer server =
                new org.fuin.porelo.wire.varlink.VarlinkServer(socket, AgentProtocol.INTERFACE);
        methods.forEach(
                (name, method) ->
                        server.method(name, org.fuin.porelo.wire.varlink.Allowed.OWNER, method));
        Thread.ofPlatform().daemon().start(server);
        return server;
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
        return AgentDefinitionJson.write(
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
        java.nio.file.Files.writeString(answers, org.fuin.porelo.wire.Json.write(said));
        final Path folder =
                java.nio.file.Files.createDirectories(dir.resolve("agents").resolve(name));
        java.nio.file.Files.setPosixFilePermissions(
                folder, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        final Path file = folder.resolve("adapter");
        java.nio.file.Files.writeString(
                file,
                """
                #!/usr/bin/python3
                import json, os, socket, sys
                answers = json.load(open("%s"))
                if len(sys.argv) > 1 and sys.argv[1] == "describe":
                    print(json.dumps(answers["Describe"]))
                    sys.exit(0)
                path = sys.argv[-1]
                if os.path.exists(path):
                    os.unlink(path)
                s = socket.socket(socket.AF_UNIX)
                s.bind(path)
                s.listen(4)
                print("ready now", flush=True)
                while True:
                    c, _ = s.accept()
                    buf = b""
                    while True:
                        d = c.recv(65536)
                        if not d:
                            break
                        buf += d
                        while b"\\0" in buf:
                            raw, buf = buf.split(b"\\0", 1)
                            m = json.loads(raw)["method"].rsplit(".", 1)[1]
                            with open("%s", "a") as calls:
                                calls.write(m + "\\n")
                            if m in answers:
                                c.sendall(json.dumps({"parameters": answers[m]}).encode() + b"\\0")
                            else:
                                c.sendall(json.dumps({"error": "test.Unanswered", "parameters": {"method": m}}).encode() + b"\\0")
                """
                        .formatted(answers, dir.resolve(name + ".calls")));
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
        final Path executable = speaking(dir, "example", description(version), definition());

        final Throwable refusal = startRefusal(dir, executable);

        if (offset == 0) {
            assertThat(refusal).as("the exact version starts").isNull();
        } else {
            assertThat(refusal)
                    .as("a version other than the one served is refused")
                    .isInstanceOf(AgentException.class)
                    .hasMessageContaining("Agent " + version + ".0; this Porelo serves Agent 7.0");
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(longs = {4_294_967_303L})
    void aVersionBeyondAnIntIsRefusedAndNotWrappedAroundToTheOneServed(
            final long version, @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // 2^32 + 7 read as an int by its low bits is 7, the version served: it would start.
        final Path executable = speaking(dir, "example", description(version), definition());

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
                new java.util.HashMap<>(description(AgentProtocol.VERSION));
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
        final Path executable = speaking(dir, "example", description(AgentProtocol.VERSION), other);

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
        final Path executable = speaking(dir, "example", description(7), definition());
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
        final Path executable = speaking(dir, "example", description(7), definition());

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
                        described(7, "definition", "build-command", "container-setup"),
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
                        described(7, "definition", "build-command", "extract-credential"),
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

    @Test
    void anAgentWithoutFormatShowsItsLinesAsTheyAre(@org.junit.jupiter.api.io.TempDir Path dir)
            throws Exception {
        final Path socket = dir.resolve("s.sock");
        try (var server = agent(socket, java.util.Map.of());
                var client = new org.fuin.porelo.wire.varlink.VarlinkClient(socket)) {
            assertThat(InstalledAgent.format(client, java.util.List.of("one", "two")))
                    .containsExactly("one", "two");
        }
    }

    @Test
    void anAgentWithoutEndedSaysNothingAboutItsEnd(@org.junit.jupiter.api.io.TempDir Path dir)
            throws Exception {
        final Path socket = dir.resolve("s.sock");
        try (var server = agent(socket, java.util.Map.of());
                var client = new org.fuin.porelo.wire.varlink.VarlinkClient(socket)) {
            assertThat(InstalledAgent.ended(client, "a line")).isNull();
        }
    }

    @Test
    void aFailingFormatOrEndedIsAFailureAndNotAnOldAgent(@org.junit.jupiter.api.io.TempDir Path dir)
            throws Exception {
        // Both caught every error once, so a broken agent read exactly like an old one.
        final Path socket = dir.resolve("s.sock");
        final org.fuin.porelo.wire.varlink.VarlinkServer.Method broken =
                (caller, parameters, replies) -> {
                    throw new AgentException("it broke");
                };
        try (var server = agent(socket, java.util.Map.of("Format", broken, "Ended", broken));
                var client = new org.fuin.porelo.wire.varlink.VarlinkClient(socket)) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> InstalledAgent.format(client, java.util.List.of("one")))
                    .isInstanceOf(org.fuin.porelo.wire.varlink.VarlinkException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> InstalledAgent.ended(client, "a line"))
                    .isInstanceOf(org.fuin.porelo.wire.varlink.VarlinkException.class);
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(10)
    void anAgentThatHangsInContainerSetupFailsTheStartAtTheDeadlineNamingTheMethod(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // The call waited without a limit: an agent that accepted the question and never
        // answered held the task's start for ever, and its start had no word of why.
        final Path socket = dir.resolve("s.sock");
        final java.util.concurrent.CountDownLatch released =
                new java.util.concurrent.CountDownLatch(1);
        final org.fuin.porelo.wire.varlink.VarlinkServer.Method hangs =
                (caller, parameters, replies) -> {
                    try {
                        released.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    replies.last(java.util.Map.of("files", java.util.List.of()));
                };
        try (var server = agent(socket, java.util.Map.of("ContainerSetup", hangs));
                var client = new org.fuin.porelo.wire.varlink.VarlinkClient(socket)) {
            final long started = System.nanoTime();

            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    InstalledAgent.containerSetup(
                                            client,
                                            new SetupContext(
                                                    "t", "api-key", "/workspace", "", "p", 0),
                                            java.time.Duration.ofMillis(300)))
                    .isInstanceOf(org.fuin.porelo.wire.varlink.VarlinkTimeoutException.class)
                    .hasMessageContaining(AgentProtocol.CONTAINER_SETUP);
            assertThat(java.time.Duration.ofNanos(System.nanoTime() - started))
                    .as("given up on at its deadline")
                    .isLessThan(java.time.Duration.ofSeconds(2));
        } finally {
            released.countDown();
        }
    }

    /**
     * A connection to an agent on a stretched clock: each answer comes a given time after its
     * question, so a call whose deadline is shorter ends as a call that got no answer in time, and
     * one whose deadline is longer gets the agent's answer, without a test waiting that long.
     *
     * @param socket Where the stand-in agent listens.
     * @param answersAfter When, on the stretched clock, each answer comes.
     * @return The connection.
     */
    private static org.fuin.porelo.wire.varlink.VarlinkClient answeringAfter(
            final Path socket, final java.time.Duration answersAfter) {
        return new org.fuin.porelo.wire.varlink.VarlinkClient(socket) {
            @Override
            public java.util.Map<String, Object> call(
                    final String method,
                    final java.util.Map<String, Object> parameters,
                    final java.time.Duration deadline) {
                if (deadline.compareTo(answersAfter) < 0) {
                    throw new org.fuin.porelo.wire.varlink.VarlinkTimeoutException(
                            method, deadline);
                }
                return super.call(method, parameters, deadline);
            }
        };
    }

    @Test
    void anAgentAnsweringABatchedFormatAfterThirtyOneSecondsIsWaitedFor(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // Format had the 30 s every call has: a large batch answered rightly but slowly failed,
        // and lost the connection with it.
        final Path socket = dir.resolve("s.sock");
        final org.fuin.porelo.wire.varlink.VarlinkServer.Method formats =
                (caller, parameters, replies) ->
                        replies.last(java.util.Map.of("lines", java.util.List.of("shown")));
        try (var server = agent(socket, java.util.Map.of("Format", formats));
                var client = answeringAfter(socket, java.time.Duration.ofSeconds(31))) {
            assertThat(InstalledAgent.format(client, java.util.List.of("raw")))
                    .containsExactly("shown");
        }
    }

    @Test
    void anAgentAnsweringContainerSetupAfterThirtyOneSecondsIsWaitedFor(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        // ContainerSetup had the 30 s every call has, and a start had no way to give it more.
        final Path socket = dir.resolve("s.sock");
        final org.fuin.porelo.wire.varlink.VarlinkServer.Method setsUp =
                (caller, parameters, replies) ->
                        replies.last(
                                java.util.Map.of(
                                        "files",
                                        java.util.List.of(
                                                java.util.Map.of(
                                                        "path", "/home/agent/.config",
                                                        "content", "set"))));
        try (var server = agent(socket, java.util.Map.of("ContainerSetup", setsUp));
                var client = answeringAfter(socket, java.time.Duration.ofSeconds(31))) {
            assertThat(
                            InstalledAgent.containerSetup(
                                    client,
                                    new SetupContext("t", "api-key", "/workspace", "", "p", 0)))
                    .extracting(ContainerFile::content)
                    .containsExactly("set");
        }
    }
}
