package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.vault.AgentLogin;
import org.fuin.porelo.app.vault.AgentSignInRuns;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the agent and provider methods answer for each shape of call a client can send, over the
 * socket: a change to how they read their parameters keeps every one of these answers.
 *
 * <p>The harm guarded: a sign-in started with a force or a remote the person did not ask for, one
 * started or awaited for another agent than the one named, a model list from another provider, and
 * a method that refuses a call it answered before.
 */
class AgentRequestsPinTest {

    private static final String CONTAINER = "porelo-login-1000000000042";

    @TempDir Path dir;

    private PoreloContext context;

    @BeforeEach
    void machine() throws Exception {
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
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        // A provider without a model listing: Models answers it without asking anybody.
        final Path providers = Files.createDirectories(dir.resolve("data/porelo/providers"));
        Files.writeString(
                providers.resolve("example.yaml"),
                """
                name: example
                label: Example
                upstream: https://models.example.invalid
                dialects:
                  example-messages: ""
                auth_header:
                  _default: x-api-key
                auth_prefix:
                  _default: ""
                token_env:
                  _default: EXAMPLE_API_KEY
                """);
    }

    private interface Calls {
        void with(VarlinkClient client) throws Exception;
    }

    /** Serves with the machine's own sign-ins, which refuse an agent not installed here. */
    private void serving(final Calls calls) throws Exception {
        try (VarlinkServer server = PoreloDaemon.serving(context, dir.resolve("porelod.sock"))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }

    /** Serves with sign-ins against the stand-in given, which runs no container. */
    private void serving(final SignIns signIns, final Calls calls) throws Exception {
        try (VarlinkServer server =
                PoreloDaemon.serving(
                        context,
                        dir.resolve("porelod.sock"),
                        org.fuin.porelo.core.process.SocketPeer::read,
                        new AgentSignInRuns(signIns, Duration.ofSeconds(30), Duration.ofMillis(10)),
                        new ReadingSweep(context.limits().polling(ReadingSweep.EVERY)))) {
            Thread.ofVirtual().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                calls.with(client);
            }
        }
    }

    /** One sign-in the stand-in was asked for, as the registry passed it on. */
    private record Asked(String agent, boolean force, boolean remote) {}

    /**
     * A machine whose sign-ins run at once and store under the agent's name: what each start and
     * each state question named is kept for the test.
     */
    private static final class SignIns implements AgentSignInRuns.Machine {

        final List<Asked> started = new CopyOnWriteArrayList<>();

        final List<String> stateOf = new CopyOnWriteArrayList<>();

        @Override
        public AgentLogin.Result signIn(
                final String agent,
                final boolean force,
                final boolean remote,
                final Consumer<String> running) {
            started.add(new Asked(agent, force, remote));
            running.accept(CONTAINER);
            return new AgentLogin.Result(AgentLogin.Outcome.STORED, agent, "oauth", 8, "");
        }

        @Override
        public Optional<String> running(final String agent) {
            return Optional.empty();
        }

        @Override
        public AgentSignInRuns.State state(final String agent, final @Nullable String provider) {
            stateOf.add(agent);
            return provider == null
                    ? AgentSignInRuns.State.NOT_SIGNED_IN
                    : AgentSignInRuns.State.SIGNED_IN;
        }
    }

    private static Map<String, Object> call(
            final VarlinkClient client, final String method, final Map<String, Object> parameters) {
        return client.call(PoreloDaemon.INTERFACE + "." + method, parameters);
    }

    private static VarlinkException refused(
            final VarlinkClient client, final String method, final Map<String, Object> parameters) {
        final VarlinkException[] caught = new VarlinkException[1];
        assertThatThrownBy(() -> call(client, method, parameters))
                .as("%s %s", method, parameters)
                .isInstanceOfSatisfying(VarlinkException.class, ex -> caught[0] = ex);
        return caught[0];
    }

    // --- methods without parameters

    @Test
    void theListingMethodsAnswerAnUnknownFieldAsWithoutIt() throws Exception {
        serving(
                client -> {
                    for (final String method :
                            List.of("Providers", "Agents", "AgentSignIns", "Installable")) {
                        assertThat(call(client, method, Map.of("unknown", "x")))
                                .as("%s with a field it does not take", method)
                                .isEqualTo(call(client, method, Map.of()));
                    }
                });
    }

    @Test
    void theListingMethodsAnswerAMachineWithNoAgentInstalled() throws Exception {
        serving(
                client -> {
                    assertThat(call(client, "Agents", Map.of()))
                            .containsEntry("agents", List.of())
                            .containsEntry("failures", Map.of())
                            .containsEntry("shadowed", List.of());
                    assertThat(call(client, "AgentSignIns", Map.of()))
                            .isEqualTo(Map.of("signIns", List.of()));
                    assertThat(call(client, "Installable", Map.of()))
                            .isEqualTo(Map.of("packages", List.of()));
                    assertThat((List<?>) call(client, "Providers", Map.of()).get("providers"))
                            .singleElement()
                            .asInstanceOf(
                                    org.assertj.core.api.InstanceOfAssertFactories.map(
                                            String.class, Object.class))
                            .containsEntry("name", "example");
                });
    }

    // --- Models

    @Test
    void modelsOfADeclaredProviderWithoutAListingAnswersNone() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> reply =
                            call(client, "Models", Map.of("provider", "example"));

                    assertThat(reply)
                            .containsEntry("models", List.of())
                            .containsEntry("from", "none");
                    assertThat(reply.get("readAt")).isInstanceOf(String.class);
                    assertThat(call(client, "Models", Map.of("provider", "example", "fresh", true)))
                            .as("fresh asks nobody where there is no listing")
                            .containsEntry("from", "none");
                    assertThat(
                                    call(
                                            client,
                                            "Models",
                                            Map.of("provider", "example", "fresh", "true")))
                            .as("fresh as text is answered, never refused")
                            .containsEntry("from", "none");
                });
    }

    @Test
    void modelsOfAnAgentNotInstalledIsInvalidNamingAgent() throws Exception {
        serving(
                client -> {
                    for (final Object agent : List.of("absent", 7L)) {
                        final VarlinkException ex =
                                refused(
                                        client,
                                        "Models",
                                        Map.of("provider", "example", "agent", agent));
                        assertThat(ex.getErrorName())
                                .as("agent %s", agent)
                                .isEqualTo("org.varlink.service.InvalidParameter");
                        assertThat(ex.getParameters()).isEqualTo(Map.of("parameter", "agent"));
                    }
                });
    }

    @Test
    void modelsOfAProviderNotDeclaredIsModelsFailedNamingIt() throws Exception {
        serving(
                client -> {
                    final VarlinkException ex =
                            refused(client, "Models", Map.of("provider", "nowhere"));
                    assertThat(ex.getErrorName())
                            .isEqualTo(PoreloDaemon.INTERFACE + ".ModelsFailed");
                    assertThat(ex.getParameters())
                            .isEqualTo(
                                    Map.of(
                                            "provider",
                                            "nowhere",
                                            "message",
                                            "this machine declares no provider 'nowhere';"
                                                    + " 'porelo providers' lists those it does"));
                });
    }

    @Test
    void modelsWithProviderAsANumberOrMissingAsksForTheProviderNamedEmpty() throws Exception {
        serving(
                client -> {
                    for (final Map<String, Object> asked :
                            List.<Map<String, Object>>of(Map.of("provider", 7L), Map.of())) {
                        final VarlinkException ex = refused(client, "Models", asked);
                        assertThat(ex.getErrorName())
                                .as("%s", asked)
                                .isEqualTo(PoreloDaemon.INTERFACE + ".ModelsFailed");
                        assertThat(ex.getParameters())
                                .as("%s", asked)
                                .isEqualTo(
                                        Map.of(
                                                "provider",
                                                "",
                                                "message",
                                                "this machine declares no provider '';"
                                                        + " 'porelo providers' lists those it"
                                                        + " does"));
                    }
                });
    }

    // --- AgentSignInStart

    @Test
    void aSignInStartPassesTheAgentForceAndRemoteAsGiven() throws Exception {
        final SignIns machine = new SignIns();
        serving(
                machine,
                client -> {
                    final Map<String, Object> reply =
                            call(
                                    client,
                                    "AgentSignInStart",
                                    Map.of("agent", "given", "force", true, "remote", true));

                    assertThat(reply).containsEntry("container", CONTAINER);
                    assertThat(reply).containsEntry("started", true);
                    assertThat(reply.get("attach"))
                            .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                            .endsWith("attach", "--sig-proxy=false", CONTAINER);
                    assertThat(machine.started).containsExactly(new Asked("given", true, true));
                });
    }

    @Test
    void aSignInStartWithoutForceAndRemoteStartsWithNeither() throws Exception {
        final SignIns machine = new SignIns();
        serving(
                machine,
                client -> {
                    assertThat(call(client, "AgentSignInStart", Map.of("agent", "bare")))
                            .containsEntry("started", true);
                    assertThat(machine.started).containsExactly(new Asked("bare", false, false));
                });
    }

    @Test
    void aSignInStartWithForceAndRemoteAsTextStartsWithNeither() throws Exception {
        final SignIns machine = new SignIns();
        serving(
                machine,
                client -> {
                    assertThat(
                                    call(
                                            client,
                                            "AgentSignInStart",
                                            Map.of(
                                                    "agent", "texts", "force", "true", "remote",
                                                    "true")))
                            .containsEntry("started", true);
                    assertThat(machine.started).containsExactly(new Asked("texts", false, false));
                });
    }

    @Test
    void aSignInStartWithAgentAsANumberStartsOneForTheAgentNamedEmpty() throws Exception {
        final SignIns machine = new SignIns();
        serving(
                machine,
                client -> {
                    assertThat(call(client, "AgentSignInStart", Map.of("agent", 7L)))
                            .containsEntry("started", true);
                    assertThat(machine.started).containsExactly(new Asked("", false, false));
                });
    }

    @Test
    void aSignInStartOfAnAgentNotInstalledIsSignInRefusedNamingIt() throws Exception {
        serving(
                client -> {
                    final VarlinkException ex =
                            refused(client, "AgentSignInStart", Map.of("agent", "nobody"));
                    assertThat(ex.getErrorName())
                            .isEqualTo(PoreloDaemon.INTERFACE + ".SignInRefused");
                    assertThat(ex.getParameters())
                            .isEqualTo(
                                    Map.of(
                                            "agent",
                                            "nobody",
                                            "reason",
                                            "NO_SUCH_AGENT",
                                            "detail",
                                            "no such agent; installed: "));
                    final VarlinkException empty =
                            refused(client, "AgentSignInStart", Map.of("agent", 7L));
                    assertThat(empty.getParameters())
                            .as("a number is the agent named empty")
                            .isEqualTo(
                                    Map.of(
                                            "agent",
                                            "",
                                            "reason",
                                            "NO_SUCH_AGENT",
                                            "detail",
                                            "no such agent; installed: "));
                });
    }

    // --- AgentSignInWait

    @Test
    void aWaitAfterASignInThatStoredAnswersStored() throws Exception {
        final SignIns machine = new SignIns();
        serving(
                machine,
                client -> {
                    call(client, "AgentSignInStart", Map.of("agent", "given"));
                    assertThat(call(client, "AgentSignInWait", Map.of("agent", "given")))
                            .isEqualTo(Map.of("stored", true, "reason", ""));
                    assertThat(machine.stateOf).containsExactly("given");
                });
    }

    @Test
    void aWaitWithNoSignInAnswersNoneRunningForTheAgentNamed() throws Exception {
        final SignIns machine = new SignIns();
        serving(
                machine,
                client -> {
                    assertThat(call(client, "AgentSignInWait", Map.of("agent", "idle")))
                            .isEqualTo(Map.of("stored", false, "reason", "NONE_RUNNING"));
                    assertThat(call(client, "AgentSignInWait", Map.of("agent", 7L)))
                            .isEqualTo(Map.of("stored", false, "reason", "NONE_RUNNING"));
                    assertThat(machine.stateOf)
                            .as("a number is the agent named empty")
                            .containsExactly("idle", "");
                });
    }

    @Test
    void aWaitOnTheMachineForAnAgentNotInstalledCannotSay() throws Exception {
        serving(
                client -> {
                    for (final Object agent : List.of("nobody", 7L)) {
                        assertThat(call(client, "AgentSignInWait", Map.of("agent", agent)))
                                .as("agent %s", agent)
                                .isEqualTo(Map.of("stored", false, "reason", "CANNOT_SAY"));
                    }
                });
    }

    // --- Ecosystems

    @Test
    void ecosystemsWithCheckoutAsANumberIsRefusedAsNoAbsolutePath() throws Exception {
        serving(
                client -> {
                    final VarlinkException ex =
                            refused(client, "Ecosystems", Map.of("checkout", 7L));
                    assertThat(ex.getErrorName())
                            .isEqualTo(PoreloDaemon.INTERFACE + ".FirstStartRefused");
                    assertThat(ex.getParameters())
                            .isEqualTo(
                                    Map.of(
                                            "reason",
                                            "NOT_A_CHECKOUT",
                                            "detail",
                                            "a checkout is named by its absolute path"));
                });
    }

    @Test
    void ecosystemsWithARelativeCheckoutIsRefusedAsNoAbsolutePath() throws Exception {
        serving(
                client ->
                        assertThat(
                                        refused(client, "Ecosystems", Map.of("checkout", "work"))
                                                .getParameters())
                                .isEqualTo(
                                        Map.of(
                                                "reason",
                                                "NOT_A_CHECKOUT",
                                                "detail",
                                                "a checkout is named by its absolute path")));
    }

    @Test
    void ecosystemsWithoutCheckoutOnAMachineWithoutPluginsListsNone() throws Exception {
        serving(
                client -> {
                    final Map<String, Object> reply = call(client, "Ecosystems", Map.of());
                    assertThat(reply).containsEntry("ecosystems", List.of());
                    assertThat(reply).doesNotContainKey("placing");
                });
    }
}
