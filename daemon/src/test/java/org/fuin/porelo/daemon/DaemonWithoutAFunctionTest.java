package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.runtime.recording.RecordingRuntime;
import org.fuin.porelo.testing.DaemonClient;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A daemon built without one of its functions, over its socket.
 *
 * <p>The harm guarded: a start that drops an input whose function is missing and makes a task other
 * than the one asked for, or makes something before it refuses; and a client told that the daemon
 * offers what it does not.
 */
@ExtendWith(WatcherStandIn.class)
class DaemonWithoutAFunctionTest {

    private static final String PROJECT = "uc";

    /** A value each marked input takes; an input the contract adds needs one here. */
    private static final Map<String, Object> VALUES =
            Map.ofEntries(
                    Map.entry("tokenHours", 4),
                    Map.entry("upstream", "https://forge.example/uc/shop.git"),
                    Map.entry("branch", "porelo/t1"),
                    Map.entry("online", true),
                    Map.entry("from", "main"),
                    Map.entry("fromLanded", Map.of("task", "other")),
                    Map.entry("goesOnIn", "https://forge.example/uc/shop/pull/7"),
                    Map.entry("readLanded", List.of()),
                    Map.entry("place", Map.of("ownPullRequest", true)),
                    Map.entry("parameters", Map.of()),
                    Map.entry("allRepositories", true),
                    Map.entry("readOnly", true),
                    Map.entry("projectServices", true),
                    Map.entry("sources", List.of()),
                    Map.entry("checkout", Map.of("name", "shop")),
                    Map.entry("credentialType", "api-key"),
                    Map.entry("credentials", Map.of()),
                    Map.entry("conversation", "plan-7"),
                    Map.entry("screenGiven", true),
                    Map.entry("certify", true),
                    Map.entry("certifiedAhead", "ahead"),
                    Map.entry("certificateMeantToEnd", true),
                    Map.entry("waitForSignIn", true),
                    Map.entry("given", Map.of()),
                    Map.entry("hostDirectory", "/srv/shared"),
                    Map.entry("hostDirectoryAccepted", true),
                    Map.entry("clearance", "prompt"));

    @TempDir Path dir;

    private final FakeCommandRunner runner = new FakeCommandRunner();

    private final RecordingRuntime runtime = new RecordingRuntime();

    private interface Calls {
        void with(DaemonClient client) throws Exception;
    }

    private void serving(final OfferedFunctions functions, final Calls calls) throws Exception {
        final PoreloContext context = context();
        final Path socket = dir.resolve("porelod.sock");
        try (DaemonSocket server =
                PoreloDaemon.serving(
                        context,
                        socket,
                        org.fuin.porelo.core.process.SocketPeer::read,
                        null,
                        null,
                        new ReadingSweep(java.time.Duration.ofMinutes(1)),
                        null,
                        null,
                        functions)) {
            final Thread thread = Thread.ofVirtual().start(server);
            try (DaemonClient client = new DaemonClient(socket)) {
                calls.with(client);
            } finally {
                server.close();
                thread.join(java.time.Duration.ofSeconds(5));
            }
        }
    }

    private PoreloContext context() throws IOException {
        final XdgPaths xdg =
                new XdgPaths(
                        dir.resolve("config"),
                        dir.resolve("data"),
                        dir.resolve("state"),
                        dir.resolve("run"),
                        dir);
        final PoreloContext context =
                new PoreloContext(runner, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0)
                        .withRuntimes(settings -> runtime)
                        .withEnforcement(org.fuin.porelo.app.testsupport.RulesLoadedAsPrepared::of);
        runtime.state().version = "5.8.1";
        Files.createDirectories(dir.resolve("bin"));
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = dir.resolve("bin").resolve(name);
            Files.writeString(binary, "#!/bin/sh\n");
            binary.toFile().setExecutable(true);
        }
        new org.fuin.porelo.runtime.HookInstaller(
                        context.paths().hooksDirectory(), context.paths().binaryDirectory())
                .install();
        PoreloDaemonTest.installedExample(context);
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                """
                project:
                  name: "uc"
                  security_class: "guarded"
                image:
                  from: "ubuntu:24.04"
                """);
        final Path recorded =
                Files.createDirectories(context.paths().xdg().data().resolve("projects"));
        Files.writeString(recorded.resolve(PROJECT), file.toAbsolutePath() + "\n");
        return context;
    }

    /** The answer to a call: its members, or the error's name and fields. */
    private static Map<String, Object> answer(
            final DaemonClient client, final String method, final Map<String, Object> fields) {
        try {
            return client.call(method, fields);
        } catch (final ContractException ex) {
            final Map<String, Object> said = new LinkedHashMap<>();
            said.put("error", ex.error());
            ex.parameters().forEach((key, value) -> said.put(key, String.valueOf(value)));
            return said;
        } catch (final CallFailedException ex) {
            throw new AssertionError(method + " was not answered", ex);
        }
    }

    private static Map<String, Object> invalid(final String input) {
        return Map.of("error", "InvalidParameter", "parameter", input);
    }

    private static Map<String, Object> with(
            final Map<String, Object> members, final String input, final Object value) {
        final Map<String, Object> asked = new LinkedHashMap<>(members);
        asked.put(input, value);
        return asked;
    }

    static Stream<String> functions() {
        return StartInputsTest.functionsBesideTheCore();
    }

    static Stream<String> functionsWithInputs() {
        return DaemonDocument.startMarks().start().values().stream().distinct().sorted();
    }

    @ParameterizedTest
    @MethodSource("functions")
    void itDoesNotNameTheFunctionAndItsCallsAreNotFound(final String missing) throws Exception {
        final Set<String> calls = new TreeSet<>();
        final Set<String> others = new TreeSet<>();
        final List<org.fuin.porelo.contracts.http.ContractRoutes> every = everyContract();
        final List<String> gone = StartInputsTest.goingWith(missing, every);
        for (final org.fuin.porelo.contracts.http.ContractRoutes contract : every) {
            contract.routes()
                    .forEach(
                            route ->
                                    (route.operation().function().equals(missing) ? calls : others)
                                            .add(route.operation().call()));
        }
        // HostDirectory is only members of a start, which the test over the inputs covers.
        assertThat(calls.isEmpty())
                .as("the calls of %s", missing)
                .isEqualTo("HostDirectory".equals(missing));

        serving(
                StartInputsTest.without(missing),
                client -> {
                    final Object named = answer(client, "Describe", Map.of()).get("functions");
                    assertThat(named)
                            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                            .contains("TaskControl")
                            .doesNotContainAnyElementsOf(gone)
                            .hasSize(OfferedFunctions.ALL.offered().size() - gone.size());
                    for (final String call : calls) {
                        assertThat(answer(client, call, Map.of()))
                                .as(call)
                                .containsEntry("error", "MethodNotFound");
                    }
                });
    }

    private List<org.fuin.porelo.contracts.http.ContractRoutes> everyContract() throws IOException {
        final PoreloContext context = context();
        final DaemonContracts contracts = new DaemonContracts(DaemonContracts.Rules.NONE);
        try (ReadingSweep sweep = new ReadingSweep(java.time.Duration.ofMinutes(1))) {
            PoreloDaemon.register(
                    contracts,
                    context,
                    org.fuin.porelo.app.model.TaskInventory.deriving(context),
                    new org.fuin.porelo.app.task.TaskControl(context),
                    org.fuin.porelo.app.vault.AgentSignInRuns.of(context),
                    sweep,
                    ReviewParts.of(context, new org.fuin.porelo.app.gate.HeldRuns()),
                    null);
        }
        return contracts.routes();
    }

    @Test
    void theContractMarksInputsOfEveryFunctionAStartUses() {
        assertThat(functionsWithInputs())
                .as("without marks the test over every input below has no case")
                .containsExactly(
                        "Agents",
                        "Egress",
                        "Gate",
                        "HostDirectory",
                        "Messaging",
                        "Projects",
                        "TaskCertificates",
                        "TaskFiles",
                        "Vault");
    }

    @ParameterizedTest(allowZeroInvocations = true)
    @MethodSource("functionsWithInputs")
    void eachOfItsInputsIsRefusedByNameBeforeAnythingIsMadeAndAsksForNothingWhenEmpty(
            final String missing) throws Exception {
        final Map<String, Object> start =
                Map.of(
                        "project",
                        PROJECT,
                        "task",
                        "t1",
                        "repository",
                        PROJECT,
                        "noGate",
                        true,
                        "dryRun",
                        true);
        final Map<String, Object> canStart = Map.of("project", PROJECT, "noGate", true);

        serving(
                StartInputsTest.without(missing),
                client -> {
                    judged(client, "Start", start, DaemonDocument.startMarks().start(), missing);
                    judged(
                            client,
                            "CanStart",
                            canStart,
                            DaemonDocument.startMarks().canStart(),
                            missing);
                });
    }

    private void judged(
            final DaemonClient client,
            final String call,
            final Map<String, Object> plain,
            final Map<String, String> marks,
            final String missing) {
        marks.forEach(
                (input, function) -> {
                    if (!function.equals(missing)) {
                        return;
                    }
                    assertThat(VALUES).as("a value for %s", input).containsKey(input);
                    final Object value = VALUES.get(input);
                    final int run = runner.lines().size();
                    final int asked = runtime.state().asked.size();
                    // Not a dry run: a start let through would make its task.
                    final Map<String, Object> given = with(plain, input, value);
                    given.remove("dryRun");

                    assertThat(answer(client, call, given))
                            .as("%s with %s", call, input)
                            .isEqualTo(invalid(input));
                    assertThat(runner.lines()).as("nothing was run").hasSize(run);
                    assertThat(runtime.state().asked).as("nothing was asked").hasSize(asked);

                    goesOn(answer(client, call, plain), call + " without " + input);
                    goesOn(answer(client, call, with(plain, input, null)), input + " as null");
                    if (value instanceof Boolean) {
                        goesOn(
                                answer(client, call, with(plain, input, false)),
                                input + " as false");
                    }
                });
    }

    /** A dry start ends well, and the question about one is answered whatever it says. */
    private static void goesOn(final Map<String, Object> answer, final String asked) {
        if (answer.containsKey("outcome")) {
            return;
        }
        assertThat(answer).as(asked).containsEntry("exitCode", 0L);
    }

    @Test
    void withoutTheGateAStartHasToSayThatItHasNone() throws Exception {
        final Map<String, Object> start =
                Map.of("project", PROJECT, "task", "t1", "repository", PROJECT, "dryRun", true);
        final Map<String, Object> canStart = Map.of("project", PROJECT);
        serving(
                StartInputsTest.without("Gate"),
                client -> {
                    assertThat(answer(client, "Start", start)).isEqualTo(invalid("noGate"));
                    assertThat(answer(client, "CanStart", canStart)).isEqualTo(invalid("noGate"));
                    assertThat(answer(client, "Start", with(start, "noGate", false)))
                            .isEqualTo(invalid("noGate"));
                    assertThat(runtime.state().asked).as("nothing was asked").isEmpty();
                    for (final String input : List.of("noGate", "readOnly", "allRepositories")) {
                        assertThat(answer(client, "Start", with(start, input, true)))
                                .as("a start with %s", input)
                                .isNotEqualTo(invalid("noGate"))
                                .containsKey("exitCode");
                        assertThat(answer(client, "CanStart", with(canStart, input, true)))
                                .as("the question about a start with %s", input)
                                .containsKey("outcome");
                    }
                });
    }

    // Harm: a client is told to mend a value where it sent a member that is no more.
    @Test
    void aMemberThatIsGoneIsNamedBeforeAMalformedOneAndBeforeOneNotOffered() throws Exception {
        final Map<String, Object> asked =
                Map.of("project", PROJECT, "role", "reviewer", "effort", 5, "upstream", "x");
        serving(
                StartInputsTest.without("Gate"),
                client -> {
                    assertThat(answer(client, "Start", asked)).isEqualTo(invalid("role"));
                    assertThat(answer(client, "CanStart", asked)).isEqualTo(invalid("role"));
                });
    }

    @Test
    void theCoreAloneStartsATaskWithoutAGate() throws Exception {
        serving(
                new OfferedFunctions(Set.of()),
                client -> {
                    assertThat(answer(client, "Describe", Map.of()))
                            .containsEntry("functions", List.of("TaskControl"));
                    final Map<String, Object> started =
                            answer(
                                    client,
                                    "Start",
                                    Map.of(
                                            "project",
                                            PROJECT,
                                            "task",
                                            "t1",
                                            "repository",
                                            PROJECT,
                                            "noGate",
                                            true,
                                            "noAgent",
                                            true));

                    assertThat(started)
                            .as("%s", started)
                            .containsEntry("exitCode", 0L)
                            .containsEntry("container", "porelo-uc_t1");
                    assertThat(runtime.state().tasks.get("porelo-uc_t1").running).isTrue();
                });
    }
}
