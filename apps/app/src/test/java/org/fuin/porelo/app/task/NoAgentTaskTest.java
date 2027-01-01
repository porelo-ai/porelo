package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.app.NoPodman;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.model.StartSteps;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

@ExtendWith(NoPodman.class)
class NoAgentTaskTest {
    private static final String TASK = "porelo-p-t";
    private static final TaskParts PARTS =
            new TaskParts(TaskParts.Workspace.FOREIGN, List.of(), true, Set.of(), true);
    private static final String REFUSAL =
            "NoAgent: task " + TASK + " was started without an agent; attach a shell";
    private static final String PROJECT =
            """
            project:
              name: p
              security_class: guarded
            repositories:
              r:
                central: /nowhere/r
            image:
              from: ubuntu:24.04
            egress:
              domains: [packages.example]
              host_services: [registry.example]
            mcp:
              methods: [List]
              agents:
                stub:
            """;
    @TempDir Path dir;
    private final FakeCommandRunner runner = new FakeCommandRunner();
    private final StringWriter output = new StringWriter();
    private final PrintWriter out = new PrintWriter(output, true);

    @Test
    void aNoAgentForeignStartGetsServicesButNoProjectCredentialOrForgeToken() {
        final Project project = ProjectReader.read(new StringReader(PROJECT), "test");
        assertThat(
                        ReviewerStart.credentials(
                                PARTS, Map.of("PROJECT_TOKEN", "project", "GH_TOKEN", "forge")))
                .as("neither project credentials nor a forge token reaches the container")
                .isEmpty();
        assertThat(ReviewerStart.serviced(PARTS)).as("project services").isTrue();
        assertThat(ReviewerStart.repositories(PARTS, List.of("mirror"))).containsExactly("mirror");
        assertThat(
                        ReviewerStart.reachable(
                                        PARTS,
                                        null,
                                        null,
                                        Map.of("packages.example", "project file"))
                                .domains())
                .containsExactly("packages.example");
        assertThat(ReviewerStart.started(PARTS, project).egress().hostServices())
                .containsExactly("registry.example");
    }

    @Test
    void noAgentGetsNoMcpEndpointEvenWhenTheProjectAllowsOne() throws Exception {
        final PoreloContext context = context();
        final List<String> opened = new ArrayList<>();
        final McpDaemonSockets.Opener before = McpDaemonSockets.install(opener(opened));
        final String binaryBefore = System.getProperty(McpWiring.BINARY_PROPERTY);
        System.setProperty(McpWiring.BINARY_PROPERTY, "/bin/true");
        try {
            assertThat(McpWiring.open(context, TASK, "p", PARTS)).as("no endpoint").isEmpty();
            assertThat(opened).as("no daemon socket opened").isEmpty();
        } finally {
            McpDaemonSockets.install(before);
            if (binaryBefore == null) System.clearProperty(McpWiring.BINARY_PROPERTY);
            else System.setProperty(McpWiring.BINARY_PROPERTY, binaryBefore);
        }
    }

    @Test
    void noAgentResumeOpensNoMcpSocketAndReadsNoKey() throws Exception {
        final PoreloContext context = context();
        record(context);
        final List<String> opened = new ArrayList<>();
        final McpDaemonSockets.Opener before = McpDaemonSockets.install(opener(opened));
        try {
            assertThat(McpWiring.resume(context, TASK, "p", Optional::empty))
                    .as("no endpoint to resume")
                    .isNull();
            assertThat(opened).as("no daemon socket opened").isEmpty();
        } finally {
            McpDaemonSockets.install(before);
        }
    }

    @Test
    void directAgentRunIsRefusedBeforeSelectingAnAgent() throws Exception {
        final PoreloContext context = context();
        record(context);
        assertThatThrownBy(
                        () ->
                                launch(context)
                                        .runAgent(
                                                TaskRunner.of(context),
                                                null,
                                                TASK,
                                                Map.of(),
                                                new PrintedNotices(out, out))
                                        .exitCode())
                .as("the direct run cannot start an agent")
                .hasMessage(REFUSAL);
        assertThat(runner.lines()).isEmpty();
    }

    @Test
    void anExistingAgentRunIsRefusedBeforeSelectingAnAgent() throws Exception {
        final PoreloContext context = context();
        record(context);
        assertThatThrownBy(
                        () ->
                                launch(context)
                                        .runAgentInExisting(
                                                TASK, null, new PrintedNotices(out, out))
                                        .exitCode())
                .as("an existing run cannot start an agent")
                .hasMessage(REFUSAL);
        assertThat(runner.lines()).isEmpty();
    }

    @Test
    void anInboxAgentRunIsRefusedBeforeSelectingAnAgent() throws Exception {
        final PoreloContext context = context();
        record(context);
        assertThatThrownBy(
                        () ->
                                launch(context)
                                        .runAgentFromInbox(TASK, null, new PrintedNotices(out, out))
                                        .exitCode())
                .as("an inbox run cannot start an agent")
                .hasMessage(REFUSAL);
        assertThat(runner.lines()).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"agent", "prompt", "inbox"})
    void anExistingStartRefusesEveryAgentEntry(String entry) throws Exception {
        final PoreloContext context = context();
        existing(context);
        final TaskRunCommand start =
                new TaskRunCommand()
                        .placedBy(
                                (machine,
                                        file,
                                        task,
                                        repository,
                                        asked,
                                        credentials,
                                        clearance,
                                        place,
                                        branch,
                                        recorded) -> new StartParts(asked, PARTS, null));
        start.setContext(context);
        start.terminal = () -> false;
        final picocli.CommandLine command = new picocli.CommandLine(start);
        command.setOut(out);
        command.setErr(out);
        final List<String> arguments =
                new ArrayList<>(List.of("t", "-p", "p", "--repository", "r", "--no-input"));
        if (entry.equals("agent")) arguments.addAll(List.of("--attach", "agent"));
        if (entry.equals("prompt")) arguments.addAll(List.of("--prompt", "build"));
        if (entry.equals("inbox")) {
            arguments.add("--detach");
            Files.writeString(
                    context.paths()
                            .tasks()
                            .containerState(TASK)
                            .resolve(org.fuin.porelo.wire.TaskProfile.FILE),
                    "{\"version\":11,\"agent\":\"stub\",\"mode\":\"unattended\"}");
        }
        assertThat(command.execute(arguments.toArray(String[]::new)))
                .as("%s: %s", entry, output)
                .isEqualTo(64);
        assertThat(output.toString()).contains("porelo: " + REFUSAL);
        assertThat(runner.lines())
                .noneMatch(line -> line.contains("podman exec") || line.contains("podman start"));
    }

    @Test
    void aStartWithAPromptIsRefusedBeforeResumingTheContainer() throws Exception {
        final PoreloContext context = context();
        existing(context);
        final TaskLaunch launch =
                new TaskLaunch(
                        context,
                        LaunchRequest.builder()
                                .task("t")
                                .projectFile(dir.resolve("project.yml"))
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .tokenHours(8)
                                .upstream(null)
                                .noGate(false)
                                .dryRun(false)
                                .clearance("deny")
                                .keep(false)
                                .mode(org.fuin.porelo.wire.TaskMode.UNATTENDED)
                                .prompt("build")
                                .minutes(60)
                                .build(),
                        new StartSteps(step -> {}),
                        new HostPerson(context),
                        null);
        assertThatThrownBy(() -> launch.startExisting(new PrintedNotices(out, out), false))
                .as("the daemon and CLI start share this refusal")
                .hasMessage(REFUSAL);
        assertThat(runner.lines()).noneMatch(line -> line.contains("podman start"));
    }

    @Test
    void reopeningANoAgentTaskClosesItsStaleMcpEndpoint() throws Exception {
        final PoreloContext context = context();
        record(context);
        final Path state = Files.createDirectories(context.paths().tasks().containerState(TASK));
        Files.writeString(state.resolve(McpWiring.RECORD), "{\"state\":\"running\"}");
        final Process helper = new ProcessBuilder("/bin/sleep", "30").start();
        final List<String> opened = new ArrayList<>();
        org.fuin.porelo.wire.HelperPid.record(
                state.resolve(McpWiring.HELPER + ".pid"), helper.toHandle());
        try {
            assertThat(McpWiring.reopen(context, TASK, "p", opener(opened)))
                    .as("no endpoint reopened")
                    .isNull();
            assertThat(opened).isEmpty();
            assertThat(helper.isAlive()).as("a stale helper is stopped").isFalse();
        } finally {
            helper.destroyForcibly();
        }
    }

    @Test
    void ordinaryAttachUsesAShellWithoutTryingToStartAnAgent() throws Exception {
        final PoreloContext context = context();
        record(context);
        assertThat(
                        org.assertj.core.api.Assertions.catchThrowable(
                                () -> TaskAttachCommand.goInto(context, TASK, false, out, out)))
                .as("ordinary attach must bypass agent startup")
                .isNull();
        assertThat(output.toString()).doesNotContain(REFUSAL);
    }

    @Test
    void resumeDoesNotCountAnExcludedMcpHelperAsMissing() throws Exception {
        final PoreloContext context = context();
        existing(context);
        runner.answering("ps", TASK + "\tExited (0)\t\t\tp\tguarded\tr\t\ta1b2c3d4e5f6\n");
        runner.answering("{{.Id}}", "a1b2c3d4e5f6");
        runner.answering("{{.State.Pid}}", "123 a1b2c3d4e5f6");
        final Path state = context.paths().tasks().containerState(TASK);
        new TaskHelpers(
                        List.of(
                                new TaskHelpers.Helper(
                                        McpWiring.HELPER,
                                        List.of("/bin/false"),
                                        Map.of(),
                                        TaskHelpers.AFTER)))
                .writeTo(state);
        org.fuin.porelo.app.LegacyTaskFixture.resolverAndProxy(context, TASK);
        final TaskControl.Resumed resumed = new TaskControl(context).resume(TASK);
        assertThat(resumed.outcome())
                .as("no excluded helper can make resume incomplete: %s", resumed)
                .isEqualTo(TaskControl.Outcome.RESUMED);
        assertThat(resumed.problems()).isEmpty();
    }

    private void existing(PoreloContext context) throws Exception {
        record(context);
        final Path durable = context.paths().tasks().taskRecord(TASK);
        final Path state = Files.createDirectories(context.paths().tasks().containerState(TASK));
        org.fuin.porelo.wire.Sidecar.recordId(durable, "a1b2c3d4e5f6");
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        "p",
                        "guarded",
                        state.resolve("ruleset.nft").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(durable.resolve("sidecar.json"));
        runner.answering("ps", TASK + "\tUp 4 minutes\t\t\tp\tguarded\tr\t\ta1b2c3d4e5f6\n");
    }

    private TaskLaunch launch(PoreloContext context) {
        return new TaskLaunch(
                context,
                LaunchRequest.builder()
                        .task("t")
                        .projectFile(dir.resolve("project.yml"))
                        .agentName(null)
                        .providerName(null)
                        .credentialType(null)
                        .tokenHours(8)
                        .upstream(null)
                        .noGate(false)
                        .dryRun(false)
                        .clearance("deny")
                        .keep(false)
                        .build(),
                new StartSteps(step -> {}),
                new HostPerson(context),
                null);
    }

    private void record(PoreloContext context) throws Exception {
        RunPlace.recordParts(
                Files.createDirectories(context.paths().tasks().taskRecord(TASK)), PARTS);
    }

    private McpDaemonSockets.Opener opener(List<String> opened) {
        return new McpDaemonSockets.Opener() {
            @Override
            public Optional<Path> open(String container, String project) {
                opened.add(container);
                return Optional.of(dir.resolve("daemon.sock"));
            }

            @Override
            public void close(String container) {}
        };
    }

    private PoreloContext context() throws Exception {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        Files.writeString(dir.resolve("project.yml"), PROJECT);
        final Path project = context.paths().projects().defaultProjectFile("p");
        Files.createDirectories(project.getParent());
        Files.writeString(project, PROJECT);
        return context;
    }
}
