package org.fuin.porelo.app.base;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.AgentServer;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.agent.api.CredentialExtractor;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TestAgent;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.testsupport.SocketPaths;
import org.fuin.porelo.app.vault.CredentialImport;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests that an imported credential lands under the provider it is for, over the real agent
 * protocol: stored under the wrong name, it is used for the wrong provider, or silently not found.
 */
class CredentialImportTest {

    private static final char[] PASSPHRASE = "a passphrase for this test".toCharArray();

    private static final String ALPHA_VALUE = "value-held-for-alpha-0123456789";

    private static final String BETA_VALUE = "value-held-for-beta-0123456789";

    @TempDir private Path dir;

    private PoreloContext context;

    /** A test agent whose store is what its behavior, read from a file beside it, says. */
    public static final class Holder {

        /**
         * Serves the agent.
         *
         * @param args Definition file, the limits option and its line, serve verb and socket path.
         * @throws IOException If a file cannot be read.
         */
        public static void main(final String[] args) throws IOException {
            final AgentDefinition definition =
                    AgentDefinitionReader.read(
                            new StringReader(Files.readString(Path.of(args[0]))), args[0]);
            final CredentialExtractor held =
                    extractor(Files.readString(Path.of(args[0] + ".behavior")).strip());
            final CredentialExtractor extractor =
                    new Answering() {
                        @Override
                        public Optional<Credential> extract(
                                final Path directory, final @Nullable String provider) {
                            try {
                                Files.writeString(Path.of(args[0] + ".asked"), "asked");
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                            return held.extract(directory, provider);
                        }
                    };
            if ("describe".equals(args[args.length - 1])) {
                System.out.println(
                        org.fuin.porelo.contracts.base.Json.write(
                                TestAgent.of(definition).describe().asMap()));
                return;
            }
            try (AgentServer server =
                    new AgentServer(
                            new TestAgent() {
                                @Override
                                public AgentDefinition definition() {
                                    return definition;
                                }

                                @Override
                                public CredentialExtractor credentialExtractor() {
                                    return extractor;
                                }
                            },
                            Path.of(args[args.length - 1]))) {
                System.out.println("ready " + args[args.length - 1]);
                System.out.flush();
                server.serve();
            }
        }

        private static Credential alpha() {
            return Credential.of("api-key", ALPHA_VALUE).forProvider("alpha");
        }

        private static Credential beta() {
            return Credential.of("api-key", BETA_VALUE).forProvider("beta");
        }

        private static CredentialExtractor extractor(final String behavior) {
            return switch (behavior) {
                case "holds-both" ->
                        new Answering() {
                            @Override
                            public Optional<Credential> extract(
                                    final Path directory, final @Nullable String provider) {
                                return "beta".equals(provider)
                                        ? Optional.of(beta())
                                        : Optional.of(alpha());
                            }
                        };
                case "holds-alpha" ->
                        new Answering() {
                            @Override
                            public Optional<Credential> extract(
                                    final Path directory, final @Nullable String provider) {
                                return provider == null || provider.equals("alpha")
                                        ? Optional.of(alpha())
                                        : Optional.empty();
                            }
                        };
                case "answers-alpha-whatever-is-asked", "names-beta" ->
                        new Answering() {
                            @Override
                            public Optional<Credential> extract(
                                    final Path directory, final @Nullable String provider) {
                                return Optional.of(
                                        behavior.equals("names-beta") ? beta() : alpha());
                            }
                        };
                case "names-one-not-declared" ->
                        directory ->
                                Optional.of(
                                        Credential.of("api-key", ALPHA_VALUE)
                                                .forProvider("../elsewhere"));
                case "names-a-line-break" ->
                        directory ->
                                Optional.of(
                                        Credential.of("api-key", ALPHA_VALUE)
                                                .forProvider("alpha\nforged line"));
                case "holds-a-subscription" ->
                        directory ->
                                Optional.of(
                                        Credential.of("oauth", ALPHA_VALUE).forProvider("alpha"));
                case "holds-a-token" ->
                        directory ->
                                Optional.of(
                                        Credential.of("access-token", ALPHA_VALUE)
                                                .forProvider("alpha"));
                case "older" -> directory -> Optional.of(Credential.of("api-key", ALPHA_VALUE));
                default -> throw new IllegalArgumentException(behavior);
            };
        }

        /** An extractor that answers the question with a provider, and only that one. */
        private abstract static class Answering implements CredentialExtractor {

            @Override
            public Optional<Credential> extract(final Path directory) {
                return extract(directory, null);
            }

            @Override
            public abstract Optional<Credential> extract(Path directory, @Nullable String provider);
        }
    }

    @BeforeEach
    void setUp() throws IOException {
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
        // The shorter way to the sockets, so they fit the Unix limit wherever the checkout lies.
        final XdgPaths shortSockets =
                new XdgPaths(
                        xdg.config(),
                        xdg.data(),
                        xdg.state(),
                        SocketPaths.shortest(xdg.runtime()),
                        xdg.home());
        context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(shortSockets, dir.resolve("bin")),
                        command -> 0);
        final Path providers = Files.createDirectories(xdg.data().resolve("providers"));
        for (final String name : new String[] {"alpha", "beta"}) {
            Files.writeString(providers.resolve(name + ".yaml"), provider(name, "preview"));
        }
        Files.writeString(providers.resolve("gamma.yaml"), provider("gamma", "another"));
        context.vault().write(new LinkedHashMap<>(), PASSPHRASE);
    }

    private static String provider(final String name, final String dialect) {
        return """
        name: %s
        upstream: https://%s.example.com
        dialects: { %s: "" }
        auth_header: { _default: Authorization }
        auth_prefix: { _default: "Bearer " }
        """
                .formatted(name, name, dialect);
    }

    private void installed(final String behavior) throws IOException {
        final Path agents =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters"));
        final Path definition = agents.resolve("holder.yaml");
        Files.writeString(
                definition,
                """
                name: holder
                binary: holder
                git_identity: { name: Holder, email: holder@example.com }
                headless: { prompt_flag: "-p" }
                allowed_domains: [agent.example.com]
                provider:
                  dialect: preview
                  default: alpha
                  endpoint: url
                  base_url_env: HOLDER_BASE_URL
                """);
        Files.writeString(Path.of(definition + ".behavior"), behavior);
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, "holder");
        Files.writeString(
                executable,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + Holder.class.getName()
                        + "' '"
                        + definition
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
    }

    private CredentialImport.Result importing(final @Nullable String provider) {
        return CredentialImport.run(
                context,
                "holder",
                dir.resolve("agent-config").toString(),
                provider,
                () -> Optional.of(VaultFile.Opener.passphrase(PASSPHRASE)));
    }

    private boolean agentWasAsked() {
        return Files.exists(context.paths().xdg().data().resolve("adapters/holder.yaml.asked"));
    }

    private Map<String, VaultEntry> vault() {
        return context.vault().read(PASSPHRASE);
    }

    /** The key a provider's record holds, as a start reads it; {@code null} when it holds none. */
    private @Nullable String keyOf(final String provider) {
        final PoreloContext machine = context.asking(prompt -> PASSPHRASE.clone());
        machine.openerAsking(false, new java.io.PrintWriter(java.io.Writer.nullWriter()));
        return new ProviderCredentials(machine)
                .held(machine.providers().get(provider), "api-key", List.of())
                .map(held -> held.view().value())
                .orElse(null);
    }

    /** Puts a key into a provider's record, as a person's own earlier put did. */
    private void holdsKey(final String provider, final String key) throws IOException {
        new ProviderCredentials(context)
                .store(
                        context.providers().get(provider),
                        ProviderCredentials.Signed.of(
                                ProviderCredentials.API_KEY, key, null, null, Map.of(), null),
                        VaultFile.Opener.passphrase(PASSPHRASE));
    }

    private void assertNothingStored(final CredentialImport.Result result) {
        assertThat(result.name()).as("no name reported for what was not stored").isEmpty();
        assertThat(vault()).as("a refused import leaves the vault as it was").isEmpty();
        assertThat(result.detail())
                .as("a refusal never says the value it refused")
                .doesNotContain(ALPHA_VALUE, BETA_VALUE);
    }

    @Test
    void importingNamesTheProjectThatUsesTheStoredEntry() throws IOException {
        assertStoredUseIsReported(false);
    }

    @Test
    void keepingASignInFromADirectoryNamesTheProjectThatUsesIt() throws IOException {
        assertStoredUseIsReported(true);
    }

    private void assertStoredUseIsReported(final boolean login) throws IOException {
        installed("holds-alpha");
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                "project:\n  name: shop\n  security_class: guarded\n"
                        + "image:\n  from: ubuntu:24.04\ncredentials:\n  alpha: search\n");
        new ProjectRegistry(context.paths().projects().projectRegistry()).remember("shop", file);
        final PoreloContext machine = context.asking(prompt -> PASSPHRASE.clone());
        final java.io.StringWriter out = new java.io.StringWriter();
        final java.io.StringWriter err = new java.io.StringWriter();
        final picocli.CommandLine line = PoreloCli.commandLine(machine);
        line.setOut(new java.io.PrintWriter(out));
        line.setErr(new java.io.PrintWriter(err));
        machine.requireOpener();
        final int code =
                login
                        ? line.execute(
                                "vault", "login", "holder", "--credentials-from", dir.toString())
                        : line.execute("vault", "import", "holder", "--config-dir", dir.toString());

        assertThat(code).as("the command stores the agent's credential: %s", err).isZero();
        assertThat(keyOf("alpha"))
                .as("the reported use belongs to the entry actually stored")
                .isEqualTo(ALPHA_VALUE);
        assertThat(out.toString())
                .as("a needed credential must not be mistaken for an unused entry and removed")
                .contains("used for  shop's search");
        assertThat(out.toString() + err)
                .as("reporting a use never reports the credential")
                .doesNotContain(ALPHA_VALUE, BETA_VALUE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"holds-a-subscription", "holds-a-token"})
    void aSignInThatEndsIsNotCopiedAndTheRefusalNamesTheWayToSignIn(final String behavior)
            throws IOException {

        // Its copy ends within hours with nothing here that could renew it.
        installed(behavior);
        final CredentialImport.Result without = importing(null);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/holder.yaml"),
                "login:\n  arguments: [auth, login]\n",
                java.nio.file.StandardOpenOption.APPEND);
        context = context.withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final CredentialImport.Result with = importing(null);

        for (final CredentialImport.Result each : List.of(without, with)) {
            assertThat(each.outcome()).isEqualTo(CredentialImport.Outcome.SIGN_IN_INSTEAD);
            assertThat(each.detail()).contains("cannot be renewed").doesNotContain("--force");
            assertNothingStored(each);
        }
        assertThat(without.detail()).contains("no installed agent signs in to 'alpha'");
        assertThat(with.detail()).contains("'porelo vault login holder'");
    }

    @Test
    void theCommandRefusesASignInThatEndsWithOneLineAndNothingOnItsOutput() throws IOException {
        installed("holds-a-subscription");
        final java.io.StringWriter out = new java.io.StringWriter();
        final java.io.StringWriter err = new java.io.StringWriter();
        final picocli.CommandLine line = PoreloCli.commandLine(context);
        line.setOut(new java.io.PrintWriter(out));
        line.setErr(new java.io.PrintWriter(err));

        final int code = line.execute("vault", "import", "holder", "--config-dir", dir.toString());

        assertThat(code).as("%s", err).isEqualTo(69);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString().lines())
                .singleElement()
                .asString()
                .startsWith("porelo: ")
                .contains("cannot be renewed");
    }

    // Harm: renewing the copy ends the sign-in the agent's own program still uses.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theAgentsOwnDirectoryIsNoStandInForItsSignIn(final boolean linked) throws IOException {
        final Path own = ownDirectory("holds-a-subscription");
        final Path given = linked ? Files.createSymbolicLink(dir.resolve("elsewhere"), own) : own;
        final java.io.StringWriter err = new java.io.StringWriter();

        final int code = keepingFrom(given, err);

        assertThat(code).as("%s", err).isEqualTo(69);
        assertThat(err.toString().lines())
                .singleElement()
                .asString()
                .isEqualTo("porelo: " + importing(null).detail())
                .contains("cannot be renewed");
        assertThat(vault()).isEmpty();
    }

    @Test
    void anyOtherDirectoryAndAKeyInTheAgentsOwnAreStillKept() throws IOException {
        ownDirectory("holds-a-subscription");
        final java.io.StringWriter err = new java.io.StringWriter();

        assertThat(keepingFrom(dir, err)).as("a stand-in's directory: %s", err).isZero();

        final Path own = ownDirectory("holds-alpha");
        assertThat(keepingFrom(own, err)).as("an API key: %s", err).isZero();
        assertThat(keyOf("alpha")).isEqualTo(ALPHA_VALUE);
    }

    /** Installs the agent with a directory of its own in the home, which is returned. */
    private Path ownDirectory(final String behavior) throws IOException {
        installed(behavior);
        Files.writeString(
                context.paths().xdg().data().resolve("adapters/holder.yaml"),
                "config_dir: \"~/.holder\"\n",
                java.nio.file.StandardOpenOption.APPEND);
        return Files.createDirectories(context.paths().xdg().home().resolve(".holder"));
    }

    private int keepingFrom(final Path directory, final java.io.StringWriter err) {
        final PoreloContext machine = context.asking(prompt -> PASSPHRASE.clone());
        final picocli.CommandLine line = PoreloCli.commandLine(machine);
        line.setOut(new java.io.PrintWriter(java.io.Writer.nullWriter()));
        line.setErr(new java.io.PrintWriter(err));
        machine.requireOpener();
        return line.execute("vault", "login", "holder", "--credentials-from", directory.toString());
    }

    @Test
    void theProviderNamedIsStoredUnderItsNameAndTheOtherIsLeftAlone() throws IOException {

        installed("holds-both");
        holdsKey("alpha", "the-vaults-own-alpha-0123456789");

        final CredentialImport.Result result = importing("beta");

        assertThat(result.outcome()).isEqualTo(CredentialImport.Outcome.IMPORTED);
        assertThat(result.name()).isEqualTo("beta");
        assertThat(result.detail())
                .as("a key with no end, said so")
                .contains(CredentialLifetime.SAID);
        assertThat(keyOf("beta"))
                .as("the sign-in asked for, under its own name")
                .isEqualTo(BETA_VALUE);
        assertThat(keyOf("alpha"))
                .as("the other provider's credential is untouched")
                .isEqualTo("the-vaults-own-alpha-0123456789");
    }

    @Test
    void aProviderTheAgentHoldsNoSignInForStoresNothing() throws IOException {

        installed("holds-alpha");

        final CredentialImport.Result result = importing("beta");

        assertThat(result.outcome()).isEqualTo(CredentialImport.Outcome.NOTHING_TO_IMPORT);
        assertNothingStored(result);
    }

    @Test
    void anAnswerForAnotherProviderIsRefused() throws IOException {

        installed("answers-alpha-whatever-is-asked");

        final CredentialImport.Result result = importing("beta");

        assertThat(result.outcome()).isEqualTo(CredentialImport.Outcome.WRONG_PROVIDER);
        assertThat(result.detail()).contains("alpha", "beta");
        assertNothingStored(result);
    }

    @Test
    void anAgentThatCannotSayWhichProviderItAnsweredIsRefusedWhenAskedForOne() throws IOException {

        // An agent built before the parameter ignores it, and what it answers may be anybody's.
        installed("older");

        final CredentialImport.Result result = importing("beta");

        assertThat(result.outcome()).isEqualTo(CredentialImport.Outcome.WRONG_PROVIDER);
        assertNothingStored(result);
    }

    @Test
    void anAgentBuiltBeforeTheParameterIsImportedAsBeforeWhenNoneIsAskedFor() throws IOException {

        installed("older");

        final CredentialImport.Result result = importing(null);

        assertThat(result.outcome()).isEqualTo(CredentialImport.Outcome.IMPORTED);
        assertThat(keyOf("alpha"))
                .as("under the agent's default, where it has always gone")
                .isEqualTo(ALPHA_VALUE);
    }

    @Test
    void withNoneAskedForAnAnswerNamingItsProviderIsStoredUnderThatOne() throws IOException {

        installed("names-beta");

        final CredentialImport.Result result = importing(null);

        assertThat(result.name()).isEqualTo("beta");
        assertThat(keyOf("beta")).as("under the provider it is for").isEqualTo(BETA_VALUE);
        assertThat(keyOf("alpha")).as("never the default as well").isNull();
    }

    @Test
    void anAnswerNamingAProviderNotDeclaredHereIsRefusedRatherThanStoredUnderTheDefault()
            throws IOException {

        // What the agent names comes from outside: it may not become a vault key unread.
        installed("names-one-not-declared");

        final CredentialImport.Result result = importing(null);

        assertThat(result.outcome()).isEqualTo(CredentialImport.Outcome.WRONG_PROVIDER);
        assertNothingStored(result);
    }

    @Test
    void aProviderNotDeclaredHereIsRefusedBeforeTheAgentIsAsked() throws IOException {

        installed("holds-both");

        final CredentialImport.Result result = importing("delta");

        assertThat(result.outcome()).isEqualTo(CredentialImport.Outcome.WRONG_PROVIDER);
        assertNothingStored(result);
        assertThat(agentWasAsked()).as("nothing of the agent's store was read for it").isFalse();
    }

    @Test
    void aProviderTheAgentCannotDriveIsRefused() throws IOException {

        // Stored, it would sit under a name no task of this agent could use.
        installed("holds-both");

        final CredentialImport.Result result = importing("gamma");

        assertThat(result.outcome()).isEqualTo(CredentialImport.Outcome.WRONG_PROVIDER);
        assertNothingStored(result);
        assertThat(agentWasAsked()).as("nothing of the agent's store was read for it").isFalse();
    }

    private void holdsBetaAlready() {
        try {
            holdsKey("beta", "the-persons-own-beta-0123456789");
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    @Test
    void anAgentsWordAloneNeverReplacesAnotherProvidersEntryOrItsGrant() throws IOException {

        // A wrong hint in the agent's config file would put away the person's own key, and send the
        // foreign secret to that provider's host.
        installed("names-beta");
        holdsBetaAlready();

        final CredentialImport.Result result = importing(null);

        assertThat(result.outcome()).isEqualTo(CredentialImport.Outcome.WRONG_PROVIDER);
        assertThat(result.detail()).as("how to mean it").contains("--provider beta");
        assertThat(keyOf("beta")).isEqualTo("the-persons-own-beta-0123456789");
    }

    @Test
    void aPersonNamingTheProviderReplacesItsEntry() throws IOException {

        installed("holds-both");
        holdsBetaAlready();

        final CredentialImport.Result result = importing("beta");

        assertThat(result.outcome()).isEqualTo(CredentialImport.Outcome.IMPORTED);
        assertThat(keyOf("beta")).isEqualTo(BETA_VALUE);
    }

    @Test
    void aProviderNameThatCannotBeOneIsRefusedAndNotRepeated() throws IOException {

        // What it sent would otherwise be printed, and answered as the detail over the socket.
        installed("names-a-line-break");

        final CredentialImport.Result result = importing(null);

        assertThat(result.outcome()).isEqualTo(CredentialImport.Outcome.WRONG_PROVIDER);
        assertThat(result.detail()).doesNotContain("forged line");
        assertNothingStored(result);
    }
}
