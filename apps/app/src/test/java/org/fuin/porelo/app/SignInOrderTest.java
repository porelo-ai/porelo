package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.StartCheck;
import org.fuin.porelo.app.task.StartCheckRequest;
import org.fuin.porelo.app.testsupport.SocketPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests that every place that tells a person how to give an agent its credential names the agent's
 * own sign-in first and the copy of what it holds on this machine second, as the alternative.
 */
class SignInOrderTest {

    /** Signed in on this machine to the provider the agent defaults to, and importable. */
    private static final String SIGNED_IN_HERE = "SIGNED_IN,true,alpha,API_KEY,/home/x/.tool/in";

    private static final String LOGIN = "porelo vault login only";

    private static final String IMPORT = "porelo vault import only --provider alpha";

    private static final String MINIMAL =
            """
            project:
              name: "uc"
              security_class: "guarded"
            image:
              from: "ubuntu:24.04"
            """;

    static PoreloContext context(final Path dir) throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        Files.createDirectories(dir.resolve("bin"));
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final Path binary = dir.resolve("bin").resolve(name);
            Files.writeString(binary, "#!/bin/sh\n");
            binary.toFile().setExecutable(true);
        }
        return new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(
                                new XdgPaths(
                                        xdg.config(),
                                        xdg.data(),
                                        xdg.state(),
                                        SocketPaths.shortest(xdg.runtime()),
                                        xdg.home()),
                                dir.resolve("bin")),
                        command -> 0)
                .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
    }

    /** An agent that signs itself in, found signed in on this machine, whose provider is alpha. */
    private static PoreloContext withAgent(final Path dir, final boolean signsIn)
            throws IOException {
        final PoreloContext context = context(dir);
        AgentChoiceTest.provider(context, "alpha", "spoken");
        AgentChoiceTest.installed(context, "only", SIGNED_IN_HERE);
        if (signsIn) {
            Files.writeString(
                    context.paths().xdg().data().resolve("adapters/only.yaml"),
                    "login:\n  arguments: [auth, login]\n",
                    StandardOpenOption.APPEND);
        }
        return context;
    }

    private static String setup(final PoreloContext context) {
        final StringWriter out = new StringWriter();
        final CommandLine command = PoreloCli.commandLine(context);
        command.setOut(new PrintWriter(out));
        command.setErr(new PrintWriter(new StringWriter()));
        assertThat(command.execute("setup")).isZero();
        return out.toString();
    }

    private static StartCheck.Result start(final PoreloContext context, final Path dir)
            throws IOException {
        return start(context, dir, "only", null);
    }

    static StartCheck.Result start(
            final PoreloContext context,
            final Path dir,
            final @Nullable String agent,
            final @Nullable String provider)
            throws IOException {
        final Path project = dir.resolve("project.yml");
        Files.writeString(project, MINIMAL);
        return StartCheck.check(
                context,
                StartCheckRequest.builder()
                        .projectFile(project)
                        .agentName(agent)
                        .providerName(provider)
                        .credentialType(null)
                        .needsRepository(false)
                        .build());
    }

    @Test
    void setupNamesTheSignInBeforeTheImportForAProviderWithNoCredential(@TempDir final Path dir)
            throws IOException {

        final String said = setup(withAgent(dir, true));

        assertThat(said).contains("only has none for 'alpha'").contains(LOGIN).contains(IMPORT);
        assertThat(said.indexOf(LOGIN)).as("login first").isLessThan(said.indexOf(IMPORT));
        assertThat(said)
                .as("the import is the alternative")
                .contains(", or copy the API key 'only'");
    }

    @Test
    void setupNamesOnlyTheImportForAnAgentThatCannotSignInHere(@TempDir final Path dir)
            throws IOException {

        final String said = setup(withAgent(dir, false));

        assertThat(said).contains(IMPORT).doesNotContain("vault login");
    }

    @Test
    void setupNamesNeitherForAProviderThatHoldsARecord(@TempDir final Path dir) throws Exception {

        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = withAgent(dir, true);
        final KernelKeyring keyring =
                AgentChoiceTest.openVault(context, Map.of("alpha", VaultEntry.of("made-up-value")));
        try {
            final String said = setup(context);

            assertThat(said).doesNotContain("vault login").doesNotContain("vault import");
        } finally {
            keyring.forget();
        }
    }

    @Test
    void aStartRefusedForTheMissingCredentialNamesTheSignInFirstAndTheImportSecond(
            @TempDir final Path dir) throws IOException {

        final StartCheck.Result result = start(withAgent(dir, true), dir);

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.CREDENTIAL_MISSING);
        assertThat(result.detail()).contains(LOGIN).contains(IMPORT);
        assertThat(result.detail().indexOf(LOGIN))
                .as("login first")
                .isLessThan(result.detail().indexOf(IMPORT));
    }

    @Test
    void theDaemonsAnswerCarriesTheSameOrderAsTheWholeCommands(@TempDir final Path dir)
            throws IOException {

        final StartCheck.Result answer = start(withAgent(dir, true), dir);

        assertThat(answer.loginCommand()).containsExactly("porelo", "vault", "login", "only");
        assertThat(answer.importCommand())
                .containsExactly("porelo", "vault", "import", "only", "--provider", "alpha");
        assertThat(answer.detail())
                .contains(LOGIN + "', or copy the API key 'only' already holds with '" + IMPORT);
    }

    @Test
    void theDaemonsAnswerNamesNoLoginForAnAgentThatCannotSignInHere(@TempDir final Path dir)
            throws IOException {

        final StartCheck.Result answer = start(withAgent(dir, false), dir);

        assertThat(answer.loginCommand()).isEmpty();
        assertThat(answer.detail()).doesNotContain("vault login");
    }

    @Test
    void aSubscriptionFoundHereIsNamedNoImportAnywhere(@TempDir final Path dir) throws IOException {

        // Named, the import would be refused: a copy of it cannot be renewed.
        final PoreloContext context = withAgent(dir, true);
        AgentChoiceTest.installed(
                context, "only", "SIGNED_IN,true,alpha,SUBSCRIPTION,/home/x/.only/in");
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/only.yaml"),
                "login:\n  arguments: [auth, login]\n",
                StandardOpenOption.APPEND);

        final String said = setup(context);
        final StartCheck.Result answer = start(context, dir);

        assertThat(said).contains(LOGIN).doesNotContain("vault import");
        assertThat(answer.outcome()).isEqualTo(StartCheck.Outcome.CREDENTIAL_MISSING);
        assertThat(answer.detail()).contains(LOGIN).doesNotContain("vault import");
        assertThat(answer.importCommand()).isEmpty();
        assertThat(answer.loginCommand()).containsExactly("porelo", "vault", "login", "only");
    }

    @Test
    void anotherInstalledAgentsSignInIsNamedWhereTheAgentHasNoneOfItsOwn(@TempDir final Path dir)
            throws IOException {

        // Without it the start would name no way at all beside an agent that has one.
        final PoreloContext context = withAgent(dir, true);
        AgentChoiceTest.installed(context, "keyless", "NOT_SIGNED_IN,,,,/home/x/.keyless");

        final StartCheck.Result answer = start(context, dir, "keyless", null);

        assertThat(answer.loginCommand()).containsExactly("porelo", "vault", "login", "only");
    }

    /** Harm: a person is told to go ahead, or to make a copy that ends the same way. */
    @Test
    void aCredentialThatEndedIsMissingAndNamesANewOneNeverTheImport(@TempDir final Path dir)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(), "no kernel keyring here");
        final StartCheck.Result signIn = ended(dir.resolve("a"), "oauth");
        final StartCheck.Result key = ended(dir.resolve("b"), "api-key");

        assertThat(signIn.outcome()).isEqualTo(StartCheck.Outcome.CREDENTIAL_MISSING);
        assertThat(signIn.detail())
                .contains("sign-in for 'alpha' ended at 2020-01-01T00:00:00Z", LOGIN)
                .doesNotContain("vault import");
        assertThat(signIn.importCommand()).isEmpty();
        assertThat(signIn.loginCommand()).containsExactly("porelo", "vault", "login", "only");
        assertThat(key.outcome()).isEqualTo(StartCheck.Outcome.CREDENTIAL_MISSING);
        assertThat(key.detail())
                .contains("key for 'alpha' ended at", "porelo vault put alpha")
                .doesNotContain("vault login", "vault import");
        assertThat(key.importCommand()).isEmpty();
    }

    /** Harm: a person told that all is well meets the refusal only at the start. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"oauth", "api-key"})
    void setupSaysOfACredentialThatEndedWhatAStartSays(final String kind, @TempDir final Path dir)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = withAgent(dir, true);
        final KernelKeyring keyring = AgentChoiceTest.openVault(context, Map.of());
        try {
            ProviderRecords.ended(
                    context, "alpha", kind, false, "made-up-passphrase".toCharArray());

            assertThat(setup(context).lines())
                    .contains("credential only: " + start(context, dir).detail());
        } finally {
            keyring.forget();
        }
    }

    /** Harm: a person signs in anew although Porelo renews the sign-in, or another one holds. */
    @Test
    void setupSaysNothingOfAnEndedSignInThatIsRenewedOrStandsBesideAGoodKey(@TempDir final Path dir)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(), "no kernel keyring here");
        assertThat(setupBeside(dir.resolve("renewed"), true, Map.of()))
                .doesNotContain("credential only");
        assertThat(
                        setupBeside(
                                dir.resolve("beside"),
                                false,
                                Map.of("alpha", VaultEntry.of("made-up-value"))))
                .doesNotContain("credential only");
    }

    private static String setupBeside(
            final Path dir, final boolean renewed, final Map<String, VaultEntry> kept)
            throws Exception {
        final PoreloContext context = withAgent(Files.createDirectories(dir), true);
        final KernelKeyring keyring = AgentChoiceTest.openVault(context, kept);
        try {
            ProviderRecords.ended(
                    context, "alpha", "oauth", renewed, "made-up-passphrase".toCharArray());
            return setup(context);
        } finally {
            keyring.forget();
        }
    }

    private static StartCheck.Result ended(final Path dir, final String kind) throws Exception {
        final PoreloContext context = withAgent(Files.createDirectories(dir), true);
        final KernelKeyring keyring = AgentChoiceTest.openVault(context, Map.of());
        try {
            ProviderRecords.ended(
                    context, "alpha", kind, false, "made-up-passphrase".toCharArray());
            return start(context, dir);
        } finally {
            keyring.forget();
        }
    }
}
