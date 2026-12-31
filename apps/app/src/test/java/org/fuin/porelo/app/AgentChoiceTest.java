package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentContracts;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.AgentDefinitionReader;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.agent.api.AgentServer;
import org.fuin.porelo.agent.api.Finder;
import org.fuin.porelo.agent.api.Finding;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.task.StartCheck;
import org.fuin.porelo.app.task.StartCheckRequest;
import org.fuin.porelo.app.testsupport.SocketPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.KernelKeyring;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Which agent a start on a repository works with: {@code --agent}, the repository's, the machine's.
 */
public class AgentChoiceTest {

    private static Repository workedWith(final String agent) {
        return new Repository("backend", null, "", agent, null);
    }

    @Test
    void theRepositorysAgentIsTakenWhenNoneIsNamed() {
        assertThat(AgentChoice.wanted(null, workedWith("helper")))
                .as("the project file's agent for the repository, said as its source")
                .isEqualTo(new AgentChoice.Wanted("helper", AgentChoice.Source.REPOSITORY));
    }

    @Test
    void agentWinsOverTheRepositorysAgent() {
        assertThat(AgentChoice.wanted("worker", workedWith("helper")))
                .isEqualTo(new AgentChoice.Wanted("worker", AgentChoice.Source.OPTION));
    }

    @Test
    void withoutEitherTheMachineDecides() {
        assertThat(AgentChoice.wanted(null, new Repository("site", null)))
                .isEqualTo(new AgentChoice.Wanted(null, AgentChoice.Source.MACHINE));
        assertThat(AgentChoice.wanted(null, null))
                .isEqualTo(new AgentChoice.Wanted(null, AgentChoice.Source.MACHINE));
    }

    @Test
    void aRepositorysAgentThatIsNotInstalledRefusesTheStartAndSaysHowToGetIt(
            @TempDir final Path dir) throws Exception {

        // Taking whatever is installed instead would start another agent than the project file
        // names, and its commits would go by the wrong name.
        final Path agents = Files.createDirectories(dir.resolve("agents"));
        try (InstalledAgents installed =
                new InstalledAgents(new AgentDirectory(List.of(agents)), dir.resolve("run"))) {

            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context(dir), installed, null, workedWith("helper"));

            assertThat(choice.refusal()).isEqualTo(AgentChoice.AgentRefusal.UNKNOWN_AGENT);
            assertThat(choice.source()).isEqualTo(AgentChoice.Source.REPOSITORY);
            assertThat(choice.detail())
                    .as("the agent, the repository, what to install and the way around it")
                    .contains("'helper'")
                    .contains("'backend'")
                    .contains("install the package of the agent 'helper'")
                    .contains("--agent");
        }
    }

    private static PoreloContext context(final Path dir) {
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
                command -> 0);
    }

    /** A test agent saying what a file beside its definition says it finds. */
    public static final class Reporting {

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
            if ("describe".equals(args[args.length - 1])) {
                System.out.println(
                        org.fuin.porelo.contracts.base.Json.write(
                                TestAgent.of(definition).describe().asMap()));
                return;
            }
            final String said = Files.readString(Path.of(args[0] + ".finds")).strip();
            if (said.equals("older") || said.equals("errors")) {
                older(definition, args[args.length - 1], said.equals("errors"));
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
                                public Finder finder() {
                                    return directory -> findings(said);
                                }
                            },
                            Path.of(args[args.length - 1]))) {
                System.out.println("ready " + args[args.length - 1]);
                System.out.flush();
                server.serve();
            }
        }

        /** Serves an agent whose describe leaves out {@code find}, or whose {@code find} fails. */
        private static void older(
                final AgentDefinition definition, final String socket, final boolean errors) {
            try (AgentServer server =
                    new AgentServer(
                            new TestAgent() {
                                @Override
                                public AgentDefinition definition() {
                                    return definition;
                                }

                                @Override
                                public Finder finder() {
                                    return directory -> {
                                        throw new IllegalStateException(
                                                "value-that-must-not-be-told");
                                    };
                                }

                                @Override
                                public org.fuin.porelo.wire.adapter.AdapterDescription describe() {
                                    final var all = super.describe().service("agent").orElseThrow();
                                    return org.fuin.porelo.wire.adapter.AdapterDescription.of(
                                            "only",
                                            List.of(),
                                            org.fuin.porelo.wire.adapter.AdapterDescription.Service
                                                    .of(
                                                            AgentContracts.AGENT,
                                                            all.credentialKinds(),
                                                            all.functions().stream()
                                                                    .filter(
                                                                            function ->
                                                                                    errors
                                                                                            || !function
                                                                                                    .equals(
                                                                                                            "find"))
                                                                    .toArray(String[]::new)));
                                }
                            },
                            Path.of(socket))) {
                System.out.println("ready " + socket);
                System.out.flush();
                server.serve();
            }
        }

        private static List<Finding> findings(final String said) throws IOException {
            if (said.equals("throws")) {
                throw new IllegalStateException("nothing can be read");
            }
            if (said.equals("hangs")) {
                try {
                    Thread.sleep(java.time.Duration.ofHours(1));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            final List<Finding> findings = new ArrayList<>();
            for (final String one : said.split(";")) {
                final String[] fields = one.split(",", -1);
                findings.add(
                        new Finding(
                                Finding.What.SIGN_IN,
                                fields[4].isEmpty() ? null : fields[4],
                                Finding.SignedIn.valueOf(fields[0]),
                                fields[1].isEmpty() ? null : Boolean.valueOf(fields[1]),
                                fields[2].isEmpty() ? null : fields[2],
                                fields[3].isEmpty() ? null : Finding.Kind.valueOf(fields[3])));
            }
            return findings;
        }
    }

    /** Public for the tests that use it, which live in another package. */
    public static void provider(
            final PoreloContext context, final String name, final String dialect)
            throws IOException {
        final Path providers =
                Files.createDirectories(context.paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve(name + ".yaml"),
                """
                name: %s
                upstream: https://%s.example.com
                dialects: { %s: "" }
                auth_header: { _default: Authorization }
                auth_prefix: { _default: "Bearer " }
                """
                        .formatted(name, name, dialect));
    }

    /** Public for the tests that use it, which live in another package. */
    public static void installed(final PoreloContext context, final String name, final String finds)
            throws IOException {
        final Path agents =
                Files.createDirectories(context.paths().xdg().data().resolve("adapters"));
        final Path definition = agents.resolve(name + ".yaml");
        Files.writeString(
                definition,
                """
                name: %s
                binary: %s-cli
                config_dir: "~/.%s"
                git_identity: { name: Reporting, email: reporting@example.com }
                headless: { prompt_flag: "-p" }
                allowed_domains: [agent.example.com]
                provider:
                  dialect: spoken
                  default: alpha
                  endpoint: url
                  base_url_env: REPORTING_BASE_URL
                  token_env: { _default: REPORTING_KEY }
                """
                        .formatted(name, name, name));
        Files.writeString(Path.of(definition + ".finds"), finds);
        final Path executable = org.fuin.porelo.testing.Adapters.file(agents, name);
        Files.writeString(
                executable,
                "#!/bin/sh\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + Reporting.class.getName()
                        + "' '"
                        + definition
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
    }

    private static PoreloContext withProviders(final Path dir) throws IOException {
        final PoreloContext context = context(dir);
        provider(context, "alpha", "spoken");
        provider(context, "beta", "spoken");
        provider(context, "gamma", "another");
        return context;
    }

    private static final String SIGNED_IN_ALPHA =
            "SIGNED_IN,true,alpha,API_KEY,/home/x/.tool/first";

    public static final String SIGNED_IN_BETA = "SIGNED_IN,true,beta,SUBSCRIPTION,/home/x/.tool/in";

    public static final String NOT_SIGNED_IN = "NOT_SIGNED_IN,,,,/home/x/.tool/empty";

    private static final String CANNOT_SAY = "CANNOT_SAY,,,,";

    @Test
    void theOneFoundSignedInIsChosenAndItsProviderAndWhereAreKept(@TempDir final Path dir)
            throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "first", NOT_SIGNED_IN);
        installed(context, "second", SIGNED_IN_BETA);

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.refusal()).isNull();
            assertThat(choice.agent().name()).isEqualTo("second");
            assertThat(choice.source()).isEqualTo(AgentChoice.Source.SIGNED_IN);
            assertThat(choice.provider())
                    .as("the provider it is signed in to, not its default")
                    .isEqualTo("beta");
            assertThat(choice.chosen().path()).isEqualTo("/home/x/.tool/in");
        }
    }

    @Test
    void theSignInTheVaultAlreadyHoldsIsChosenOverOneFoundBeforeIt(@TempDir final Path dir)
            throws Exception {

        // Prevents a start being refused for a sign-in nobody chose, with the chosen one imported.
        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = withProviders(dir);
        installed(context, "only", SIGNED_IN_ALPHA + ";" + SIGNED_IN_BETA);
        final char[] passphrase = "made-up-passphrase".toCharArray();
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, Map.of("beta", VaultEntry.of("made-up-value")), passphrase);
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        keyring.store(passphrase);

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.agent().name()).isEqualTo("only");
            assertThat(choice.provider())
                    .as("the imported provider, not the one found first")
                    .isEqualTo("beta");
            assertThat(choice.chosen().path()).isEqualTo("/home/x/.tool/in");
        } finally {
            keyring.forget();
        }
    }

    /** Writes a vault holding these entries and opens it through the keyring, which is returned. */
    public static KernelKeyring openVault(
            final PoreloContext context, final Map<String, VaultEntry> entries) throws IOException {
        final char[] passphrase = "made-up-passphrase".toCharArray();
        Files.createDirectories(context.vault().path().getParent());
        ProviderRecords.write(context, entries, passphrase);
        final KernelKeyring keyring = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        keyring.store(passphrase);
        return keyring;
    }

    @Test
    void anAgentWithNoSignInOfItsOwnIsSignedInThroughTheVaultHoldingItsProvider(
            @TempDir final Path dir) throws Exception {

        // Prevents a start's choice offering as not signed in an agent the vault signs in.
        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = withProviders(dir);
        installed(context, "only", NOT_SIGNED_IN);
        final KernelKeyring keyring =
                openVault(context, Map.of("alpha", VaultEntry.of("made-up-value")));

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.chosen().state())
                    .as("the vault holds what its start uses, so it is signed in")
                    .isEqualTo(Finding.SignedIn.SIGNED_IN);
            assertThat(choice.chosen().throughVault())
                    .as("signed in by the vault, not by files of its own")
                    .isTrue();
            assertThat(choice.provider())
                    .as("the provider whose credential the vault holds")
                    .isEqualTo("alpha");
            assertThat(choice.source())
                    .as("chosen as the one found signed in")
                    .isEqualTo(AgentChoice.Source.SIGNED_IN);
            assertThat(choice.line(dir))
                    .as("the start's line says where the sign-in is")
                    .isEqualTo("agent only, signed in through the Porelo-Vault to alpha");
            assertThat(choice.picked("only"))
                    .as("the same where a person picked it")
                    .isEqualTo("agent only, signed in through the Porelo-Vault to alpha");
        } finally {
            keyring.forget();
        }
    }

    @Test
    void aShutVaultLeavesAnAgentWithNoSignInOfItsOwnUnknownNeverNotSignedIn(@TempDir final Path dir)
            throws Exception {

        // Prevents a shut vault, which may hold the credential, being told as "not signed in".
        final PoreloContext context = withProviders(dir);
        installed(context, "only", NOT_SIGNED_IN);
        Files.createDirectories(context.vault().path().getParent());
        context.vault()
                .write(
                        Map.of("alpha", VaultEntry.of("made-up-value")),
                        "made-up-passphrase".toCharArray());

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Found found =
                    AgentChoice.considerAgent(context, agents, null, null).chosen();

            assertThat(found.state())
                    .as("what the shut vault holds cannot be said")
                    .isEqualTo(Finding.SignedIn.CANNOT_SAY);
            assertThat(found.throughVault()).as("nothing was read from it").isFalse();
        }
    }

    @Test
    void aVaultHoldingNothingTheAgentCanDriveLeavesItNotSignedIn(@TempDir final Path dir)
            throws Exception {

        // Prevents an entry for a provider the agent cannot drive passing as its sign-in.
        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = withProviders(dir);
        installed(context, "only", NOT_SIGNED_IN);
        final KernelKeyring keyring =
                openVault(context, Map.of("gamma", VaultEntry.of("made-up-value")));

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Found found =
                    AgentChoice.considerAgent(context, agents, null, null).chosen();

            assertThat(found.state())
                    .as("the open vault holds nothing its start could use")
                    .isEqualTo(Finding.SignedIn.NOT_SIGNED_IN);
            assertThat(found.throughVault()).as("nothing it holds counted").isFalse();
        } finally {
            keyring.forget();
        }
    }

    @Test
    void withNothingHeldTheFirstFoundStays(@TempDir final Path dir) throws Exception {

        // Prevents the order the agent gave being lost when the vault holds neither.
        final PoreloContext context = withProviders(dir);
        installed(context, "only", SIGNED_IN_ALPHA + ";" + SIGNED_IN_BETA);

        try (InstalledAgents agents = context.agents()) {
            assertThat(AgentChoice.considerAgent(context, agents, null, null).provider())
                    .as("no vault here: the agent's order decides")
                    .isEqualTo("alpha");
        }
    }

    @Test
    void cannotSayAndNotSignedInStillRefuseForSomebodyToChoose(@TempDir final Path dir)
            throws Exception {

        // Taking the one that said "not signed in" would read the other's silence as a no.
        final PoreloContext context = withProviders(dir);
        installed(context, "first", CANNOT_SAY);
        installed(context, "second", NOT_SIGNED_IN);

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.refusal()).isEqualTo(AgentChoice.AgentRefusal.SEVERAL_AGENTS);
            assertThat(choice.agent()).isNull();
        }
    }

    @Test
    void severalSignedInRefuseAndAreNamedFirst(@TempDir final Path dir) throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "first", NOT_SIGNED_IN);
        installed(context, "second", SIGNED_IN_BETA);
        installed(context, "third", SIGNED_IN_BETA);

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.refusal()).isEqualTo(AgentChoice.AgentRefusal.SEVERAL_AGENTS);
            assertThat(choice.signedIn()).containsExactly("second", "third");
            assertThat(choice.found().stream().map(AgentChoice.Found::agent))
                    .containsExactly("second", "third", "first");
        }
    }

    @Test
    void aNameWinsOverWhatIsFoundAndNoAgentIsAsked(@TempDir final Path dir) throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "first", NOT_SIGNED_IN);
        installed(context, "second", SIGNED_IN_BETA);

        try (InstalledAgents agents = context.agents()) {
            assertThat(AgentChoice.considerAgent(context, agents, "first", null).agent().name())
                    .isEqualTo("first");
            final AgentChoice.Choice byProject =
                    AgentChoice.considerAgent(context, agents, null, workedWith("first"));
            assertThat(byProject.agent().name()).isEqualTo("first");
            assertThat(byProject.found()).as("asked only when no name decides").isEmpty();
            assertThat(byProject.provider()).as("no vault holds one").isNull();
        }
    }

    /** The agent's own answers beside which the vault decides; "none" declares no directory. */
    private static final List<String> ANSWERS =
            List.of(NOT_SIGNED_IN, SIGNED_IN_ALPHA, SIGNED_IN_BETA, CANNOT_SAY, "throws", "none");

    /** Harm: whether a start finds its credential depends on how its agent was named. */
    @ParameterizedTest
    @CsvSource({"beta, beta", "alpha, alpha", "alpha beta, alpha"})
    void theProviderTheVaultHoldsIsTakenHoweverTheAgentIsNamedAndWhateverItFound(
            final String held, final String expected, @TempDir final Path dir) throws Exception {

        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = withProviders(dir);
        for (int i = 0; i < ANSWERS.size(); i++) {
            installed(context, "agent-" + i, ANSWERS.get(i));
            if (ANSWERS.get(i).equals("none")) {
                final Path definition =
                        context.paths().xdg().data().resolve("adapters/agent-" + i + ".yaml");
                Files.writeString(
                        definition,
                        Files.readString(definition).replaceFirst("(?m)^config_dir:.*\\n", ""));
            }
        }
        final Map<String, VaultEntry> entries = new java.util.HashMap<>();
        for (final String name : held.split(" ")) {
            entries.put(name, VaultEntry.of("made-up-value"));
        }
        final KernelKeyring keyring = openVault(context, entries);

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice unnamed =
                    AgentChoice.considerAgent(context, agents, null, null);
            final var softly = new org.assertj.core.api.SoftAssertions();
            for (int i = 0; i < ANSWERS.size(); i++) {
                final String agent = "agent-" + i;
                softly.assertThat(
                                AgentChoice.considerAgent(context, agents, agent, null).provider())
                        .as("named with --agent, answering " + ANSWERS.get(i))
                        .isEqualTo(expected);
                softly.assertThat(
                                AgentChoice.considerAgent(context, agents, null, workedWith(agent))
                                        .provider())
                        .as("named by the project file, answering " + ANSWERS.get(i))
                        .isEqualTo(expected);
                softly.assertThat(unnamed.foundBy(agent).provider())
                        .as("not named, answering " + ANSWERS.get(i))
                        .isEqualTo(expected);
                softly.assertThat(unnamed.foundBy(agent).state())
                        .as("not named, answering " + ANSWERS.get(i))
                        .isEqualTo(Finding.SignedIn.SIGNED_IN);
            }
            softly.assertAll();
        } finally {
            keyring.forget();
        }
    }

    /** Harm: naming the agent, or an update, moves a run to another account that is signed in. */
    @ParameterizedTest
    @CsvSource({"true, delta", "false, beta"})
    void ofSeveralOtherProvidersHeldTheFirstTheAgentFindsIsTakenElseTheFirstByName(
            final boolean finds, final String expected, @TempDir final Path dir) throws Exception {

        org.junit.jupiter.api.Assumptions.assumeTrue(
                KernelKeyring.available(), "no kernel keyring here");
        final PoreloContext context = withProviders(dir);
        provider(context, "delta", "spoken");
        installed(
                context,
                "only",
                finds ? SIGNED_IN_BETA.replace("beta", "delta") + ";" + SIGNED_IN_BETA : "throws");
        final KernelKeyring keyring =
                openVault(
                        context,
                        Map.of(
                                "beta",
                                VaultEntry.of("made-up-value"),
                                "delta",
                                VaultEntry.of("made-up-value")));

        try (InstalledAgents agents = context.agents()) {
            final var softly = new org.assertj.core.api.SoftAssertions();
            softly.assertThat(AgentChoice.considerAgent(context, agents, null, null).provider())
                    .as("agent not named")
                    .isEqualTo(expected);
            softly.assertThat(AgentChoice.considerAgent(context, agents, "only", null).provider())
                    .as("agent named")
                    .isEqualTo(expected);
            softly.assertAll();
        } finally {
            keyring.forget();
        }
    }

    @Test
    void anAgentThatLeavesFindOutIsChosenAndNeverReadAsNotSignedIn(@TempDir final Path dir)
            throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "only", "older");

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.agent().name()).isEqualTo("only");
            assertThat(choice.source()).isEqualTo(AgentChoice.Source.MACHINE);
            assertThat(choice.chosen().state()).isEqualTo(Finding.SignedIn.CANNOT_SAY);
            assertThat(choice.chosen().warning())
                    .as("the missing function is named with the program")
                    .contains("find")
                    .contains("only");
            assertThat(choice.line(dir)).contains("cannot say");
        }
    }

    @Test
    void aFindThatFailsIsCannotSayWithAWarningAndStopsNoStart(@TempDir final Path dir)
            throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "only", "errors");

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.agent().name()).isEqualTo("only");
            assertThat(choice.chosen().state()).isEqualTo(Finding.SignedIn.CANNOT_SAY);
            assertThat(choice.chosen().warning())
                    .as("said, without what the agent said, which may hold a value")
                    .contains("'only'")
                    .doesNotContain("value-that-must-not-be-told");
        }
    }

    @Test
    void aFindThatHangsIsCannotSayAndTheAgentStillAnswersTheRestOfTheStart(@TempDir final Path dir)
            throws Exception {

        // A dead network home hangs a read: a start that used to work must go on, and goes on over
        // the agent's one connection.
        final PoreloContext context = withProviders(dir);
        installed(context, "only", "hangs");

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.chosen().state()).isEqualTo(Finding.SignedIn.CANNOT_SAY);
            assertThat(choice.chosen().warning()).isNotNull();
            assertThat(choice.agent().extractCredential(dir))
                    .as("the same agent answers after it")
                    .isEmpty();
        }
    }

    @Test
    void aProviderTheAgentCannotDriveIsDroppedAndTheAgentStaysSignedIn(@TempDir final Path dir)
            throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "wrong-dialect", "SIGNED_IN,true,gamma,API_KEY,/home/x/a");
        installed(context, "unknown", "NOT_SIGNED_IN,,../elsewhere,,");

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.agent().name()).isEqualTo("wrong-dialect");
            assertThat(choice.provider()).as("kept out of the decision").isNull();
            assertThat(choice.foundBy("unknown").provider())
                    .as("said without a sign-in, it gives nothing")
                    .isNull();
        }
    }

    @Test
    void aProviderNotDeclaredHereIsDroppedAndTheAgentStaysSignedIn(@TempDir final Path dir)
            throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "only", "SIGNED_IN,true,../elsewhere,API_KEY,/home/x/a");

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.source()).isEqualTo(AgentChoice.Source.SIGNED_IN);
            assertThat(choice.provider()).as("it comes from outside, and names nothing").isNull();
        }
    }

    @Test
    void aPickedAgentIsSaidWithTheProviderFoundSinceThePersonDidNotPickThat(@TempDir final Path dir)
            throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "first", SIGNED_IN_BETA);
        installed(context, "second", "SIGNED_IN,true,alpha,API_KEY,/home/x/a");

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.picked("first"))
                    .isEqualTo("agent first, provider beta (subscription)");
            assertThat(choice.picked("nobody")).as("nothing to add for one not found").isNull();
        }
    }

    @Test
    void theProviderComesFromTheFirstRouteTheImportCanTake(@TempDir final Path dir)
            throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(
                context,
                "only",
                "SIGNED_IN,false,alpha,API_KEY,/home/x/settings;" + SIGNED_IN_BETA);

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.provider()).isEqualTo("beta");
            assertThat(choice.chosen().importable()).isTrue();
        }
    }

    @Test
    void signedInOnlyByARouteTheImportCannotTakeCountsAndOffersNoImport(@TempDir final Path dir)
            throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "first", NOT_SIGNED_IN);
        installed(context, "second", "SIGNED_IN,false,,,/home/x/settings");

        try (InstalledAgents agents = context.agents()) {
            final AgentChoice.Choice choice =
                    AgentChoice.considerAgent(context, agents, null, null);

            assertThat(choice.agent().name()).isEqualTo("second");
            assertThat(AgentChoice.importCommand(choice.chosen(), "alpha", "alpha")).isEmpty();
        }
    }

    private static AgentChoice.Found signedIn(final @Nullable String provider) {
        return signedIn(provider, Finding.Kind.API_KEY);
    }

    private static AgentChoice.Found signedIn(
            final @Nullable String provider, final Finding.@Nullable Kind kind) {
        return new AgentChoice.Found(
                "tool",
                Finding.SignedIn.SIGNED_IN,
                true,
                provider,
                kind,
                null,
                List.of(),
                null,
                false);
    }

    @Test
    void anImportIsOfferedOnlyWhereItStoresWhatTheTaskLooksFor() {

        // Offered otherwise, it would store a credential under a name the task then does not find.
        assertThat(AgentChoice.importCommand(signedIn("beta"), "beta", "alpha"))
                .containsExactly("vault", "import", "tool", "--provider", "beta");
        assertThat(AgentChoice.importCommand(signedIn("beta"), "alpha", "alpha")).isEmpty();
        assertThat(AgentChoice.importCommand(signedIn(null), "alpha", "alpha"))
                .containsExactly("vault", "import", "tool");
        assertThat(AgentChoice.importCommand(signedIn(null), "beta", "alpha")).isEmpty();
    }

    @Test
    void noImportIsOfferedForASubscriptionOrAKindTheAgentDoesNotSay() {

        // Offered, it would send a person to a command that refuses.
        assertThat(
                        AgentChoice.importCommand(
                                signedIn("beta", Finding.Kind.SUBSCRIPTION), "beta", "alpha"))
                .isEmpty();
        assertThat(AgentChoice.importCommand(signedIn("beta", null), "beta", "alpha")).isEmpty();
    }

    @Test
    void theStartChecksAnswerNamesTheChoiceAndUsesTheProviderFound(@TempDir final Path dir)
            throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "first", NOT_SIGNED_IN);
        installed(context, "second", SIGNED_IN_BETA);

        final StartCheck.Result answer =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile((Path) null)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .build());

        assertThat(answer.agent()).isEqualTo("second");
        assertThat(answer.provider()).isEqualTo("beta");
        assertThat(answer.agentSource()).isEqualTo("SIGNED_IN");
        assertThat(answer.agentFoundIn()).isEqualTo("/home/x/.tool/in");
    }

    @Test
    void aProviderFlagWinsOverTheProviderFound(@TempDir final Path dir) throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "only", SIGNED_IN_BETA);

        assertThat(
                        StartCheck.check(
                                        context,
                                        StartCheckRequest.builder()
                                                .projectFile((Path) null)
                                                .agentName(null)
                                                .providerName("alpha")
                                                .credentialType(null)
                                                .build())
                                .provider())
                .isEqualTo("alpha");
    }

    @Test
    void severalSignedInReachAClientAsAList(@TempDir final Path dir) throws Exception {

        final PoreloContext context = withProviders(dir);
        installed(context, "first", SIGNED_IN_BETA);
        installed(context, "second", SIGNED_IN_BETA);

        final StartCheck.Result result =
                StartCheck.check(
                        context,
                        StartCheckRequest.builder()
                                .projectFile((Path) null)
                                .agentName(null)
                                .providerName(null)
                                .credentialType(null)
                                .build());

        assertThat(result.outcome()).isEqualTo(StartCheck.Outcome.SEVERAL_AGENTS);
        assertThat(result.signedIn()).containsExactly("first", "second");
    }
}
