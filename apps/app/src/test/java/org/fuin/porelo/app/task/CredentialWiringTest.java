package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.HelperStandIn;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloBinary;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskRunner;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.app.vault.CredentialChoice;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for what a task is told when it starts without a credential.
 *
 * <p>A launch does not stop for a missing credential - the task comes up and the agent fails to
 * authenticate from inside - so this line is the only warning anybody gets, and it has to name the
 * thing they actually have to do.
 */
class CredentialWiringTest {

    private static final String BROKER = "http://host.containers.internal:41234";

    @Test
    void aRelayNeverStartsInAReusedPid(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        final var processes =
                new TaskProcessFixture(
                        new org.fuin.porelo.runtime.container.TaskPid(4242, 1L), () -> false);
        final var runner =
                new org.fuin.porelo.testing.FakeCommandRunner()
                        .answering("{{.State.Pid}}", "4242 a1b2c3d4e5f6");
        final var paths =
                new PoreloPaths(
                        org.fuin.porelo.core.config.XdgPaths.of(
                                org.fuin.porelo.app.TaskProcessFixture.inside(dir)::apply, dir),
                        dir.resolve("bin"));
        final var context =
                processes.on(
                        new PoreloContext(runner, paths, args -> 0)
                                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));
        java.nio.file.Files.createDirectories(paths.tasks().containerState("porelo-uc-example"));
        final java.util.List<String> recorded = new java.util.ArrayList<>();
        final var wiring =
                new CredentialWiring(
                        context,
                        new CredentialChoice(context, null, null, null),
                        (name, command, environment, phase) -> recorded.add(name),
                        "example",
                        8,
                        null);
        final var helpers = dir.resolve("helpers");
        final var standIn = HelperStandIn.write(helpers, true);
        wiring.namespace =
                (entry, command) -> entry.enter(pid -> java.util.List.of(standIn.toString()));
        final var err = new java.io.StringWriter();
        try {
            assertThat(
                            wiring.startRelay(
                                    new TaskRunner(
                                            runner,
                                            paths,
                                            new org.fuin.porelo.runtime.Podman(runner)),
                                    "porelo-uc-example",
                                    dir.resolve("broker.sock"),
                                    new java.io.PrintWriter(java.io.Writer.nullWriter()),
                                    new java.io.PrintWriter(err, true)))
                    .isFalse();
            assertThat(err.toString()).contains("no longer");
            assertThat(recorded).isEmpty();
            assertThat(HelperStandIn.started(helpers)).isZero();
            assertThat(processes.calls).containsExactly("markOf porelo-uc-example", "ask");
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    @Test
    void aRuntimeWithoutTheProcessRoleRefusesTheRelayBeforeAnythingIsAskedOrStarted(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        final org.fuin.porelo.runtime.recording.LackingRuntime runtime =
                org.fuin.porelo.runtime.recording.LackingRuntime.withoutProcesses();
        final var task =
                new org.fuin.porelo.runtime.recording.RecordingRuntime.Task(
                        "porelo-uc-example", "a1b2c3d4e5f6");
        task.running = true;
        runtime.state().tasks.put("porelo-uc-example", task);
        final var runner = new org.fuin.porelo.testing.FakeCommandRunner();
        final var paths =
                new PoreloPaths(
                        org.fuin.porelo.core.config.XdgPaths.of(
                                org.fuin.porelo.app.TaskProcessFixture.inside(dir)::apply, dir),
                        dir.resolve("bin"));
        final var context =
                new PoreloContext(runner, paths, args -> 0).withRuntimes(settings -> runtime);
        final java.util.List<String> recorded = new java.util.ArrayList<>();
        final var wiring =
                new CredentialWiring(
                        context,
                        new CredentialChoice(context, null, null, null),
                        (name, command, environment, phase) -> recorded.add(name),
                        "example",
                        8,
                        null);
        final var helpers = dir.resolve("helpers");
        final var standIn = HelperStandIn.write(helpers, true);
        wiring.namespace =
                (entry, command) -> entry.enter(pid -> java.util.List.of(standIn.toString()));
        final var err = new java.io.StringWriter();
        try {
            assertThat(
                            wiring.startRelay(
                                    TaskRunner.of(context),
                                    "porelo-uc-example",
                                    dir.resolve("broker.sock"),
                                    new java.io.PrintWriter(java.io.Writer.nullWriter()),
                                    new java.io.PrintWriter(err, true)))
                    .as("the start fails, never goes on without its relay")
                    .isFalse();
            assertThat(err.toString())
                    .isEqualTo(
                            "porelo: no relay was started, since a relay into the task needs the"
                                    + " container runtime's process role, which this machine's"
                                    + " runtime does not have: its tasks do not run as processes"
                                    + " of this machine\n");
            assertThat(recorded).as("nothing recorded").isEmpty();
            assertThat(HelperStandIn.started(helpers)).as("no relay").isZero();
            assertThat(runtime.state().asked).as("nothing asked of the runtime").isEmpty();
            assertThat(runner.invocations()).as("nothing run").isEmpty();
            assertThat(paths.tasks().containerState("porelo-uc-example"))
                    .as("no pid file or state")
                    .doesNotExist();
        } finally {
            HelperStandIn.stop(helpers);
        }
    }

    private static final Map<String, VaultEntry> HOLDING =
            Map.of("provider-a", VaultEntry.of("sk-test-value"));

    @Test
    void aLockedVaultSaysSoRatherThanClaimingTheCredentialIsMissing() {

        // The bug this replaced: a locked vault reads as an empty set, so the credential sitting in
        // it was reported absent. That sent somebody to store a credential they already had, and it
        // is the one confusion the interface asked never to be shown.
        assertThat(CredentialWiring.credentialUnavailable(Optional.empty(), "provider-a"))
                .isEqualTo(StartCredentials.State.VAULT_LOCKED);
    }

    @Test
    void anUnlockedVaultWithoutThisCredentialNamesTheOneItWouldNeed() {

        // The name, not the category: 'provider-a is not in the vault' is something somebody can
        // act
        // on, 'a credential is missing' is not.
        assertThat(CredentialWiring.credentialUnavailable(Optional.of(HOLDING), "openai"))
                .isEqualTo(StartCredentials.State.MISSING);
    }

    @Test
    void anUnlockedVaultHoldingItSaysNothing() {

        assertThat(CredentialWiring.credentialUnavailable(Optional.of(HOLDING), "provider-a"))
                .isEqualTo(StartCredentials.State.PRESENT);
    }

    @Test
    void anUnlockedButEmptyVaultReportsTheCredentialAbsentRatherThanTheVaultLocked() {

        // The case the fix turns on. Both are "nothing to authenticate with", and only one of them
        // is fixed by unlocking - so an empty vault must not borrow the locked wording.
        assertThat(CredentialWiring.credentialUnavailable(Optional.of(Map.of()), "provider-a"))
                .isEqualTo(StartCredentials.State.MISSING);
    }

    @Test
    void askingForTheAgentsSessionIsRefusedWhenItsCredentialCannotBeHad() {

        // The defect this pins: only UNATTENDED refused, so 'porelo task start' - whose --attach
        // defaults to 'agent' - warned "the vault is locked" and then built an image, a container
        // and a workspace, landing somebody in an agent that fails on its first request. The
        // refusal for a missing agent two checks later already argues this exact case: a person who
        // asked for an agent must not be handed something that is not one.
        assertThat(
                        StartCredentialRefusals.refusesWithoutCredential(
                                org.fuin.porelo.wire.TaskMode.AGENT))
                .as("--attach agent asked for the agent itself")
                .isTrue();
        assertThat(
                        StartCredentialRefusals.refusesWithoutCredential(
                                org.fuin.porelo.wire.TaskMode.UNATTENDED))
                .as("nobody is watching an unattended run")
                .isTrue();
    }

    @Test
    void aShellTaskStartsWithoutOneBecauseThatIsWhatItIsFor() {

        // Not symmetry for its own sake. Working inside the container by hand is exactly what a
        // shell task is for, and it is the fallback the agent refusal points people at - so
        // refusing it too would close the door the message holds open.
        assertThat(
                        StartCredentialRefusals.refusesWithoutCredential(
                                org.fuin.porelo.wire.TaskMode.SHELL))
                .isFalse();
    }

    @Test
    void namesTheOneCommandThatGetsTheCredential() {
        // On 2026-10-09 a start said only that the vault held nothing for 'provider-a'.
        final org.fuin.porelo.agent.api.ProviderDefinition providerA =
                org.fuin.porelo.agent.api.ProviderDefinitionReader.read(
                        new java.io.StringReader(
                                """
                        name: provider-a
                        upstream: https://api.provider-a.example
                        dialects:
                          openai: ""
                        grant:
                          kind: oauth-device
                          device_authorization_url: https://forge.example/login/device/code
                          token_url: https://forge.example/login/oauth/access_token
                        """),
                        "provider-a.yaml");
        final org.fuin.porelo.agent.api.ProviderDefinition openrouter =
                org.fuin.porelo.agent.api.ProviderDefinitionReader.read(
                        new java.io.StringReader(
                                """
                        name: openrouter
                        upstream: https://openrouter.ai
                        dialects:
                          openai: "/api/v1"
                        """),
                        "openrouter.yaml");

        assertThat(StartCredentialRefusals.nextStep(null, false, providerA, "provider-a"))
                .isEqualTo("Grant it first with 'porelo vault authorize provider-a'; ");
        assertThat(StartCredentialRefusals.nextStep("agent-a", true, null, "provider-a"))
                .isEqualTo("Sign in first with 'porelo vault login agent-a'; ");
        assertThat(StartCredentialRefusals.nextStep("pi", false, openrouter, "openrouter"))
                .isEqualTo("Store its key first with 'porelo vault put openrouter'; ");
    }

    @Test
    void anAgentThatAddsTheDialectsPathItselfGetsTheBrokersBareAddressInItsBaseUrlVariable() {
        // An agent whose client appends '/v1beta' itself sends '/v1beta/v1beta/...' when the base
        // URL already ends in '/v1beta'; an agent that does not needs the path on the URL.
        final org.fuin.porelo.agent.api.ProviderDefinition google =
                org.fuin.porelo.agent.api.ProviderDefinitionReader.read(
                        new java.io.StringReader(
                                """
                        name: google
                        upstream: https://generativelanguage.googleapis.com
                        dialects:
                          google-generative-ai: "/v1beta"
                        """),
                        "google.yaml");
        final org.fuin.porelo.agent.api.AgentDefinition addsItself =
                org.fuin.porelo.agent.api.AgentDefinitionReader.read(
                        new java.io.StringReader(
                                """
                        name: example
                        binary: example-cli
                        git_identity:
                          name: Example
                          email: noreply@example.com
                        headless:
                          prompt_flag: "-p"
                        provider:
                          default: google
                          dialect: google-generative-ai
                          endpoint: url
                          base_url_env: PROVIDER_B_BASE_URL
                          adds_path: true
                        """),
                        "adds-path.yaml");
        final org.fuin.porelo.agent.api.AgentDefinition takesPath =
                org.fuin.porelo.agent.api.AgentDefinitionReader.read(
                        new java.io.StringReader(
                                """
                        name: example
                        binary: example-cli
                        git_identity:
                          name: Example
                          email: noreply@example.com
                        headless:
                          prompt_flag: "-p"
                        provider:
                          default: google
                          dialect: google-generative-ai
                          endpoint: url
                          base_url_env: PROVIDER_B_BASE_URL
                        """),
                        "takes-path.yaml");

        assertThat(
                        CredentialWiring.agentEnvironment(
                                        addsItself,
                                        "PROVIDER_B_API_KEY",
                                        "porelo_pt_test",
                                        org.fuin.porelo.agent.api.ProviderRoute.of(
                                                google, addsItself.provider()),
                                        41234)
                                .get("PROVIDER_B_BASE_URL"))
                .as("adds_path: true gets the broker's bare address in base_url_env")
                .isEqualTo(BROKER);
        assertThat(
                        CredentialWiring.agentEnvironment(
                                        takesPath,
                                        "PROVIDER_B_API_KEY",
                                        "porelo_pt_test",
                                        org.fuin.porelo.agent.api.ProviderRoute.of(
                                                google, takesPath.provider()),
                                        41234)
                                .get("PROVIDER_B_BASE_URL"))
                .as("without adds_path, base_url_env includes the dialect's path")
                .isEqualTo(BROKER + "/v1beta");
        assertThat(
                        CredentialWiring.endpointFor(
                                org.fuin.porelo.agent.api.ProviderRoute.of(
                                        google, addsItself.provider()),
                                true,
                                41234,
                                java.util.Map.of()))
                .as("the endpoint the agent's setup is told is the same bare address")
                .isEqualTo(BROKER);
        assertThat(
                        CredentialWiring.endpointFor(
                                org.fuin.porelo.agent.api.ProviderRoute.of(
                                        google, takesPath.provider()),
                                false,
                                41234,
                                java.util.Map.of()))
                .as("and with the path for an agent that does not add it")
                .isEqualTo(BROKER + "/v1beta");
    }

    @Test
    void environmentAndEndpointForTakeTheChosenDialectsVariableAndAddsPath() {
        // An agent speaking two dialects gets the variable and adds_path of whichever dialect fits
        // the chosen provider, never the other dialect's variable.
        final org.fuin.porelo.agent.api.ProviderDefinition google =
                org.fuin.porelo.agent.api.ProviderDefinitionReader.read(
                        new java.io.StringReader(
                                """
                        name: google
                        upstream: https://generativelanguage.googleapis.com
                        dialects:
                          google-generative-ai: "/v1beta"
                        """),
                        "google.yaml");
        final org.fuin.porelo.agent.api.ProviderDefinition googleSignIn =
                org.fuin.porelo.agent.api.ProviderDefinitionReader.read(
                        new java.io.StringReader(
                                """
                        name: google-sign-in
                        upstream: https://daily-cloudcode-pa.googleapis.com
                        dialects:
                          cloud-code: "/v1internal"
                        """),
                        "google-sign-in.yaml");
        final org.fuin.porelo.agent.api.AgentDefinition agent =
                org.fuin.porelo.agent.api.AgentDefinitionReader.read(
                        new java.io.StringReader(
                                """
                        name: example
                        binary: example-cli
                        git_identity:
                          name: Example
                          email: noreply@example.com
                        headless:
                          prompt_flag: "-p"
                        provider:
                          default: google
                          dialect: google-generative-ai
                          endpoint: url
                          base_url_env: PROVIDER_B_API_BASE_URL
                          adds_path: false
                          dialects:
                            cloud-code:
                              base_url_env: CLOUDCODE_URL
                              adds_path: true
                        """),
                        "example.yaml");

        final org.fuin.porelo.agent.api.ProviderRoute signInRoute =
                org.fuin.porelo.agent.api.ProviderRoute.of(googleSignIn, agent.provider());
        final java.util.Map<String, String> signInEnv =
                CredentialWiring.agentEnvironment(
                        agent, "GOOGLE_SIGN_IN_TOKEN", "porelo_pt_test", signInRoute, 41234);
        assertThat(signInEnv)
                .as(
                        "the chosen secondary dialect's variable carries the bare origin when adds_path is true")
                .containsEntry("CLOUDCODE_URL", BROKER)
                .doesNotContainKey("PROVIDER_B_API_BASE_URL");
        assertThat(
                        CredentialWiring.endpointFor(
                                signInRoute, signInRoute.addsPath(), 41234, signInEnv))
                .as("endpointFor uses the chosen secondary dialect's adds_path")
                .isEqualTo(BROKER);

        final org.fuin.porelo.agent.api.ProviderRoute googleRoute =
                org.fuin.porelo.agent.api.ProviderRoute.of(google, agent.provider());
        final java.util.Map<String, String> googleEnv =
                CredentialWiring.agentEnvironment(
                        agent, "PROVIDER_B_API_KEY", "porelo_pt_test", googleRoute, 41234);
        assertThat(googleEnv)
                .as("the primary dialect's variable carries the path when its adds_path is false")
                .containsEntry("PROVIDER_B_API_BASE_URL", BROKER + "/v1beta")
                .doesNotContainKey("CLOUDCODE_URL");
        assertThat(
                        CredentialWiring.endpointFor(
                                googleRoute, googleRoute.addsPath(), 41234, googleEnv))
                .as("endpointFor uses the primary dialect's adds_path")
                .isEqualTo(BROKER + "/v1beta");
    }

    @Test
    void aRelayThatNeverRecordsItsPidIsNotUpAndIsNotLeftRunning(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {

        // Taken for up as soon as it was started, a relay that never came up left the agent
        // without an endpoint, the start answering 0, and a process no pid file named.
        relayStarts(dir, false, false);
        relayStarts(dir.resolve("again"), true, true);
    }

    @Test
    void aRelayWhoseRunEndedOnceItJoinedIsNeverReleasedNorRecorded(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {

        // Confirmed before the start, and the run ended while nsenter started: the relay joined
        // whatever the process id named then, and must neither listen nor be named for a resume.
        final java.util.concurrent.atomic.AtomicInteger asked =
                new java.util.concurrent.atomic.AtomicInteger();
        relayStarts(dir, true, false, () -> asked.getAndIncrement() == 0, false);
    }

    private static void relayStarts(
            final java.nio.file.Path dir, final boolean recordsItsPid, final boolean up)
            throws Exception {
        relayStarts(dir, recordsItsPid, up, () -> true, true);
    }

    private static void relayStarts(
            final java.nio.file.Path dir,
            final boolean recordsItsPid,
            final boolean up,
            final java.util.function.BooleanSupplier holding,
            final boolean released)
            throws Exception {
        final org.fuin.porelo.core.config.XdgPaths xdg =
                org.fuin.porelo.core.config.XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final org.fuin.porelo.testing.FakeCommandRunner runner =
                new org.fuin.porelo.testing.FakeCommandRunner()
                        .answering("{{.State.Pid}}", "4242 a1b2c3d4e5f6");
        final PoreloPaths paths = new PoreloPaths(xdg, dir.resolve("bin"));
        final TaskProcessFixture processes =
                new TaskProcessFixture(
                        new org.fuin.porelo.runtime.container.TaskPid(4242, 1L), holding);
        final PoreloContext context =
                processes.on(
                        new PoreloContext(runner, paths, arguments -> 0)
                                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN));
        final String container = "porelo-uc-relay";
        final java.nio.file.Path state = paths.tasks().containerState(container);
        java.nio.file.Files.createDirectories(state);
        org.fuin.porelo.wire.Sidecar.recordId(state, "c0ffeec0ffee");
        final java.nio.file.Path helpers = dir.resolve("helpers");
        final java.nio.file.Path standIn = HelperStandIn.write(helpers, recordsItsPid);
        final java.util.List<String> recorded = new java.util.ArrayList<>();
        final java.util.List<java.util.List<String>> commands = new java.util.ArrayList<>();
        final CredentialWiring wiring =
                new CredentialWiring(
                        context,
                        new CredentialChoice(context, null, null, null),
                        (name, command, environment, phase) -> {
                            recorded.add(name);
                            commands.add(command);
                        },
                        "relay",
                        8,
                        null);
        // Where the task's namespace would be entered: here the relay runs where it is.
        wiring.namespace = (entry, command) -> entry.enter(pid -> command);
        final String before = System.getProperty(PoreloBinary.NAMED);
        System.setProperty(PoreloBinary.NAMED, standIn.toString());
        final java.io.StringWriter err = new java.io.StringWriter();
        try {
            final boolean started =
                    wiring.startRelay(
                            new TaskRunner(
                                    runner, paths, new org.fuin.porelo.runtime.Podman(runner)),
                            container,
                            state.resolve("vault.sock"),
                            new java.io.PrintWriter(new java.io.StringWriter()),
                            new java.io.PrintWriter(err, true));

            assertThat(started).as("whether it came up: %s", err).isEqualTo(up);
            assertThat(HelperStandIn.started(helpers))
                    .as("it was started, and past its gate only when released")
                    .isEqualTo(released ? 1 : 0);
            assertThat(HelperStandIn.anyRunning(helpers))
                    .as("running only when it came up")
                    .isEqualTo(up);
            assertThat(state.resolve("relay.pid"))
                    .as("no pid record left")
                    .matches(file -> up == java.nio.file.Files.exists(file));
            if (released) {
                assertThat(recorded)
                        .as("recorded for a resume once released")
                        .containsExactly("relay");
                assertThat(commands.getFirst())
                        .containsSequence("--pid-started", processes.process.format())
                        .containsSequence("--bind-in", "4242", "--at", TaskWiring.VAULT_SOCKET);
            } else {
                assertThat(recorded).as("nothing named for a resume").isEmpty();
                assertThat(err.toString()).contains("was not released");
            }
            if (!recordsItsPid) {
                assertThat(err.toString()).contains("the endpoint relay did not come up");
                org.fuin.porelo.app.PlantedLog.assertSaidWithoutSecrets(err.toString());
            }
            assertThat(processes.calls)
                    .as("asked before the start and once it joined")
                    .containsExactly("markOf " + container, "ask", "ask");
        } finally {
            if (before == null) {
                System.clearProperty(PoreloBinary.NAMED);
            } else {
                System.setProperty(PoreloBinary.NAMED, before);
            }
            HelperStandIn.stop(helpers);
        }
    }

    @Test
    void theVaultsValuesAreGivenWhenItIsOpenAndNotTakenAsNoneWhenItIsShut(
            @TempDir java.nio.file.Path dir) {
        // Harm: a shut vault read as an empty one lets a helper's log be said unmasked.
        final PoreloContext context =
                new PoreloContext(
                        new org.fuin.porelo.testing.FakeCommandRunner(),
                        new PoreloPaths(
                                org.fuin.porelo.core.config.XdgPaths.of(
                                        TaskProcessFixture.inside(dir)::apply, dir),
                                dir.resolve("bin")),
                        arguments -> 0);

        assertThat(CredentialWiring.vaultValues(context))
                .as("no vault")
                .hasValue(java.util.List.of());
        org.fuin.porelo.app.PlantedLog.store(context);
        assertThat(CredentialWiring.vaultValues(context)).as("shut").isEmpty();
        org.fuin.porelo.app.PlantedLog.open(context);
        assertThat(CredentialWiring.vaultValues(context))
                .as("open")
                .hasValue(java.util.List.of(org.fuin.porelo.app.PlantedLog.STORED));
    }

    @Test
    void aBrokerThatEndedBeforeItsTaskStartedIsSaidWithTheEndOfItsLog(
            @TempDir java.nio.file.Path dir) throws Exception {
        // Harm: a task whose image took minutes to build starts without its broker, and its agent
        // only sees each request fail.
        final PoreloContext context = plain(dir, new org.fuin.porelo.testing.FakeCommandRunner());
        final java.nio.file.Path state =
                java.nio.file.Files.createDirectories(
                        context.paths().tasks().containerState("porelo-uc-example"));
        org.fuin.porelo.wire.HelperPid.record(state.resolve("vault.pid"));
        assertThat(CredentialWiring.ended(context, "porelo-uc-example")).as("it serves").isNull();

        java.nio.file.Files.writeString(state.resolve("vault.pid"), "999999999 1");
        java.nio.file.Files.writeString(
                state.resolve("vault.log"), "porelo: a listener failed, so it ends\n");

        assertThat(CredentialWiring.ended(context, "porelo-uc-example"))
                .contains("ended before the task started", "a listener failed");
    }

    @Test
    void whetherATaskReachesItsBrokerIsReadFromItsOwnHostsFile(@TempDir java.nio.file.Path dir) {
        final var reached =
                new org.fuin.porelo.testing.FakeCommandRunner()
                        .answering("/etc/hosts", "169.254.1.2\thost.containers.internal\n");
        final var elsewhere =
                new org.fuin.porelo.testing.FakeCommandRunner()
                        .answering("/etc/hosts", "10.1.0.194\thost.containers.internal\n");
        final var unnamed =
                new org.fuin.porelo.testing.FakeCommandRunner()
                        .answering("/etc/hosts", "127.0.0.1\tlocalhost\n");
        final var unread =
                new org.fuin.porelo.testing.FakeCommandRunner()
                        .failing("/etc/hosts", 126, "refused");

        assertThat(unreached(dir, reached)).isNull();
        assertThat(unreached(dir, elsewhere)).contains("10.1.0.194", "credential broker");
        assertThat(unreached(dir, unnamed)).contains("no host.containers.internal", "broker");
        assertThat(unreached(dir, unread)).contains("could not be read (exit code 126)");
    }

    private static @org.jspecify.annotations.Nullable String unreached(
            final java.nio.file.Path dir, final org.fuin.porelo.testing.FakeCommandRunner runner) {
        final PoreloContext context = plain(dir, runner);
        return CredentialWiring.unreached(
                new TaskRunner(runner, context.paths(), new org.fuin.porelo.runtime.Podman(runner)),
                "porelo-uc-example");
    }

    private static PoreloContext plain(
            final java.nio.file.Path dir, final org.fuin.porelo.testing.FakeCommandRunner runner) {
        return new PoreloContext(
                runner,
                new PoreloPaths(
                        org.fuin.porelo.core.config.XdgPaths.of(
                                TaskProcessFixture.inside(dir)::apply, dir),
                        dir.resolve("bin")),
                arguments -> 0);
    }
}
