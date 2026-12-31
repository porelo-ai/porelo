package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.testing.KeptConnection;
import org.fuin.porelo.testing.RecordedHere;
import org.fuin.porelo.testing.TestCollector;
import org.fuin.porelo.wire.TaskMode;
import org.fuin.porelo.wire.TaskProfile;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The per-task daemon socket porelod serves a task's {@code porelo-mcp} on: only the methods the
 * project's signed file allows, the caller taken from the socket, and the file's limits on a start.
 */
class McpTaskSocketsTest {

    private static final String LEAD = "porelo-uc-lead";

    private static final String HEAD =
            "project:\n  name: \"uc\"\n  security_class: \"guarded\"\nimage:\n  from:"
                    + " \"ubuntu:24.04\"\n";

    private static final String SECTION =
            "mcp:\n"
                    + "  methods: [\"ProjectFileSchema\", \"Start\", \"Stop\"]\n"
                    + "  agents:\n"
                    + "    alpha:\n"
                    + "    beta: [\"small\"]\n"
                    + "  tasks: 1\n"
                    + "  minutes: 60\n";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    /** What a start the tests run themselves answers. */
    private static final StartAnswer ENDED = StartAnswer.builder().exitCode(0L).build();

    /** Holds preflight at the callback boundary after the start has reserved its place. */
    private static final class HeldStart implements TaskStarts.Started {
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger held = new AtomicInteger();
        private final CountDownLatch entered = new CountDownLatch(1);

        @Override
        public void with(
                final org.fuin.porelo.contracts.http.Caller caller,
                final StartRequest request,
                final org.fuin.porelo.contracts.http.Answers<? super WireRecord> replies)
                throws IOException {
            held.incrementAndGet();
            entered.countDown();
            try {
                if (!release.await(30, TimeUnit.SECONDS)) {
                    throw new IOException("the held start was not released");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("the held start was interrupted", ex);
            }
            replies.last(ENDED);
        }

        void letGo() {
            release.countDown();
        }
    }

    private McpTaskSockets sockets;

    @AfterEach
    void closeAll() {
        if (sockets != null) {
            sockets.close();
        }
    }

    private PoreloContext context(final String file) throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final Path project = dir.resolve("project.yml");
        Files.writeString(project, file);
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(dir.resolve("data/porelo/projects/uc"), project + "\n");
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        sockets = new McpTaskSockets(context);
        identity(context, LEAD, "uc", null);
        // As the lead's start records it: its own work, with every right its endpoint can carry.
        new RunPlace(
                        new TaskParts(
                                TaskParts.Workspace.OWN,
                                List.of(),
                                true,
                                Set.of(
                                        Right.PUSH,
                                        Right.REPLY,
                                        Right.START,
                                        Right.STOP,
                                        Right.DONE,
                                        Right.REPORT),
                                false),
                        null,
                        "lead")
                .writeTo(context.paths().tasks().containerState(LEAD));
        identity(context, "porelo-uc-child", "uc", null);
        return context;
    }

    private Path opened(final String file) throws IOException {
        context(file);
        return sockets.open(LEAD, "uc").orElseThrow();
    }

    /** A running task's ps row as podman lists it, with the id its identity records. */
    private static String row(final String task, final String project) {
        return row(task, project, "Up 4 minutes");
    }

    /** A stopped task's ps row, a task a start brings back. */
    private static String stopped(final String task, final String project) {
        return row(task, project, "Exited (0) 4 minutes ago");
    }

    private static String row(final String task, final String project, final String status) {
        return task
                + "\t"
                + status
                + "\t1700000000\t0\t"
                + project
                + "\tguarded\t"
                + project
                + "\t\t"
                + "a".repeat(64)
                + "\n";
    }

    private void child(final PoreloContext context, final String task, final String parent)
            throws IOException {
        made(context.paths().tasks().containerState(task), "alpha", null, parent);
        identity(context, task, task.startsWith("porelo-other-") ? "other" : "uc", null);
    }

    private static void identity(PoreloContext context, String task, String project, String logical)
            throws IOException {
        final Path state = context.paths().tasks().containerState(task);
        org.fuin.porelo.wire.Sidecar.recordId(state, "a".repeat(64));
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        project,
                        "guarded",
                        "/rules",
                        "/porelo",
                        state.toString(),
                        logical,
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        org.fuin.porelo.wire.Sidecar.NETWORK)
                .writeTo(state.resolve("sidecar.json"));
    }

    /** Writes a task's record where it is kept, as a start that made it with an agent wrote it. */
    private void made(final Path where, final String agent, final String model, final String parent)
            throws IOException {
        new TaskProfile(
                        TaskProfile.VERSION,
                        agent,
                        TaskMode.UNATTENDED,
                        "work",
                        null,
                        "2026-11-08T00:00:00Z",
                        "deny",
                        null,
                        null,
                        model,
                        null,
                        0,
                        parent)
                .writeTo(Files.createDirectories(where));
        final String task = where.getFileName().toString();
        // The parts a start through an endpoint gives a child that names none.
        new RunPlace(TaskParts.ownWork(), null, task).writeTo(where);
        identity(sockets.context(), task, "uc", null);
    }

    private static Map<String, Object> call(
            final Path socket, final String method, final Map<String, Object> parameters)
            throws IOException {
        try (DaemonClient client = new DaemonClient(socket)) {
            return client.call(method, parameters);
        }
    }

    private static void refused(
            final Path socket,
            final String method,
            final Map<String, Object> parameters,
            final String error,
            final Map<String, Object> said) {
        assertThatThrownBy(() -> call(socket, method, parameters))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> {
                            assertThat(ex.error()).isEqualTo(error);
                            // Numbers as text: the wire hands back the kind of number it read.
                            said.forEach(
                                    (key, value) ->
                                            assertThat(String.valueOf(ex.parameters().get(key)))
                                                    .as(key)
                                                    .isEqualTo(String.valueOf(value)));
                        });
    }

    @Test
    void aCallerCannotReadOrStopACrossProjectChildEvenWhenItsProfileNamesTheCaller()
            throws Exception {
        // A forged parent field cannot lend a different project's container or logs.
        final var context = context(HEAD + SECTION);
        child(context, "porelo-other-work", LEAD);
        for (boolean reading : List.of(false, true)) {
            assertThatThrownBy(() -> starts().own(Callers.task(LEAD), "porelo-other-work", reading))
                    .isInstanceOf(ContractException.class)
                    .hasMessageContaining("NotItsOwn");
        }
        final Path state = context.paths().tasks().containerState(LEAD);
        org.fuin.porelo.wire.Sidecar.recordId(
                context.paths().tasks().taskRecord(LEAD), "b".repeat(64));
        assertThatThrownBy(() -> starts().own(Callers.task(LEAD), LEAD, true))
                .isInstanceOf(ContractException.class)
                .hasMessageContaining("NotItsOwn");
    }

    @Test
    void anOldParentResumesAnEncodedChildByItsLogicalIdentity() throws Exception {
        // Reconstructing the old spelling bypasses the real child's parent check.
        final var context = context(HEAD + SECTION);
        final String actual = "porelo-uc_work";
        child(context, actual, "porelo-uc-other");
        final Path state = context.paths().tasks().containerState(actual);
        org.fuin.porelo.wire.Sidecar.recordId(state, "a".repeat(64));
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        "uc",
                        "guarded",
                        "/rules",
                        "/porelo",
                        state.toString(),
                        "work",
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        org.fuin.porelo.wire.Sidecar.NETWORK)
                .writeTo(state.resolve("sidecar.json"));
        runner.answering(
                "podman ps",
                actual
                        + "\tExited (0) 1 minute ago\t\t\tuc\tguarded\tr\t\t"
                        + "a".repeat(64)
                        + "\twork\n");
        final var endpoint =
                new org.fuin.porelo.core.project.McpEndpoint(
                        List.of("Start"), Map.of("alpha", List.of()), 2, 60, List.of());
        assertThatThrownBy(
                        () ->
                                starts().start(
                                                Callers.task(LEAD),
                                                endpoint,
                                                named("work", start("alpha", null, 30)),
                                                null,
                                                (caller, parameters, replies) -> {
                                                    throw new AssertionError(
                                                            "a sibling was started");
                                                }))
                .isInstanceOf(ContractException.class)
                .hasMessageContaining("NotItsOwn");
    }

    @Test
    void anOldParentCanResumeItsOwnEncodedChildAtTheRecordedName() throws Exception {
        // The real child's ownership and spelling must reach the shared launch unchanged.
        final var context = context(HEAD + SECTION);
        final String actual = "porelo-uc_work";
        child(context, actual, LEAD);
        identity(context, actual, "uc", "work");
        runner.answering(
                "podman ps",
                actual
                        + "\tExited (0) 1 minute ago\t\t\tuc\tguarded\tr\t\t"
                        + "a".repeat(64)
                        + "\twork\n");
        final var endpoint =
                new org.fuin.porelo.core.project.McpEndpoint(
                        List.of("Start"), Map.of("alpha", List.of()), 2, 60, List.of());
        final var selected = new java.util.ArrayList<String>();
        starts().start(
                        Callers.task(LEAD),
                        endpoint,
                        named("work", start("alpha", null, 30)),
                        null,
                        (caller, request, replies) -> selected.add(request.task()));
        assertThat(selected).containsExactly(actual);
        starts().own(Callers.task(LEAD), actual, false);
        starts().own(Callers.task(LEAD), actual, true);
    }

    @Test
    void anEncodedEndpointSurvivesDaemonRecreationWithoutReplacingALiveSocket() throws Exception {
        // A mounted inode must keep serving its owner when open is requested again.
        final var context = context(HEAD + SECTION);
        final String actual = "porelo-uc_work";
        final Path state = context.paths().tasks().containerState(actual);
        org.fuin.porelo.wire.Sidecar.recordId(state, "a".repeat(64));
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        "uc",
                        "guarded",
                        "/rules",
                        "/porelo",
                        state.toString(),
                        "work",
                        null,
                        null,
                        org.fuin.porelo.wire.LimitFactors.DEFAULT,
                        org.fuin.porelo.wire.Sidecar.NETWORK)
                .writeTo(state.resolve("sidecar.json"));
        final Path socket = sockets.open(actual, "uc").orElseThrow();
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(socket)))
                .isEqualTo("rwx------");
        final Object inode = Files.getAttribute(socket, "unix:ino");
        assertThat(call(socket, "ProjectFileSchema", Map.of())).isNotEmpty();
        sockets.open(actual, "uc");
        assertThat(Files.getAttribute(socket, "unix:ino")).isEqualTo(inode);
        sockets.close();
        sockets = new McpTaskSockets(context);
        final Path reopened = sockets.open(actual, "uc").orElseThrow();
        assertThat(reopened).isEqualTo(socket);
        assertThat(call(reopened, "ProjectFileSchema", Map.of())).isNotEmpty();
    }

    @Test
    void aTaskOfProjectPoreloUnderItsNewNameIsGivenItsSocket() throws Exception {
        // Refused by its beginning as no task's name, porelo_work's porelo-mcp had no daemon.
        final var context = context(HEAD + SECTION);
        final Path porelo = dir.resolve("porelo.yml");
        Files.writeString(porelo, HEAD.replace("\"uc\"", "\"porelo\"") + SECTION);
        Files.writeString(dir.resolve("data/porelo/projects/porelo"), porelo + "\n");
        identity(context, "porelo_work", "porelo", "work");

        final Path socket = sockets.open("porelo_work", "porelo").orElseThrow();

        assertThat(socket).isEqualTo(dir.resolve("run/porelo/mcp/porelo_work.daemon.sock"));
        assertThat(call(socket, "ProjectFileSchema", Map.of())).isNotEmpty();
    }

    @Test
    void aTaskCanMarkOnlyItselfDone() throws IOException {
        // Finishing a sibling, child or another project's task would hide somebody else's work.
        final PoreloContext context =
                context(HEAD + SECTION.replace("\"Stop\"", "\"Stop\", \"Done\""));
        child(context, "porelo-uc-child", LEAD);
        child(context, "porelo-uc-other", null);
        child(context, "porelo-other-work", LEAD);
        final Path socket = sockets.open(LEAD, "uc").orElseThrow();
        for (final String other :
                List.of("porelo-uc-child", "porelo-uc-other", "porelo-other-work", "../escape")) {
            refused(socket, "Done", Map.of("task", other), "NotItsOwn", Map.of());
            assertThat(context.paths().tasks().taskRecord(other).resolve("done")).doesNotExist();
        }
        call(socket, "Done", Map.of("task", LEAD));
        final Path record = context.paths().tasks().taskRecord(LEAD).resolve("done");
        assertThat(new org.fuin.porelo.app.taskstate.TaskDone(context.paths()).read(LEAD))
                .as("the default declaration still completes the task")
                .isNotNull()
                .satisfies(
                        ended -> {
                            assertThat(ended.outcome())
                                    .as("default outcome")
                                    .isEqualTo(org.fuin.porelo.app.taskstate.TaskDone.Outcome.DONE);
                            assertThat(ended.why()).as("default reason").isEmpty();
                        });
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(record)))
                .isEqualTo("rw-------");
        assertThat(record.startsWith(context.paths().messaging().mailbox(LEAD))).isFalse();
    }

    /** Writes the project's file anew, as a person editing it between two starts of a task. */
    private void rewrite(final String file) throws IOException {
        Files.writeString(dir.resolve("project.yml"), file);
    }

    /** Returns the method names a socket's description offers. */
    private static Set<String> offered(final Path socket) throws IOException {
        try (DaemonClient client = new DaemonClient(socket)) {
            return client.described();
        }
    }

    // Harm: an agent ends the start of another project by an id it guessed or was told.
    @Test
    void aTaskCannotEndAStartUnderWay() throws Exception {
        refused(
                opened(HEAD + SECTION),
                "StopStart",
                Map.of("id", "0".repeat(32)),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("StopStart")));
    }

    @Test
    void aMethodTakenFromTheFileIsNotFoundAfterTheNextOpenOnTheSameSocket() throws Exception {
        // A resumed task kept the methods its file allowed when its socket was first opened.
        final Path socket = opened(HEAD + SECTION);
        final Object inode = Files.getAttribute(socket, "unix:ino");
        rewrite(HEAD + SECTION.replace("\"Start\", ", ""));

        assertThat(sockets.open(LEAD, "uc")).contains(socket);

        refused(
                socket,
                "Start",
                Map.of(),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("Start")));
        assertThat(offered(socket))
                .containsExactly("HandInFetched", "Info", "ProjectFileSchema", "Stop");
        assertThat(Files.getAttribute(socket, "unix:ino"))
                .as("the mounted socket keeps its inode")
                .isEqualTo(inode);
    }

    @Test
    void aMethodAddedToTheFileAnswersAfterTheNextOpen() throws Exception {
        final Path socket = opened(HEAD + SECTION.replace("\"ProjectFileSchema\", ", ""));
        refused(
                socket,
                "ProjectFileSchema",
                Map.of(),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("ProjectFileSchema")));
        rewrite(HEAD + SECTION);

        sockets.open(LEAD, "uc");

        assertThat(call(socket, "ProjectFileSchema", Map.of())).containsKey("sections");
        assertThat(offered(socket)).contains("ProjectFileSchema");
    }

    @Test
    void aTasksCallHasATraceOfItsOwnThatOnlyLinksTheOneTheTaskSent() throws Exception {
        final String sent = "00-%s-%s-01".formatted("5".repeat(32), "6".repeat(16));
        try (RecordedHere recorded = new RecordedHere()) {
            final Path socket = opened(HEAD + SECTION);
            try (DaemonClient client = new DaemonClient(socket)) {
                client.traced("Info", Map.of(), sent, "vendor=marker-value");
                // A call is measured after its answer; the connection's next call starts later.
                client.call("Info", Map.of());
            }

            final var served = recorded.finished(DaemonClient.path("Info"));
            assertThat(served.traceId())
                    .as("a task chooses what it sends, so it joins no trace with it")
                    .isNotEqualTo("5".repeat(32));
            assertThat(served.parentId()).isNull();
            assertThat(served.links()).containsExactly(sent);
            assertThat(served.attributes()).containsEntry("porelo.task", LEAD);
            assertThat(recorded.measures())
                    .as("no measure names a task")
                    .isNotEmpty()
                    .allSatisfy(
                            each -> assertThat(each.attributes()).doesNotContainKey("porelo.task"));
            assertThat(recorded.spans() + " " + recorded.measures()).doesNotContain("marker-value");
        }
    }

    @Test
    void aTasksTracestateReachesNoCollector() throws Exception {
        // Read from the bytes sent: a recorded link shows its traceparent alone.
        final String sent = "00-%s-%s-01".formatted("5".repeat(32), "6".repeat(16));
        try (TestCollector collector = new TestCollector();
                Telemetry telemetry = Telemetry.service("porelod", "1", collector.settings())) {
            final Telemetry before = RunningTelemetry.install(telemetry);
            try {
                final Path socket = opened(HEAD + SECTION);
                try (DaemonClient client = new DaemonClient(socket)) {
                    client.traced("Info", Map.of(), sent, "vendor=marker-value");
                    // A call's span ends after its answer; the connection's next call starts later.
                    client.call("Info", Map.of());
                }
                sockets.close();
            } finally {
                RunningTelemetry.install(before);
            }
            telemetry.close();

            assertThat(collector.received())
                    .as("the call was sent, with the link and without the rest")
                    .contains(DaemonClient.path("Info"), "U".repeat(16))
                    .doesNotContain("marker-value", "vendor");
        }
    }

    @Test
    void everyMethodTheFileDoesNotNameAnswersNotFound() throws Exception {
        // Each method is registered and refused at the call: one the check missed would answer.
        final Path socket = opened(HEAD + SECTION);
        final Set<String> allowed =
                Set.of("HandInFetched", "Info", "ProjectFileSchema", "Start", "Stop");

        for (final String method : DaemonDocument.markers().keySet()) {
            if (!allowed.contains(method)) {
                refused(
                        socket,
                        method,
                        Map.of(),
                        "MethodNotFound",
                        Map.of("method", DaemonClient.path(method)));
            }
        }
    }

    @Test
    void aFileWhoseSectionIsGoneTakesTheSocketAwayAtTheNextOpen() throws Exception {
        final Path socket = opened(HEAD + SECTION);
        rewrite(HEAD);

        assertThat(sockets.open(LEAD, "uc")).isEmpty();
        assertThat(socket).doesNotExist();
    }

    @Test
    void aSectionRefusedOnTheNextOpenLeavesTheServedSocketAsItWas() throws Exception {
        final Path socket = opened(HEAD + SECTION);
        rewrite(HEAD + SECTION.replace("\"Stop\"]", "\"Stop\", \"Panic\"]"));

        assertThatThrownBy(() -> sockets.open(LEAD, "uc")).isInstanceOf(IOException.class);

        assertThat(call(socket, "ProjectFileSchema", Map.of())).containsKey("sections");
        assertThat(offered(socket))
                .containsExactly("HandInFetched", "Info", "ProjectFileSchema", "Start", "Stop");
    }

    @Test
    void aProjectWhoseFileHasNoSectionGetsNoSocket() throws IOException {
        context(HEAD);

        assertThat(sockets.open(LEAD, "uc")).isEmpty();
        assertThat(dir.resolve("run/porelo/mcp")).doesNotExist();
    }

    @Test
    void theSocketLiesInAPrivateDirectoryAndGoesWithClose() throws IOException {
        final Path socket = opened(HEAD + SECTION);

        assertThat(socket).isEqualTo(dir.resolve("run/porelo/mcp/" + LEAD + ".daemon.sock"));
        assertThat(socket).exists();
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(socket.getParent())))
                .isEqualTo("rwx------");

        sockets.close(LEAD);

        assertThat(socket).doesNotExist();
    }

    @Test
    void aStaleSocketIsReplaced() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);
        final Path stale = context.paths().daemonSocket().resolveSibling("mcp");
        Files.createDirectories(stale);
        Files.setPosixFilePermissions(stale, PosixFilePermissions.fromString("rwx------"));
        // A socket whose daemon ended without taking its file away.
        final Path left = stale.resolve(LEAD + ".daemon.sock");
        try (var gone =
                java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX)) {
            gone.bind(java.net.UnixDomainSocketAddress.of(left));
        }
        assertThat(left).exists();

        final Path socket = sockets.open(LEAD, "uc").orElseThrow();

        assertThat(call(socket, "ProjectFileSchema", Map.of())).containsKey("sections");
    }

    /** A file that names every method and refuses none, counting what each call asks of it. */
    private static final class EveryMethod implements McpTaskSockets.EndpointPolicy {
        final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public List<String> refusals(final List<String> methods) {
            return List.of();
        }

        @Override
        public boolean allows(
                final org.fuin.porelo.core.project.McpEndpoint endpoint, final String method) {
            asked.add(method);
            return true;
        }
    }

    /** The calls of the daemon that are the person's alone, whatever a task's file names. */
    private static Set<String> owners() {
        final Set<String> owners = new TreeSet<>();
        DaemonDocument.markers()
                .forEach(
                        (name, marker) -> {
                            if (marker.isPresent()) {
                                owners.add(name);
                            }
                        });
        // The task's own: whoever holds a socket is told who answers, and a task signs as itself
        // and takes in what it fetched.
        owners.remove("Info");
        owners.removeAll(org.fuin.porelo.app.task.TaskMethodRights.TASK_ONLY);
        return owners;
    }

    /** Opens the lead's socket over a file that names {@code methods} and refuses none. */
    private Path openedNamingAll(final EveryMethod policy, final String methods)
            throws IOException {
        final PoreloContext context = context(HEAD + SECTION);
        sockets =
                new McpTaskSockets(
                        context,
                        org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                        ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                        policy);
        rewrite(HEAD + SECTION.replace("[\"ProjectFileSchema\", \"Start\", \"Stop\"]", methods));
        return sockets.open(LEAD, "uc").orElseThrow();
    }

    @Test
    void everyMethodRegisteredForThePersonIsNotFoundToATaskAndNeverRuns() throws IOException {
        final EveryMethod policy = new EveryMethod();
        Path socket = openedNamingAll(policy, "[\"Start\"]");
        final Set<String> owners = owners();
        assertThat(owners)
                .as("the person's methods a task's socket holds")
                .contains("LiftStartsHold", "HostIdentityRead", "VaultClear");
        // Named in the task's own file, as a file the daemon would refuse could name them.
        sockets.close(LEAD);
        socket =
                openedNamingAll(
                        policy,
                        owners.stream()
                                .map(name -> "\"" + name + "\"")
                                .collect(java.util.stream.Collectors.joining(", ", "[", "]")));
        policy.asked.clear();

        final Map<String, String> answered = new java.util.TreeMap<>();
        for (final String method : owners) {
            try {
                call(socket, method, Map.of());
                answered.put(method, "a reply");
            } catch (ContractException ex) {
                if (!"MethodNotFound".equals(ex.error())
                        || !DaemonClient.path(method).equals(ex.parameters().get("method"))) {
                    answered.put(method, ex.error() + " " + ex.parameters());
                }
            }
        }
        assertThat(answered).as("each is answered as a method the file does not name").isEmpty();
        assertThat(policy.asked)
                .as("refused before the file is asked for it, so before anything runs")
                .doesNotContainAnyElementsOf(owners);
        policy.asked.clear();
        final Path asked = socket;
        org.assertj.core.api.Assertions.catchThrowable(() -> call(asked, "Start", Map.of()));
        assertThat(policy.asked)
                .as("a method a task may call reaches the file, so the check is not a blanket one")
                .contains("Start");
    }

    // Harm: an agent takes files out of another task, or says itself that the person was reminded.
    @Test
    void aTaskTakesNoFileOutOfItselfOrAnotherAndListsNone() throws IOException {
        final Path socket = openedNamingAll(new EveryMethod(), "[\"TakeOut\", \"FilesOf\"]");

        for (final String task : List.of(LEAD, "porelo-uc-other")) {
            refused(
                    socket,
                    "TakeOut",
                    Map.of("task", task, "path", "/workspace/x", "accepted", true, "offset", 0),
                    "MethodNotFound",
                    Map.of("method", DaemonClient.path("TakeOut")));
            refused(
                    socket,
                    "FilesOf",
                    Map.of("task", task),
                    "MethodNotFound",
                    Map.of("method", DaemonClient.path("FilesOf")));
        }
        assertThat(offered(socket)).doesNotContain("TakeOut", "FilesOf");
    }

    // Harm: an agent clears or removes the person's projects, restores or deletes a backup, trusts
    // a host key or changes 'default' through its own socket, even where its file names the method.
    @Test
    void aTaskIsRefusedEveryProjectMethodButTheFourItMayRead() throws IOException {
        final Set<String> forTasks =
                Set.of("Projects", "WatchProjects", "ProjectFileSchema", "ProviderModels");
        final Set<String> ownersOnly =
                Set.of(
                        "AllowSettings",
                        "FirstStart",
                        "ConfirmFirstStart",
                        "HostKeys",
                        "TrustHostKey",
                        "TakeProject",
                        "SyncUpstream",
                        "Backups",
                        "RestoreBackup",
                        "DeleteBackup",
                        "DefaultRepositories",
                        "AddToDefault",
                        "RemoveFromDefault",
                        "NamedDefaultRepositories",
                        "LeaveDefault",
                        "ProposeProject",
                        "TakeProposal",
                        "Prune",
                        "RemoveProject",
                        "Clear",
                        "DeployKey",
                        "CheckProjectFile",
                        "ForgeRepositories",
                        "ForgeRepositoriesPage",
                        "RepositoryBranches",
                        "RepositoryBranchesPage",
                        "Subtrees",
                        "KeepSubtreeSource",
                        "ForgetSubtreeSource",
                        "PullSubtrees");
        final Set<String> part = new TreeSet<>();
        for (final var operation : org.fuin.porelo.contracts.daemon.projects.Operation.values()) {
            part.add(operation.call());
        }
        // The list of the projects is a call of the tasks' contract.
        part.add("Projects");
        final Set<String> named = new TreeSet<>(forTasks);
        named.addAll(ownersOnly);
        assertThat(ownersOnly).hasSize(30);
        assertThat(part).as("the project part's methods").isEqualTo(named);

        final EveryMethod policy = new EveryMethod();
        final Path socket =
                openedNamingAll(
                        policy,
                        part.stream()
                                .map(name -> "\"" + name + "\"")
                                .collect(java.util.stream.Collectors.joining(", ", "[", "]")));
        assertThat(owners())
                .as("the person's methods on a task's socket")
                .containsAll(ownersOnly)
                .doesNotContainAnyElementsOf(forTasks);
        policy.asked.clear();

        for (final String method : ownersOnly) {
            refused(
                    socket,
                    method,
                    Map.of(),
                    "MethodNotFound",
                    Map.of("method", DaemonClient.path(method)));
        }
        assertThat(policy.asked)
                .as("no one of them was asked of the file")
                .doesNotContainAnyElementsOf(ownersOnly);

        final Map<String, String> notFound = new java.util.TreeMap<>();
        for (final String method : forTasks) {
            try {
                call(socket, method, Map.of());
            } catch (ContractException ex) {
                if ("MethodNotFound".equals(ex.error())) {
                    notFound.put(method, String.valueOf(ex.parameters()));
                }
            }
        }
        assertThat(notFound).as("each the file names reaches its handler").isEmpty();
        assertThat(policy.asked).as("each was asked of the file").containsAll(forTasks);
    }

    @Test
    void aStreamedCallOfThePersonsMethodFromATaskIsOneNotFoundAndNothingElse() throws Exception {
        final EveryMethod policy = new EveryMethod();
        final Path socket = openedNamingAll(policy, "[\"Watch\", \"WatchPrompts\"]");
        final String method = owners().iterator().next();

        try (KeptConnection task = new KeptConnection(socket)) {
            assertThat(task.ask(method, Map.of(), "text/event-stream"))
                    .containsEntry("error", "MethodNotFound");
            assertThat(task.saysMore()).as("the error, and nothing after it").isFalse();
        }
        assertThat(policy.asked).as("it was not asked of the file").doesNotContain(method);
    }

    @Test
    void fieldsNamingACallerTaskOrProjectNeverChangeWhoCalls() throws IOException {
        final Path socket = opened(HEAD + SECTION.replace("\"Stop\"]", "\"Stop\", \"Report\"]"));
        final String child = "porelo-uc-child";
        final Map<String, Object> asChild = new java.util.HashMap<>();
        asChild.put("caller", child);
        asChild.put("parent", child);
        asChild.put("project", "uc");
        asChild.put("kind", "note");
        asChild.put("text", "words");

        final Map<String, Object> forChild = new java.util.HashMap<>(asChild);
        forChild.put("task", child);
        refused(socket, "Report", forChild, "NotItsOwn", Map.of("task", child));
        final Map<String, Object> forItself = new java.util.HashMap<>(asChild);
        forItself.put("task", LEAD);
        // Past the check that it reports for itself: only then is a field it may not send named.
        refused(socket, "Report", forItself, "InvalidParameter", Map.of("parameter", "caller"));
    }

    @Test
    void aConnectionToAClosedSocketOrAGoneTasksReachesNothingAfterwards() throws Exception {
        final Path socket = opened(HEAD + SECTION + "signed: [ledger]\n");
        final Path state = sockets.context().paths().tasks().containerState(LEAD);
        final Map<String, Object> sign =
                Map.of("service", "ledger", "bytes", requestForm("ledger"));

        // Closed, and a new task of the same name opened: the old connection sends later.
        try (var old = new KeptConnection(socket)) {
            assertThat(old.describe()).as("answered while open").isNotNull();
            sockets.close(LEAD);
            org.fuin.porelo.wire.Sidecar.recordId(state, "c".repeat(64));
            final Path again = sockets.open(LEAD, "uc").orElseThrow();

            assertThat(old.ask("SignFor", sign, "application/json"))
                    .as("a connection to the closed socket is answered nothing")
                    .isNull();
            try (var fresh = new KeptConnection(again)) {
                assertThat(fresh.describe())
                        .as("the new task's socket answers")
                        .isNotNull()
                        .doesNotContainKey("error");
            }
        }

        // Never closed, and the name taken by another container: neither the old connection nor
        // the socket answers for the new one.
        try (var old = new KeptConnection(socket)) {
            assertThat(old.describe()).as("answered before").isNotNull();
            org.fuin.porelo.wire.Sidecar.recordId(state, "d".repeat(64));

            assertThat(old.ask("SignFor", sign, "application/json"))
                    .as("a container gone is answered nothing")
                    .isNull();
        }
        try (var late = new KeptConnection(socket)) {
            assertThat(late.describe())
                    .as("nor is a connection made to its socket after the container went")
                    .isNull();
        }
        final Path replaced = sockets.open(LEAD, "uc").orElseThrow();
        try (var fresh = new KeptConnection(replaced)) {
            assertThat(fresh.describe())
                    .as("opened again, the new container's socket answers")
                    .isNotNull()
                    .doesNotContainKey("error");
        }
    }

    @Test
    void aContainerRecordedAfterItsSocketOpenedIsAnsweredOnIt() throws Exception {
        context(HEAD + SECTION);
        final String task = "porelo-uc-fresh";
        try (var lease =
                new org.fuin.porelo.app.taskstate.TaskReservations(sockets.context())
                        .reserve("uc", "fresh", task, "first")) {
            // A start opens the socket for its container's mount before it creates the container:
            // no id is recorded yet.
            final Path socket = sockets.open(task, "uc").orElseThrow();
            try (var early = new KeptConnection(socket)) {
                assertThat(early.describe()).as("answered before the create").isNotNull();
                // Then the create records the new container's id, as the start does.
                identity(sockets.context(), task, "uc", null);
                lease.created("a".repeat(64));

                assertThat(early.describe())
                        .as("the new container's calls are answered, on a connection made before")
                        .isNotNull()
                        .doesNotContainKey("error");
                // A resume opens it again for the container it now records: the same socket.
                assertThat(sockets.open(task, "uc")).contains(socket);
                assertThat(early.describe()).as("and after the resume").isNotNull();
            }
            try (var late = new KeptConnection(socket)) {
                assertThat(late.describe()).as("on a connection made after the create").isNotNull();
            }
        }
    }

    @Test
    void aSocketOpenedBeforeItsContainerAnswersNothingOnceItsStartGaveTheNameUp() throws Exception {
        context(HEAD + SECTION);
        final String task = "porelo-uc-fresh";
        try (var lease =
                new org.fuin.porelo.app.taskstate.TaskReservations(sockets.context())
                        .reserve("uc", "fresh", task, "first")) {
            final Path socket = sockets.open(task, "uc").orElseThrow();
            try (var held = new KeptConnection(socket)) {
                assertThat(held.describe())
                        .as("answered while its start holds the name")
                        .isNotNull();
            }
            assertThat(lease.withdraw()).as("the start gave the name up").isTrue();

            try (var after = new KeptConnection(socket)) {
                assertThat(after.describe())
                        .as("no task is reserved or found under the name: nothing is answered")
                        .isNull();
            }
        }
    }

    @Test
    void aNameRegisteredNowhereIsNotFoundToATaskAsToTheOwner() throws IOException {
        final Path socket = opened(HEAD + SECTION);

        try (KeptConnection task = new KeptConnection(socket)) {
            assertThat(task.ask("NoSuchMethod", Map.of(), "application/json"))
                    .as("an answer, not an ended connection")
                    .containsEntry("error", "MethodNotFound")
                    .containsEntry(
                            "parameters", Map.of("method", DaemonClient.path("NoSuchMethod")));
        }
    }

    @Test
    void theDescriptionOfATasksSocketNamesNoMethodItsTaskCannotCall() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);
        // The file's own per-call rule; its refusal at the open is left out, so the file can name
        // a method of the person's.
        final McpTaskSockets.EndpointPolicy fileAlone =
                new McpTaskSockets.EndpointPolicy() {
                    @Override
                    public List<String> refusals(final List<String> methods) {
                        return List.of();
                    }

                    @Override
                    public boolean allows(
                            final org.fuin.porelo.core.project.McpEndpoint endpoint,
                            final String method) {
                        return org.fuin.porelo.app.task.TaskMethodRights.fileAllows(
                                endpoint, method);
                    }
                };
        sockets =
                new McpTaskSockets(
                        context,
                        org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                        ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                        fileAlone);
        rewrite(
                HEAD
                        + SECTION.replace(
                                "[\"ProjectFileSchema\", \"Start\", \"Stop\"]",
                                "[\"ProjectFileSchema\", \"VaultClear\"]"));

        final Path socket = sockets.open(LEAD, "uc").orElseThrow();

        assertThat(offered(socket))
                .as("the file names both; the task may call only the one")
                .contains("ProjectFileSchema")
                .doesNotContain("VaultClear");
    }

    @Test
    void aStartNamingACallerParentAndProjectIsAChildOfTheSocketsTask() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);
        final Map<String, Object> asked = start("alpha", null, 30);
        asked.put("caller", "porelo-other-x");
        asked.put("parent", "porelo-uc-other");
        asked.put("project", "uc");

        assertThat(
                        StartCalls.request(
                                        asked,
                                        context,
                                        new org.fuin.porelo.contracts.http.Caller.Task("uc", LEAD))
                                .parent())
                .as("the socket's task, whatever the fields say")
                .isEqualTo(LEAD);
        assertThat(StartCalls.request(asked, context, Callers.PERSON).parent())
                .as("the owner's start has no parent, whatever the fields say")
                .isNull();
    }

    @Test
    void releaseAsTheDaemonRegistersItNamingItsCallersIsHeldToTheFile() throws IOException {
        // Release names its callers; on a task's socket it is still asked of the file first.
        final Path socket = opened(HEAD + SECTION);

        refused(
                socket,
                "Release",
                Map.of("task", LEAD, "id", "m-1", "refuse", true),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("Release")));
    }

    @Test
    void aMethodNotAllowedIsNotFoundWhileAnAllowedOneAnswers() throws IOException {
        final Path socket = opened(HEAD + SECTION);

        assertThat(call(socket, "ProjectFileSchema", Map.of())).containsKey("sections");
        refused(
                socket,
                "Projects",
                Map.of(),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("Projects")));
        refused(
                socket,
                "Panic",
                Map.of(),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("Panic")));
        // What is open at a place is the person's service's to read, never a task's.
        refused(
                socket,
                "ReviewOpen",
                Map.of("project", "uc", "place", Map.of("gatePush", Map.of("name", "lead"))),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("ReviewOpen")));
    }

    @Test
    void whatTheDaemonOffersAndProtectsIsNeverAskedThroughATasksSocket() throws IOException {
        final Path socket = opened(HEAD + SECTION);

        refused(
                socket,
                "Describe",
                Map.of(),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("Describe")));
        assertThat(TaskRightsPolicy.refusals(List.of("Describe")))
                .as("a task's section naming it is refused")
                .singleElement()
                .satisfies(refusal -> assertThat(refusal).contains("is never offered to MCP"));
    }

    @Test
    void describeIsTheOwnersAloneOnATasksSocketEvenWhereItsFileNamesIt() throws IOException {
        // The policy refuses nothing, so what refuses is Describe's own Allowed.OWNER.
        final EveryMethod policy = new EveryMethod();
        final Path socket = openedNamingAll(policy, "[\"Describe\", \"Start\"]");
        policy.asked.clear();

        assertThat(owners())
                .as("registered on the task's socket for the owner")
                .contains("Describe");
        refused(
                socket,
                "Describe",
                Map.of(),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("Describe")));
        assertThat(policy.asked)
                .as("refused before the file is asked for it")
                .doesNotContain("Describe");
    }

    @Test
    void theSignatureForAServiceIsCarriedOnlyWhereTheFileListsAService() throws Exception {
        final Path without = opened(HEAD + SECTION);
        assertThat(offered(without)).doesNotContain("SignFor");
        refused(
                without,
                "SignFor",
                Map.of("service", "ledger", "bytes", requestForm("ledger")),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("SignFor")));

        rewrite(HEAD + SECTION + "signed: [ledger]\n");
        sockets.open(LEAD, "uc");

        assertThat(offered(without)).contains("SignFor");
        // Reached, and refused for want of the task's certified key: no vault here holds one.
        assertThatThrownBy(
                        () ->
                                call(
                                        without,
                                        "SignFor",
                                        Map.of(
                                                "service",
                                                "ledger",
                                                "bytes",
                                                requestForm("ledger"))))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> {
                            assertThat(ex.error()).isEqualTo("TaskUncertified");
                            assertThat(String.valueOf(ex.parameters().get("reason")))
                                    .contains("key cannot be read");
                        });

        // Taken from the file, it goes from the served socket at the next open.
        rewrite(HEAD + SECTION);
        sockets.open(LEAD, "uc");

        assertThat(offered(without)).doesNotContain("SignFor");
        refused(
                without,
                "SignFor",
                Map.of("service", "ledger", "bytes", requestForm("ledger")),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("SignFor")));
    }

    // Harm: a task is told of a tool every call of which is refused, or not of one it may call.
    @Test
    void aTasksSocketAnswersWhichOperationsItMayCallNow() throws Exception {
        final String released =
                HEAD
                        + "signed: [ledger, audit]\ntools:\n  ledger:\n    tools: [getPage,"
                        + " setTitle]\n    access: read\n    prompts:\n      names: [review]\n";
        final Path socket = opened(released);
        final Path state = sockets.context().paths().tasks().containerState(LEAD);
        RunPlace.recordParts(
                state,
                new TaskParts(
                        TaskParts.Workspace.OWN,
                        List.of(),
                        false,
                        Set.of(),
                        false,
                        Map.of(
                                "ledger",
                                org.fuin.porelo.core.project.ToolRelease.of(
                                        Map.of(
                                                "tools",
                                                List.of("getPage", "dropPage"),
                                                "access",
                                                "read")))));
        final Map<String, Object> read =
                Map.of("name", "listPages", "kind", "tool", "access", "read");
        final Map<String, Object> asked =
                Map.of(
                        "service",
                        "ledger",
                        "operations",
                        List.of(
                                Map.of("name", "getPage", "kind", "tool"),
                                Map.of("name", "setTitle", "kind", "tool"),
                                Map.of("name", "dropPage", "kind", "tool"),
                                read,
                                Map.of("name", "addPage", "kind", "tool", "access", "write"),
                                Map.of("name", "review", "kind", "prompt"),
                                Map.of("kind", "sampling")));

        assertThat(granted(socket, asked)).containsExactly("getPage", "listPages");
        assertThat(call(socket, "ToolsGranted", asked))
                .as("each as it was asked, its kind with it")
                .isEqualTo(
                        Map.of(
                                "granted",
                                List.of(Map.of("name", "getPage", "kind", "tool"), read)));

        // Fewer released: the next question is answered by the file as it reads now.
        rewrite(released.replace("getPage, ", "").replace("    access: read\n", ""));
        assertThat(granted(socket, asked)).isEmpty();
        rewrite(released);

        assertThat(
                        granted(
                                socket,
                                Map.of(
                                        "service",
                                        "audit",
                                        "operations",
                                        List.of(Map.of("name", "getPage", "kind", "tool")))))
                .as("a listed service without an entry")
                .isEmpty();
        refused(
                socket,
                "ToolsGranted",
                Map.of("service", "other", "operations", List.of()),
                "ServiceNotSigned",
                Map.of("service", "other"));
        refused(
                socket,
                "ToolsGranted",
                Map.of("service", "ledger", "operations", List.of(Map.of("kind", "tool"))),
                "InvalidParameter",
                Map.of("parameter", "operations"));

        refused(
                socket,
                "ToolsGranted",
                Map.of(
                        "service",
                        "ledger",
                        "operations",
                        List.of(Map.of("name", "getPage", "kind", "sampling"))),
                "InvalidParameter",
                Map.of("parameter", "operations"));

        rewrite("project: [unclosed\n");
        refused(
                socket,
                "ToolsGranted",
                asked,
                "CheckImpossible",
                Map.of(
                        "reason",
                        "listingUnreadable",
                        "detail",
                        "the project's file cannot be read"));
        rewrite(released);
        Files.writeString(state.resolve(RunPlace.FILE), "{ not a record");
        refused(
                socket,
                "ToolsGranted",
                asked,
                "CheckImpossible",
                Map.of(
                        "reason",
                        "listingUnreadable",
                        "detail",
                        "this task's record cannot be read"));
    }

    // Harm: a bridge offers a prompt the person granted nobody, since a tool has its name.
    @Test
    void aToolAndAPromptOfOneNameAreAnsweredApart() throws Exception {
        final Path socket =
                opened(
                        HEAD
                                + "signed: [ledger]\ntools:\n  ledger:\n    tools: [review]\n"
                                + "    prompts:\n      names: [review]\n");
        RunPlace.recordParts(
                sockets.context().paths().tasks().containerState(LEAD),
                new TaskParts(
                        TaskParts.Workspace.OWN,
                        List.of(),
                        false,
                        Set.of(),
                        false,
                        Map.of(
                                "ledger",
                                org.fuin.porelo.core.project.ToolRelease.of(
                                        Map.of("tools", List.of("review"))))));
        final Map<String, Object> tool = Map.of("name", "review", "kind", "tool");
        final Map<String, Object> prompt = Map.of("name", "review", "kind", "prompt");

        assertThat(
                        call(
                                socket,
                                "ToolsGranted",
                                Map.of("service", "ledger", "operations", List.of(prompt, tool))))
                .as("the tool alone was granted")
                .isEqualTo(Map.of("granted", List.of(tool)));
    }

    @Test
    void whichOperationsATaskMayCallIsAnsweredOnlyWhereTheFileListsAService() throws Exception {
        final Path socket = opened(HEAD + SECTION);

        assertThat(offered(socket)).doesNotContain("ToolsGranted");
        refused(
                socket,
                "ToolsGranted",
                Map.of("service", "ledger", "operations", List.of()),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("ToolsGranted")));
        assertThat(TaskRightsPolicy.refusals(List.of("ToolsGranted")))
                .as("no file's methods can name it")
                .isNotEmpty();
    }

    private static List<Object> granted(final Path socket, final Map<String, Object> asked)
            throws IOException {
        return ((List<?>) call(socket, "ToolsGranted", asked).get("granted"))
                .stream().<Object>map(each -> ((Map<?, ?>) each).get("name")).toList();
    }

    @Test
    void aFileWithSignedAndNoMcpSectionGivesTheSocketTheSignatureAlone() throws Exception {
        final Path socket = opened(HEAD + "signed: [ledger]\n");

        assertThat(offered(socket)).contains("SignFor").doesNotContain("List");
        // Reached, and refused for want of the task's certified key: no vault here holds one.
        assertThatThrownBy(
                        () ->
                                call(
                                        socket,
                                        "SignFor",
                                        Map.of(
                                                "service",
                                                "ledger",
                                                "bytes",
                                                requestForm("ledger"))))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> assertThat(ex.error()).isEqualTo("TaskUncertified"));
        refused(
                socket,
                "List",
                Map.of("project", "uc"),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("List")));
        refused(
                socket,
                "SignFor",
                Map.of("service", "other", "bytes", requestForm("other")),
                "ServiceNotSigned",
                Map.of("service", "other"));
    }

    @Test
    void aServiceTheFileDoesNotListIsRefusedAsNotSignedAndOneOfAnotherShapeAsInvalid()
            throws Exception {
        final Path socket = opened(HEAD + SECTION + "signed: [ledger]\n");

        refused(
                socket,
                "SignFor",
                Map.of("service", "other", "bytes", requestForm("other")),
                "ServiceNotSigned",
                Map.of("service", "other"));
        // The shape is judged first, so a name that is no service's is no list lookup.
        for (final String shape : new String[] {"Ledger", "", "led ger", "a".repeat(33)}) {
            refused(
                    socket,
                    "SignFor",
                    Map.of("service", shape, "bytes", requestForm("ledger")),
                    "InvalidParameter",
                    Map.of("parameter", "service"));
        }
    }

    @Test
    void theSignatureIsRefusedForBytesThatAreNoRequestFormOfThatService() throws Exception {
        final Path socket = opened(HEAD + SECTION + "signed: [ledger, audit]\n");
        final String commit =
                java.util.Base64.getEncoder()
                        .encodeToString("tree 1\n\nfix\n".getBytes(StandardCharsets.UTF_8));

        refused(
                socket,
                "SignFor",
                Map.of("service", "ledger", "bytes", commit),
                "InvalidParameter",
                Map.of("parameter", "bytes"));
        refused(
                socket,
                "SignFor",
                Map.of("service", "ledger", "bytes", "not base64!"),
                "InvalidParameter",
                Map.of("parameter", "bytes"));
        // Another listed service's label is no form of this one.
        refused(
                socket,
                "SignFor",
                Map.of("service", "ledger", "bytes", requestForm("audit")),
                "InvalidParameter",
                Map.of("parameter", "bytes"));
    }

    @Test
    void aSectionNamingTheSignatureAmongItsMethodsIsRefused() throws IOException {
        // It is porelo-mcp's own call, carried by the file's signed list alone, never a tool an
        // agent names.
        assertThat(TaskRightsPolicy.refusals(List.of("List", "SignFor")))
                .singleElement()
                .asString()
                .contains("'SignFor'")
                .contains("never an agent's tool");
        context(HEAD + SECTION.replace("\"Stop\"]", "\"Stop\", \"SignFor\"]"));

        assertThatThrownBy(() -> sockets.open(LEAD, "uc"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("'SignFor'");
    }

    /** A request form's head: the label and its zero byte, as porelo-mcp begins every one. */
    private static String requestForm(final String service) {
        return java.util.Base64.getEncoder()
                .encodeToString(org.fuin.porelo.app.task.ServiceSigner.prefix(service));
    }

    @Test
    void theDocumentIsTheDaemonsCutDownToTheAllowedCalls() throws IOException {
        final Path socket = opened(HEAD + SECTION);

        final Map<String, Object> cut;
        try (DaemonClient client = new DaemonClient(socket)) {
            cut = client.document();
        }

        assertThat(offered(socket))
                .containsExactly("HandInFetched", "Info", "ProjectFileSchema", "Start", "Stop");
        final String text = Json.write(cut);
        assertThat(text).doesNotContain(DaemonClient.path("Panic"));
        final Map<?, ?> types = (Map<?, ?>) ((Map<?, ?>) cut.get("components")).get("schemas");
        final Matcher used =
                Pattern.compile("#/components/schemas/([A-Za-z0-9._-]+)").matcher(text);
        final Set<String> named = new TreeSet<>();
        while (used.find()) {
            named.add(used.group(1));
        }
        assertThat(named).as("types the allowed calls use").isNotEmpty();
        assertThat(types.keySet().stream().map(String::valueOf))
                .as("every type a call uses is kept, so it parses whole")
                .containsAll(named);
    }

    @Test
    void aTaskMcpStartCannotDrawAKeyFromAStockOrGiveACallerKey() throws Exception {
        final Path socket = opened(HEAD + SECTION);
        for (final String key : List.of("certifiedAhead", "callerKey")) {
            final Map<String, Object> parameters = start("alpha", null, 30);
            parameters.put(key, "nightly");

            refused(socket, "Start", parameters, "ParameterNotAllowed", Map.of("parameter", key));
        }

        assertNothingStarted();
        assertThat(org.fuin.porelo.app.task.ChildStartAdmission.PARAMETERS)
                .doesNotContain("certifiedAhead", "callerKey");
    }

    @Test
    void aTaskMcpStartCannotCreateAReadOnlyTaskOrGiveItAGate() throws Exception {
        final Path socket = opened(HEAD + SECTION);
        final Map<String, Object> parameters = start("alpha", null, 30);
        parameters.put("readOnly", true);

        refused(
                socket,
                "Start",
                parameters,
                "ParameterNotAllowed",
                Map.of("parameter", "readOnly"));

        assertNothingStarted();
        assertThat(runner.lines()).noneMatch(line -> line.contains(" create "));
        assertThat(dir.resolve("data/porelo/mirrors")).doesNotExist();
    }

    @Test
    void aStartReadsOneRepositoryAndTakesTheFilesItIsGiven() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);
        final Map<String, Object> asked = new java.util.LinkedHashMap<>();
        asked.put("project", "uc");
        asked.put("repository", "uc");
        asked.put("readOnly", true);
        asked.put("given", Map.of("the-item.md", "# The item\n"));

        final org.fuin.porelo.app.task.LaunchRequest reading =
                StartCalls.request(asked, context, Callers.PERSON);

        assertThat(reading.readOnly()).isTrue();
        assertThat(reading.given()).containsExactly(Map.entry("the-item.md", "# The item\n"));
        asked.put("given", Map.of("the-item.md", 7));
        assertThatThrownBy(() -> StartCalls.request(asked, context, Callers.PERSON))
                .as("a file's text is text")
                .isInstanceOf(org.fuin.porelo.contracts.http.InvalidParameter.class);
    }

    @Test
    void aStartTakesItsEffortAsTextAndNothingElse() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);
        final Map<String, Object> asked = new java.util.LinkedHashMap<>();
        asked.put("project", "uc");
        asked.put("repository", "uc");
        asked.put("effort", "high");

        assertThat(StartCalls.request(asked, context, Callers.PERSON).effort()).isEqualTo("high");
        asked.remove("effort");
        assertThat(StartCalls.request(asked, context, Callers.PERSON).effort())
                .as("absent: none")
                .isNull();
        asked.put("effort", 3);
        assertThatThrownBy(() -> StartCalls.request(asked, context, Callers.PERSON))
                .as("an effort is one of the agent's words")
                .isInstanceOf(org.fuin.porelo.contracts.http.InvalidParameter.class);
    }

    @Test
    void aStartTakesTheSessionEndChoicesAndDefaultsThemOff() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);
        final Map<String, Object> asked = new java.util.LinkedHashMap<>();
        asked.put("project", "uc");
        asked.put("repository", "uc");

        assertThat(StartCalls.request(asked, context, Callers.PERSON).stopOnExit()).isFalse();
        assertThat(StartCalls.request(asked, context, Callers.PERSON).endWithAgent()).isFalse();
        asked.put("stopOnExit", true);
        assertThat(StartCalls.request(asked, context, Callers.PERSON).stopOnExit()).isTrue();
        assertThat(StartCalls.request(asked, context, Callers.PERSON).endWithAgent()).isFalse();
        asked.put("stopOnExit", false);
        asked.put("endWithAgent", true);
        final var request = StartCalls.request(asked, context, Callers.PERSON);
        assertThat(request.stopOnExit()).isTrue();
        assertThat(request.endWithAgent()).isTrue();
        assertThat(request.withTask("another").stopOnExit()).isTrue();
        assertThat(request.withTask("another").endWithAgent()).isTrue();
    }

    @Test
    void aStartWithEveryKeySetCarriesEachIntoItsComponent() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);
        final Map<String, Object> asked = new java.util.LinkedHashMap<>();
        asked.put("task", "named-task");
        asked.put("project", "uc");
        asked.put("agent", "some-agent");
        asked.put("provider", "prov");
        asked.put("credentialType", "api-key");
        asked.put("tokenHours", 3);
        asked.put("upstream", "https://forge.example/r.git");
        asked.put("noGate", true);
        asked.put("dryRun", true);
        asked.put("clearance", "deny");
        asked.put("rm", true);
        asked.put("mode", "AGENT");
        asked.put("prompt", "echo marker");
        asked.put("model", "m1");
        asked.put("maxTurns", 4);
        asked.put("minutes", 12);
        asked.put("repository", "uc");
        asked.put("credentials", Map.of("key", "forge.example"));
        asked.put("parameters", Map.of("x", Map.of("values", List.of("1"), "origin", "form")));
        asked.put("branch", "feature/x");
        asked.put("subagents", 2);
        asked.put("from", "main");
        asked.put("short", "sh");
        asked.put("allRepositories", true);
        asked.put("screenGiven", false);
        asked.put("result", "out.txt");
        asked.put("readOnly", true);
        asked.put("given", Map.of("f.txt", "text"));
        asked.put("effort", "high");
        asked.put("stopOnExit", true);
        asked.put("endWithAgent", true);
        asked.put(
                "sources",
                List.of(Map.of("address", "/srv/lib.git", "branch", "main", "directory", "lib")));
        asked.put("checkout", Map.of("folder", "/srv/work", "name", "both"));
        asked.put("conversation", "plan-7");
        asked.put("fromLanded", Map.of("task", "other", "branch", "main"));
        asked.put("goesOnIn", "https://forge.example/uc/shop/pull/7");
        asked.put("online", true);
        asked.put("hostDirectory", "/srv/shared");
        asked.put("hostDirectoryAccepted", true);

        final org.fuin.porelo.app.task.LaunchRequest request =
                StartCalls.request(asked, context, Callers.PERSON);

        assertThat(request.hostDirectory())
                .isEqualTo(
                        new org.fuin.porelo.app.task.LaunchRequest.HostDirectoryAsked(
                                "/srv/shared", true));
        assertThat(request.task()).isEqualTo("named-task");
        assertThat(request.projectFile()).isEqualTo(PoreloDaemon.projectFile("uc", context));
        assertThat(request.agentName()).isEqualTo("some-agent");
        assertThat(request.providerName()).isEqualTo("prov");
        assertThat(request.credentialType()).isEqualTo("api-key");
        assertThat(request.tokenHours()).isEqualTo(3);
        assertThat(request.upstream()).isEqualTo("https://forge.example/r.git");
        assertThat(request.noGate()).isTrue();
        assertThat(request.dryRun()).isTrue();
        assertThat(request.clearance()).isEqualTo("deny");
        assertThat(request.keep()).as("rm asks to remove").isFalse();
        assertThat(request.mode()).isEqualTo(TaskMode.AGENT);
        assertThat(request.prompt()).isEqualTo("echo marker");
        assertThat(request.model()).isEqualTo("m1");
        assertThat(request.maxTurns()).isEqualTo(4);
        assertThat(request.minutes()).isEqualTo(12);
        assertThat(request.repository()).isEqualTo("uc");
        assertThat(request.credentials()).containsExactly(Map.entry("key", "forge.example"));
        assertThat(request.parameters())
                .containsExactly(
                        Map.entry(
                                "x",
                                new org.fuin.porelo.core.project.Parameters.Given("1", "form")));
        assertThat(request.branch()).isEqualTo("feature/x");
        assertThat(request.subagents()).isEqualTo(2);
        assertThat(request.base()).isEqualTo(org.fuin.porelo.app.model.TaskBase.named("main"));
        assertThat(request.parent()).as("no task's socket carried the call").isNull();
        assertThat(request.named()).isEqualTo("named-task");
        assertThat(request.shortName()).isEqualTo("sh");
        assertThat(request.allRepositories()).isTrue();
        assertThat(request.screenGiven()).isFalse();
        assertThat(request.result()).isEqualTo("out.txt");
        assertThat(request.readOnly()).isTrue();
        assertThat(request.given()).containsExactly(Map.entry("f.txt", "text"));
        assertThat(request.effort()).isEqualTo("high");
        assertThat(request.stopOnExit()).isTrue();
        assertThat(request.endWithAgent()).isTrue();
        assertThat(request.sources())
                .containsExactly(
                        new org.fuin.porelo.app.task.ChosenSource("/srv/lib.git", "main", "lib"));
        assertThat(request.checkout())
                .isEqualTo(new org.fuin.porelo.app.task.NewCheckout("/srv/work", "both"));
        assertThat(request.conversation()).isEqualTo("plan-7");
        assertThat(request.fromLanded())
                .isEqualTo(new org.fuin.porelo.app.task.LandedBase("other", "main", null));
        assertThat(request.goesOnIn()).isEqualTo("https://forge.example/uc/shop/pull/7");
        assertThat(request.online()).isTrue();
        assertThat(request.endWhenSettled()).as("the command line's alone").isFalse();
        assertThat(org.fuin.porelo.app.task.LaunchRequest.class.getRecordComponents())
                .as("every component is asserted above")
                .hasSize(41);
    }

    @Test
    void aSectionNamingAMethodNeverOfferedOrUnknownIsRefusedWhenRead() throws IOException {
        context(
                HEAD
                        + "mcp:\n  methods: [\"Start\", \"Panic\", \"Teleport\"]\n  agents:\n    alpha:\n");

        assertThatThrownBy(() -> sockets.open(LEAD, "uc"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("'Panic'")
                .hasMessageContaining("'Teleport'");
        assertThat(dir.resolve("run/porelo/mcp/" + LEAD + ".daemon.sock")).doesNotExist();
        assertThat(TaskRightsPolicy.refusals(List.of("Start", "Panic", "Teleport")))
                .hasSize(2)
                .anySatisfy(each -> assertThat(each).contains("Panic").contains("never"))
                .anySatisfy(each -> assertThat(each).contains("Teleport").contains("no call"));
    }

    @Test
    void theDaemonsCheckOfADraftRefusesAMethodNeverOffered() throws Exception {
        final PoreloContext context = context(HEAD);
        final Path socket = dir.resolve("porelod.sock");
        try (var server = PoreloDaemon.serving(context, socket)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try {
                final Map<String, Object> checked =
                        call(
                                socket,
                                "CheckProjectFile",
                                Map.of(
                                        "text",
                                        HEAD
                                                + "mcp:\n  methods: [\"Start\", \"Panic\"]\n  agents:\n    alpha:\n"));
                assertThat(checked.get("refused")).asString().contains("'Panic'");
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    @Test
    void theCallerIsTheSocketsTaskWhateverTheCallSays() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);

        final TaskRequestSeen seen = new TaskRequestSeen();
        seen.parent =
                StartCalls.request(
                                Map.of(
                                        "project",
                                        "uc",
                                        "task",
                                        "child",
                                        "repository",
                                        "uc",
                                        "parent",
                                        "porelo-uc-other"),
                                context,
                                Callers.task(LEAD))
                        .parent();
        assertThat(seen.parent).isEqualTo(LEAD);
        assertThat(
                        StartCalls.request(
                                        Map.of(
                                                "project",
                                                "uc",
                                                "task",
                                                "child",
                                                "repository",
                                                "uc",
                                                "parent",
                                                LEAD),
                                        context,
                                        Callers.PERSON)
                                .parent())
                .as("a field never makes a parent")
                .isNull();
    }

    @Test
    void noMethodReadsItsCallerFromAValueBoundForTheCall() throws IOException {
        final StringBuilder all = new StringBuilder();
        try (var files = Files.list(Path.of("src/main/java/org/fuin/porelo/daemon"))) {
            for (final Path file :
                    files.filter(each -> each.toString().endsWith(".java")).sorted().toList()) {
                all.append(Files.readString(file)).append('\n');
            }
        }
        final List<String> bound = new java.util.ArrayList<>();
        final Matcher scoped = Pattern.compile("ScopedValue<[^>]+>\\s+(\\w+)").matcher(all);
        while (scoped.find()) {
            bound.add(scoped.group(1));
        }

        // The file's section a call read, and what a child's admission settled beside its request,
        // are the values a task's socket binds for a call: neither says who calls.
        assertThat(bound).as("values bound for a call").containsExactly("ALLOWED", "TOLD");
        assertThat(all.toString())
                .as("a caller comes as a parameter, never from the socket's thread")
                .doesNotContain("McpTaskSockets.caller(")
                .doesNotContain("McpTaskSockets.as(");
    }

    @Test
    void aStartThatReadsEveryRepositoryIsAskedForItAndNamedForIt() throws IOException {
        final PoreloContext context = context(HEAD + SECTION);

        final org.fuin.porelo.app.task.LaunchRequest reading =
                StartCalls.request(
                        Map.of("project", "uc", "allRepositories", true), context, Callers.PERSON);
        assertThat(reading.allRepositories()).isTrue();
        assertThat(reading.repository()).as("it names none").isNull();
        assertThat(reading.task())
                .as("unnamed, after what it reads, as at the command line")
                .isEqualTo(org.fuin.porelo.app.task.TaskLaunch.ALL_REPOSITORIES_TASK);
        assertThat(
                        StartCalls.request(
                                        Map.of("project", "uc", "task", "x", "repository", "uc"),
                                        context,
                                        Callers.PERSON)
                                .allRepositories())
                .isFalse();
    }

    @Test
    void aNameTheEndpointPicksIsRecordedAsNoNameTheStartWasGiven() throws IOException {
        // Recorded as given, a picked name would show a child as named by somebody.
        final PoreloContext context = context(HEAD + SECTION);
        final Map<String, Object> unnamed = start("alpha", null, 30);
        unnamed.remove("task");

        assertThat(
                        TaskRequestMapper.request(
                                        ContractCalls.read(StartRequest::read, unnamed).toBuilder()
                                                .task("child-2")
                                                .build(),
                                        context,
                                        null,
                                        Callers.PERSON,
                                        new org.fuin.porelo.app.task.StartTold(null, true))
                                .named())
                .as("the endpoint picked the name, nobody gave it")
                .isNull();
        assertThat(
                        TaskRequestMapper.request(
                                        ContractCalls.read(
                                                StartRequest::read, start("alpha", null, 30)),
                                        context,
                                        null,
                                        Callers.PERSON)
                                .named())
                .as("the calling task gave the name")
                .isEqualTo("child");
        assertThat(StartCalls.request(unnamed, context, Callers.PERSON).named())
                .as("a start over the daemon's own socket that gave no name")
                .isNull();
    }

    private static final class TaskRequestSeen {
        private String parent;
    }

    @Test
    void aStopOfAnotherTasksChildIsRefusedNamingItsParent() throws IOException {
        final Path socket = opened(HEAD + SECTION);
        final PoreloContext context = sockets.context();
        child(context, "porelo-uc-theirs", "porelo-uc-other");
        child(context, "porelo-uc-person", null);

        refused(
                socket,
                "Stop",
                Map.of("task", "porelo-uc-theirs", "caller", "porelo-uc-other"),
                "NotItsOwn",
                Map.of("task", "porelo-uc-theirs", "parent", "porelo-uc-other"));
        refused(
                socket,
                "Stop",
                Map.of("task", "porelo-uc-person"),
                "NotItsOwn",
                Map.of("task", "porelo-uc-person", "parent", ""));
        assertThat(runner.lines()).as("nothing was stopped").noneMatch(l -> l.contains("stop"));
    }

    @Test
    void aStopOfItsOwnChildGoesThrough() throws IOException {
        final Path socket = opened(HEAD + SECTION);
        child(sockets.context(), "porelo-uc-mine", LEAD);

        final Map<String, Object> stopped = call(socket, "Stop", Map.of("task", "porelo-uc-mine"));

        assertThat(stopped).containsKey("outcome");
    }

    @Test
    void aStartOverTheLongestRunIsRefused() throws IOException {
        final Path socket = opened(HEAD + SECTION);

        refused(
                socket,
                "Start",
                start("alpha", null, 61),
                "RunTooLong",
                Map.of("minutes", 61L, "limit", 60L));
    }

    @Test
    void aStartWithAnAgentOrModelNotAllowedIsRefused() throws IOException {
        final Path socket = opened(HEAD + SECTION);

        refused(
                socket,
                "Start",
                start("gamma", null, 30),
                "AgentNotAllowed",
                Map.of("agent", "gamma", "model", "", "allowed", List.of("alpha", "beta:small")));
        refused(
                socket,
                "Start",
                start("beta", "large", 30),
                "AgentNotAllowed",
                Map.of("agent", "beta", "model", "large"));
        refused(
                socket,
                "Start",
                start("beta", null, 30),
                "AgentNotAllowed",
                Map.of("agent", "beta", "model", ""));
        refused(
                socket,
                "Start",
                Map.of("project", "uc", "repository", "uc", "minutes", 30, "prompt", "go"),
                "AgentNotAllowed",
                Map.of("agent", ""));
    }

    @Test
    void aStartPastTheTasksAtOnceIsRefused() throws IOException {
        final Path socket = opened(HEAD + SECTION);
        child(sockets.context(), "porelo-uc-first", LEAD);
        child(sockets.context(), "porelo-uc-theirs", "porelo-uc-other");
        runner.answering("ps", row("porelo-uc-first", "uc") + row("porelo-uc-theirs", "uc"));

        refused(
                socket,
                "Start",
                start("alpha", null, 30),
                "ChildLimitReached",
                Map.of("parent", LEAD, "running", 1L, "limit", 1L));
    }

    @Test
    void aStartBringingBackAnotherTasksChildIsRefused() throws IOException {
        final Path socket = opened(HEAD + SECTION);
        child(sockets.context(), "porelo-uc-theirs", "porelo-uc-other");
        // Made before, under the old name, and stopped: podman still lists it.
        runner.answering("ps", stopped("porelo-uc-theirs", "uc"));

        final Map<String, Object> start = new java.util.HashMap<>(start("alpha", null, 30));
        start.put("task", "theirs");
        refused(
                socket,
                "Start",
                start,
                "NotItsOwn",
                Map.of("task", "porelo-uc-theirs", "parent", "porelo-uc-other"));
    }

    @Test
    void aStartBringingBackATaskKeptOnlyInItsRecordIsRefusedUnlessItsOwn() throws IOException {
        // After a reboot the runtime directory is empty; the kept record still says whose it is.
        final Path socket = opened(HEAD + SECTION);
        final PoreloContext context = sockets.context();
        made(context.paths().tasks().taskRecord("porelo-uc-work"), "alpha", null, null);
        made(
                context.paths().tasks().taskRecord("porelo-uc-theirs"),
                "alpha",
                null,
                "porelo-uc-other");

        refused(
                socket,
                "Start",
                named("work", start("alpha", null, 30)),
                "NotItsOwn",
                Map.of("task", "porelo-uc-work", "parent", ""));
        refused(
                socket,
                "Start",
                named("theirs", start("alpha", null, 30)),
                "NotItsOwn",
                Map.of("task", "porelo-uc-theirs", "parent", "porelo-uc-other"));
        assertNothingStarted();
    }

    @Test
    void aStartBringingBackItsOwnTaskTakesOnlyTheAgentAndModelItWasMadeWith() throws IOException {
        final Path socket = opened(HEAD + SECTION);
        final PoreloContext context = sockets.context();
        made(context.paths().tasks().taskRecord("porelo-uc-small"), "beta", "small", LEAD);
        made(context.paths().tasks().containerState("porelo-uc-plain"), "beta", null, LEAD);
        made(context.paths().tasks().containerState("porelo-uc-gone"), "gamma", null, LEAD);
        runner.answering(
                "ps",
                stopped("porelo-uc-small", "uc")
                        + stopped("porelo-uc-plain", "uc")
                        + stopped("porelo-uc-gone", "uc")
                        + stopped("porelo-uc-own", "uc"));

        refused(
                socket,
                "Start",
                named("small", start("alpha", null, 30)),
                "MadeWithAnother",
                Map.of("task", "porelo-uc-small", "agent", "beta", "model", "small"));
        refused(
                socket,
                "Start",
                named("small", start("beta", "large", 30)),
                "MadeWithAnother",
                Map.of("task", "porelo-uc-small", "agent", "beta", "model", "small"));
        // Naming none, the task's own count, and the file must still allow them.
        refused(
                socket,
                "Start",
                named("plain", start(null, null, 30)),
                "AgentNotAllowed",
                Map.of("agent", "beta", "model", ""));
        refused(
                socket,
                "Start",
                named("gone", start(null, null, 30)),
                "AgentNotAllowed",
                Map.of("agent", "gamma", "model", ""));
        assertNothingStarted();

        made(context.paths().tasks().taskRecord("porelo-uc-own"), "beta", "small", LEAD);
        assertThat(call(socket, "Start", named("own", start(null, null, 30))))
                .as("its own agent and model, named by nothing")
                .containsKey("exitCode");
        assertThat(call(socket, "Start", named("own", start("beta", "small", 30))))
                .as("its own agent and model, named")
                .containsKey("exitCode");
    }

    @Test
    void aStartBringingBackItsOwnTaskWithOtherPartsIsRightsChanged() throws IOException {
        // Harm: a child brought back with other parts than its start recorded changed what it may
        // do for the rest of its life.
        final Path socket = opened(HEAD + SECTION);
        made(
                sockets.context().paths().tasks().containerState("porelo-uc-own"),
                "alpha",
                null,
                LEAD);
        runner.answering("ps", stopped("porelo-uc-own", "uc"));
        final Map<String, Object> fewer = named("own", start("alpha", null, 30));
        fewer.put("rights", List.of("push"));

        refused(socket, "Start", fewer, "RightsChanged", Map.of());
        assertNothingStarted();
    }

    @Test
    void aStartRunsAPromptUnattendedForAtLeastAMinute() throws IOException {
        final Path socket = opened(HEAD + SECTION);

        final Map<String, Object> none = start("alpha", null, 30);
        none.remove("prompt");
        refused(socket, "Start", none, "PromptRequired", Map.of());
        final Map<String, Object> blank = start("alpha", null, 30);
        blank.put("prompt", "  ");
        refused(socket, "Start", blank, "PromptRequired", Map.of());
        for (final String mode : List.of("SHELL", "AGENT")) {
            final Map<String, Object> start = start("alpha", null, 30);
            start.put("mode", mode);
            refused(socket, "Start", start, "UnattendedOnly", Map.of("mode", mode));
        }
        for (final String mode : List.of("session", "agent", "")) {
            final Map<String, Object> start = start("alpha", null, 30);
            start.put("mode", mode);
            refused(socket, "Start", start, "InvalidParameter", Map.of("parameter", "mode"));
        }
        for (final int minutes : new int[] {0, -1}) {
            refused(
                    socket,
                    "Start",
                    start("alpha", null, minutes),
                    "RunTooShort",
                    Map.of("minutes", (long) minutes));
        }
        assertNothingStarted();

        final Map<String, Object> unattended = start("alpha", null, 30);
        unattended.put("mode", "UNATTENDED");
        assertThat(call(socket, "Start", unattended)).containsKey("exitCode");
    }

    @Test
    void theDefaultRunMustFitTheFileToo() throws IOException {
        final Path socket = opened(HEAD + SECTION.replace("minutes: 60", "minutes: 20"));
        final Map<String, Object> start = start("alpha", null, 30);
        start.remove("minutes");

        refused(socket, "Start", start, "RunTooLong", Map.of("minutes", 30L, "limit", 20L));
    }

    @Test
    void aStartIntoAnotherProjectIsRefused() throws IOException {
        final Path socket = opened(HEAD + SECTION);
        final Map<String, Object> other = start("alpha", null, 30);
        other.put("project", "other");
        final Map<String, Object> none = start("alpha", null, 30);
        none.remove("project");

        refused(
                socket,
                "Start",
                other,
                "ProjectNotItsOwn",
                Map.of("project", "other", "own", "uc"));
        refused(socket, "Start", none, "ProjectNotItsOwn", Map.of("project", "", "own", "uc"));
        assertNothingStarted();
    }

    @Test
    void aStartFromATaskWithoutAnIdentityIsNotItsOwn() throws IOException {
        // Harm: a socket whose task's records are gone started tasks as no task at all; judged
        // before the call is read, so a malformed one is told the same.
        context(HEAD + SECTION);
        final var endpoint =
                org.fuin.porelo.core.project.file.ProjectReader.endpoint(dir.resolve("project.yml"))
                        .orElseThrow();

        final Map<String, Object> malformed = start("alpha", null, 30);
        malformed.put("mode", 7);

        assertThatThrownBy(
                        () ->
                                starts().start(
                                                Callers.task("porelo-uc-ghost"),
                                                endpoint,
                                                malformed,
                                                null,
                                                (caller, request, replies) -> {
                                                    throw new AssertionError(
                                                            "no start was expected");
                                                }))
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> {
                            assertThat(ex.error()).isEqualTo("NotItsOwn");
                            assertThat(ex.parameters())
                                    .as("the caller itself, with no parent")
                                    .isEqualTo(Map.of("task", "porelo-uc-ghost", "parent", ""));
                        });
        assertNothingStarted();
    }

    @Test
    void aStartBringingBackItsOwnTaskWhosePartsDoNotReadIsRefused() throws IOException {
        // Harm: a child whose recorded parts are unreadable came back with the parts of the start.
        final Path socket = opened(HEAD + SECTION);
        final Path state = sockets.context().paths().tasks().containerState("porelo-uc-own");
        made(state, "alpha", null, LEAD);
        Files.writeString(state.resolve("run-place"), "{\"parts\": 7}");
        runner.answering("ps", stopped("porelo-uc-own", "uc"));

        refused(
                socket,
                "Start",
                named("own", start("alpha", null, 30)),
                "StartRuleBroken",
                Map.of("rule", "exceedsParent", "detail", "no recorded parts that read"));
        assertNothingStarted();
    }

    @Test
    void aStartBringingBackItsOwnTaskWithPartsBeyondItsParentsIsRefused() throws IOException {
        // Harm: a parent that lost a right brought back a child that still held it.
        final Path socket = opened(HEAD + SECTION);
        final Path state = sockets.context().paths().tasks().containerState("porelo-uc-own");
        made(state, "alpha", null, LEAD);
        new RunPlace(
                        new TaskParts(
                                TaskParts.Workspace.OWN,
                                List.of(),
                                true,
                                Set.of(Right.PUSH, Right.OPEN_THREADS),
                                false),
                        null,
                        "own")
                .writeTo(state);
        runner.answering("ps", stopped("porelo-uc-own", "uc"));

        refused(
                socket,
                "Start",
                named("own", start("alpha", null, 30)),
                "StartRuleBroken",
                Map.of("rule", "exceedsParent", "detail", "rights openThreads"));
        assertNothingStarted();
    }

    @Test
    void aStartWithSeveralFaultsIsAnsweredForTheFirstInTheOrderTheStartJudgesThem()
            throws IOException {
        // Harm: a changed order answers a caller another refusal than before for the same call.
        final Path socket = opened(HEAD + SECTION);

        final Map<String, Object> twoKeys = start("alpha", null, 30);
        twoKeys.put("zeta", "x");
        twoKeys.put("clearance", "off");
        refused(socket, "Start", twoKeys, "ParameterNotAllowed", Map.of("parameter", "clearance"));

        // A parameter no task may set is refused before a malformed one, sent as null too.
        final Map<String, Object> notAllowedAndMalformed = start("alpha", null, 30);
        notAllowedAndMalformed.put("clearance", null);
        notAllowedAndMalformed.put("mode", 7);
        refused(
                socket,
                "Start",
                notAllowedAndMalformed,
                "ParameterNotAllowed",
                Map.of("parameter", "clearance"));

        // A malformed field before every refusal of the admission's own.
        final Map<String, Object> malformedElsewhere = start("gamma", null, 0);
        malformedElsewhere.put("project", "other");
        malformedElsewhere.put("rights", List.of("openThreads"));
        malformedElsewhere.put("minutes", "an hour");
        refused(
                socket,
                "Start",
                malformedElsewhere,
                "InvalidParameter",
                Map.of("parameter", "minutes"));

        final Map<String, Object> beyondAndElsewhere = start("gamma", null, 0);
        beyondAndElsewhere.put("rights", List.of("openThreads"));
        beyondAndElsewhere.put("project", "other");
        refused(
                socket,
                "Start",
                beyondAndElsewhere,
                "StartRuleBroken",
                Map.of("rule", "exceedsParent", "detail", "rights openThreads"));

        final Map<String, Object> elsewhere = start("gamma", null, 0);
        elsewhere.put("project", "other");
        elsewhere.put("mode", "SHELL");
        elsewhere.remove("prompt");
        refused(
                socket,
                "Start",
                elsewhere,
                "ProjectNotItsOwn",
                Map.of("project", "other", "own", "uc"));

        final Map<String, Object> shellWithoutPrompt = start("gamma", null, 0);
        shellWithoutPrompt.put("mode", "SHELL");
        shellWithoutPrompt.remove("prompt");
        refused(socket, "Start", shellWithoutPrompt, "UnattendedOnly", Map.of("mode", "SHELL"));

        final Map<String, Object> noPromptNoTime = start("gamma", null, 0);
        noPromptNoTime.remove("prompt");
        refused(socket, "Start", noPromptNoTime, "PromptRequired", Map.of());

        refused(
                socket,
                "Start",
                start("gamma", null, 61),
                "RunTooLong",
                Map.of("minutes", 61L, "limit", 60L));
        assertNothingStarted();
    }

    @Test
    void aStartWithMinutesOfAnotherTypeIsAnInvalidParameter() throws IOException {
        final Path socket = opened(HEAD + SECTION);
        final Map<String, Object> start = start("alpha", null, 30);
        start.put("minutes", "half an hour");

        refused(socket, "Start", start, "InvalidParameter", Map.of("parameter", "minutes"));
        assertNothingStarted();
    }

    @Test
    void aStartThatFailsFreesItsPlace() throws Exception {
        // Harm: a start that failed held its place for good, and the task could start no other.
        context(HEAD + SECTION);
        final Object failed =
                attempt(
                                named("first", start("alpha", null, 30)),
                                (caller, request, replies) -> {
                                    throw new IOException("the preflight failed");
                                })
                        .get(30, TimeUnit.SECONDS);
        assertThat(failed).as("the first start failed").isInstanceOf(IOException.class);

        final HeldStart next = new HeldStart();
        next.letGo();
        assertThat(
                        attempt(named("second", start("alpha", null, 30)), next)
                                .get(30, TimeUnit.SECONDS))
                .as("another start takes the one place")
                .isEqualTo(Map.of("exitCode", 0L));
    }

    @Test
    void aStartRefusedForAFunctionNotOfferedReservesNoPlace() throws Exception {
        // Harm: a refused start that keeps its place, so the task can start no other one.
        context(HEAD + SECTION);
        starts =
                new TaskStarts(
                        sockets.context(),
                        new StartInputs(
                                new StartInputs.Parts(
                                        StartInputsTest.without("Projects"),
                                        new StartInputs.Marks(
                                                Map.of("projectServices", "Projects"), Map.of()))));
        startsOf = sockets;
        final SeenStart never = new SeenStart();
        final Map<String, Object> asked = named("first", start("alpha", null, 30));
        asked.put("projectServices", true);

        final Object refused = attempt(asked, never).get(30, TimeUnit.SECONDS);

        assertThat(refused)
                .isInstanceOfSatisfying(
                        org.fuin.porelo.contracts.http.InvalidParameter.class,
                        ex -> assertThat(ex.parameter()).isEqualTo("projectServices"));
        assertThat(never.seen).as("no start was run").isNull();
        // An agent the file does not allow is the admission's to refuse, which was not asked.
        final Map<String, Object> notAllowed = named("other", start("gamma", null, 30));
        notAllowed.put("projectServices", true);
        assertThat(attempt(notAllowed, never).get(30, TimeUnit.SECONDS))
                .isInstanceOf(org.fuin.porelo.contracts.http.InvalidParameter.class);
        final HeldStart next = new HeldStart();
        next.letGo();
        assertThat(
                        attempt(named("second", start("alpha", null, 30)), next)
                                .get(30, TimeUnit.SECONDS))
                .as("the one place is free")
                .isEqualTo(Map.of("exitCode", 0L));
    }

    @Test
    void aFunctionTheDaemonDoesNotOfferIsNotFoundOnATasksSocketEvenWhereItsFileNamesIt()
            throws IOException {
        final PoreloContext context = context(HEAD + SECTION);
        final String events = "[\"ProjectFileSchema\", \"Start\", \"Events\"]";
        rewrite(HEAD + SECTION.replace("[\"ProjectFileSchema\", \"Start\", \"Stop\"]", events));
        sockets =
                new McpTaskSockets(
                        context,
                        org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                        ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                        McpTaskSockets.EndpointPolicy.FILE,
                        new OfferedFunctions(Set.of("Projects")));

        final Path socket = sockets.open(LEAD, "uc").orElseThrow();

        assertThat(call(socket, "ProjectFileSchema", Map.of())).containsKey("sections");
        refused(
                socket,
                "Events",
                Map.of(),
                "MethodNotFound",
                Map.of("method", DaemonClient.path("Events")));
        assertThat(offered(socket)).contains("ProjectFileSchema").doesNotContain("Events");
        // The task may not say that it has no gate, so none starts another here. The admission
        // would refuse this agent, which the file does not allow: it was not asked.
        refused(
                socket,
                "Start",
                start("gamma", null, 30),
                "InvalidParameter",
                Map.of("parameter", "noGate"));
        assertNothingStarted();
    }

    /** Keeps what the start handed on to the daemon's own Start. */
    private static final class SeenStart implements TaskStarts.Started {
        private volatile org.fuin.porelo.app.task.StartTold told =
                org.fuin.porelo.app.task.StartTold.NOTHING;
        private volatile @Nullable StartRequest seen;

        @Override
        public void with(
                final org.fuin.porelo.contracts.http.Caller caller,
                final StartRequest request,
                final org.fuin.porelo.contracts.http.Answers<? super WireRecord> replies)
                throws IOException {
            seen = request;
            told = TaskStartMethods.TOLD.orElse(org.fuin.porelo.app.task.StartTold.NOTHING);
            replies.last(ENDED);
        }
    }

    @Test
    void aTaskStartingAnotherWithNoNameIsToldWhichNameWasHeld() throws Exception {
        // As a person is: a task that believes its child is 'uc' while it is 'uc-2' is as misled.
        context(HEAD + SECTION);
        runner.answering("ps", row("porelo-uc-uc", "uc"));
        final Map<String, Object> unnamed = start("alpha", null, 30);
        unnamed.remove("task");
        final SeenStart seen = new SeenStart();

        attempt(unnamed, seen).get(30, TimeUnit.SECONDS);

        final var request = java.util.Objects.requireNonNull(seen.seen, "the start was seen");
        assertThat(request.task()).isEqualTo("uc-2");
        assertThat(seen.told.unnamed()).as("the endpoint picked the name").isTrue();
        assertThat(seen.told.nameNote())
                .contains("name uc is held by a container of that name; this task is uc-2");
    }

    @Test
    void aTaskStartingAnotherWithNoNameAndAFreeNameIsToldNothing() throws Exception {
        context(HEAD + SECTION);
        final Map<String, Object> unnamed = start("alpha", null, 30);
        unnamed.remove("task");
        final SeenStart seen = new SeenStart();

        attempt(unnamed, seen).get(30, TimeUnit.SECONDS);

        final var request = java.util.Objects.requireNonNull(seen.seen, "the start was seen");
        assertThat(request.task()).isEqualTo("uc");
        assertThat(seen.told.nameNote()).isNull();
    }

    @Test
    void aTaskCannotSetTheKeysPorelosOwnStartSetsForItself() throws Exception {
        // Any key with a dot is Porelo's: text a task sent there would be printed to a person as
        // Porelo's own line.
        final Path socket = opened(HEAD + SECTION);
        for (final String key : List.of(".nameNote", ".unnamed")) {
            final Map<String, Object> forged = start("alpha", null, 30);
            forged.put(key, key.equals(".unnamed") ? (Object) true : "name x is held");
            refused(socket, "Start", forged, "ParameterNotAllowed", Map.of("parameter", key));
        }
        assertNothingStarted();
    }

    @Test
    void twoUnnamedStartsAtOnceBothCountAgainstTheLimit() throws Exception {
        // Overlapping preflights must not spend more task places than the project allows.
        context(HEAD + SECTION);
        final Map<String, Object> unnamed = start("alpha", null, 30);
        unnamed.remove("task");
        final HeldStart held = new HeldStart();
        final CompletableFuture<Object> first = attempt(unnamed, held);
        try {
            assertThat(held.entered.await(5, TimeUnit.SECONDS))
                    .as("the first preflight is held")
                    .isTrue();
            final CompletableFuture<Object> second = attempt(unnamed, held);
            until(() -> second.isDone() || held.held.get() > 1);

            assertThat(held.held.get()).as("the second start was let through").isEqualTo(1);
            assertRefused(
                    second.get(5, TimeUnit.SECONDS),
                    "ChildLimitReached",
                    Map.of("running", 1L, "limit", 1L));
        } finally {
            held.letGo();
            assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(Map.of("exitCode", 0L));
        }
    }

    @Test
    void twoStartsOfOneNameAtOnceAreOneAndTheRefusedOneFreesNoPlace() throws Exception {
        // A duplicate refusal must not release another start's task place.
        context(HEAD + SECTION);
        final HeldStart held = new HeldStart();
        final CompletableFuture<Object> first = attempt(start("alpha", null, 30), held);
        try {
            assertThat(held.entered.await(5, TimeUnit.SECONDS))
                    .as("the first preflight is held")
                    .isTrue();
            final CompletableFuture<Object> again = attempt(start("alpha", null, 30), held);
            until(() -> again.isDone() || held.held.get() > 1);

            assertThat(held.held.get()).as("the second start was let through").isEqualTo(1);
            assertRefused(
                    again.get(5, TimeUnit.SECONDS),
                    "AlreadyStarting",
                    Map.of("task", "porelo-uc_child"));
            assertRefused(
                    attempt(named("other", start("alpha", null, 30)), held)
                            .get(5, TimeUnit.SECONDS),
                    "ChildLimitReached",
                    Map.of("running", 1L, "limit", 1L));
        } finally {
            held.letGo();
            assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(Map.of("exitCode", 0L));
        }
    }

    @Test
    void aStartThatHasAnsweredNoLongerHoldsItsName() throws Exception {
        // A caller told the start ended may start the task again at once, before the start's
        // thread has returned: its answer, not its return, ends the reservation.
        context(HEAD + SECTION);
        final CountDownLatch answered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final TaskStarts.Started answersThenLingers =
                (caller, parameters, replies) -> {
                    replies.last(ENDED);
                    answered.countDown();
                    try {
                        if (!release.await(30, TimeUnit.SECONDS)) {
                            throw new IOException("the lingering start was not released");
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IOException("the lingering start was interrupted", ex);
                    }
                };
        final CompletableFuture<Object> first =
                attempt(named("own", start("alpha", null, 30)), answersThenLingers);
        try {
            assertThat(answered.await(5, TimeUnit.SECONDS)).as("the first start answered").isTrue();
            final HeldStart again = new HeldStart();
            again.letGo();
            assertThat(
                            attempt(named("own", start("alpha", null, 30)), again)
                                    .get(5, TimeUnit.SECONDS))
                    .as("the same task started again once the first start answered")
                    .isEqualTo(Map.of("exitCode", 0L));
        } finally {
            release.countDown();
            first.get(30, TimeUnit.SECONDS);
        }
    }

    @Test
    void aStartCarryingAParameterATaskMayNotSetIsRefusedNamingIt() throws IOException {
        final Path socket = opened(HEAD + SECTION);
        final Map<String, Object> refusedOnes = new java.util.LinkedHashMap<>();
        refusedOnes.put("clearance", "off");
        refusedOnes.put("noGate", true);
        refusedOnes.put("credentials", Map.of("forge", "elsewhere"));
        refusedOnes.put("upstream", "https://example.org/other.git");
        refusedOnes.put("tokenHours", 10000);
        refusedOnes.put("subagents", 50);
        refusedOnes.put("provider", "other");
        refusedOnes.put("credentialType", "api-key");
        refusedOnes.put("rm", true);
        refusedOnes.put("now", true);
        refusedOnes.put("waitForSignIn", true);
        refusedOnes.put("stopOnExit", true);
        refusedOnes.put("endWithAgent", true);
        refusedOnes.put("certify", true);
        refusedOnes.put("callerKey", "offer-17");
        refusedOnes.put("display", "Assistant");
        refusedOnes.put("certificateMeantToEnd", true);
        refusedOnes.put("conversation", "plan-7");
        refusedOnes.put("fromLanded", Map.of("task", "other"));
        refusedOnes.put("goesOnIn", "https://forge.example/uc/shop/pull/7");
        refusedOnes.put("noAgent", true);
        refusedOnes.put(
                "sources", List.of(Map.of("address", "https://forge.example/uc/other.git")));
        refusedOnes.put("checkout", Map.of("folder", "/srv/work", "name", "both"));
        refusedOnes.put("parent", "porelo-uc-other");

        refusedOnes.forEach(
                (parameter, value) -> {
                    final Map<String, Object> start = start("alpha", null, 30);
                    start.put(parameter, value);
                    refused(
                            socket,
                            "Start",
                            start,
                            "ParameterNotAllowed",
                            Map.of("parameter", parameter));
                });
        assertNothingStarted();
    }

    @Test
    void aStartWithOnlyWhatATaskMaySetGoesOn() throws IOException {
        final Path socket = opened(HEAD + SECTION);
        final Map<String, Object> start = start("beta", "small", 30);
        start.put("branch", "porelo/child");
        start.put("from", "main");
        start.put("mode", "UNATTENDED");
        start.put("maxTurns", 5);
        start.put("dryRun", true);
        start.put("steps", true);
        start.put("parameters", Map.of());

        assertThat(call(socket, "Start", start)).containsKey("exitCode");
    }

    @Test
    void aSectionMayNameOnlyMethodsMeantForAgents() throws IOException {
        assertThat(
                        TaskRightsPolicy.refusals(
                                List.of("Start", "Stop", "List", "Logs", "Label", "Approve")))
                .hasSize(2)
                .anySatisfy(
                        each ->
                                assertThat(each)
                                        .contains("'Label'")
                                        .contains("not meant for agents"))
                .anySatisfy(
                        each ->
                                assertThat(each)
                                        .contains("'Approve'")
                                        .contains("the person's own judgement"));
        final String file =
                HEAD + "mcp:\n  methods: [\"Start\", \"Label\"]\n  agents:\n    alpha:\n";
        assertThat(TaskRightsPolicy.checked(Map.of(), file).get("refused"))
                .asString()
                .contains("'Label'");
        context(file);

        assertThatThrownBy(() -> sockets.open(LEAD, "uc"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("'Label'");
    }

    @Test
    void aMethodTakingATaskActsOnlyOnTheCallerOrItsOwnChild() throws IOException {
        final Path socket =
                opened(HEAD + SECTION.replace("\"Stop\"]", "\"Stop\", \"Logs\", \"Held\"]"));
        final PoreloContext context = sockets.context();
        child(context, "porelo-uc-theirs", "porelo-uc-other");
        child(context, "porelo-uc-person", null);
        child(context, "porelo-uc-mine", LEAD);

        refused(
                socket,
                "Logs",
                Map.of("task", "porelo-uc-theirs"),
                "NotItsOwn",
                Map.of("task", "porelo-uc-theirs", "parent", "porelo-uc-other"));
        refused(
                socket,
                "Logs",
                Map.of("task", "porelo-uc-person"),
                "NotItsOwn",
                Map.of("task", "porelo-uc-person", "parent", ""));
        // Without one, every task's: not the caller's alone.
        refused(socket, "Held", Map.of(), "NotItsOwn", Map.of("task", "", "parent", ""));
        for (final String own : List.of(LEAD, "porelo-uc-mine")) {
            final Object answer = attempt(socket, Map.of("task", own), "Logs").join();
            if (answer instanceof ContractException ex) {
                assertThat(ex.error()).as(own).doesNotEndWith(".NotItsOwn");
            }
        }
    }

    @Test
    void anotherTasksNameIsRefusedAsNotItsOwnBeforeAnyFieldOfTheCallIsJudged() throws IOException {
        // A task learns nothing of how a call about another task would be read.
        final String theirs = "porelo-uc-theirs";
        // Each task method a task's socket can carry, naming another task, with a field the
        // method would refuse; Start holds its task itself, and Stop is children-only.
        final Map<String, Map<String, Object>> malformed = new java.util.TreeMap<>();
        malformed.put("Done", Map.of("task", theirs, "outcome", "x"));
        malformed.put("HandIns", Map.of("task", theirs, "extra", true));
        malformed.put("ImageSettings", Map.of("task", theirs, "extra", true));
        malformed.put("LogBefore", Map.of("task", theirs, "lines", "x", "before", -1, "of", 7));
        malformed.put("Logs", Map.of("task", theirs, "extra", true));
        malformed.put("Report", Map.of("task", theirs, "kind", 7));
        malformed.put("Show", Map.of("task", theirs, "path", 7));
        malformed.put("Tail", Map.of("task", theirs, "log", "agent", "last", "x"));
        malformed.put("Usage", Map.of("task", theirs, "extra", true));
        malformed.put("WorkHeld", Map.of("task", theirs, "extra", true));
        assertThat(malformed.keySet())
                .as("the task methods declaring a task that a task's socket offers")
                .isEqualTo(offeredTaskMethods());
        final Path socket =
                opened(
                        HEAD
                                + SECTION.replace(
                                        "\"Stop\"]",
                                        "\"Stop\", \""
                                                + String.join("\", \"", malformed.keySet())
                                                + "\"]"));
        child(sockets.context(), theirs, "porelo-uc-other");

        malformed.forEach(
                (method, parameters) ->
                        refused(
                                socket,
                                method,
                                parameters,
                                "NotItsOwn",
                                Map.of("task", theirs, "parent", "porelo-uc-other")));
        refused(socket, "Usage", Map.of("task", 7), "NotItsOwn", Map.of("task", "", "parent", ""));
        refused(
                socket,
                "Stop",
                Map.of("task", 7, "extra", true),
                "NotItsOwn",
                Map.of("task", "", "parent", ""));
    }

    /** The calls a project file may carry to a task's socket whose request has a member. */
    private static Set<String> offeredNaming(final String member) {
        final Set<String> offered = DaemonClient.naming(member);
        offered.removeIf(name -> !TaskRightsPolicy.refusals(List.of(name)).isEmpty());
        return offered;
    }

    private static Set<String> offeredTaskMethods() {
        final Set<String> offered = offeredNaming("task");
        // Each belongs to an area of its own beside the task's.
        offered.removeAll(Set.of("Start", "Stop", "Held", "Peers", "Reach"));
        return offered;
    }

    @Test
    void everyOfferedCallThatNamesNoTaskOrProjectIsCutHeldOrTheAccountsByNature()
            throws IOException {
        final Set<String> unscoped = new TreeSet<>(McpMethodsTest.OFFERED);
        unscoped.removeAll(offeredNaming("task"));
        unscoped.removeAll(offeredNaming("project"));
        final Set<String> cut = new TaskAnswerCuts(context(HEAD + SECTION)).byCall().keySet();

        for (final String call : unscoped) {
            assertThat(
                            java.util.stream.Stream.of(
                                            cut,
                                            TaskRightsPolicy.HELD,
                                            TaskRightsPolicy.ACCOUNT_WIDE)
                                    .filter(each -> each.contains(call))
                                    .count())
                    .as("%s is cut, held or named the account's in exactly one place", call)
                    .isEqualTo(1);
        }
        assertThat(McpMethodsTest.OFFERED)
                .as("answered whole only what is meant for agents")
                .containsAll(TaskRightsPolicy.ACCOUNT_WIDE);
    }

    /** What a call answers, as its error's short name and every field it carries. */
    private static String answered(
            final Path socket, final String method, final Map<String, Object> parameters) {
        try {
            call(socket, method, parameters);
            return "a reply";
        } catch (ContractException ex) {
            return ex.error().replace("", "") + " " + new java.util.TreeMap<>(ex.parameters());
        } catch (IOException ex) {
            return "no answer: " + ex.getMessage();
        }
    }

    @Test
    void everyMethodATaskReachesThatNamesATaskRefusesAnotherTaskBeforeItsProject()
            throws IOException {
        // Harm: a method naming a task that the guard missed let a task read or act on another.
        final Path socket = openedNamingAll(new EveryMethod(), "[\"Start\"]");
        child(sockets.context(), "porelo-uc-theirs", "porelo-uc-other");
        final Set<String> guarded = offeredNaming("task");
        guarded.remove("Start");
        assertThat(guarded)
                .as("the methods naming a task that a task's socket answers")
                .containsExactly(
                        "Done",
                        "HandIns",
                        "Held",
                        "ImageSettings",
                        "LogBefore",
                        "Logs",
                        "Peers",
                        "Reach",
                        "Report",
                        "Show",
                        "Stop",
                        "Tail",
                        "Usage",
                        "WorkHeld");
        final String theirs = "NotItsOwn {parent=porelo-uc-other, task=porelo-uc-theirs}";
        final String none = "NotItsOwn {parent=, task=}";

        final Map<String, String> answers = new java.util.TreeMap<>();
        final Map<String, String> expected = new java.util.TreeMap<>();
        for (final String method : guarded) {
            answers.put(
                    method + " of another's child, in another project",
                    answered(
                            socket,
                            method,
                            Map.of("task", "porelo-uc-theirs", "project", "other")));
            expected.put(method + " of another's child, in another project", theirs);
            answers.put(method + " of none", answered(socket, method, Map.of()));
            expected.put(method + " of none", none);
            answers.put(method + " of a number", answered(socket, method, Map.of("task", 7)));
            expected.put(method + " of a number", none);
        }
        answers.put("Stop of itself", answered(socket, "Stop", Map.of("task", LEAD)));
        expected.put("Stop of itself", "NotItsOwn {parent=, task=" + LEAD + "}");
        // An optional task left out or of another shape names no task: never every mailbox or
        // the machine's reach.
        for (final String method : List.of("Held", "Reach")) {
            answers.put(method + " of a list", answered(socket, method, Map.of("task", List.of())));
            expected.put(method + " of a list", none);
            answers.put(method + " of blank", answered(socket, method, Map.of("task", " ")));
            expected.put(method + " of blank", "NotItsOwn {parent=, task= }");
        }

        assertThat(answers).as("each refusal on the wire, with its fields").isEqualTo(expected);
    }

    @Test
    void everyMethodATaskReachesThatNamesAProjectRefusesAnotherBeforeItsPlace() throws IOException {
        // Harm: a read held to the caller's project by the guard reached another project's.
        final Path socket = openedNamingAll(new EveryMethod(), "[\"Start\"]");
        final Set<String> guarded = offeredNaming("project");
        guarded.removeAll(DaemonClient.naming("task"));
        guarded.removeAll(TaskRightsPolicy.ANY_PROJECT);
        assertThat(guarded)
                .as("the methods naming only a project that a task's socket answers")
                .containsExactly("Arrivals", "Pending", "ProviderModels", "Review", "ReviewPage");
        final Map<String, Object> another = new java.util.HashMap<>();
        // The lead's own push and repository, so only the project is wrong.
        another.put("project", "other");
        another.put("repository", "uc");
        another.put("name", "lead");
        another.put("commit", "a".repeat(40));
        another.put("part", "diff");

        final Map<String, String> answers = new java.util.TreeMap<>();
        final Map<String, String> expected = new java.util.TreeMap<>();
        for (final String method : guarded) {
            answers.put(method + " of another", answered(socket, method, another));
            expected.put(method + " of another", "ProjectNotItsOwn {own=uc, project=other}");
            answers.put(method + " of none", answered(socket, method, Map.of()));
            expected.put(method + " of none", "ProjectNotItsOwn {own=uc, project=}");
            answers.put(method + " of a number", answered(socket, method, Map.of("project", 7)));
            expected.put(method + " of a number", "ProjectNotItsOwn {own=uc, project=}");
            answers.put(
                    method + " of its own, spaced",
                    answered(socket, method, Map.of("project", " uc")));
            expected.put(method + " of its own, spaced", "ProjectNotItsOwn {own=uc, project= uc}");
        }
        answers.put(
                "Peers of itself, of a number",
                answered(socket, "Peers", Map.of("task", LEAD, "project", 7)));
        expected.put("Peers of itself, of a number", "ProjectNotItsOwn {own=uc, project=}");

        assertThat(answers).as("each refusal on the wire, with its fields").isEqualTo(expected);
    }

    @Test
    void aMethodTheFileDoesNotNameIsNotFoundBeforeTheTaskOrProjectItNamesIsJudged()
            throws IOException {
        // Harm: a task learned from NotItsOwn or ProjectNotItsOwn which tasks or projects exist
        // through methods its file does not give it.
        final Path socket = opened(HEAD + SECTION);
        child(sockets.context(), "porelo-uc-theirs", "porelo-uc-other");

        final Map<String, String> answers = new java.util.TreeMap<>();
        answers.put("Logs", answered(socket, "Logs", Map.of("task", "porelo-uc-theirs")));
        answers.put(
                "Peers",
                answered(socket, "Peers", Map.of("task", "porelo-uc-theirs", "project", "other")));
        answers.put("Arrivals", answered(socket, "Arrivals", Map.of("project", "other")));
        answers.put("Review", answered(socket, "Review", Map.of("project", "other", "name", "x")));
        // A malformed field is judged after the file too.
        answers.put(
                "LogBefore",
                answered(
                        socket,
                        "LogBefore",
                        Map.of("task", "porelo-uc-theirs", "lines", "x", "before", -1, "of", 7)));

        final Map<String, String> expected = new java.util.TreeMap<>();
        for (final String method : answers.keySet()) {
            expected.put(method, notFound(method));
        }
        assertThat(answers).isEqualTo(expected);
    }

    @Test
    void theReadingsHeldOrCutForATaskAreThePersonsAndNotFoundOnATasksSocket() throws IOException {
        // Harm: Doctor's findings, the repositories' claims, a checkout looked into wherever it
        // lies, or another project's authorizations, messages or prompts read by a task.
        final Path socket = openedNamingAll(new EveryMethod(), "[\"Start\"]");
        assertThat(owners())
                .as("registered for the person alone, so the guard's own hold is never reached")
                .contains("Doctor", "DefaultRepositories", "Ecosystems")
                .contains("Authorizations", "Talk", "Prompts");

        final Map<String, String> answers = new java.util.TreeMap<>();
        answers.put("Doctor", answered(socket, "Doctor", Map.of()));
        answers.put("DefaultRepositories", answered(socket, "DefaultRepositories", Map.of()));
        answers.put("Ecosystems", answered(socket, "Ecosystems", Map.of()));
        answers.put(
                "Ecosystems with a checkout",
                answered(socket, "Ecosystems", Map.of("checkout", "work")));
        answers.put("Authorizations", answered(socket, "Authorizations", Map.of()));
        answers.put("Talk", answered(socket, "Talk", Map.of()));
        answers.put("Prompts", answered(socket, "Prompts", Map.of()));

        final Map<String, String> expected = new java.util.TreeMap<>();
        for (final String asked : answers.keySet()) {
            expected.put(asked, notFound(asked.split(" ")[0]));
        }
        assertThat(answers).isEqualTo(expected);
    }

    @Test
    void aFieldOfAnotherTypeOnATasksSocketIsRefusedNamingItAndNeverReachesTheMethod()
            throws IOException {
        // Harm: a scope field of another type read as none by the guard named the caller's own
        // place, and the method acted at it on a call it should have refused.
        final Path socket = openedNamingAll(new EveryMethod(), "[\"Start\"]");
        final String invalid = "InvalidParameter {parameter=%s}";

        final Map<String, String> answers = new java.util.TreeMap<>();
        final Map<String, String> expected = new java.util.TreeMap<>();
        answers.put(
                "Review repository",
                answered(
                        socket,
                        "Review",
                        Map.of("project", "uc", "repository", 7, "name", "lead")));
        expected.put("Review repository", invalid.formatted("repository"));
        answers.put("Review name", answered(socket, "Review", Map.of("project", "uc", "name", 7)));
        expected.put("Review name", invalid.formatted("name"));
        answers.put(
                "Pending repository",
                answered(socket, "Pending", Map.of("project", "uc", "repository", 7)));
        expected.put("Pending repository", invalid.formatted("repository"));
        answers.put(
                "Pending upstream",
                answered(socket, "Pending", Map.of("project", "uc", "upstream", 7)));
        expected.put("Pending upstream", invalid.formatted("upstream"));
        // The person's alone: not found to a task, whatever its checkout.
        answers.put("Ecosystems checkout", answered(socket, "Ecosystems", Map.of("checkout", 7)));
        expected.put("Ecosystems checkout", notFound("Ecosystems"));

        rewrite(HEAD + SECTION + "signed: [ledger]\n");
        sockets.open(LEAD, "uc");
        answers.put(
                "SignFor service",
                answered(socket, "SignFor", Map.of("service", 5, "bytes", requestForm("ledger"))));
        expected.put("SignFor service", invalid.formatted("service"));
        answers.put(
                "SignFor bytes",
                answered(socket, "SignFor", Map.of("service", "ledger", "bytes", 5)));
        expected.put("SignFor bytes", invalid.formatted("bytes"));
        answers.put(
                "SignFor bytes missing", answered(socket, "SignFor", Map.of("service", "ledger")));
        expected.put("SignFor bytes missing", invalid.formatted("bytes"));

        assertThat(answers).as("each refusal on the wire, with its fields").isEqualTo(expected);
        assertNothingStarted();
    }

    @Test
    void aReviewOfTheCallersOwnPushWithARepositoryOfAnotherTypeIsRefusedBeforeItsGateOpens()
            throws IOException {
        // Harm: a repository of another type, read as none by the guard, named the caller's own
        // push, and its gate ran git on the project's mirror for a call the record refuses.
        final Path socket = openedNamingAll(new EveryMethod(), "[\"Start\"]");
        // The project's own mirror is there, so a gate opened for the call would run git on it.
        Files.createDirectories(
                org.fuin.porelo.app.model.GateSupport.mirror(sockets.context(), "uc", null)
                        .resolve("objects"));
        final Map<String, Object> page = new java.util.HashMap<>();
        page.put("project", "uc");
        page.put("repository", 7);
        page.put("name", "lead");
        page.put("commit", "a".repeat(40));
        page.put("against", "");
        page.put("ignoreLineEndings", false);
        page.put("part", "diff");
        page.put("from", 0);

        final Map<String, String> answers = new java.util.TreeMap<>();
        answers.put("ReviewPage", answered(socket, "ReviewPage", page));
        answers.put(
                "Review",
                answered(
                        socket,
                        "Review",
                        Map.of("project", "uc", "repository", 7, "name", "lead")));

        final String invalid = "InvalidParameter {parameter=repository}";
        assertThat(answers)
                .as("each refused naming the repository")
                .isEqualTo(Map.of("Review", invalid, "ReviewPage", invalid));
        assertThat(runner.invocations())
                .as("no git command ran, so the gate never opened")
                .noneMatch(command -> "git".equals(command.program()));
    }

    /** A method's MethodNotFound, as {@link #answered} prints it. */
    private static String notFound(final String method) {
        return "MethodNotFound {method=" + DaemonClient.path(method) + "}";
    }

    @Test
    void aStartNamingAFieldItMayNotSetIsRefusedEvenWhenTheFieldIsNullOrUnknown()
            throws IOException {
        // Harm: a field sent as null, or one the record does not read, reached the launch
        // unchecked because only what the record holds was judged.
        final Path socket = opened(HEAD + SECTION);
        final Map<String, Object> asNull = start("alpha", null, 30);
        asNull.put("clearance", null);
        final Map<String, Object> unknown = start("alpha", null, 30);
        unknown.put("marker", "x");
        final Map<String, Object> nested = start("alpha", null, 30);
        nested.put("place", Map.of("gatePush", "other"));

        refused(socket, "Start", asNull, "ParameterNotAllowed", Map.of("parameter", "clearance"));
        refused(socket, "Start", unknown, "ParameterNotAllowed", Map.of("parameter", "marker"));
        refused(socket, "Start", nested, "ParameterNotAllowed", Map.of("parameter", "place"));
        assertNothingStarted();
    }

    @Test
    void theEgressMethodsHoldATaskToItsOwnReachAndLeaveChangesToThePerson() throws IOException {
        // Harm: a task's agent reading another task's reach, or changing what a task may reach,
        // its clearance or a prompt's answer, which are the person's alone.
        final Path socket = opened(HEAD + SECTION.replace("\"Stop\"]", "\"Stop\", \"Reach\"]"));
        child(sockets.context(), "porelo-uc-theirs", "porelo-uc-other");

        refused(
                socket,
                "Reach",
                Map.of("task", "porelo-uc-theirs"),
                "NotItsOwn",
                Map.of("task", "porelo-uc-theirs", "parent", "porelo-uc-other"));
        // A task that is no text is read as none by the guard and the method alike.
        refused(socket, "Reach", Map.of("task", 7), "NotItsOwn", Map.of("task", "", "parent", ""));
        // Its own task listed running, with a recorded clearance, so the answer is the task's own
        // rows: the undeclared reach carries the task's mode, which the machine's rows never do.
        runner.answering("podman ps", row(LEAD, "uc"));
        new TaskProfile(
                        TaskProfile.VERSION,
                        "alpha",
                        TaskMode.UNATTENDED,
                        "work",
                        null,
                        "2026-11-08T00:00:00Z",
                        "deny")
                .writeTo(sockets.context().paths().tasks().containerState(LEAD));
        final Map<String, Object> own = call(socket, "Reach", Map.of("task", LEAD));
        assertThat((List<?>) own.get("rows"))
                .as("its own reach")
                .isNotEmpty()
                .filteredOn(
                        row ->
                                "A reach for an address nobody allowed"
                                        .equals(((Map<?, ?>) row).get("subject")))
                .singleElement()
                .satisfies(
                        row ->
                                assertThat(((Map<?, ?>) row).get("task"))
                                        .isEqualTo(
                                                "Blocked, and nobody is asked: this task's"
                                                        + " clearance is `deny`"));
        final Map<String, Object> another =
                Map.of(
                        "task", "porelo-uc-theirs",
                        "project", "other",
                        "domains", List.of("docs.example.test"),
                        "scope", "RUN",
                        "mode", "off",
                        "key", "k",
                        "address", "a",
                        "allow", true);
        for (final String method :
                List.of(
                        "Egress",
                        "SetEgress",
                        "NarrowTask",
                        "WidenTask",
                        "SetClearance",
                        "Decide")) {
            refused(
                    socket,
                    method,
                    another,
                    "MethodNotFound",
                    Map.of("method", DaemonClient.path(method)));
        }
    }

    @Test
    void aMethodTakingAProjectReadsOnlyTheCallersOwnProject() throws IOException {
        // A task cannot read another project's arrivals.
        final Path socket = opened(HEAD + SECTION.replace("\"Stop\"]", "\"Stop\", \"Arrivals\"]"));

        refused(
                socket,
                "Arrivals",
                Map.of("project", "other", "repository", "app"),
                "ProjectNotItsOwn",
                Map.of("project", "other", "own", "uc"));
        refused(
                socket,
                "Arrivals",
                Map.of(),
                "ProjectNotItsOwn",
                Map.of("project", "", "own", "uc"));
        final Object own =
                attempt(socket, Map.of("project", "uc", "repository", "app"), "Arrivals").join();
        if (own instanceof ContractException ex) {
            assertThat(ex.error()).as("its own project").doesNotEndWith(".ProjectNotItsOwn");
        }
    }

    @Test
    void noReadOverATasksSocketReachesAnotherOfThePersonsProjects() throws IOException {
        // Harm: a task granted Pending or Review in one project read the pushes waiting at another
        // project's gate. Backups, Egress and MessageMembers, which read what another project
        // keeps, reaches or talks with, are not meant for agents at all, so no section names them.
        final List<String> reads =
                List.of("ProviderModels", "Pending", "Review", "ReviewPage", "Peers");
        assertThat(DaemonDocument.withheld("Backups")).isPresent();
        assertThat(DaemonDocument.withheld("Egress")).isPresent();
        assertThat(DaemonDocument.withheld("MessageMembers")).isPresent();
        final Path socket =
                opened(
                        HEAD
                                + SECTION.replace(
                                        "\"Stop\"]",
                                        "\"Stop\", \"" + String.join("\", \"", reads) + "\"]"));
        assertThat(TaskRightsPolicy.ANY_PROJECT)
                .as("only Start, which checks its project itself, is left out")
                .containsExactly("Start");

        for (final String read : reads) {
            final Map<String, Object> other = new java.util.HashMap<>(Map.of("project", "other"));
            final Map<String, Object> none = new java.util.HashMap<>();
            if ("Peers".equals(read)) {
                other.put("task", LEAD);
                none.put("task", LEAD);
            }
            refused(
                    socket,
                    read,
                    other,
                    "ProjectNotItsOwn",
                    Map.of("project", "other", "own", "uc"));
            refused(socket, read, none, "ProjectNotItsOwn", Map.of("project", "", "own", "uc"));
            final Map<String, Object> own = new java.util.HashMap<>(other);
            own.put("project", "uc");
            final Object answer = attempt(socket, own, read).join();
            if (answer instanceof ContractException ex) {
                assertThat(ex.error())
                        .as(read + " still answers for its own project")
                        .doesNotEndWith(".ProjectNotItsOwn");
            }
        }
    }

    @Test
    void aListShowsOnlyTheTasksOfTheCallersOwnProject() throws IOException {
        final Path socket = opened(HEAD + SECTION.replace("\"Stop\"]", "\"Stop\", \"List\"]"));
        identity(sockets.context(), LEAD, "uc", null);
        identity(sockets.context(), "porelo-other-x", "other", null);
        runner.answering("podman ps", row(LEAD, "uc") + row("porelo-other-x", "other"));

        final Map<String, Object> answer = call(socket, "List", Map.of());

        assertThat((List<?>) answer.get("tasks"))
                .as("a task's agent reads its own project's tasks, not the person's every one")
                .isNotEmpty()
                .allSatisfy(task -> assertThat(((Map<?, ?>) task).get("project")).isEqualTo("uc"));
    }

    @Test
    void aReaderTasksListAndWatchOverItsSocketAnswerItsOwnRowAlone() throws IOException {
        final String reader = "porelo-uc-review";
        context(HEAD + SECTION.replace("\"Stop\"]", "\"Stop\", \"List\", \"Watch\"]"));
        identity(sockets.context(), reader, "uc", null);
        identity(sockets.context(), "porelo-other-x", "other", null);
        // As a reader's start records it: another's work, pinned to the push it reads.
        new RunPlace(
                        TaskParts.anothersWork(Set.of(Right.REPLY)),
                        null,
                        "feature",
                        new RunPlace.Pin("a".repeat(40), "b".repeat(40), null, "a".repeat(64)))
                .writeTo(sockets.context().paths().tasks().containerState(reader));
        runner.answering(
                "podman ps", row(LEAD, "uc") + row(reader, "uc") + row("porelo-other-x", "other"));
        final Path socket = sockets.open(reader, "uc").orElseThrow();

        for (final String method : List.of("List", "Watch")) {
            final Map<String, Object> answer = call(socket, method, Map.of());

            assertThat((List<?>) answer.get("tasks"))
                    .as(method + ": a reader is answered its own row, never another task's")
                    .<Object>extracting(task -> ((Map<?, ?>) task).get("name"))
                    .containsExactly(reader);
            assertThat((List<?>) answer.get("unrecognized")).as(method).isEmpty();
        }
    }

    /** Registers a second project of the person beside the caller's. */
    private void another(final String name) throws IOException {
        final Path file = Files.createDirectories(dir.resolve(name)).resolve("project.yml");
        Files.writeString(file, HEAD.replace("\"uc\"", "\"" + name + "\""));
        Files.writeString(dir.resolve("data/porelo/projects/" + name), file + "\n");
    }

    private static List<Object> named(final Map<String, Object> answer) {
        return ((List<?>) answer.get("projects"))
                .stream().<Object>map(row -> ((Map<?, ?>) row).get("name")).toList();
    }

    @Test
    void theProjectsATaskReadsAreItsOwnAlone() throws IOException {
        final Path socket =
                opened(
                        HEAD
                                + SECTION.replace(
                                        "\"Stop\"]", "\"Stop\", \"Projects\", \"WatchProjects\"]"));
        another("other");

        assertThat(named(call(socket, "Projects", Map.of())))
                .as("a task's agent reads its own project, not the person's every one")
                .containsExactly("uc");
        assertThat(named(call(socket, "WatchProjects", Map.of())))
                .as("a watch asked once")
                .containsExactly("uc");
    }

    @Test
    void aReadingThatNamesOtherProjectsAndHasNoRowToCutIsNotMeantForAgents() {
        assertThat(
                        TaskRightsPolicy.refusals(
                                List.of("Doctor", "DefaultRepositories", "Ecosystems")))
                .hasSize(3)
                .allSatisfy(each -> assertThat(each).contains("is not meant for agents"));
        assertThat(TaskRightsPolicy.HELD)
                .as("held from a task as well, should a marker ever say true")
                .contains("Doctor", "DefaultRepositories");
    }

    @Test
    void theEventsATaskReadsAreItsOwnProjectsAlone() throws IOException {
        final Path socket = opened(HEAD + SECTION.replace("\"Stop\"]", "\"Stop\", \"Events\"]"));
        org.fuin.porelo.app.base.EventLog.record(
                sockets.context(), org.fuin.porelo.app.base.EventLog.APPROVED, "uc", LEAD, "own");
        org.fuin.porelo.app.base.EventLog.record(
                sockets.context(),
                org.fuin.porelo.app.base.EventLog.APPROVED,
                "other",
                "porelo-other-x",
                "another's");

        final List<?> events = (List<?>) call(socket, "Events", Map.of()).get("events");

        assertThat(events)
                .as("a task reads its own project's events, not the machine's every one")
                .isNotEmpty()
                .allSatisfy(
                        event -> assertThat(((Map<?, ?>) event).get("project")).isEqualTo("uc"));
    }

    /** What holds a start, kept for the sockets now open: it knows the starts running now. */
    private synchronized TaskStarts starts() {
        if (starts == null || startsOf != sockets) {
            starts = new TaskStarts(sockets.context());
            startsOf = sockets;
        }
        return starts;
    }

    private @Nullable TaskStarts starts;

    private @Nullable McpTaskSockets startsOf;

    private void assertNothingStarted() {
        assertThat(runner.lines())
                .as("no start reached the machine's check")
                .noneMatch(line -> line.startsWith("podman version"));
    }

    private static Map<String, Object> named(final String task, final Map<String, Object> start) {
        start.put("task", task);
        return start;
    }

    private CompletableFuture<Object> attempt(
            final Map<String, Object> parameters, final TaskStarts.Started preflight) {
        return CompletableFuture.supplyAsync(
                () -> {
                    final Map<String, Object> answer = new java.util.LinkedHashMap<>();
                    try {
                        final org.fuin.porelo.core.project.McpEndpoint endpoint =
                                org.fuin.porelo.core.project.file.ProjectReader.endpoint(
                                                dir.resolve("project.yml"))
                                        .orElseThrow();
                        starts().start(
                                        Callers.task(LEAD),
                                        endpoint,
                                        parameters,
                                        new org.fuin.porelo.contracts.http.Answers<>() {
                                            @Override
                                            public void more(final WireRecord progress) {
                                                throw new AssertionError(
                                                        "no progress was expected");
                                            }

                                            @Override
                                            public void last(final WireRecord ended) {
                                                ended.toDocument()
                                                        .forEach(
                                                                (name, value) -> {
                                                                    if (value != null) {
                                                                        answer.put(name, value);
                                                                    }
                                                                });
                                            }

                                            @Override
                                            public boolean streaming() {
                                                return false;
                                            }

                                            @Override
                                            public boolean open() {
                                                return true;
                                            }
                                        },
                                        preflight);
                        return Map.copyOf(answer);
                    } catch (IOException | RuntimeException ex) {
                        return ex;
                    }
                });
    }

    private static CompletableFuture<Object> attempt(
            final Path socket, final Map<String, Object> parameters) {
        return attempt(socket, parameters, "Start");
    }

    private static CompletableFuture<Object> attempt(
            final Path socket, final Map<String, Object> parameters, final String method) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        return call(socket, method, parameters);
                    } catch (IOException | RuntimeException ex) {
                        return ex;
                    }
                });
    }

    private static void assertRefused(
            final Object answer, final String error, final Map<String, Object> said) {
        assertThat(answer)
                .isInstanceOfSatisfying(
                        ContractException.class,
                        ex -> {
                            assertThat(ex.error()).isEqualTo(error);
                            said.forEach(
                                    (key, value) ->
                                            assertThat(String.valueOf(ex.parameters().get(key)))
                                                    .as(key)
                                                    .isEqualTo(String.valueOf(value)));
                        });
    }

    private static void until(final java.util.function.BooleanSupplier condition)
            throws InterruptedException {
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < end) {
            Thread.sleep(20);
        }
    }

    private static Map<String, Object> start(
            final String agent, final String model, final int minutes) {
        final Map<String, Object> start = new java.util.HashMap<>();
        start.put("project", "uc");
        start.put("repository", "uc");
        start.put("task", "child");
        if (agent != null) {
            start.put("agent", agent);
        }
        if (model != null) {
            start.put("model", model);
        }
        start.put("minutes", minutes);
        start.put("prompt", "go");
        return start;
    }

    private static final String FETCHED_FROM = "https://files.example/files/7/spec.txt";

    private static final String CHILD = "porelo-uc-child";

    /** One part of a fetched file, as porelo-mcp sends it. */
    private static Map<String, Object> fetched(
            final String whole, final int offset, final int end, final String from) {
        final byte[] bytes = whole.getBytes(StandardCharsets.UTF_8);
        final Map<String, Object> part = new java.util.HashMap<>();
        part.put("name", "spec.txt");
        part.put("bytes", bytes.length);
        part.put("sha256", sha256(bytes));
        part.put("offset", offset);
        part.put(
                "part",
                java.util.Base64.getEncoder()
                        .encodeToString(java.util.Arrays.copyOfRange(bytes, offset, end)));
        part.put("from", from);
        return part;
    }

    private static String sha256(final byte[] bytes) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (final java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private List<org.fuin.porelo.app.model.HandIns.Entry> handedTo(final String task)
            throws IOException {
        return org.fuin.porelo.app.model.HandIns.of(sockets.context()).record(task);
    }

    /** Lets the file commands a hand-in runs in its container succeed without a podman. */
    private static void placingFiles() {
        System.setProperty(org.fuin.porelo.runtime.Podman.NAMED, "true");
    }

    @org.junit.jupiter.api.AfterEach
    void forgetTheStandIn() {
        System.clearProperty(org.fuin.porelo.runtime.Podman.NAMED);
    }

    @Test
    void aFetchedFileReachesTheSocketsOwnTaskAndNoOtherWhateverTheCallNames() throws IOException {
        // Harm: one task writes into another.
        placingFiles();
        final Path socket = opened(HEAD + SECTION);
        runner.answering("podman ps", row(LEAD, "uc") + row(CHILD, "uc"));

        final Map<String, Object> first = fetched("whole", 0, 3, FETCHED_FROM);
        first.put("task", CHILD);
        final Map<String, Object> last = fetched("whole", 3, 5, FETCHED_FROM);
        last.put("task", CHILD);
        assertThat(call(socket, "HandInFetched", first))
                .doesNotContainKey("file")
                .hasEntrySatisfying("received", at -> assertThat(at).hasToString("3"));
        final Map<String, Object> whole;
        try (DaemonClient client = new DaemonClient(socket)) {
            whole = client.call("HandInFetched", last);
            // The task's agent is told after the answer; the connection's next call starts later.
            client.call("Info", Map.of());
        }
        assertThat(whole.get("file"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("name", "spec.txt")
                .containsEntry("from", FETCHED_FROM);
        assertThat(handedTo(CHILD)).isEmpty();
        assertThat(handedTo(LEAD))
                .singleElement()
                .satisfies(entry -> assertThat(entry.file().from()).isEqualTo(FETCHED_FROM));
    }

    @Test
    void aFetchedFileWithAUserInItsAddressOrAMisleadingNameIsRefusedNamingWhich()
            throws IOException {
        // Harm: a credential in an address is kept, shown and logged.
        final Path socket = opened(HEAD + SECTION);
        runner.answering("podman ps", row(LEAD, "uc"));

        refused(
                socket,
                "HandInFetched",
                fetched("whole", 0, 5, "https://user:word@files.example/a"),
                "InvalidParameter",
                Map.of("parameter", "from"));
        final Map<String, Object> misleading = fetched("whole", 0, 5, FETCHED_FROM);
        misleading.put("name", "a\u202etxt.exe");
        refused(
                socket,
                "HandInFetched",
                misleading,
                "InvalidParameter",
                Map.of("parameter", "name"));
        assertThat(handedTo(LEAD)).isEmpty();
    }

    @Test
    void aTaskCannotHandItselfAFileAsAPersonNorNameEitherCallAsATool() throws IOException {
        // Harm: an agent hands itself a file as if a person had.
        final Path socket = opened(HEAD + SECTION);
        final Map<String, Object> asPerson = fetched("whole", 0, 5, FETCHED_FROM);
        asPerson.remove("from");
        asPerson.put("task", LEAD);

        refused(
                socket,
                "HandIn",
                asPerson,
                "MethodNotFound",
                Map.of("method", DaemonClient.path("HandIn")));
        for (final String method : List.of("HandIn", "HandInFetched")) {
            assertThat(TaskRightsPolicy.refusals(List.of(method)))
                    .singleElement()
                    .asString()
                    .contains("'" + method + "'");
        }
    }

    @Test
    void theAddressOfAFetchedFileIsToldItsOwnTaskAndNoOtherOfTheProject() throws IOException {
        // Harm: where one task's porelo-mcp reads from is told to every task of the project.
        placingFiles();
        context(HEAD + SECTION.replace("\"Stop\"]", "\"Stop\", \"List\", \"HandIns\"]"));
        child(sockets.context(), CHILD, LEAD);
        final Path socket = sockets.open(LEAD, "uc").orElseThrow();
        runner.answering("podman ps", row(LEAD, "uc") + row(CHILD, "uc"));
        final byte[] bytes = "whole".getBytes(StandardCharsets.UTF_8);
        for (final String task : List.of(LEAD, CHILD)) {
            org.fuin.porelo.app.model.HandIns.of(sockets.context())
                    .fetchedPart(
                            task, "spec.txt", 5, sha256(bytes), 0, bytes, "alice", FETCHED_FROM);
        }

        final Map<Object, Object> listed = new java.util.HashMap<>();
        for (final Object task : (List<?>) call(socket, "List", Map.of()).get("tasks")) {
            final Map<?, ?> file =
                    (Map<?, ?>) ((List<?>) ((Map<?, ?>) task).get("files")).getFirst();
            listed.put(((Map<?, ?>) task).get("name"), file.containsKey("from"));
        }
        assertThat(listed).isEqualTo(Map.of(LEAD, true, CHILD, false));
        for (final String task : List.of(LEAD, CHILD)) {
            assertThat(Json.write(call(socket, "HandIns", Map.of("task", task))))
                    .contains("spec.txt")
                    .matches(said -> said.contains(FETCHED_FROM) == task.equals(LEAD), task);
        }
    }
}
