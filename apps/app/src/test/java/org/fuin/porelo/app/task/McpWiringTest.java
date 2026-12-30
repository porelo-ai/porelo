package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.app.PlantedLog;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.TaskGuideText;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.taskstate.TaskLifecycle;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.RecordedHere;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for the one {@code porelo-mcp} a task the project allows an endpoint gets: whether it gets
 * one, what it is told, how it is handed its token, and what its exit says.
 *
 * <p>Against a stand-in {@code porelo-mcp}, a shell script that writes down what it was given and
 * then behaves as each test asks.
 */
class McpWiringTest {

    private static final String TASK = "porelo-p-task";

    private static final String PROJECT = "p";

    /** Ready, then running until stopped, which ends it with 0 as porelo-mcp's SIGTERM does. */
    private static final String RUNS = "trap 'exit 0' TERM; echo ready; sleep 30 & wait $!";

    @TempDir Path dir;

    private final List<String> opened = new ArrayList<>();

    private final List<String> closed = new ArrayList<>();

    private McpDaemonSockets.Opener before = McpDaemonSockets.NONE;

    private String binaryBefore;

    private Path daemonSocket;

    @BeforeEach
    void install() {
        daemonSocket = dir.resolve("run/porelo/mcp/" + TASK + ".daemon.sock");
        before = McpDaemonSockets.install(opening(Optional.of(daemonSocket)));
        binaryBefore = System.getProperty(McpWiring.BINARY_PROPERTY);
    }

    @AfterEach
    void restore() {
        McpDaemonSockets.install(before);
        if (binaryBefore == null) {
            System.clearProperty(McpWiring.BINARY_PROPERTY);
        } else {
            System.setProperty(McpWiring.BINARY_PROPERTY, binaryBefore);
        }
        // Whatever a test left running, by the pid file it was recorded in, never by name.
        TaskLifecycle.stopHelpers(context().paths().tasks().containerState(TASK));
    }

    @Test
    void aProjectThatAllowsNoEndpointGetsNoProcessAndNothingChanges() throws Exception {
        McpDaemonSockets.install(opening(Optional.empty()));
        stand(RUNS);
        final PoreloContext context = context();

        assertThat(
                        McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork()))
                .isEmpty();

        assertThat(opened).containsExactly(TASK + "@" + PROJECT);
        assertThat(context.paths().xdg().runtime().resolve("mcp")).doesNotExist();
        assertThat(McpWiring.statusLine(context, TASK)).isNull();
    }

    @Test
    void aStartOutsidePorelodWhoseProjectAllowsAnEndpointIsRefusedNotRunWithout() throws Exception {
        // Only porelod can open a task's daemon socket. A start in a command's own process that
        // went on without the endpoint its project allows would look like a project allowing none.
        McpDaemonSockets.install(McpDaemonSockets.NONE);
        final PoreloContext context = context();
        final Path file = context.paths().projects().defaultProjectFile(PROJECT);
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                """
                project:
                  name: p
                  security_class: guarded
                repositories:
                  r:
                    central: /nowhere/r
                image:
                  from: ubuntu:24.04
                mcp:
                  methods: ["List"]
                  agents:
                    alpha:
                """);

        assertThatThrownBy(
                        () ->
                                McpWiring.open(
                                        context,
                                        TASK,
                                        PROJECT,
                                        org.fuin.porelo.gate.review.TaskParts.ownWork()))
                .isInstanceOf(McpWiring.Refused.class)
                .hasMessageContaining("porelod");
    }

    @Test
    void aStartOutsidePorelodWhoseProjectAllowsNoneGoesOnWithout() throws Exception {
        McpDaemonSockets.install(McpDaemonSockets.NONE);
        final PoreloContext context = context();
        final Path file = context.paths().projects().defaultProjectFile(PROJECT);
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                """
                project:
                  name: p
                  security_class: guarded
                repositories:
                  r:
                    central: /nowhere/r
                image:
                  from: ubuntu:24.04
                """);

        assertThat(
                        McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork()))
                .isEmpty();
    }

    @Test
    void theGuideIsToldTheMethodsTheFileHasTheEndpointCarryAndTheIdeasBound() throws Exception {
        final PoreloContext context = context();
        // As its start records it: a task that may report.
        final Path state = Files.createDirectories(context.paths().tasks().containerState(TASK));
        RunPlace.recordParts(
                state,
                new org.fuin.porelo.gate.review.TaskParts(
                        org.fuin.porelo.gate.review.TaskParts.Workspace.NONE,
                        List.of(),
                        true,
                        java.util.Set.of(org.fuin.porelo.gate.review.Right.REPORT),
                        false));
        final Path file = context.paths().projects().defaultProjectFile(PROJECT);
        Files.createDirectories(file.getParent());
        final String head =
                """
                project:
                  name: p
                  security_class: guarded
                repositories:
                  r:
                    central: /nowhere/r
                image:
                  from: ubuntu:24.04
                """;
        Files.writeString(
                file,
                head
                        + """
                        limits:
                          reports: 1
                        mcp:
                          methods: ["List", "Report"]
                          agents:
                            alpha:
                        """);

        assertThat(McpWiring.told(context, TASK, PROJECT))
                .isEqualTo(new TaskGuideText.Endpoint(TASK, List.of("List", "Report"), 1));

        RunPlace.recordParts(
                state, org.fuin.porelo.gate.review.TaskParts.withoutGate(false, false));
        assertThat(McpWiring.told(context, TASK, PROJECT))
                .as("a task whose rights lack report is told only what its endpoint carries")
                .isEqualTo(new TaskGuideText.Endpoint(TASK, List.of("List"), 1));

        Files.writeString(state.resolve("run-place"), "{\"parts\": 7}");
        assertThat(McpWiring.told(context, TASK, PROJECT))
                .as("a record that does not read holds no right")
                .isEqualTo(new TaskGuideText.Endpoint(TASK, List.of("List"), 1));

        Files.writeString(file, head);

        assertThat(McpWiring.told(context, TASK, PROJECT))
                .as("a project that gives its tasks no endpoint")
                .isNull();
    }

    @Test
    void theCommandNamesTheTaskItsSocketTheDaemonSocketAndTheLimitsAndNoToken() throws Exception {
        stand(RUNS);
        final PoreloContext context =
                context()
                        .withAccount(
                                AccountConfig.read(
                                        new java.io.StringReader("limits:\n  services: 2\n"), "t"));
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        McpWiring.start(context, endpoint);

        final List<String> arguments = Files.readAllLines(dir.resolve("args"));
        assertThat(arguments)
                .containsExactly(
                        "serve",
                        "--task",
                        TASK,
                        "--socket",
                        context.paths().xdg().runtime().resolve("mcp/" + TASK + ".sock").toString(),
                        "--daemon-socket",
                        daemonSocket.toString(),
                        "--limits",
                        "services=2.0,machines=1.0,polling=1.0,retries=1.0");
        assertThat(String.join(" ", arguments)).doesNotContain(endpoint.token());
        assertThat(Files.readString(dir.resolve("env"))).doesNotContain(endpoint.token());
        assertThat(endpoint.toString()).doesNotContain(endpoint.token());
        assertThat(context.paths().xdg().runtime().resolve("mcp"))
                .satisfies(
                        made ->
                                assertThat(
                                                PosixFilePermissions.toString(
                                                        Files.getPosixFilePermissions(made)))
                                        .isEqualTo("rwx------"));
    }

    @Test
    void aNewAndAResumedTasksEndpointIsToldItsNameAndTheTraceOfItsStart() throws Exception {
        stand(RUNS);
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        try (RecordedHere recorded = new RecordedHere()) {
            try (Span span = recorded.span()) {
                McpWiring.start(context, endpoint);

                assertThat(Files.readAllLines(dir.resolve("env")))
                        .as("a new task's")
                        .contains("OTEL_SERVICE_NAME=porelo-mcp", "TRACEPARENT=" + span.trace());
            }
            McpWiring.stop(context, TASK);
            try (Span span = recorded.span()) {
                assertThat(
                                McpWiring.resume(
                                        context,
                                        TASK,
                                        PROJECT,
                                        () -> Optional.of(endpoint.token())))
                        .as("it runs again")
                        .isNull();

                assertThat(Files.readAllLines(dir.resolve("env")))
                        .as("a resumed task's")
                        .contains("OTEL_SERVICE_NAME=porelo-mcp", "TRACEPARENT=" + span.trace());
            }
        }
    }

    // Harm: named by its container's short names, porelo-mcp throws every signature of it away.
    @Test
    void aTaskIsNamedByItsFullNamesAtItsStartAndItsResumeWhateverItsContainerIsCalled()
            throws Exception {
        stand(RUNS);
        final PoreloContext context = context();
        final String named =
                org.fuin.porelo.core.project.ContainerName.encoded(
                        "a-long-project", "a-long-task", "ap", "at", 1000);
        assertThat(named).as("the short names alone").doesNotContain("long");
        TaskIdentityFixture.running(
                context.paths(), named, "a-long-project", "a-long-task", "1".repeat(64));
        for (final Path record :
                List.of(
                        context.paths().tasks().containerState(named),
                        context.paths().tasks().taskRecord(named))) {
            final Path sidecar = record.resolve("sidecar.json");
            Files.writeString(
                    sidecar,
                    Files.readString(sidecar)
                            .replaceFirst("\\{", "{\"projectShort\":\"ap\",\"taskShort\":\"at\","));
        }
        try {
            final McpWiring.Endpoint endpoint =
                    McpWiring.open(
                                    context,
                                    named,
                                    "a-long-project",
                                    org.fuin.porelo.gate.review.TaskParts.ownWork())
                            .orElseThrow();

            McpWiring.start(context, endpoint);

            assertThat(Files.readAllLines(dir.resolve("env")))
                    .contains("PORELO_TASK_PRINCIPAL=task:a-long-project:a-long-task");
            assertThat(Files.readAllLines(dir.resolve("args")))
                    .as("one that does not know it is started as before")
                    .noneMatch(argument -> argument.contains("a-long-task"));

            McpWiring.stop(context, named);
            Files.delete(dir.resolve("env"));
            assertThat(
                            McpWiring.resume(
                                    context,
                                    named,
                                    "a-long-project",
                                    () -> Optional.of(endpoint.token())))
                    .isNull();
            assertThat(Files.readAllLines(dir.resolve("env")))
                    .contains("PORELO_TASK_PRINCIPAL=task:a-long-project:a-long-task");
        } finally {
            TaskLifecycle.stopHelpers(context.paths().tasks().containerState(named));
        }
    }

    @Test
    void aTaskWhoseRecordsDoNotReadIsNamedByNoPrincipal() throws Exception {
        stand(RUNS);
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        McpWiring.start(context, endpoint);

        assertThat(Files.readString(dir.resolve("env"))).doesNotContain("PORELO_TASK_PRINCIPAL");
    }

    @Test
    void theTokenIsOneLineOfSixtyFourHexCharactersOnStandardInput() throws Exception {
        stand(RUNS);
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        McpWiring.start(context, endpoint);

        assertThat(endpoint.token()).matches("[0-9a-f]{64}");
        assertThat(Files.readString(dir.resolve("token"))).isEqualTo(endpoint.token() + "\n");
        assertThat(
                        McpWiring.open(
                                        context,
                                        "porelo-p-other",
                                        PROJECT,
                                        org.fuin.porelo.gate.review.TaskParts.ownWork())
                                .orElseThrow()
                                .token())
                .as("a token of its own for every start")
                .isNotEqualTo(endpoint.token());
    }

    @Test
    void twoTasksEachHaveTheirOwnRouteKeyAndDaemonSocketAndAResumeKeepsThem() throws Exception {
        stand(RUNS);
        final PoreloContext context = context();
        final String other = "porelo-p-other";
        Files.createDirectories(context.paths().tasks().containerState(other));
        final Path runtime = context.paths().xdg().runtime();
        // The daemon's socket of each task its own, as porelod opens one per task.
        McpDaemonSockets.install(
                new McpDaemonSockets.Opener() {
                    @Override
                    public Optional<Path> open(String task, String project) {
                        opened.add(task + "@" + project);
                        return Optional.of(runtime.resolve("porelo/mcp/" + task + ".daemon.sock"));
                    }

                    @Override
                    public void close(String task) {
                        closed.add(task);
                    }
                });
        final java.util.Map<String, McpWiring.Endpoint> endpoints = new java.util.LinkedHashMap<>();
        for (final String task : List.of(TASK, other)) {
            endpoints.put(
                    task,
                    McpWiring.open(
                                    context,
                                    task,
                                    PROJECT,
                                    org.fuin.porelo.gate.review.TaskParts.ownWork())
                            .orElseThrow());
        }

        try {
            for (final String task : List.of(TASK, other)) {
                final McpWiring.Endpoint endpoint = endpoints.get(task);
                final Path route = runtime.resolve("mcp/" + task + ".sock");
                final Path relay = runtime.resolve("porelo/mcp/" + task + ".daemon.sock");
                assertThat(endpoint.socket()).as(task + ": its route's socket").isEqualTo(route);
                assertThat(McpWiring.destination(endpoint.socket()).upstream())
                        .as(task + ": the gateway reaches its own route")
                        .isEqualTo("unix:" + route);
                assertThat(org.fuin.porelo.app.model.TaskSecrets.mcpKeyEntry(task))
                        .as(task + ": its key is kept under its own name")
                        .contains(task);
                assertThat(endpoint.daemonSocket())
                        .as(task + ": its porelo-mcp is bound to its own daemon socket")
                        .isEqualTo(relay);
                McpWiring.start(context, endpoint);
                assertThat(Files.readAllLines(dir.resolve("args")))
                        .as(task + ": what its porelo-mcp is told")
                        .containsSubsequence("--task", task, "--socket", route.toString())
                        .containsSubsequence("--daemon-socket", relay.toString());
                assertThat(Files.readString(dir.resolve("token")))
                        .as(task + ": its own token")
                        .isEqualTo(endpoint.token() + "\n");
            }
            assertThat(org.fuin.porelo.app.model.TaskSecrets.mcpKeyEntry(TASK))
                    .isNotEqualTo(org.fuin.porelo.app.model.TaskSecrets.mcpKeyEntry(other));
            assertThat(endpoints.get(TASK).token()).isNotEqualTo(endpoints.get(other).token());

            // Brought back after the other started: the same route, key and daemon socket again.
            McpWiring.stop(context, TASK);
            assertThat(
                            McpWiring.resume(
                                    context,
                                    TASK,
                                    PROJECT,
                                    () -> Optional.of(endpoints.get(TASK).token())))
                    .as("it runs again")
                    .isNull();

            assertThat(Files.readAllLines(dir.resolve("args")))
                    .as("a resume tells the task's own route and daemon socket again")
                    .containsSubsequence(
                            "--task", TASK, "--socket", endpoints.get(TASK).socket().toString())
                    .containsSubsequence(
                            "--daemon-socket", endpoints.get(TASK).daemonSocket().toString());
            assertThat(Files.readString(dir.resolve("token")))
                    .as("with the key kept for it, never the other's")
                    .isEqualTo(endpoints.get(TASK).token() + "\n");
            assertThat(opened)
                    .as("each task's daemon socket opened for it alone, the resume's again")
                    .containsExactly(
                            TASK + "@" + PROJECT, other + "@" + PROJECT, TASK + "@" + PROJECT);
        } finally {
            TaskLifecycle.stopHelpers(context.paths().tasks().containerState(other));
        }
    }

    @Test
    void theStartWaitsForReadyBeforeTheTaskCountsAsStartedWithIt() throws Exception {
        // Ready only after a second: a start that did not wait returns before the line is there.
        stand("sleep 1; " + RUNS);
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        McpWiring.start(context, endpoint);

        final Path state = context.paths().tasks().containerState(TASK);
        assertThat(Files.readString(state.resolve(McpWiring.OUT))).contains("ready");
        assertThat(TaskLifecycle.alive(state.resolve(McpWiring.HELPER + ".pid"))).isTrue();
        assertThat(McpWiring.statusLine(context, TASK)).isEqualTo("running, " + endpoint.socket());
    }

    @Test
    void aProgramThatNeverSaysReadyIsGivenUpOnAtTheLimitUnderTheMachinesFactor() throws Exception {
        stand("sleep 30");
        final PoreloContext context =
                context()
                        .withAccount(
                                AccountConfig.read(
                                        new java.io.StringReader("limits:\n  machines: 0.1\n"),
                                        "t"));
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                java.time.Duration.ofSeconds(25),
                () ->
                        assertThatThrownBy(() -> McpWiring.start(context, endpoint))
                                .isInstanceOfSatisfying(
                                        McpWiring.Refused.class,
                                        refused ->
                                                assertThat(refused.refusal())
                                                        .isEqualTo(McpWiring.Refusal.NOT_READY)));
    }

    @Test
    void anExitTwoBeforeReadyIsRefusedAsRefusedAtStart() throws Exception {
        stand("exit 2");
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        assertThatThrownBy(() -> McpWiring.start(context, endpoint))
                .isInstanceOfSatisfying(
                        McpWiring.Refused.class,
                        refused -> {
                            assertThat(refused.refusal())
                                    .isEqualTo(McpWiring.Refusal.REFUSED_AT_START);
                            assertThat(refused.getMessage()).contains("refused", "exit 2");
                        });
        assertThat(McpWiring.statusLine(context, TASK)).isEqualTo("failed, exit 2");
    }

    @Test
    void aStartSaysWhatThisProgramWroteWithoutItsSecretsAndNothingOfTheLastOne() throws Exception {
        // Harm: a start names a log its clean-up removes, or shows a secret or an older run's
        // lines.
        stand("printf 'given %s here\\n' \"$line\" >&2\n" + PlantedLog.shell() + "\nexit 2");
        final PoreloContext context = context();
        final Path state = context.paths().tasks().containerState(TASK);
        Files.createDirectories(state);
        Files.writeString(state.resolve(McpWiring.LOG), "marker-older-run\n");
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        assertThatThrownBy(() -> McpWiring.start(context, endpoint))
                .isInstanceOfSatisfying(
                        McpWiring.Refused.class,
                        refused -> {
                            PlantedLog.assertSaidWithoutSecrets(refused.getMessage());
                            assertThat(refused.getMessage())
                                    .contains("given *** here")
                                    .doesNotContain(endpoint.token(), "marker-older-run");
                        });
    }

    @Test
    void aStartSaysNothingOfThisProgramsLogWhileTheVaultIsShut() throws Exception {
        stand(PlantedLog.shell() + "\nexit 2");
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();
        PlantedLog.store(context);

        assertThatThrownBy(() -> McpWiring.start(context, endpoint))
                .isInstanceOf(McpWiring.Refused.class)
                .satisfies(ex -> PlantedLog.assertNotShownWhileShut(ex.getMessage()));
    }

    @Test
    void aResumeNamesTheLogWhichStaysWithItsTask() throws Exception {
        stand("exit 2");
        final PoreloContext context = context();
        Files.createDirectories(context.paths().tasks().containerState(TASK));

        final String problem =
                McpWiring.resume(context, TASK, PROJECT, () -> Optional.of("a".repeat(64)));

        assertThat(problem)
                .endsWith(
                        "; see "
                                + context.paths()
                                        .tasks()
                                        .containerState(TASK)
                                        .resolve(McpWiring.LOG));
    }

    @Test
    void anExitThreeBeforeReadyIsRefusedAsItsDaemonSocketUnreachable() throws Exception {
        stand("exit 3");
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        assertThatThrownBy(() -> McpWiring.start(context, endpoint))
                .isInstanceOfSatisfying(
                        McpWiring.Refused.class,
                        refused -> {
                            assertThat(refused.refusal())
                                    .isEqualTo(McpWiring.Refusal.DAEMON_UNREACHABLE);
                            assertThat(refused.getMessage()).contains("daemon socket", "exit 3");
                        });
        assertThat(McpWiring.statusLine(context, TASK))
                .isEqualTo("could not reach its daemon socket, exit 3");
    }

    @Test
    void anyOtherEndBeforeReadyIsAFailedStart() throws Exception {
        stand("exit 1");
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        assertThatThrownBy(() -> McpWiring.start(context, endpoint))
                .isInstanceOfSatisfying(
                        McpWiring.Refused.class,
                        refused ->
                                assertThat(refused.refusal()).isEqualTo(McpWiring.Refusal.FAILED));
    }

    @Test
    void aRecordedCodeThatIsNoWholeNumberIsSaidNamingItNeverTakenAsNone() throws Exception {
        final PoreloContext context = context();
        final Path state = context.paths().tasks().containerState(TASK);
        Files.createDirectories(state);
        Files.writeString(state.resolve(McpWiring.RECORD), "{\"state\":\"failed\",\"code\":1.5}\n");

        assertThat(McpWiring.statusLine(context, TASK))
                .contains("code")
                .contains("1.5")
                .doesNotContain("failed to start");
    }

    @Test
    void anExitOneAfterReadyShowsAsFailedWithItsCode() throws Exception {
        stand("echo ready; sleep 1; exit 1");
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        McpWiring.start(context, endpoint);

        awaitStatus(context, "failed, exit 1");
    }

    @Test
    void anExitZeroShowsAsStopped() throws Exception {
        stand("echo ready; sleep 1; exit 0");
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();

        McpWiring.start(context, endpoint);

        awaitStatus(context, "stopped");
    }

    @Test
    void aMachineWithoutTheBinaryIsRefusedNamingThePackage() throws Exception {
        System.setProperty(McpWiring.BINARY_PROPERTY, dir.resolve("absent/porelo-mcp").toString());
        final PoreloContext context = context();

        assertThatThrownBy(
                        () ->
                                McpWiring.open(
                                        context,
                                        TASK,
                                        PROJECT,
                                        org.fuin.porelo.gate.review.TaskParts.ownWork()))
                .isInstanceOfSatisfying(
                        McpWiring.Refused.class,
                        refused -> {
                            assertThat(refused.refusal())
                                    .isEqualTo(McpWiring.Refusal.NOT_INSTALLED);
                            assertThat(refused.getMessage()).contains("porelo-mcp package");
                        });
        assertThat(closed).as("the socket opened for it is closed again").containsExactly(TASK);
    }

    @Test
    void theStopEndsTheProcessClosesTheDaemonSocketAndRemovesItsOwn() throws Exception {
        // The stand-in binds nothing, so it makes the file the real one would bind.
        stand("touch \"$5\"; " + RUNS);
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();
        McpWiring.start(context, endpoint);
        final Path state = context.paths().tasks().containerState(TASK);
        final ProcessHandle process =
                org.fuin.porelo.wire.HelperPid.verified(state.resolve(McpWiring.HELPER + ".pid"))
                        .orElseThrow();
        assertThat(endpoint.socket()).exists();

        McpWiring.stop(context, TASK);

        process.onExit().get(10, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(process.isAlive()).isFalse();
        assertThat(closed).containsExactly(TASK);
        assertThat(endpoint.socket()).doesNotExist();
        assertThat(McpWiring.statusLine(context, TASK)).isEqualTo("stopped");
    }

    @Test
    void anEndThatLookedBeforeAStopNeverRecordsTheStoppedProcessAsFailed() throws Exception {
        // Without a trap the stand-in ends by the stop's signal, with exit 143, as a process can.
        stand("touch \"$5\"; echo ready; sleep 30 & wait $!");
        final PoreloContext context = context();
        final McpWiring.Endpoint endpoint =
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow();
        McpWiring.start(context, endpoint);
        final Path state = context.paths().tasks().containerState(TASK);
        final long pid =
                org.fuin.porelo.wire.HelperPid.verified(state.resolve(McpWiring.HELPER + ".pid"))
                        .orElseThrow()
                        .pid();
        final Thread here = Thread.currentThread();
        final List<Thread> stopping = new ArrayList<>();
        // The end has looked at the record and found it its own; a stop runs before it writes.
        McpWiring.betweenLookAndWrite =
                () -> {
                    if (Thread.currentThread() != here) {
                        return;
                    }
                    final Thread stop =
                            Thread.ofPlatform().start(() -> McpWiring.stop(context, TASK));
                    stopping.add(stop);
                    try {
                        stop.join(java.time.Duration.ofSeconds(2));
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                };
        try {
            McpWiring.ended(state, endpoint.socket(), pid, 143);
        } finally {
            McpWiring.betweenLookAndWrite = () -> {};
        }
        for (final Thread stop : stopping) {
            stop.join(java.time.Duration.ofSeconds(20));
        }

        assertThat(stopping)
                .as("the stop ran while the end was between its look and its write")
                .hasSize(1);
        assertThat(McpWiring.statusLine(context, TASK))
                .as("a task whose porelo-mcp was stopped says so, not that it failed")
                .isEqualTo("stopped");
    }

    @Test
    void aStatusReadWhileTheRecordIsWrittenSeesTheOldRecordOrTheNewNeverNone() throws Exception {
        // A process's end writes its record from another thread while a stop or a status reads it;
        // a reader that met a half-written record said the task never had a porelo-mcp.
        final PoreloContext context = context();
        final Path state = context.paths().tasks().containerState(TASK);
        final Path socket = dir.resolve("mcp.sock");
        McpWiring.write(state, socket, "stopped", 0);
        final java.util.concurrent.atomic.AtomicBoolean writing =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        final Thread writer =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    while (writing.get()) {
                                        McpWiring.write(state, socket, "stopped", 0);
                                    }
                                });
        final List<String> seen = new ArrayList<>();
        try {
            for (int read = 0; read < 20_000; read++) {
                final String line = McpWiring.statusLine(context, TASK);
                if (!"stopped".equals(line)) {
                    seen.add(String.valueOf(line));
                }
            }
        } finally {
            writing.set(false);
            writer.join();
        }

        assertThat(seen).as("every read while the record is rewritten finds it whole").isEmpty();
        try (var left = Files.list(state)) {
            assertThat(left.map(path -> path.getFileName().toString()).toList())
                    .as("no part of a write is left beside the record")
                    .containsExactly(McpWiring.RECORD);
        }
    }

    @Test
    void aStartThatFailsAfterItsEndpointEndsItsProcessAndClosesItsDaemonSocket() throws Exception {
        // What a launch's clean-up runs once its container exists, when the gateway, the hooks,
        // 'podman create' or 'podman start' failed after porelo-mcp said ready.
        stand(RUNS);
        final PoreloContext context = context();
        McpWiring.start(
                context,
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow());
        final ProcessHandle process =
                org.fuin.porelo.wire.HelperPid.verified(
                                context.paths()
                                        .tasks()
                                        .containerState(TASK)
                                        .resolve(McpWiring.HELPER + ".pid"))
                        .orElseThrow();

        TaskLaunch.reapOrphans(context, TASK);

        process.onExit().get(10, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(process.isAlive()).isFalse();
        assertThat(closed).as("the daemon socket opened for it").containsExactly(TASK);
    }

    @Test
    void aResumeOpensTheSocketAgainAndStartsItWithTheKeptKey() throws Exception {
        stand(RUNS);
        final PoreloContext context = context();
        final Path again = dir.resolve("run/porelo/mcp/" + TASK + ".daemon.sock.2");
        McpDaemonSockets.install(opening(Optional.of(again)));

        final String problem =
                McpWiring.resume(context, TASK, PROJECT, () -> Optional.of("a".repeat(64)));

        assertThat(problem).isNull();
        assertThat(opened).containsExactly(TASK + "@" + PROJECT);
        assertThat(Files.readAllLines(dir.resolve("args"))).contains(again.toString());
        assertThat(Files.readString(dir.resolve("token"))).isEqualTo("a".repeat(64) + "\n");
        assertThat(McpWiring.statusLine(context, TASK)).startsWith("running, ");
    }

    @Test
    void aResumeWithoutTheKeptKeyStartsNothingAndSaysWhy() throws Exception {
        stand(RUNS);
        final PoreloContext context = context();

        final String problem = McpWiring.resume(context, TASK, PROJECT, Optional::empty);

        assertThat(problem).contains("vault");
        assertThat(dir.resolve("args")).doesNotExist();
        assertThat(closed).containsExactly(TASK);
    }

    @Test
    void aResumeThatStartsNothingSaysWhyInTheStatusLine() throws Exception {
        stand(RUNS);
        final PoreloContext context = context();
        Files.createDirectories(context.paths().tasks().containerState(TASK));

        McpWiring.resume(context, TASK, PROJECT, Optional::empty);
        assertThat(McpWiring.statusLine(context, TASK))
                .isEqualTo("absent - its key is not in the vault, which may be locked");

        McpDaemonSockets.install(opening(Optional.empty()));
        McpWiring.resume(context, TASK, PROJECT, Optional::empty);
        assertThat(McpWiring.statusLine(context, TASK))
                .isEqualTo("absent - its project allows it none now");

        McpWiring.resume(context, TASK, null, Optional::empty);
        assertThat(McpWiring.statusLine(context, TASK))
                .isEqualTo("absent - its records name no project");
    }

    @Test
    void anAbsentRecordThatSaysNoReasonPrintsNone() throws Exception {
        final PoreloContext context = context();
        final Path state = Files.createDirectories(context.paths().tasks().containerState(TASK));
        Files.writeString(
                state.resolve("mcp.json"),
                "{\"state\":\"absent\",\"socket\":\"/x.sock\",\"code\":-1}",
                StandardCharsets.UTF_8);

        assertThat(McpWiring.statusLine(context, TASK)).isEqualTo("absent");
    }

    @Test
    void theStatusLineSaysWhyItIsAbsentWhenItsProcessIsGone() throws Exception {
        stand(RUNS);
        final PoreloContext context = context();
        McpWiring.start(
                context,
                McpWiring.open(
                                context,
                                TASK,
                                PROJECT,
                                org.fuin.porelo.gate.review.TaskParts.ownWork())
                        .orElseThrow());
        final Path pidFile =
                context.paths().tasks().containerState(TASK).resolve(McpWiring.HELPER + ".pid");
        final ProcessHandle process =
                org.fuin.porelo.wire.HelperPid.verified(pidFile).orElseThrow();
        try {
            // What a restart of the machine leaves: a record of it running, and no such process.
            Files.delete(pidFile);

            assertThat(McpWiring.statusLine(context, TASK))
                    .isEqualTo("absent - its process is gone");
        } finally {
            org.fuin.porelo.wire.HelperPid.stop(process);
        }
    }

    private void awaitStatus(PoreloContext context, String expected) throws Exception {
        final long deadline = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
        String seen = McpWiring.statusLine(context, TASK);
        while (!expected.equals(seen) && System.nanoTime() < deadline) {
            Thread.sleep(50);
            seen = McpWiring.statusLine(context, TASK);
        }
        assertThat(seen).isEqualTo(expected);
    }

    private McpDaemonSockets.Opener opening(Optional<Path> answer) {
        return new McpDaemonSockets.Opener() {
            @Override
            public Optional<Path> open(String task, String project) {
                opened.add(task + "@" + project);
                return answer;
            }

            @Override
            public void close(String task) {
                closed.add(task);
            }
        };
    }

    /**
     * Writes the stand-in: it records its arguments, its environment and what came on standard
     * input, then runs the given lines.
     */
    private void stand(String then) throws IOException {
        final Path binary = dir.resolve("bin/porelo-mcp");
        Files.createDirectories(binary.getParent());
        Files.writeString(
                binary,
                "#!/bin/bash\n"
                        + "printf '%s\\n' \"$@\" > '"
                        + dir.resolve("args")
                        + "'\n"
                        + "env > '"
                        + dir.resolve("env")
                        + "'\n"
                        + "IFS= read -r line; printf '%s\\n' \"$line\" > '"
                        + dir.resolve("token")
                        + "'\n"
                        + then
                        + "\n",
                StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(binary, PosixFilePermissions.fromString("rwx------"));
        System.setProperty(McpWiring.BINARY_PROPERTY, binary.toString());
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0);
        try {
            Files.createDirectories(context.paths().tasks().containerState(TASK));
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        return context;
    }
}
