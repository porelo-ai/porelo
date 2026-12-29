package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.McpServer;
import org.fuin.porelo.app.PlantedLog;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.Destination;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.messaging.TaskGuideText;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.taskstate.TaskGuide;
import org.fuin.porelo.app.taskstate.TaskHelpers;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.TestRuntimes;
import org.fuin.porelo.supervisor.McpJournal;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.RecordedHere;
import org.fuin.porelo.wire.HelperPid;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A start with MCP servers outside of Porelo. Harm: a server the gateway does not read, an agent
 * that is never told of one, or a key reached under another's name.
 */
class McpServersAtStartTest {

    private static final String TASK = "porelo-shop-example";

    private static final Destination OPEN =
            new Destination("docs", "Docs", "https://docs.example/mcp", "", "", null, true);

    private static final Destination OTHER =
            new Destination("more", "More", "https://more.example/mcp", "", "", null, true);

    @TempDir Path dir;

    /** Listens where the stand-in's broker would. */
    private java.net.ServerSocket broker;

    @org.junit.jupiter.api.BeforeEach
    void listen() throws java.io.IOException {
        broker = new java.net.ServerSocket(0, 5, java.net.InetAddress.ofLiteral("127.0.0.1"));
    }

    private final List<Process> standIns = new ArrayList<>();

    @org.junit.jupiter.api.AfterEach
    void listenNoMore() throws java.io.IOException {
        broker.close();
        standIns.forEach(Process::destroyForcibly);
    }

    @Test
    void theBrokerIsToldWhichRoutesAreServersAndEachGetsATokenOfItsOwnWithoutAnyStoredKey()
            throws Exception {
        final PoreloContext context = context();
        final Path state = context.paths().tasks().containerState(TASK);
        Files.createDirectories(state);
        final List<List<String>> recorded = new ArrayList<>();
        final StringWriter err = new StringWriter();
        final Map<String, Destination> servers = new LinkedHashMap<>();
        servers.put("docs", OPEN);
        servers.put("more", OTHER);

        final CredentialWiring.CredentialPlumbing plumbing =
                start(
                        new CredentialWiring(
                                context,
                                new CredentialChoice(context, null, null, null),
                                (name, command, environment, phase) -> recorded.add(command),
                                "example",
                                8,
                                null,
                                builder -> standIn(state)),
                        servers,
                        null,
                        new PrintWriter(Writer.nullWriter()),
                        new PrintWriter(err, true));

        assertThat(plumbing).as("%s", err).isNotNull();
        assertThat(plumbing.mcpServers())
                .containsExactly(
                        new McpServer(
                                "docs", TaskWiring.brokerUrl(broker.getLocalPort()), "porelo_docs"),
                        new McpServer(
                                "more",
                                TaskWiring.brokerUrl(broker.getLocalPort()),
                                "porelo_more"));
        // A connection made only to ask whether the broker listens is gone before its account is
        // looked up, and would stand in each task's log as one refused.
        broker.setSoTimeout(200);
        assertThatThrownBy(broker::accept)
                .as("the start asks the kernel, not the broker")
                .isInstanceOf(java.net.SocketTimeoutException.class);
        assertThat(plumbing.environment())
                .containsEntry("PORELO_TOKEN_DOCS", "porelo_docs")
                .containsEntry("PORELO_TOKEN_MORE", "porelo_more");
        assertThat(recorded).hasSize(1);
        assertThat(recorded.getFirst())
                .containsSequence("--port", String.valueOf(broker.getLocalPort()))
                .as("no socket")
                .doesNotContain("--socket")
                .containsSequence("--credential", "docs")
                .containsSequence("--auth-header", "")
                .containsSequence("--route", "more=https://more.example/mcp|||")
                .containsSequence("--mcp-server", "docs")
                .containsSequence("--mcp-server", "more")
                .containsSequence(
                        "--mcp-journal",
                        context.paths()
                                .tasks()
                                .taskRecord(TASK)
                                .resolve(McpJournal.FILE)
                                .toString())
                .as("whose recorded grant holds")
                .containsSequence("--container", TASK)
                .as("no token on a command line")
                .noneMatch(each -> each.contains("porelo_"));
        assertThat(
                        CredentialWiring.recordedMcpServers(
                                new TaskHelpers(
                                        List.of(
                                                new TaskHelpers.Helper(
                                                        "vault",
                                                        recorded.getFirst(),
                                                        Map.of(),
                                                        TaskHelpers.BEFORE)))))
                .as("what a task brought back is told")
                .containsExactly("docs", "more");
    }

    /** Harm: one log floods the start's output, said anew for every route without a token. */
    @Test
    void theProxysLogIsSaidOnceHoweverManyRoutesGotNoToken() throws Exception {
        final PoreloContext context =
                context().withLimits(org.fuin.porelo.wire.LimitFactors.parse("services=0.1"));
        final Path state = context.paths().tasks().containerState(TASK);
        Files.createDirectories(state);
        final StringWriter err = new StringWriter();
        final Map<String, Destination> servers = new LinkedHashMap<>();
        servers.put("docs", OPEN);
        servers.put("more", OTHER);
        servers.put("third", OTHER);

        start(
                new CredentialWiring(
                        context,
                        new CredentialChoice(context, null, null, null),
                        (name, command, environment, phase) -> {},
                        "example",
                        8,
                        null,
                        builder -> {
                            final Path said = dir.resolve("said");
                            final Process proxy =
                                    running(
                                            builder.command(
                                                    "/bin/sh",
                                                    "-c",
                                                    PlantedLog.shell()
                                                            + "; : > '"
                                                            + said
                                                            + "'; exec sleep 60"));
                            try {
                                while (proxy.isAlive() && !Files.exists(said)) {
                                    Thread.sleep(10);
                                }
                            } catch (final InterruptedException ex) {
                                throw new java.io.IOException(ex);
                            }
                            HelperPid.record(state.resolve("vault.pid"));
                            Files.writeString(state.resolve("vault.token"), "porelo_docs");
                            return proxy;
                        }),
                servers,
                null,
                new PrintWriter(Writer.nullWriter()),
                new PrintWriter(err, true));

        PlantedLog.assertSaidWithoutSecrets(err.toString());
        assertThat(err.toString())
                .contains("wrote no token for more", "wrote no token for third")
                .containsOnlyOnce(PlantedLog.REASON);
    }

    /** Harm: the calls to the task's own endpoint are recorded without the task's name. */
    @Test
    void theBrokerIsToldTheContainerWithoutAnOutsideServerToo() throws Exception {
        final PoreloContext context = context();
        final Path state = context.paths().tasks().containerState(TASK);
        Files.createDirectories(state);
        final List<List<String>> recorded = new ArrayList<>();
        Files.createDirectories(state.resolve("routes"));
        final Destination own =
                new Destination(
                        McpWiring.DESTINATION,
                        "stand-in",
                        "https://mcp.example",
                        "Authorization",
                        "Bearer ",
                        null);

        start(
                new CredentialWiring(
                        context,
                        new CredentialChoice(context, null, null, null),
                        (name, command, environment, phase) -> recorded.add(command),
                        "example",
                        8,
                        null,
                        builder -> standIn(state)),
                Map.of(),
                new CredentialWiring.McpRoute(own, TaskSecrets.mcpKeyEntry(TASK)),
                new PrintWriter(Writer.nullWriter()),
                new PrintWriter(Writer.nullWriter()));

        assertThat(recorded).hasSize(1);
        assertThat(recorded.getFirst())
                .doesNotContain("--mcp-server", "--mcp-journal")
                .containsSequence("--task", "example")
                .containsSequence("--container", TASK);
    }

    @Test
    void theBrokerIsToldItsNameAndTheTraceOfTheTasksStart() throws Exception {
        final PoreloContext context = context();
        final Path state = context.paths().tasks().containerState(TASK);
        Files.createDirectories(state);
        final Map<String, String> handed = new LinkedHashMap<>();
        final List<Map<String, String>> recorded = new ArrayList<>();
        final Map<String, Destination> servers = new LinkedHashMap<>();
        servers.put("docs", OPEN);
        servers.put("more", OTHER);

        try (RecordedHere here = new RecordedHere();
                Span start = here.span()) {
            start(
                    new CredentialWiring(
                            context,
                            new CredentialChoice(context, null, null, null),
                            (name, command, environment, phase) -> recorded.add(environment),
                            "example",
                            8,
                            null,
                            builder -> {
                                handed.putAll(builder.environment());
                                return standIn(state);
                            }),
                    servers,
                    null,
                    new PrintWriter(Writer.nullWriter()),
                    new PrintWriter(Writer.nullWriter()));

            assertThat(handed)
                    .containsEntry("OTEL_SERVICE_NAME", "porelo-vault")
                    .containsEntry("TRACEPARENT", start.trace());
        }
        assertThat(recorded)
                .as("a resume hands its own trace, so none is kept")
                .containsExactly(Map.of());
    }

    @Test
    void theGuideNamesEachServerByItsVariablesAndSaysNothingWithoutOne() throws Exception {
        final TaskGuide guide = new TaskGuide(context().paths(), TASK);

        write(guide, List.of("docs", "a-b"));
        final String named = Files.readString(guide.file());
        write(guide, List.of());

        assertThat(named)
                .contains(
                        "`docs`: address `$PORELO_URL_DOCS`, token `$PORELO_TOKEN_DOCS`",
                        "`$PORELO_TOKEN_A_B`");
        assertThat(Files.readString(guide.file())).doesNotContain("# MCP servers this task");
    }

    @Test
    void theStatusNamesTheChangedToolsAlone() throws Exception {
        final Path journal = dir.resolve(McpJournal.FILE);
        assertThat(TaskStatusCommand.toolChanges(journal)).as("no journal").isEmpty();
        Files.writeString(
                journal,
                """
                {"server":"docs","event":"list","tools":2,"digests":{"a":"1","b":"1"}}
                {"server":"docs","event":"list","tools":2,"changed":["a"],"new":["c\\u001b[2J"],"gone":[],"digests":{"a":"2"}}
                {"server":"docs","event":"li
                """);

        assertThat(TaskStatusCommand.toolChanges(journal))
                .singleElement()
                .satisfies(
                        line ->
                                assertThat(line)
                                        .startsWith("docs: a changed, c")
                                        .endsWith(" new")
                                        .doesNotContain("\u001b", "b "));
    }

    private static void write(final TaskGuide guide, final List<String> servers)
            throws java.io.IOException {
        TaskGuideText.write(
                guide, false, Map.of(), null, null, List.of(), null, Map.of(), servers, null);
    }

    /** What the broker leaves once it serves: its pid and a token for each route. */
    private Process standIn(final Path state) throws java.io.IOException {
        HelperPid.record(state.resolve("vault.pid"));
        Files.writeString(state.resolve("vault.token"), "porelo_docs");
        Files.writeString(state.resolve("routes").resolve("more.token"), "porelo_more");
        return running(new ProcessBuilder("sleep", "60"));
    }

    /** Starts a stand-in that still runs when the start looks at it, and ends it with the test. */
    private Process running(final ProcessBuilder builder) throws java.io.IOException {
        final Process begun = builder.start();
        standIns.add(begun);
        return begun;
    }

    private CredentialWiring.CredentialPlumbing start(
            final CredentialWiring wiring,
            final Map<String, Destination> servers,
            final CredentialWiring.McpRoute mcp,
            final PrintWriter out,
            final PrintWriter err) {
        return wiring.startVault(
                wiring.brokered(null, servers, mcp, out, err),
                TASK,
                broker.getLocalPort(),
                out,
                err);
    }

    private PoreloContext context() {
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(
                                XdgPaths.of(TaskProcessFixture.inside(dir)::apply, dir),
                                dir.resolve("bin")),
                        arguments -> 0)
                .withRuntimes(TestRuntimes.PODMAN);
    }
}
