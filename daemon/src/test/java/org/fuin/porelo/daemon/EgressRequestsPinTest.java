package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.clearance.ClearanceHub;
import org.fuin.porelo.clearance.ClearanceService;
import org.fuin.porelo.clearance.Verdict;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.GrantedNames;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the egress, shield and clearance methods answer for each shape of call a client can send,
 * over the socket: a change to how they read their parameters keeps every one of these answers.
 *
 * <p>The harm guarded: a widening or narrowing of a running task, a project's egress change or a
 * prompt's answer that a client meant as a preview or a refusal carried out for real, or the other
 * way round; a change applied to a scope the client did not say; a refusal that loses the field
 * that says what it is about; and a method that refuses a call it answered before.
 */
class EgressRequestsPinTest {

    private static final String PROJECT = "uc";

    private static final String TASK = "porelo-uc-shell-1";

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), args -> 0)
                .withRuntimes(settings -> runtime)
                .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
    }

    private interface Calls {
        void with(VarlinkClient client) throws Exception;
    }

    private void serving(final Calls calls) throws Exception {
        try (VarlinkServer server = PoreloDaemon.serving(context(), dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }

    private static Map<String, Object> call(
            final VarlinkClient client, final String method, final Map<String, Object> parameters) {
        return client.call(PoreloDaemon.INTERFACE + "." + method, parameters);
    }

    /** Fails unless the call is refused with the contract's error and exactly these fields. */
    private static void refused(
            final VarlinkClient client,
            final String method,
            final Map<String, Object> parameters,
            final String error,
            final Map<String, Object> fields) {
        assertThatThrownBy(() -> call(client, method, parameters))
                .as("%s with %s", method, parameters)
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        ex -> {
                            assertThat(ex.getErrorName())
                                    .isEqualTo(PoreloDaemon.INTERFACE + "." + error);
                            assertThat(ex.getParameters())
                                    .as("the fields of %s", error)
                                    .isEqualTo(fields);
                        });
    }

    /** Fails unless the call is refused as malformed, naming the field. */
    private static void invalid(
            final VarlinkClient client,
            final String method,
            final Map<String, Object> parameters,
            final String field) {
        assertThatThrownBy(() -> call(client, method, parameters))
                .as("%s with %s", method, parameters)
                .isInstanceOfSatisfying(
                        VarlinkException.class,
                        ex -> {
                            assertThat(ex.getErrorName())
                                    .isEqualTo("org.varlink.service.InvalidParameter");
                            assertThat(ex.getParameters()).isEqualTo(Map.of("parameter", field));
                        });
    }

    /** A project file with nothing granted, recorded under {@link #PROJECT}. */
    private Path project() throws Exception {
        final Path file =
                Files.writeString(
                        dir.resolve("project.yml"),
                        """
                        project:
                          name: "uc"
                          security_class: "guarded"
                        image:
                          from: "ubuntu:24.04"
                        """);
        Files.createDirectories(dir.resolve("data/porelo/projects"));
        Files.writeString(
                dir.resolve("data/porelo/projects").resolve(PROJECT), file.toAbsolutePath() + "\n");
        return file;
    }

    /** A running task whose resolver a widening tells, and whose names a narrowing takes back. */
    private Path running() throws Exception {
        runningTask("c".repeat(64));
        final Path state = Files.createDirectories(dir.resolve("run/porelo").resolve(TASK));
        new org.fuin.porelo.wire.Sidecar(
                        org.fuin.porelo.wire.Sidecar.VERSION,
                        PROJECT,
                        "guarded",
                        state.resolve("r.nft").toString(),
                        state.resolve("dns.conf").toString(),
                        "/usr/bin/porelo",
                        state.toString())
                .writeTo(state.resolve("sidecar.json"));
        Files.writeString(
                state.resolve(org.fuin.porelo.shield.DnsPolicy.SERVERS_FILE),
                "server=/declared.test/192.0.2.53\n");
        // A live process stands in for the resolver: its record is verified before it is signalled.
        org.fuin.porelo.wire.HelperPid.record(state.resolve("dnsmasq.pid"));
        return state;
    }

    /** Puts {@link #TASK} running into the runtime, with the id given. */
    private RecordingRuntime.Task runningTask(final String id) {
        final RecordingRuntime.Task task = new RecordingRuntime.Task(TASK, id);
        task.running = true;
        runtime.state().tasks.put(TASK, task);
        return task;
    }

    private static String servers(final Path state) throws Exception {
        return Files.readString(state.resolve(org.fuin.porelo.shield.DnsPolicy.SERVERS_FILE));
    }

    @Test
    void setsAndPromptsAnswerAnUnknownFieldAsWithoutIt() throws Exception {
        serving(
                client -> {
                    assertThat(call(client, "Sets", Map.of("unknown", 7)))
                            .as("Sets with a field it does not take")
                            .isEqualTo(call(client, "Sets", Map.of()));
                    refused(
                            client,
                            "Prompts",
                            Map.of("unknown", "x"),
                            "StreamRequired",
                            Map.of("method", "Prompts"));
                });
    }

    @Test
    void egressWithoutAProjectOrWithOneOfAnotherTypeIsRefusedNamingIt() throws Exception {
        serving(
                client -> {
                    invalid(client, "Egress", Map.of(), "project");
                    invalid(client, "Egress", Map.of("project", 7), "project");
                    invalid(client, "SetEgress", Map.of(), "project");
                    // A well-typed empty name is still no project named.
                    refused(client, "Egress", Map.of("project", ""), "ProjectRequired", Map.of());
                });
    }

    @Test
    void egressAnswersAnEmptyRepositoryAndAgentAsWithoutThemAndRefusesOnesOfAnotherType()
            throws Exception {
        project();
        serving(
                client -> {
                    final Map<String, Object> plain =
                            call(client, "Egress", Map.of("project", PROJECT));

                    assertThat(plain).containsOnlyKeys("hosts", "refused", "removed");
                    assertThat(
                                    call(
                                            client,
                                            "Egress",
                                            Map.of(
                                                    "project",
                                                    PROJECT,
                                                    "repository",
                                                    "",
                                                    "agent",
                                                    "")))
                            .as(
                                    "an empty repository and agent are the project's own and the default")
                            .isEqualTo(plain);
                    invalid(
                            client,
                            "Egress",
                            Map.of("project", PROJECT, "repository", 7),
                            "repository");
                    invalid(client, "Egress", Map.of("project", PROJECT, "agent", false), "agent");
                });
    }

    @Test
    void setEgressWithOnlyItsProjectChangesNothing() throws Exception {
        project();
        serving(
                client ->
                        assertThat(call(client, "SetEgress", Map.of("project", PROJECT)))
                                .isEqualTo(
                                        Map.of(
                                                "outcome",
                                                "NO_CHANGE",
                                                "opens",
                                                List.of(),
                                                "closes",
                                                List.of(),
                                                "cost",
                                                "",
                                                "detail",
                                                "")));
    }

    @Test
    void setEgressRefusesAListSentAsText() throws Exception {
        final Path file = project();
        serving(
                client ->
                        invalid(
                                client,
                                "SetEgress",
                                Map.of(
                                        "project",
                                        PROJECT,
                                        "addDomains",
                                        "mirror.example.test",
                                        "dryRun",
                                        true),
                                "addDomains"));
        assertThat(Files.readString(file)).doesNotContain("egress");
    }

    @Test
    void setEgressWithDryRunGivenAsTextIsRefusedNamingIt() throws Exception {
        final Path file = project();
        final Map<String, Object> change =
                Map.of(
                        "project",
                        PROJECT,
                        "repository",
                        "",
                        "addDomains",
                        List.of("m.example.test"));
        serving(
                client -> {
                    final Map<String, Object> preview =
                            call(client, "SetEgress", with(change, "dryRun", true));
                    assertThat(preview).containsEntry("outcome", "PREVIEWED");
                    assertThat(preview.get("entry")).asString().contains("m.example.test");

                    // Neither a preview nor a change: refused before either is asked for.
                    invalid(client, "SetEgress", with(change, "dryRun", "true"), "dryRun");
                    assertThat(Files.readString(file)).doesNotContain("egress");
                });
    }

    @Test
    void narrowingOrWideningWithoutAScopeIsRefusedNamingItAndAnEmptyOneAsScopeRequired()
            throws Exception {
        serving(
                client -> {
                    for (final String method : List.of("NarrowTask", "WidenTask")) {
                        final Map<String, Object> call =
                                Map.of("task", TASK, "domains", List.of("docs.example.test"));
                        invalid(client, method, call, "scope");
                        // An empty scope is never chosen for the caller.
                        refused(client, method, with(call, "scope", ""), "ScopeRequired", Map.of());
                        invalid(client, method, with(call, "scope", 7), "scope");
                        invalid(client, method, Map.of("scope", true, "dryRun", true), "scope");
                        invalid(client, method, with(call, "scope", "anything"), "scope");
                    }
                });
    }

    @Test
    void narrowingOrWideningATaskThatIsNotRunningAnswersNotRunning() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> narrowed =
                            call(
                                    client,
                                    "NarrowTask",
                                    Map.of(
                                            "task",
                                            "porelo-uc-gone",
                                            "domains",
                                            List.of(),
                                            "scope",
                                            "RUN"));
                    assertThat(narrowed)
                            .containsOnlyKeys(
                                    "outcome", "closes", "addresses", "persisted", "detail")
                            .containsEntry("outcome", "NOT_RUNNING")
                            .containsEntry("closes", List.of())
                            .containsEntry("persisted", false);
                    assertThat(((Number) narrowed.get("addresses")).intValue()).isZero();
                    assertThat(narrowed.get("detail")).asString().contains("porelo-uc-gone");

                    final Map<String, Object> widened =
                            call(
                                    client,
                                    "WidenTask",
                                    Map.of(
                                            "task",
                                            "porelo-uc-gone",
                                            "domains",
                                            List.of("docs.example.test"),
                                            "scope",
                                            "RUN"));
                    assertThat(widened)
                            .containsOnlyKeys("outcome", "opens", "persisted", "detail")
                            .containsEntry("outcome", "NOT_RUNNING")
                            .containsEntry("opens", List.of())
                            .containsEntry("persisted", false);
                });
    }

    @Test
    void wideningAndNarrowingRefuseADryRunOrScopeTheyCannotReadAndReadAScopeInAnyCase()
            throws Exception {
        final Path state = running();
        serving(
                client -> {
                    invalid(
                            client,
                            "WidenTask",
                            Map.of(
                                    "task",
                                    TASK,
                                    "domains",
                                    List.of("docs.example.test"),
                                    "scope",
                                    "RUN",
                                    "dryRun",
                                    "true"),
                            "dryRun");
                    assertThat(servers(state))
                            .as("a refused widening opens nothing")
                            .doesNotContain("server=/docs.example.test/192.0.2.53");
                    assertThat(
                                    call(
                                            client,
                                            "WidenTask",
                                            Map.of(
                                                    "task",
                                                    TASK,
                                                    "domains",
                                                    List.of("docs.example.test"),
                                                    "scope",
                                                    "RUN")))
                            .containsEntry("outcome", "WIDENED")
                            .containsEntry("opens", List.of("docs.example.test"))
                            .containsEntry("detail", "");
                    assertThat(servers(state)).contains("server=/docs.example.test/192.0.2.53");

                    assertThat(
                                    call(
                                            client,
                                            "WidenTask",
                                            Map.of(
                                                    "task",
                                                    TASK,
                                                    "domains",
                                                    List.of("lower.example.test"),
                                                    "scope",
                                                    "run_and_project")))
                            .as("the scope's name is read without regard to case")
                            .containsEntry("outcome", "NO_PROJECT_FILE");
                    invalid(
                            client,
                            "WidenTask",
                            Map.of(
                                    "task",
                                    TASK,
                                    "domains",
                                    List.of("other.example.test"),
                                    "scope",
                                    "anything"),
                            "scope");

                    final Map<String, Object> narrow =
                            Map.of(
                                    "task",
                                    TASK,
                                    "domains",
                                    List.of("docs.example.test"),
                                    "scope",
                                    "RUN");
                    assertThat(call(client, "NarrowTask", with(narrow, "dryRun", true)))
                            .containsEntry("outcome", "PREVIEWED")
                            .containsEntry("closes", List.of("docs.example.test"));
                    assertThat(GrantedNames.all(state)).contains("docs.example.test");

                    invalid(client, "NarrowTask", with(narrow, "dryRun", "true"), "dryRun");
                    assertThat(GrantedNames.all(state))
                            .as("a refused narrowing closes nothing")
                            .contains("docs.example.test");
                    assertThat(call(client, "NarrowTask", with(narrow, "dryRun", false)))
                            .containsEntry("outcome", "NARROWED")
                            .containsEntry("closes", List.of("docs.example.test"));
                    assertThat(GrantedNames.all(state)).doesNotContain("docs.example.test");
                });
    }

    @Test
    void reachReadsAnEmptyTaskAsTheMachineAndRefusesOneOfAnotherTypeOrNotThere() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> machine = call(client, "Reach", Map.of());

                    assertThat((List<?>) machine.get("rows")).isNotEmpty();
                    assertThat(call(client, "Reach", Map.of("task", ""))).isEqualTo(machine);
                    invalid(client, "Reach", Map.of("task", 7), "task");
                    refused(
                            client,
                            "Reach",
                            Map.of("task", "porelo-uc-gone"),
                            "NoSuchTask",
                            Map.of("task", "porelo-uc-gone"));
                });
    }

    @Test
    void setClearanceRefusesAMissingOrMalformedFieldAndAnswersATaskNotThereAsAnOutcome()
            throws Exception {
        serving(
                client -> {
                    invalid(client, "SetClearance", Map.of(), "task");
                    invalid(client, "SetClearance", Map.of("task", TASK), "mode");
                    invalid(client, "SetClearance", Map.of("task", TASK, "mode", 7), "mode");
                    invalid(client, "SetClearance", Map.of("task", 7, "mode", "off"), "task");
                    invalid(
                            client,
                            "SetClearance",
                            Map.of("task", "porelo-uc-gone", "mode", "off", "dryRun", "true"),
                            "dryRun");
                    assertThat(
                                    call(
                                            client,
                                            "SetClearance",
                                            Map.of(
                                                    "task",
                                                    "porelo-uc-gone",
                                                    "mode",
                                                    "off",
                                                    "dryRun",
                                                    true)))
                            .containsEntry("outcome", "NO_SUCH_TASK");
                });
    }

    @Test
    void setClearanceOnARunningTaskPreviewsOnlyForADryRunThatIsABoolean() throws Exception {
        final Path state = running();
        // Listed with the id its records hold, so the task's identity is verified as a start
        // leaves it.
        final String id = "b".repeat(64);
        runningTask(id)
                .labels
                .putAll(
                        Map.of(
                                org.fuin.porelo.wire.Sidecar.PROJECT_LABEL,
                                PROJECT,
                                org.fuin.porelo.wire.Sidecar.CLASS_LABEL,
                                "guarded"));
        org.fuin.porelo.wire.Sidecar.recordId(state, id);
        new org.fuin.porelo.wire.TaskProfile(
                        org.fuin.porelo.wire.TaskProfile.VERSION,
                        "agent-a",
                        org.fuin.porelo.wire.TaskMode.SHELL,
                        null,
                        null,
                        "2026-11-01T00:00:00Z",
                        "prompt")
                .writeTo(state);
        // Turned off, which stops a watcher and needs no process to enter, so the real change
        // can be made here.
        final Map<String, Object> change = Map.of("task", TASK, "mode", "off");
        serving(
                client -> {
                    assertThat(call(client, "SetClearance", with(change, "dryRun", true)))
                            .isEqualTo(
                                    Map.of(
                                            "outcome",
                                            "PREVIEWED",
                                            "was",
                                            "prompt",
                                            "now",
                                            "off",
                                            "detail",
                                            ""));
                    assertThat(org.fuin.porelo.wire.TaskProfile.readFrom(state).clearance())
                            .as("a preview leaves the task's mode as it was")
                            .isEqualTo("prompt");

                    invalid(client, "SetClearance", with(change, "dryRun", "true"), "dryRun");
                    assertThat(org.fuin.porelo.wire.TaskProfile.readFrom(state).clearance())
                            .as("a refused call leaves the task's mode as it was")
                            .isEqualTo("prompt");

                    assertThat(call(client, "SetClearance", change))
                            .as("without a dry run the mode is changed")
                            .isEqualTo(
                                    Map.of(
                                            "outcome", "CHANGED", "was", "prompt", "now", "off",
                                            "detail", ""));
                    assertThat(org.fuin.porelo.wire.TaskProfile.readFrom(state).clearance())
                            .isEqualTo("off");
                });
    }

    @Test
    void decideForATaskWithoutAWatcherIsRefusedAsNoClearanceNamingIt() throws Exception {
        serving(
                client -> {
                    refused(
                            client,
                            "Decide",
                            Map.of("task", TASK, "key", "k", "address", "a", "allow", true),
                            "NoClearance",
                            Map.of("task", TASK));
                    invalid(client, "Decide", Map.of(), "task");
                    invalid(client, "Decide", Map.of("task", 7, "allow", "true"), "task");
                });
    }

    @Test
    void decideRefusesAnAllowThatIsNoBooleanAndReadsNoneAsADeny() throws Exception {
        runningTask("d".repeat(64));
        final Path state = Files.createDirectories(dir.resolve("run/porelo").resolve(TASK));
        final List<String> allowed = new CopyOnWriteArrayList<>();
        final ClearanceHub hub =
                new ClearanceHub(
                        PROJECT,
                        "shell",
                        request -> Verdict.TIMEOUT,
                        (address, name, sequence) -> {
                            allowed.add(address);
                            return ClearanceHub.AllowResult.APPLIED;
                        });
        try (ClearanceService watcher =
                new ClearanceService(state.resolve("clearance.sock"), hub)) {
            watcher.start();
            serving(
                    client -> {
                        for (final Object allow : List.of("true", 1)) {
                            invalid(
                                    client,
                                    "Decide",
                                    Map.of(
                                            "task",
                                            TASK,
                                            "key",
                                            "tcp/192.0.2.1/443",
                                            "address",
                                            "192.0.2.1",
                                            "allow",
                                            allow),
                                    "allow");
                        }
                        assertThat(
                                        call(
                                                client,
                                                "Decide",
                                                Map.of(
                                                        "task",
                                                        TASK,
                                                        "key",
                                                        "tcp/192.0.2.2/443",
                                                        "address",
                                                        "192.0.2.2")))
                                .isEqualTo(Map.of("ok", true));
                        assertThat(allowed).as("no allow but true lets anything through").isEmpty();

                        assertThat(
                                        call(
                                                client,
                                                "Decide",
                                                Map.of(
                                                        "task",
                                                        TASK,
                                                        "key",
                                                        "tcp/192.0.2.3/443",
                                                        "address",
                                                        "192.0.2.3",
                                                        "allow",
                                                        true)))
                                .isEqualTo(Map.of("ok", true));
                        assertThat(allowed).containsExactly("192.0.2.3");
                    });
        }
    }

    private static Map<String, Object> with(
            final Map<String, Object> call, final String name, final Object value) {
        final Map<String, Object> more = new java.util.HashMap<>(call);
        more.put(name, value);
        return more;
    }
}
