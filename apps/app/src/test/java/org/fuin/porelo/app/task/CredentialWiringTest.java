package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.TaskProcessFixture;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.taskstate.TaskRunner;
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

    private static final Map<String, VaultEntry> HOLDING =
            Map.of("provider-a", VaultEntry.of("sk-test-value"));

    private static final String BROKER = "http://host.containers.internal:41234";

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

        assertThat(
                        StartCredentialRefusals.nextStep(
                                StartCredentialRefusals.nextCommand(providerA, "provider-a")))
                .isEqualTo("Grant it first with 'porelo vault authorize provider-a'; ");
        assertThat(StartCredentialRefusals.nextStep(List.of("vault", "login", "agent-a")))
                .isEqualTo("Sign in first with 'porelo vault login agent-a'; ");
        assertThat(
                        StartCredentialRefusals.nextStep(
                                StartCredentialRefusals.nextCommand(openrouter, "openrouter")))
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
                                41234))
                .as("the endpoint the agent's setup is told is the same bare address")
                .isEqualTo(BROKER);
        assertThat(
                        CredentialWiring.endpointFor(
                                org.fuin.porelo.agent.api.ProviderRoute.of(
                                        google, takesPath.provider()),
                                false,
                                41234))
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
        assertThat(CredentialWiring.endpointFor(signInRoute, signInRoute.addsPath(), 41234))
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
        assertThat(CredentialWiring.endpointFor(googleRoute, googleRoute.addsPath(), 41234))
                .as("endpointFor uses the primary dialect's adds_path")
                .isEqualTo(BROKER + "/v1beta");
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

        assertThat(unreached(dir, reached, true)).isNull();
        assertThat(unreached(dir, elsewhere, true)).contains("10.1.0.194", "credential broker");
        assertThat(unreached(dir, unnamed, true)).contains("no host.containers.internal", "broker");
        assertThat(unreached(dir, unread, true)).contains("could not be read (exit code 126)");
        assertThat(unreached(dir, elsewhere, false))
                .as("a task with package repositories alone")
                .contains("10.1.0.194", "package repository broker");
    }

    private static @org.jspecify.annotations.Nullable String unreached(
            final java.nio.file.Path dir,
            final org.fuin.porelo.testing.FakeCommandRunner runner,
            final boolean credential) {
        final PoreloContext context = plain(dir, runner);
        return CredentialWiring.unreached(
                new TaskRunner(runner, context.paths(), new org.fuin.porelo.runtime.Podman(runner)),
                "porelo-uc-example",
                CredentialWiring.called(credential));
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

    @Test
    void aCommandsLogIsSaidWithoutTheTokenOfARepositorysAddress(@TempDir java.nio.file.Path dir)
            throws Exception {
        // Harm: the environment holds the token only within an address, and a tool that prints
        // another address of the same repository has the start print the token.
        final String token = "porelo_pt_" + "b".repeat(32);
        final java.nio.file.Path log = dir.resolve("command.log");
        java.nio.file.Files.writeString(
                log, "fetching http://host.containers.internal:1/" + token + "/other/a.jar\n");

        assertThat(
                        CredentialWiring.commandLogEnd(
                                plain(dir, new org.fuin.porelo.testing.FakeCommandRunner()),
                                "porelo: a command failed",
                                log,
                                Map.of(
                                        "PORELO_REPOSITORY_CORP_URL",
                                        "http://host.containers.internal:1/" + token + "/corp/")))
                .contains("a command failed", "fetching")
                .doesNotContain(token);
    }
}
