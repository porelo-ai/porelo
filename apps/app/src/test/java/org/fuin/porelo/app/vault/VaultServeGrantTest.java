package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TaskIdentityFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.telemetry.TelemetryInMemory.FinishedSpan;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * The gateway holds each MCP server's route to what the task's start recorded. Harm: a task calls
 * what it was not granted, since the gateway never learned of the grant.
 */
@Timeout(60)
class VaultServeGrantTest {

    private static final String TASK = "porelo-shop-example";

    /** The port the broker is started on. */
    private final int port = freePort();

    private static int freePort() {
        try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
            return free.getLocalPort();
        } catch (final java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    @TempDir Path dir;

    private final StringWriter err = new StringWriter();

    @Test
    void eachServersRouteIsHeldToTheRecordedGrantAndOneWithoutAGrantToNothing() throws Exception {
        final PoreloContext context = context();
        release(context, TASK, "{docs: {tools: [read_a]}, more: {tools: [read_b]}}");
        RunPlace.record(
                context,
                TASK,
                null,
                TaskParts.withoutGate(false, false)
                        .granted(
                                Map.of(
                                        "docs", ToolRelease.of(Map.of("tools", List.of("read_a"))),
                                        "more",
                                                ToolRelease.of(
                                                        Map.of("tools", List.of("read_b"))))));
        final CompletableFuture<Integer> served =
                CompletableFuture.supplyAsync(() -> serve(context, "--container", TASK));
        final Path token = dir.resolve("t");
        while (!Files.exists(token) || Files.size(token) == 0) {
            assertThat(served).as("%s", err).isNotDone();
            Thread.sleep(20);
        }
        // A record changed later changes nothing.
        RunPlace.record(context, TASK, null, TaskParts.withoutGate(false, false));

        // Nothing listens at the servers' address, so a granted call ends in the gateway's own 502.
        assertThat(call(token, "read_a")).as("docs, granted").contains("502");
        assertThat(call(token, "read_b")).as("docs").contains("-32602", "read_b", "not granted");
        final Path more = dir.resolve("routes/more.token");
        assertThat(call(more, "read_b")).as("more, granted").contains("502");
        assertThat(call(more, "read_a")).as("more").contains("-32602", "read_a", "not granted");
        assertThat(call(dir.resolve("routes/bare.token"), "read_a"))
                .as("a server the record does not name")
                .contains("-32602", "read_a", "not granted");
        assertThat(served.get()).isZero();
    }

    /** Harm: a gateway started again gives the task more, or what the file took back. */
    @Test
    void aTaskBroughtBackIsHeldToItsDurableRecordAndToTheFileAsItReadsNow() throws Exception {
        final PoreloContext context = context();
        release(context, TASK, "{docs: {tools: [read_a, gone]}}");
        recorded(context, "read_a", "gone");
        assertThat(serve(context, "--container", TASK)).as("%s", err).isZero();
        final Path token = dir.resolve("t");
        final String before = Files.readString(token);
        // A reboot takes the state directory; the durable record stays.
        final Path state = context.paths().tasks().containerState(TASK);
        final Path durable = context.paths().tasks().taskRecord(TASK);
        Files.copy(state.resolve(RunPlace.FILE), durable.resolve(RunPlace.FILE));
        Files.delete(state.resolve(RunPlace.FILE));
        release(context, TASK, "{docs: {tools: [read_a, read_b]}}");
        // A listener just closed takes connections for a moment more, and then resets them.
        while (listens()) {
            Thread.sleep(20);
        }

        final CompletableFuture<Integer> served =
                CompletableFuture.supplyAsync(
                        () -> serve(context, "--container", TASK, "--reuse-token"));
        while (!listens()) {
            assertThat(served).as("%s", err).isNotDone();
            Thread.sleep(20);
        }

        assertThat(Files.readString(token)).as("the task's token is the same").isEqualTo(before);
        assertThat(call(token, "read_a")).as("recorded and released").contains("502");
        assertThat(call(token, "read_b")).as("released since").contains("-32602", "not granted");
        assertThat(call(token, "gone")).as("no longer released").contains("-32602", "not granted");
        assertThat(served.get()).isZero();
    }

    /** Harm: a file that is broken or gone leaves the task all its start recorded. */
    @Test
    void aCallIsRefusedWithoutAPathWhileTheProjectFileDoesNotReadOrIsGone() throws Exception {
        final PoreloContext context = context();
        final Path file = release(context, TASK, "{docs: {tools: [read_a]}}");
        recorded(context, "read_a");
        final CompletableFuture<Integer> served =
                CompletableFuture.supplyAsync(() -> serve(context, "--container", TASK));
        final Path token = dir.resolve("t");
        while (!Files.exists(token) || Files.size(token) == 0) {
            assertThat(served).as("%s", err).isNotDone();
            Thread.sleep(20);
        }
        assertThat(call(token, "read_a")).as("as started").contains("502");

        Files.writeString(file, "project: [");
        final String broken = call(token, "read_a");
        Files.delete(file);
        final String gone = call(token, "read_a");

        assertThat(List.of(broken, gone))
                .allSatisfy(
                        answer ->
                                assertThat(answer)
                                        .contains("-32603", "project file cannot be read")
                                        .doesNotContain(dir.toString(), "project.yml"));
        assertThat(served.get()).isZero();
    }

    /** Records a start that granted these tools of the server {@code docs}. */
    private static void recorded(final PoreloContext context, final String... tools)
            throws Exception {
        RunPlace.record(
                context,
                TASK,
                null,
                TaskParts.withoutGate(false, false)
                        .granted(Map.of("docs", ToolRelease.of(Map.of("tools", List.of(tools))))));
    }

    /** Writes the task's sidecar, and its project's file with these releases. */
    static Path release(final PoreloContext context, final String task, final String tools)
            throws Exception {
        TaskIdentityFixture.record(context.paths(), task, "shop", "example", "0".repeat(64));
        Files.createDirectories(context.paths().tasks().containerState(task));
        final Path data = Files.createDirectories(context.paths().xdg().data());
        final Path file = data.resolve("project.yml");
        Files.writeString(
                file,
                """
                project: {name: shop, security_class: guarded}
                image: {from: "ubuntu:24.04"}
                mcp_servers: {docs: vendor-docs, more: vendor-more, bare: vendor-bare}
                tools: %s
                """
                        .formatted(tools));
        final Path projects = Files.createDirectories(data.resolve("projects"));
        Files.writeString(projects.resolve("shop"), file + "\n");
        return file;
    }

    @Test
    void aTaskWithoutARecordIsGrantedNothing() throws Exception {
        final PoreloContext context = context();
        release(context, TASK, "{docs: {tools: [read_a]}}");
        final CompletableFuture<Integer> served =
                CompletableFuture.supplyAsync(() -> serve(context, "--container", TASK));
        final Path token = dir.resolve("t");
        while (!Files.exists(token) || Files.size(token) == 0) {
            assertThat(served).as("%s", err).isNotDone();
            Thread.sleep(20);
        }

        assertThat(call(token, "read_a")).contains("-32602", "read_a", "not granted");
        assertThat(served.get()).isZero();
    }

    @Test
    void aServerWithoutAContainerOrWithARecordThatDoesNotReadIsNotServed() throws Exception {
        final PoreloContext context = context();
        assertThat(serve(context)).isEqualTo(2);
        assertThat(err.toString()).contains("--mcp-server needs --container");

        final Path state = Files.createDirectories(context.paths().tasks().containerState(TASK));
        Files.writeString(state.resolve(RunPlace.FILE), "no record");
        assertThat(serve(context, "--container", TASK)).isEqualTo(2);
        assertThat(err.toString()).contains("the task is given no right");
        assertThat(dir.resolve("t")).as("no token is published").doesNotExist();
    }

    /** Harm: who searches for a task by the name every other part writes misses its refusals. */
    @Test
    void aCallIsASpanWithTheContainersNameTheRefusedOneToo() throws Exception {
        assertThat(recorded(Map.of()).attributes())
                .containsEntry("mcp.method.name", "tools/call")
                .containsEntry("gen_ai.tool.name", "unknown")
                .containsEntry("porelo.target", "docs")
                .containsEntry("porelo.task", TASK)
                .containsEntry("error.type", "-32602");
    }

    @Test
    void aCallLinksTheTraceOfItsTask() throws Exception {
        final String trace = "00-11111111111111111111111111111111-2222222222222222-01";

        final FinishedSpan call = recorded(Map.of("TRACEPARENT", trace));

        assertThat(call.links()).containsExactly(trace);
        assertThat(call.traceId()).as("a trace of its own").isNotEqualTo(trace.substring(3, 35));
    }

    /** Serves one call with telemetry on, to a task that was granted nothing. */
    private FinishedSpan recorded(final Map<String, String> environment) throws Exception {
        final TelemetryInMemory telemetry =
                TelemetryInMemory.process(
                        "gateway",
                        "1",
                        environment,
                        new PrintStream(OutputStream.nullOutputStream()));
        final Telemetry before = RunningTelemetry.install(telemetry);
        final String traced =
                org.fuin.porelo.core.process.ServedTask.install(environment.get("TRACEPARENT"));
        try {
            aTaskWithoutARecordIsGrantedNothing();
        } finally {
            org.fuin.porelo.core.process.ServedTask.install(traced);
            RunningTelemetry.install(before);
        }
        assertThat(telemetry.spans()).as("the call, and no request").hasSize(1);
        return telemetry.spans().getFirst();
    }

    private PoreloContext context() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(
                        XdgPaths.of(
                                name ->
                                        switch (name) {
                                            case "XDG_STATE_HOME" ->
                                                    dir.resolve("state").toString();
                                            case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                            default -> null;
                                        },
                                dir),
                        dir.resolve("bin")),
                arguments -> 0);
    }

    private int serve(final PoreloContext context, final String... more) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(new StringWriter()));
        cmd.setErr(new PrintWriter(err, true));
        try {
            Files.createDirectories(dir.resolve("routes"));
        } catch (final java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
        final List<String> arguments = new ArrayList<>(List.of("vault", "serve"));
        arguments.addAll(List.of("--port", String.valueOf(port), "--task", "example"));
        arguments.addAll(List.of("--credential", "docs", "--auth-header", ""));
        arguments.addAll(List.of("--upstream", "https://127.0.0.1:1/mcp"));
        arguments.addAll(List.of("--token-file", dir.resolve("t").toString()));
        arguments.addAll(List.of("--pid-file", dir.resolve("p").toString()));
        arguments.addAll(List.of("--route-tokens", dir.resolve("routes").toString()));
        arguments.addAll(List.of("--mcp-journal", dir.resolve("j").toString()));
        arguments.addAll(List.of("--mcp-server", "docs", "--seconds", "5"));
        for (final String name : List.of("more", "bare")) {
            arguments.addAll(List.of("--mcp-server", name));
            arguments.addAll(List.of("--route", name + "=https://127.0.0.1:1/mcp|||"));
        }
        arguments.addAll(List.of(more));
        return cmd.execute(arguments.toArray(String[]::new));
    }

    /** Whether something listens at the broker's port. */
    private boolean listens() {
        try (SocketChannel open = SocketChannel.open(new InetSocketAddress("127.0.0.1", port))) {
            return open.isConnected();
        } catch (final java.io.IOException ex) {
            return false;
        }
    }

    private String call(final Path token, final String tool) throws Exception {
        final String body =
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"%s\"}}"
                        .formatted(tool);
        final String request =
                "POST / HTTP/1.1\r\nAuthorization: Bearer "
                        + Files.readString(token).strip()
                        + "\r\nContent-Type: application/json\r\nContent-Length: "
                        + body.length()
                        + "\r\n\r\n"
                        + body;
        try (SocketChannel channel = SocketChannel.open(new InetSocketAddress("127.0.0.1", port))) {
            channel.write(ByteBuffer.wrap(request.getBytes(StandardCharsets.UTF_8)));
            return new String(
                    Channels.newInputStream(channel).readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
