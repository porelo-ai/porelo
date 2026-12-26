package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.TokenForge;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.gittree.GitTreeStore;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/** A change of a private organization, whose forge says who owns it only to a token. */
class OrgWritingTokenTest {

    private static final String[] CHANGE = {
        "org",
        "host",
        "change",
        "build",
        "--address",
        "build.example.org",
        "--ssh-port",
        "22",
        "--service",
        "chat=8448:messaging",
        "--json"
    };

    @TempDir Path dir;
    private RegistryCheckout machine;
    private TestOrganization organization;
    private TokenForge forge;

    /** The organizations whose forge was asked with the token. */
    private final java.util.Set<String> lentTo = new java.util.TreeSet<>();

    /** An empty repository to found an organization in, or the one founded already. */
    private @Nullable Path founded;

    /** A project's repository beside the organization's, when a test has one. */
    private @Nullable Path project;

    @BeforeEach
    void organization() throws Exception {
        machine = new RegistryCheckout(dir);
        organization = new TestOrganization(machine);
        organization.filed("michael");
        organization
                .writes()
                .addHost(organization.change("michael", "michael", "host"), "build", "michael");
        final Path identity = machine.paths.xdg().config().resolve("identity");
        Files.createDirectories(identity);
        Files.writeString(identity.resolve("card"), organization.card("michael"));
        forge = new TokenForge(machine.forge);
        machine.agent("michael");
    }

    @AfterEach
    void close() {
        machine.close();
    }

    private int run(final String[] all, final String... more) {
        machine.out.getBuffer().setLength(0);
        machine.err.getBuffer().setLength(0);
        final CommandLine line =
                PoreloCli.commandLine(
                        new PoreloContext(
                                forge.serving(
                                        project == null
                                                ? machine.runner
                                                : forge.serving(
                                                        machine.runner,
                                                        "https://forge.example.org/acme/demo.git",
                                                        project),
                                        TestOrganization.ADDRESS,
                                        founded == null ? organization.repo : founded),
                                machine.paths,
                                arguments -> 0,
                                machine.environment()));
        line.setOut(new PrintWriter(machine.out));
        line.setErr(new PrintWriter(machine.err));
        seams(line);
        final String[] arguments = java.util.Arrays.copyOf(all, all.length + more.length);
        System.arraycopy(more, 0, arguments, all.length, more.length);
        return line.execute(arguments);
    }

    private void seams(final CommandLine line) {
        final OrgAccess.Opener opener = opener();
        if (line.getCommand() instanceof OrgReading reading) {
            reading.opener = opener;
        }
        if (line.getCommand() instanceof OrgWriting writing) {
            writing.given.at(forge);
        }
        if (line.getCommand() instanceof OrgCreateCommand create) {
            create.given.at(forge);
        }
        if (line.getCommand() instanceof OrgCommand org) {
            org.given.at(forge);
        }
        if (line.getCommand() instanceof OrgHostCommand.Change change) {
            final String key = machine.key("bob");
            change.reader =
                    (context, host) ->
                            new org.fuin.porelo.organization.Organization.Card(
                                    "old.example.org", 22, key, java.util.List.of(), "michael");
        }
        line.getSubcommands().values().forEach(this::seams);
    }

    private OrgAccess.Opener opener() {
        return new OrgAccess.Opener() {
            @Override
            public OrgAccess.Opened open(
                    final AccountContext context, final OrganizationForge asked) {
                return new OrgAccess.Opened(store(), forge.asks(null));
            }

            @Override
            public OrgAccess.Opened open(
                    final AccountContext context,
                    final OrganizationForge asked,
                    final String token) {
                lentTo.add(asked.repository());
                return new OrgAccess.Opened(store(), forge.asks(token));
            }
        };
    }

    private GitTreeStore store() {
        return GitTreeStore.at(
                machine.runner,
                organization.repo.toString(),
                "acme",
                "forge.example.org",
                FetchAccess.NONE,
                machine.paths.xdg().state().resolve("organization"));
    }

    // Harm: the person is told of a shut vault their computer does not have, and has no way on.
    @Test
    void aChangeWithoutATokenAndAVaultSaysThatItTakesOneAndPushesNothing() {
        final String before = organization.tip();

        assertThat(run(CHANGE)).as("a first read: %s", machine.err).isEqualTo(77);
        assertThat(machine.answer().get("reason")).isEqualTo("forge-token-needed");

        assertThat(run(new String[] {"org", "--refresh", "--ask-token", "--json"})).isZero();
        assertThat(run(CHANGE))
                .as("the change judges the founder anew, whatever is known here: %s", machine.err)
                .isEqualTo(77);
        assertThat(machine.answer().get("reason")).isEqualTo("forge-token-needed");
        assertThat(machine.answer().get("words")).asString().contains("--ask-token");
        assertThat(organization.tip()).isEqualTo(before);
    }

    // Harm: a person changes nothing without a vault, or their token stays on the computer.
    @Test
    void aTokenTypedOnceServesTheReadAndTheChangeAndIsKeptNowhere() throws Exception {
        final String before = organization.tip();

        assertThat(run(CHANGE, "--ask-token", "--id", "one"))
                .as("what it said: %s", machine.err)
                .isZero();

        assertThat(forge.asked).as("once for the read and the change").isEqualTo(1);
        final Map<?, ?> made = machine.answer();
        assertThat(made.get("revision")).isEqualTo(organization.tip()).isNotEqualTo(before);
        assertThat(organization.git("show", "HEAD:hosts/build/card")).contains("messaging");
        nowhere();

        assertThat(run(CHANGE, "--ask-token", "--id", "one"))
                .as("asked again: %s", machine.err)
                .isZero();
        assertThat(machine.answer().get("again")).isEqualTo(true);
        assertThat(machine.answer().get("revision")).isEqualTo(made.get("revision"));
        assertThat(forge.asked).as("the change alone waits for it now").isEqualTo(2);
        nowhere();
    }

    private void nowhere() throws Exception {
        assertThat(TokenForge.holdingTheToken(dir)).as("files with the token").isEmpty();
        assertThat(machine.out.toString() + machine.err).doesNotContain(TokenForge.TYPED);
        assertThat(forge.commands).isNotEmpty();
        assertThat(forge.commands.toString()).doesNotContain(TokenForge.TYPED);
    }

    @Test
    void aPublicOrganizationsChangeAsksForNothing() {
        forge.closed = false;

        assertThat(run(CHANGE, "--ask-token")).as("what it said: %s", machine.err).isZero();

        assertThat(forge.asked).isZero();
    }

    // Harm: a setup at another terminal, while the token is typed, hands it to another forge.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aTokenIsNeverSentToAnotherOrganizationThanTheOneItWasAskedFor(final boolean known)
            throws Exception {
        final String before = organization.tip();
        if (known) {
            assertThat(run(new String[] {"org", "--refresh", "--ask-token", "--json"})).isZero();
            lentTo.clear();
        }
        forge.before = organization::nameTheOther;

        assertThat(
                        known
                                ? run(CHANGE, "--ask-token")
                                : run(new String[] {"org", "--refresh", "--ask-token", "--json"}))
                .as("what it said: %s", machine.err)
                .isEqualTo(65);

        assertThat(machine.answer().get("reason")).isEqualTo("moved-on");
        assertThat(machine.answer().get("words")).asString().contains("another organization");
        assertThat(lentTo).as("the forges asked with the token").isEmpty();
        assertThat(organization.tip()).as("nothing was pushed").isEqualTo(before);
        assertThat(TokenForge.holdingTheToken(dir)).as("files with the token").isEmpty();
    }

    @Test
    void aFirstChangesTokenIsNotSentToAnotherOrganization() {
        forge.before = organization::nameTheOther;

        assertThat(run(CHANGE, "--ask-token")).as("what it said: %s", machine.err).isEqualTo(65);

        assertThat(machine.answer().get("reason")).isEqualTo("moved-on");
        assertThat(lentTo).as("the forges asked with the token").isEmpty();
    }

    // Harm: the project's repository holds a first commit, the organization names no such
    // repository, and the same command with the token meets one that is filled.
    @Test
    void aProjectsRepositoryIsLeftAloneUntilTheOrganizationsChangeHasItsToken() throws Exception {
        organization
                .writes()
                .addProject(
                        organization.change("michael", "michael", "project"), "demo", "michael");
        project = dir.resolve("demo.git");
        organization.git("init", "-q", "--bare", "-b", "main", project.toString());
        assertThat(run(new String[] {"org", "--refresh", "--ask-token", "--json"})).isZero();
        final String[] create = {"project", "create-repository", "demo", "--json"};

        assertThat(run(create)).as("what it said: %s", machine.err).isEqualTo(77);
        assertThat(machine.answer().get("reason")).isEqualTo("forge-token-needed");
        assertThat(organization.git("--git-dir", project.toString(), "for-each-ref"))
                .as("what the project's repository holds")
                .isEmpty();

        assertThat(run(create, "--ask-token")).as("what it said: %s", machine.err).isZero();
        assertThat(organization.git("--git-dir", project.toString(), "for-each-ref")).isNotEmpty();
    }

    // Harm: nobody founds an organization on a computer without a vault.
    @Test
    void aFoundingTakesATokenTypedOnce() throws Exception {
        founded = dir.resolve("empty.git");
        organization.git("init", "-q", "--bare", "-b", "main", founded.toString());
        Files.delete(machine.paths.xdg().config().resolve("organization.yml"));
        final String[] create = {"org", "create", TestOrganization.ADDRESS, "--json"};

        assertThat(run(create)).as(machine.err.toString()).isEqualTo(77);
        assertThat(machine.answer().get("reason")).isEqualTo("forge-token-needed");
        assertThat(run(create, "--ask-token")).as(machine.err.toString()).isZero();

        assertThat(forge.asked).isEqualTo(1);
        nowhere();
    }

    // Harm: a person without a vault is told to open one, and looks for what is not there.
    @Test
    void aProposedCardWithoutAVaultSaysThatThereIsNone() {
        assertThat(run(new String[] {"org", "join", "--json"})).isEqualTo(69);

        assertThat(machine.answer().get("words")).asString().contains("no Porelo-Vault");
    }

    // Harm: a token typed for a change that asks no forge is taken and dropped without a word.
    @Test
    void aProjectsOwnFileTakesNoToken() {
        assertThat(run(new String[] {"project", "sign", "demo", "--ask-token", "--json"}))
                .isEqualTo(64);

        assertThat(machine.answer().get("reason")).isEqualTo("usage");
        assertThat(forge.asked).isZero();
    }
}
