package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.InstalledForges;
import org.fuin.porelo.app.PlacedFixture;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.ProjectRegistry;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.LentEntry;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.ForgeDirectory;
import org.fuin.porelo.organization.IdentitySource;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.gittree.GitTreeStore;
import org.fuin.porelo.organization.gittree.ProjectFile;
import org.fuin.porelo.testing.OpeningRunner;
import org.fuin.porelo.vault.HostCard;
import org.fuin.porelo.vault.OpenSshPrivateKey;
import org.fuin.porelo.vault.PersonCard;
import org.fuin.porelo.vault.SigningKey;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/**
 * The organization's reading commands, on a real signed history and throwaway keys. Harm guarded:
 * the interface reads nothing else about the organization, so a wrong field, a stale state passed
 * off as current or a project shown to a stranger is what its person then sees and acts on.
 */
class OrgReadingCommandsTest {

    private static final String ORGANIZATION_YML =
            "adapter: git\nsettings:\n  repository: git@forge.example:acme/organization.git\n";

    private static final String LOCAL_PROJECT =
            """
            project:
              name: "mine"
              description: "This machine's"
              security_class: "online"
              upstream: "git@forge.example:example/mine.git"

            image:
              from: "ubuntu:24.04"
            """;

    private static final String CHAT =
            """

            mail:
              transports:
                chat:
                  homeserver: "%s"
            """;

    @TempDir private Path dir;

    private Path repo = Path.of("");

    private String address = "";

    private final ProcessCommandRunner runner = new ProcessCommandRunner();

    /** Runs git for the organization's store; a test puts a forge that refuses there. */
    private org.fuin.porelo.core.process.CommandRunner reader = runner;

    private final Map<String, Path> keyFiles = new HashMap<>();

    private final Map<String, SigningKey> keys = new HashMap<>();

    private final Forge forge = new Forge();

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    /** Answers what a test sets, and "could not be asked" otherwise. */
    private static final class Forge implements IdentitySource {
        final Map<String, List<String>> keys = new HashMap<>();

        /** Whether it says who owns the organization only to a token, as a real one does. */
        boolean asksForAToken;

        @Nullable String token;

        private boolean silent() {
            return asksForAToken && token == null;
        }

        @Override
        public Optional<String> cannotSay() {
            return silent() ? Optional.of(ForgeDirectory.NO_TOKEN) : Optional.empty();
        }

        @Override
        public Optional<Keys> keys(final String login) {
            return Optional.ofNullable(keys.get(login)).map(listed -> new Keys(listed, true));
        }

        @Override
        public Optional<Boolean> owns(final String organisation, final String login) {
            return silent() ? Optional.empty() : Optional.of("mia".equals(login));
        }
    }

    @BeforeEach
    void organization() throws Exception {
        repo = Files.createDirectory(dir.resolve("organization"));
        address = repo.toString();
        for (final String login : List.of("mia", "alice", "bob", "carol", "stranger")) {
            final Path file = dir.resolve(login);
            runner.runOrFail(
                    Command.of(
                            "ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", file.toString()));
            keyFiles.put(login, file);
            keys.put(
                    login,
                    new SigningKey(
                            Base64.getDecoder()
                                    .decode(OpenSshPrivateKey.seedBase64(Files.readString(file))),
                            "test"));
        }
        git("init", "-q", "-b", "main");
        git("config", "user.name", "Organization");
        git("config", "user.email", "organization@example.org");
        git("config", "gpg.format", "ssh");
        forge.keys.put("mia", List.of(key("mia")));
        write("owners.yml", "owners:\n  - login: mia\n    key: \"" + key("mia") + "\"\n");
        commit("mia");
        person("alice");
        person("bob");
        person("carol");
        write("projects/demo/card", "name: demo\nadmin: alice\n");
        commit("mia");
        write(
                "projects/demo/members.yml",
                "members:\n  - login: alice\n    role: admin\n  - login: bob\n    role: developer\n"
                        + "  - login: carol\n    role: developer\n    locked: true\n");
        commit("alice");
    }

    private String git(final String... args) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(args));
        return runner.runOrFail(
                        Command.of(all)
                                .in(repo)
                                .withEnvironment(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL",
                                                "/dev/null",
                                                "GIT_CONFIG_NOSYSTEM",
                                                "1")))
                .trimmedOutput();
    }

    private void write(final String path, final String text) throws IOException {
        final Path file = repo.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private String commit(final String signer) {
        git("add", "-A");
        git(
                "-c",
                "user.signingkey=" + keyFiles.get(signer),
                "commit",
                "-q",
                "--allow-empty",
                "-S",
                "-m",
                "change");
        return git("rev-parse", "HEAD");
    }

    private String key(final String login) {
        return PersonCard.keyLine(keys.get(login));
    }

    private String card(final String login) {
        return PersonCard.write(
                login,
                login,
                "",
                keys.get(login),
                LocalDate.of(2026, 1, 1),
                LocalDate.of(2030, 1, 1),
                null);
    }

    private void person(final String login) throws IOException {
        forge.keys.put(login, List.of(key(login)));
        write("people/" + login + ".card", card(login));
        commit(login);
    }

    private void host() throws IOException {
        write("hosts/build/host.yml", "admins:\n  - login: alice\nprojects: []\n");
        commit("mia");
        write("hosts/build/host.yml", "admins:\n  - login: alice\nprojects: [demo]\n");
        commit("alice");
        write(
                "hosts/build/card",
                HostCard.write(
                        "build",
                        "build.example.org",
                        22,
                        key("carol"),
                        java.util.List.of(
                                new org.fuin.porelo.vault.HostCard.Service(
                                        "forge-web", 3000, "browser"),
                                new org.fuin.porelo.vault.HostCard.Service(
                                        "forge-git", 2222, "git"),
                                new org.fuin.porelo.vault.HostCard.Service(
                                        "chat", 8448, "messaging")),
                        keys.get("alice")));
        commit("alice");
    }

    private void iAm(final String login) throws IOException {
        final Path card = dir.resolve("config/porelo/identity/card");
        Files.createDirectories(card.getParent());
        Files.writeString(card, card(login));
    }

    private void organizationYml(final String text) throws IOException {
        final Path file = dir.resolve("config/porelo/organization.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                reader, new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0, environment::get);
    }

    private Map<String, String> environment = Map.of();

    private ProjectFile.Read projectFile =
            new ProjectFile.Read(ProjectFile.CANNOT_SAY, null, null, null);

    /** The projects' own files, as the command that counts their repositories reads them. */
    private ProjectShowCommand.Files projects =
            (machine, at, keys) -> {
                throw new AssertionError("no forge is asked for a number here: " + at);
            };

    private java.time.Duration readsLimit = java.time.Duration.ofSeconds(20);

    /** Hands the forge the token a command was given, for that one read. */
    private OrgAccess.Opener takingAToken(final OrgAccess.Opener plain) {
        return new OrgAccess.Opener() {
            @Override
            public OrgAccess.Opened open(
                    final AccountContext machine, final OrganizationForge asked) {
                forge.token = null;
                return plain.open(machine, asked);
            }

            @Override
            public OrgAccess.Opened open(
                    final AccountContext machine,
                    final OrganizationForge asked,
                    final String token) {
                forge.token = token;
                return plain.open(machine, asked);
            }
        };
    }

    private static final String TYPED = "typed-test-token";

    private boolean atATerminal = true;

    private final GivenToken.Terminal terminal =
            new GivenToken.Terminal() {
                @Override
                public boolean there() {
                    return atATerminal;
                }

                @Override
                public char[] secret(final String prompt) {
                    return TYPED.toCharArray();
                }

                @Override
                public org.fuin.porelo.app.account.KeePassXcPrograms programs() {
                    throw new AssertionError("no KeePassXC was named");
                }

                @Override
                public byte[] answer(final ProcessBuilder program) {
                    throw new AssertionError("no KeePassXC was named");
                }
            };

    private void wire(final CommandLine line) {
        if (line.getCommand() instanceof OrgReading reading) {
            reading.opener = takingAToken(this::opened);
        }
        if (line.getCommand() instanceof OrgCommand org) {
            org.given.at(terminal);
            org.reads.through(projects, readsLimit);
        }
        if (line.getCommand() instanceof ProjectShowCommand show) {
            show.files = (machine, at, keys) -> projectFile;
        }
        if (line.getCommand() instanceof ProjectListCommand list) {
            list.hostFiles = dir.resolve("host-files");
        }
        line.getSubcommands().values().forEach(this::wire);
    }

    private int run(final String... args) {
        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        final CommandLine line = PoreloCli.commandLine(context());
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        wire(line);
        final List<String> arguments = new ArrayList<>(List.of(args));
        if ((args[0].equals("org") && (args.length == 1 || args[1].startsWith("--")))
                || (args.length > 1 && args[0].equals("project") && args[1].equals("show"))) {
            arguments.add("--refresh");
        }
        return line.execute(arguments.toArray(String[]::new));
    }

    private Map<?, ?> answer() {
        return (Map<?, ?>) Json.parse(out.toString().strip());
    }

    private static @Nullable Object field(final Object map, final String name) {
        return ((Map<?, ?>) map).get(name);
    }

    @Test
    void theOrganizationAdminListAndMyRoleAreExplicit() throws Exception {
        person("mia");
        organizationYml(ORGANIZATION_YML);
        iAm("mia");
        assertThat(run("org", "--json")).isZero();
        assertThat(answer().containsKey("organization_admins"))
                .as("an absent list is explicit null")
                .isTrue();
        assertThat(answer().get("organization_admins")).isNull();
        assertThat(field(answer().get("me"), "organization_admin")).isEqualTo(true);
        iAm("alice");
        assertThat(run("org", "--json")).isZero();
        assertThat(field(answer().get("me"), "organization_admin")).isEqualTo(false);
        iAm("mia");

        write("organization-admins.yml", "admins:\n  - login: alice\n");
        commit("mia");
        assertThat(run("org", "--json")).isZero();
        assertThat(answer().get("organization_admins")).isEqualTo(List.of("alice"));
        assertThat(field(answer().get("me"), "organization_admin")).isEqualTo(false);

        iAm("alice");
        assertThat(run("org", "--json")).isZero();
        assertThat(field(answer().get("me"), "organization_admin")).isEqualTo(true);

        write("organization-admins.yml", "admins: []\n");
        commit("mia");
        assertThat(run("org", "--json")).isZero();
        assertThat(answer().get("organization_admins")).isEqualTo(List.of());
        assertThat(field(answer().get("me"), "organization_admin")).isEqualTo(false);
    }

    @Test
    void theOrganizationIsAnsweredInTheFieldsTheInterfaceReads() throws Exception {
        organizationYml(ORGANIZATION_YML);
        host();
        iAm("alice");
        final String tip = git("rev-parse", "HEAD");

        final int exit = run("org", "--json");

        assertThat(exit).as("what it said: %s", err).isZero();
        final Map<?, ?> answer = answer();
        assertThat(answer.get("revision")).as("the --base of what follows").isEqualTo(tip);
        assertThat(answer.get("stale")).as("it reached the store").isEqualTo(false);
        assertThat(String.valueOf(answer.get("address")))
                .as("no user part")
                .isEqualTo("forge.example:acme/organization.git");
        assertThat(answer.get("forge")).as("for known_hosts").isEqualTo("forge.example");
        assertThat(answer.containsKey("forge_name") && answer.get("forge_name") == null)
                .as("no adapter names this host")
                .isTrue();
        assertThat(answer.get("settings"))
                .as("handed on unparsed to a host")
                .isEqualTo(ORGANIZATION_YML);
        assertThat(field(answer.get("me"), "login")).isEqualTo("alice");
        assertThat(field(answer.get("me"), "card")).isEqualTo("trusted");
        assertThat(field(answer.get("me"), "admin_of_hosts")).isEqualTo(List.of("build"));
        assertThat(field(answer.get("me"), "projects"))
                .isEqualTo(List.of(Map.of("project", "demo", "role", "admin")));
        final Object demo = ((List<?>) answer.get("projects")).getFirst();
        assertThat(field(demo, "first_admin")).isEqualTo("alice");
        assertThat(field(demo, "opened")).as("no address filed").isEqualTo(false);
        assertThat(field(demo, "host")).isEqualTo("build");
        final Object build = ((List<?>) answer.get("hosts")).getFirst();
        assertThat(field(build, "services"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .first()
                .isEqualTo(Map.of("name", "forge-web", "port", 3000.0, "opens", "browser"));
        assertThat(field(build, "repositories"))
                .as("none for a project carried whole")
                .isEqualTo(Map.of());
        assertThat(((List<?>) field(build, "admins")))
                .as("the pin of a first up holds login and key")
                .singleElement()
                .satisfies(row -> assertThat(field(row, "key")).isEqualTo(key("alice")));
    }

    @Test
    void aServiceTheCardDoesNotListIsNotInTheHostsServices() throws Exception {
        organizationYml(ORGANIZATION_YML);
        host();
        write(
                "hosts/build/card",
                HostCard.write(
                        "build",
                        "build.example.org",
                        22,
                        key("carol"),
                        java.util.List.of(new HostCard.Service("chat", 8448, "messaging")),
                        keys.get("alice")));
        commit("alice");

        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();

        assertThat(field(((List<?>) answer().get("hosts")).getFirst(), "services"))
                .isEqualTo(List.of(Map.of("name", "chat", "port", 8448.0, "opens", "messaging")));
    }

    @Test
    void whatTheForgeSaysNowIsShownBesideTheCardAndCannotSayIsNeverYes() throws Exception {
        organizationYml(ORGANIZATION_YML);
        run("org", "--json");
        assertThat(vouched("alice")).isEqualTo("yes");

        forge.keys.put("alice", List.of(key("stranger")));
        run("org", "--json");
        assertThat(vouched("alice")).as("the key left the forge").isEqualTo("no");

        forge.keys.remove("alice");
        run("org", "--json");
        assertThat(vouched("alice")).as("the forge did not answer").isEqualTo("cannot-say");
    }

    private @Nullable Object vouched(final String login) {
        return ((List<?>) answer().get("people"))
                .stream()
                        .filter(person -> login.equals(field(person, "login")))
                        .map(person -> field(person, "vouched"))
                        .findFirst()
                        .orElseThrow();
    }

    @Test
    void aPersonWithNoCardIsAnsweredWithNoMe() throws Exception {
        organizationYml(ORGANIZATION_YML);

        assertThat(run("org", "--json")).isZero();

        assertThat(answer().containsKey("me")).as("null, never left out").isTrue();
        assertThat(answer().get("me")).as("the interface shows Add me").isNull();
    }

    @Test
    void aStoreThatCannotBeReachedAnswersItsLastStateMarkedStale() throws Exception {
        organizationYml(ORGANIZATION_YML);
        iAm("alice");
        assertThat(run("org", "--json")).isZero();
        final Object revision = answer().get("revision");

        Files.move(repo, dir.resolve("gone"));
        final int exit = run("org", "--json");

        assertThat(exit).as("what it said: %s", err).isZero();
        assertThat(answer().get("stale")).as("the interface says so").isEqualTo(true);
        assertThat(answer().get("revision")).isEqualTo(revision);
        assertThat(vouched("alice")).as("nobody was asked").isEqualTo("cannot-say");
    }

    @Test
    void aStoreThatCannotBeReachedWithNothingKeptCannotSay() throws Exception {
        organizationYml(ORGANIZATION_YML);
        address = dir.resolve("gone").toString();

        assertThat(run("org", "--json")).isEqualTo(69);

        assertThat(answer().get("reason")).as("never read as no").isEqualTo("cannot-say");
        assertThat(err.toString()).startsWith("porelo: ");
    }

    @Test
    void aTipThatDoesNotContinueWhatWasTrustedIsRefusedNotShown() throws Exception {
        organizationYml(ORGANIZATION_YML);
        assertThat(run("org", "--json")).isZero();

        git("reset", "-q", "--hard", "HEAD~1");

        assertThat(run("org", "--json")).as("an older state served again").isEqualTo(65);
        assertThat(answer().get("reason")).isEqualTo("refused-state");
    }

    @Test
    void aMachineWithNoOrganizationIsToldToSetOneUp() {
        assertThat(run("org", "--json")).isEqualTo(78);

        assertThat(answer().get("reason")).isEqualTo("no-organization");
        assertThat(answer().containsKey("revision")).isTrue();
    }

    @Test
    void settingsThatDoNotReadAreRefusedWithoutQuotingThem() throws Exception {
        organizationYml("adapter: [ git@secret-line\n");

        assertThat(run("org", "--json")).isEqualTo(64);

        assertThat(out + err.toString())
                .as("the parser quotes the line")
                .doesNotContain("secret-line");
    }

    @Test
    void anAdapterThisPoreloDoesNotHaveIsRefused() throws Exception {
        organizationYml("adapter: other\nsettings:\n  repository: x\n");

        assertThat(run("org", "--json")).isEqualTo(64);

        assertThat(answer().get("reason")).isEqualTo("usage");
    }

    /**
     * Harm guarded: a hand-edited organization.yml whose address is no forge repository's, refused
     * by a command with words that name neither the file nor anything else a person could fix, or
     * that quote a token the address holds.
     */
    @Test
    void anAddressInTheSettingsThatNamesNoForgeRepositoryIsRefusedNamingTheFile() throws Exception {
        organizationYml("adapter: git\nsettings:\n  repository: https://user:secret@host/x\n");

        assertThat(run("org", "person", "proposals", "--json")).isEqualTo(64);

        assertThat(answer().get("reason")).isEqualTo("usage");
        assertThat(String.valueOf(answer().get("words")))
                .contains("organization.yml")
                .contains("no forge repository address");
        assertThat(out + err.toString())
                .as("nothing of the address is quoted")
                .doesNotContain("secret")
                .doesNotContain("user")
                .doesNotContain("host/x");
    }

    @Test
    void aCardIsAnsweredWholeAsFiledWithItsState() throws Exception {
        organizationYml(ORGANIZATION_YML);

        assertThat(run("org", "card", "bob", "--json")).isZero();

        assertThat(answer().get("card"))
                .as("a reader checks its signature, so its lines must survive")
                .isEqualTo(card("bob"));
        assertThat(answer().get("state")).isEqualTo("trusted");
        assertThat(answer().get("login")).isEqualTo("bob");
    }

    @Test
    void aCardNobodyFiledIsNotFound() throws Exception {
        organizationYml(ORGANIZATION_YML);

        assertThat(run("org", "card", "nobody", "--json")).isEqualTo(66);

        assertThat(answer().get("reason")).isEqualTo("not-found");
        assertThat(answer().get("revision")).isEqualTo(git("rev-parse", "HEAD"));
    }

    @Test
    void aHostCardIsAnsweredWholeAsFiled() throws Exception {
        organizationYml(ORGANIZATION_YML);
        host();

        assertThat(run("org", "host-card", "build", "--json")).isZero();

        assertThat(answer().get("host")).isEqualTo("build");
        assertThat(String.valueOf(answer().get("card"))).contains("build.example.org");
        assertThat(run("org", "host-card", "other", "--json")).isEqualTo(66);
    }

    @Test
    void theProjectsAreThisPersonsThenThisMachinesThenDefault() throws Exception {
        organizationYml(ORGANIZATION_YML);
        host();
        write("projects/hidden/card", "name: hidden\nadmin: bob\n");
        commit("mia");
        iAm("carol");
        final Path file = dir.resolve("mine.yml");
        Files.writeString(file, LOCAL_PROJECT);
        new ProjectRegistry(context().paths().projects().projectRegistry()).remember("mine", file);

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        final List<?> rows = (List<?>) answer().get("projects");
        assertThat(rows.stream().map(row -> field(row, "project")))
                .as("no project this person is not in")
                .containsExactly("demo", "mine", "default");
        assertThat(field(rows.getFirst(), "locked")).as("listed, and says so").isEqualTo(true);
        assertThat(field(rows.getFirst(), "role")).isEqualTo("developer");
        assertThat(field(rows.getFirst(), "host")).isEqualTo("build");
        assertThat(field(rows.get(1), "source")).isEqualTo("local");
        assertThat(field(rows.get(2), "source")).isEqualTo("built-in");
        assertThat(rows.stream().map(row -> field(row, "hosted_here")))
                .as("a client of the person, a project of this machine alone, default: none hosted")
                .containsExactly(false, false, false);
    }

    @Test
    void aProjectBothOfTheOrganizationAndThisMachineIsListedOnceAndDefaultOnce() throws Exception {
        organizationYml(ORGANIZATION_YML);
        iAm("alice");
        final Path file = dir.resolve("mine.yml");
        Files.writeString(file, LOCAL_PROJECT);
        final ProjectRegistry registry =
                new ProjectRegistry(context().paths().projects().projectRegistry());
        registry.remember("demo", file);
        registry.remember("default", file);

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        assertThat(((List<?>) answer().get("projects")).stream().map(row -> field(row, "project")))
                .containsExactly("demo", "default");
    }

    /** Gives carol's place to another key, and that key's place to a third: carol's is revoked. */
    private void revokeCarol() throws IOException {
        forge.keys.put("carol", List.of(key("alice")));
        write(
                "people/carol.card",
                PersonCard.write(
                        "carol",
                        "carol",
                        "",
                        keys.get("alice"),
                        LocalDate.of(2026, 1, 1),
                        LocalDate.of(2030, 1, 1),
                        null));
        commit("alice");
        forge.keys.put("alice", List.of(key("stranger")));
        write(
                "people/alice.card",
                PersonCard.write(
                        "alice",
                        "alice",
                        "",
                        keys.get("stranger"),
                        LocalDate.of(2026, 1, 1),
                        LocalDate.of(2030, 1, 1),
                        null));
        commit("mia");
    }

    @Test
    void aRevokedKeyIsSaidOfMyOwnCard() throws Exception {
        organizationYml(ORGANIZATION_YML);
        iAm("carol");
        revokeCarol();

        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();

        assertThat(field(answer().get("me"), "card")).isEqualTo("revoked");
    }

    @Test
    void aProjectWithNoTransportInstalledShowsNothingLent() throws Exception {
        final Path file = dir.resolve("mine.yml");
        Files.writeString(file, LOCAL_PROJECT + CHAT.formatted("https://Chat.Example.org"));
        new ProjectRegistry(context().paths().projects().projectRegistry()).remember("mine", file);
        assertThat(run("project", "show", "mine", "--json")).as("what it said: %s", err).isZero();
        assertThat(answer().containsKey("lent")).isTrue();
        assertThat(answer().get("lent")).as("no transport to ask").isEqualTo(Map.of());
    }

    @Test
    void anAddressNotPlainHttpsLendsNothingThere() {
        assertThat(LentEntry.instance("http://chat.example.org")).isNull();
        assertThat(LentEntry.instance("https://user@chat.example.org")).isNull();
        assertThat(LentEntry.instance(42)).isNull();
        assertThat(LentEntry.instance(null)).isNull();
        assertThat(LentEntry.instance("https://chat.example.org"))
                .isEqualTo("https://chat.example.org/");
    }

    private void declareToken(final String match, final Path token) throws IOException {
        declare(match, "token", token);
    }

    private void declare(final String match, final String kind, final Path token)
            throws IOException {
        final Path declared = context().paths().vault().credentialRegistry();
        Files.createDirectories(declared.getParent());
        Files.writeString(
                declared, TestCredentials.yaml(match, kind, "file", String.valueOf(token)));
    }

    @Test
    void theForgeIsAskedWithTheTokenDeclaredForTheOrganizationAndNoOther() throws Exception {
        final org.fuin.porelo.organization.ForgeAddress origin =
                org.fuin.porelo.organization.ForgeAddress.of(
                        "git@forge.example.org:acme/organization.git");
        assertThat(OrganizationAccess.forgeToken(context(), origin))
                .as("none declared or held")
                .isNull();

        final Path token = dir.resolve("installation-token");
        Files.writeString(token, "tok-installation\n");
        declareToken("https://forge.example.org/acme/", token);
        assertThat(OrganizationAccess.forgeToken(context(), origin))
                .as("found however the repository is cloned")
                .isEqualTo("tok-installation");

        declareToken("https://elsewhere.example.org/acme/", token);
        assertThat(OrganizationAccess.forgeToken(context(), origin))
                .as("another forge's token is not sent here")
                .isNull();

        declareToken("https://forge.example.org/acme/", token);
        assertThat(
                        OrganizationAccess.forgeToken(
                                context(),
                                org.fuin.porelo.organization.ForgeAddress.of(
                                        "ssh://git@forge.example.org:2222/acme/organization.git")))
                .as("an ssh port is not the forge's")
                .isEqualTo("tok-installation");
        assertThat(
                        OrganizationAccess.forgeToken(
                                context(),
                                org.fuin.porelo.organization.ForgeAddress.of(
                                        "https://forge.example.org:8443/acme/organization.git")))
                .as("an https address with a port is another server")
                .isNull();

        declare("https://forge.example.org/acme/", "ssh-key", token);
        assertThat(OrganizationAccess.forgeToken(context(), origin))
                .as("what is declared as something else is no token to send")
                .isNull();

        declareToken("https://forge.example.org/acme/", token);
        Files.writeString(token, "  \n");
        assertThat(OrganizationAccess.forgeToken(context(), origin))
                .as("a blank file holds none")
                .isNull();
    }

    /** As on a host: a person opens a file here by its name and may not list them. */
    private Path hostFiles() throws IOException {
        final Path files = dir.resolve("host-files");
        Files.createDirectories(files);
        Files.setPosixFilePermissions(
                files, java.nio.file.attribute.PosixFilePermissions.fromString("-wx--x--x"));
        return files;
    }

    private void hostFile(final String project, final @Nullable String host) throws IOException {
        PlacedFixture.record(context(), project);
        final Path file = hostFiles().resolve(project + ".json");
        Files.writeString(
                file,
                """
                {"project": "%s", "revision": "56420b3", "address": "git@forge.example:acme/%s.git",
                 "fetch_from": null,%s
                 "signing_keys": [{"login": "alice", "role": "admin", "key": "ssh-ed25519 AAAA",
                                   "valid_from": "2026-11-02", "valid_until": "2028-11-02",
                                   "revoked_since": null}],
                 "homeserver": null, "room": null}
                """
                        .formatted(
                                project,
                                project,
                                host == null ? "" : " \"host\": \"" + host + "\","));
    }

    /** As on a host: a person opens their own file here by its name and may not list them. */
    private void personFile(final String account, final String text) throws IOException {
        hostFiles();
        final Path persons = dir.resolve("persons");
        Files.createDirectories(persons);
        Files.writeString(persons.resolve(account + ".json"), text);
        Files.setPosixFilePermissions(
                persons, java.nio.file.attribute.PosixFilePermissions.fromString("-wx--x--x"));
    }

    private void hostFileOnly(final String project) throws IOException {
        hostFile(project, "build");
        Files.delete(
                context().paths().projects().organizationProjects().resolve(project + ".json"));
    }

    private static String ownAccount() {
        return System.getProperty("user.name");
    }

    private List<Object> listed() {
        return ((List<?>) answer().get("projects"))
                .stream().map(row -> field(row, "project")).toList();
    }

    @Test
    void aProjectTheHostNamesForThisPersonIsListedBeforeTheirFirstStart() throws Exception {
        hostFileOnly("demo");
        personFile(ownAccount(), "{\"projects\": [\"demo\"]}");

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        assertThat(listed()).containsExactly("demo", "default");
    }

    @Test
    void anotherPersonsFileNamesNothingHere() throws Exception {
        hostFileOnly("demo");
        personFile("someone-else", "{\"projects\": [\"demo\"]}");

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        assertThat(listed()).containsExactly("default");
    }

    @Test
    void aNameWhoseProjectFileIsNotThereStaysOut() throws Exception {
        personFile(ownAccount(), "{\"projects\": [\"gone\"]}");

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        assertThat(listed()).containsExactly("default");
    }

    @Test
    void aNameNoProjectCanHaveIsRefusedAndNeverAPath() throws Exception {
        personFile(ownAccount(), "{\"projects\": [\"../secret\"]}");

        assertThat(run("project", "list", "--json")).isNotZero();

        assertThat(out.toString()).doesNotContain("secret");
    }

    /**
     * A person's account on a host holds no organization.yml: without this the person would be told
     * they have no project, on the machine that was set up to carry it.
     */
    @Test
    void aProjectAHostCarriesForThisPersonIsListedWithNoOrganizationHere() throws Exception {
        environment = Map.of("USER", "alice");
        hostFile("demo", "build");

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        final List<?> rows = (List<?>) answer().get("projects");
        assertThat(field(rows.getFirst(), "project")).isEqualTo("demo");
        assertThat(field(rows.getFirst(), "source")).isEqualTo("organization");
        assertThat(field(rows.getFirst(), "role")).isEqualTo("admin");
        assertThat(field(rows.getFirst(), "locked")).isEqualTo(false);
        assertThat(field(rows.getFirst(), "host")).isEqualTo("build");
        assertThat(field(rows.getFirst(), "repositories"))
                .as("a host file naming none carries the whole project")
                .isEqualTo(List.of());
        assertThat(field(rows.getFirst(), "opened")).isEqualTo(true);
        assertThat(rows).hasSize(2);
    }

    @Test
    void aHostFileNamingNoHostLeavesTheRowsHostOpen() throws Exception {
        environment = Map.of("USER", "someone-else");
        hostFile("demo", null);

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        final Object row = ((List<?>) answer().get("projects")).getFirst();
        assertThat(field(row, "host")).isNull();
        assertThat(field(row, "role")).as("the file does not name this account").isNull();
    }

    @Test
    void aProjectBothTheHostAndThisMachineNameIsListedOnceAsTheOrganizations() throws Exception {
        environment = Map.of("USER", "alice");
        hostFile("mine", "build");
        final Path file = dir.resolve("config/porelo/projects/mine/project.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, LOCAL_PROJECT);

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        final List<?> mine =
                ((List<?>) answer().get("projects"))
                        .stream().filter(row -> "mine".equals(field(row, "project"))).toList();
        assertThat(mine).hasSize(1);
        assertThat(field(mine.getFirst(), "source")).isEqualTo("organization");
    }

    /** The host keeps its projects' names from those not in them, and so from this account. */
    @Test
    void aProjectThisAccountHasNoNameForIsNotListedAndNothingFails() throws Exception {
        Files.writeString(hostFiles().resolve("unnamed.json"), "{\"project\": \"unnamed\"}");

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        assertThat(((List<?>) answer().get("projects")).stream().map(row -> field(row, "project")))
                .containsExactly("default");
    }

    @Test
    void aHostFileThatDoesNotReadIsSaidNotPassedOver() throws Exception {
        // One broken publication must neither hide another project nor lose its own diagnostic.
        environment = Map.of("USER", "alice");
        PlacedFixture.record(context(), "demo");
        final Path broken = hostFiles().resolve("demo.json");
        Files.writeString(broken, "{\"project\": \"demo\"}");
        hostFile("other", "build");

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        assertThat(listed())
                .as("both host projects stay listed")
                .containsExactly("demo", "other", "default");
        final List<?> rows = (List<?>) answer().get("projects");
        assertThat(field(rows.getFirst(), "host_file_error"))
                .as("the broken project's file and reason")
                .asString()
                .contains(broken.toString(), "does not read");
        assertThat(field(rows.get(1), "host"))
                .as("the healthy project's host is still read")
                .isEqualTo("build");
        assertThat(field(rows.get(1), "role"))
                .as("its membership is still read")
                .isEqualTo("admin");
        assertThat(field(rows.get(1), "host_file_error"))
                .as("no error on the healthy row")
                .isNull();

        assertThat(run("project", "list")).as("what it said: %s", err).isZero();
        assertThat(out.toString().lines().filter(line -> line.startsWith("demo")))
                .as("the failed host file is said on its project's line")
                .singleElement()
                .asString()
                .contains("host file does not read", broken.toString(), "does not read");
        assertThat(out.toString().lines())
                .as("the healthy project remains in text too")
                .contains("other");
    }

    @Test
    void everyRowSaysWhetherThisMachineHostsItsProject() throws Exception {
        environment = Map.of("USER", "alice");
        PlacedFixture.record(context(), "demo");
        Files.writeString(hostFiles().resolve("demo.json"), "{\"project\": \"demo\"}");
        hostFile("other", "build");

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        final Map<Object, Object> hosted = new java.util.LinkedHashMap<>();
        for (final Object row : (List<?>) answer().get("projects")) {
            hosted.put(field(row, "project"), field(row, "hosted_here"));
        }
        assertThat(hosted)
                .as("a host file here, readable or not, is a hosted project; default is none")
                .containsExactly(
                        Map.entry("demo", true),
                        Map.entry("other", true),
                        Map.entry("default", false));
        assertThat(field(((List<?>) answer().get("projects")).getFirst(), "host_file_error"))
                .as("demo's host file is here and does not read: hosted, and says why")
                .isNotNull();
    }

    @Test
    void aPersonsProjectListThatDoesNotReadStillFailsTheCall() throws Exception {
        // No per-project answer is possible when the person's list itself cannot be read.
        hostFileOnly("other");
        personFile(ownAccount(), "{\"projects\": false}");

        assertThat(run("project", "list", "--json"))
                .as("an unreadable person's list fails the whole call")
                .isNotZero();
        assertThat(out.toString())
                .as("the failed list is identified")
                .contains(
                        dir.resolve("persons").resolve(ownAccount() + ".json").toString(),
                        "does not read");
    }

    @Test
    void theProjectsOfAMachineWithNoOrganizationAreStillListed() {
        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        assertThat(answer().get("revision")).isNull();
        assertThat(((List<?>) answer().get("projects")).stream().map(row -> field(row, "project")))
                .containsExactly("default");
    }

    @Test
    void aMemberSeesAProjectWithItsRepositoriesSaidAsUnread() throws Exception {
        organizationYml(ORGANIZATION_YML);
        iAm("carol");

        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();

        assertThat(answer().get("first_admin")).isEqualTo("alice");
        assertThat(answer().get("me")).isEqualTo(Map.of("role", "developer", "locked", true));
        assertThat(((List<?>) answer().get("members"))).hasSize(3);
        assertThat(field(answer().get("repositories"), "state"))
                .as("not opened, so never an empty list read")
                .isEqualTo("not-opened");
        assertThat(field(answer().get("repositories"), "revision")).isNull();
    }

    @Test
    void anOpenedProjectWhoseFileIsNotReadCannotSayRatherThanSayEmpty() throws Exception {
        organizationYml(ORGANIZATION_YML);
        iAm("alice");
        write("projects/demo/repository.yml", "address: git@forge.example:acme/demo.git\n");
        commit("alice");

        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();

        assertThat(answer().get("opened")).isEqualTo(true);
        assertThat(answer().get("address")).isEqualTo("git@forge.example:acme/demo.git");
        assertThat(field(answer().get("repositories"), "state")).isEqualTo("cannot-say");
    }

    @Test
    void aStrangerIsNotShownAProject() throws Exception {
        organizationYml(ORGANIZATION_YML);
        iAm("stranger");

        assertThat(run("project", "show", "demo", "--json")).isEqualTo(65);

        assertThat(answer().get("reason")).isEqualTo("not-allowed");
        assertThat(out.toString()).as("no member's name").doesNotContain("carol");
    }

    // Harm: a person who may read a project at the forge is told by Porelo that they may not.
    @Test
    void aPersonOfTheOrganizationWhoIsNoMemberSeesTheMembersAndTheRepositories() throws Exception {
        organizationYml(ORGANIZATION_YML);
        write("projects/demo/repository.yml", "address: git@forge.example:acme/demo.git\n");
        commit("alice");
        person("stranger");
        iAm("stranger");
        projectFile = readWithOneRepository();

        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();

        assertThat((List<?>) answer().get("members")).as("the project's members").hasSize(3);
        assertThat((List<?>) field(answer().get("repositories"), "names"))
                .as("the repositories the forge lets this person read")
                .hasSize(1);
        assertThat(new HashMap<Object, Object>(answer()))
                .as("no role is made up for a person who has none")
                .containsEntry("me", null);
    }

    // Harm: a person whose card was withdrawn goes on reading who works on what.
    @Test
    void aRevokedPersonIsNotShownAProject() throws Exception {
        organizationYml(ORGANIZATION_YML);
        iAm("carol");
        revokeCarol();

        assertThat(run("project", "show", "demo", "--json")).isEqualTo(65);

        assertThat(answer().get("reason")).isEqualTo("not-allowed");
        assertThat(out.toString()).as("no member's name").doesNotContain("bob");
    }

    // Harm: a person takes a forge that is down for a refusal, or asks for access they have.
    @ParameterizedTest
    @ValueSource(strings = {"NOT_ALLOWED", "MISSING_OR_NOT_ALLOWED", "NO_NETWORK", "TIMEOUT"})
    void whyTheRepositoriesCannotBeSaidIsNamed(final OrganizationUnreachable.Cause cause)
            throws Exception {
        opened();
        projectFile = ProjectFile.Read.cannotSay(cause);

        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();

        final Object repositories = answer().get("repositories");
        assertThat(field(repositories, "state")).isEqualTo("cannot-say");
        assertThat(field(repositories, "cause")).as("the reason").isEqualTo(cause.word());
        assertThat(String.valueOf(field(repositories, "why")))
                .as("a sentence for a person, the same in text")
                .isEqualTo(OrgReading.meaning(cause.word()));
        assertThat((List<?>) answer().get("members")).as("the members all the same").hasSize(3);
        assertThat(run("project", "show", "demo")).as("what it said: %s", err).isZero();
        assertThat(out.toString()).contains(OrgReading.meaning(cause.word()));
    }

    /** Files projects that each have a repository of their own. */
    private void openedProjects(final String... names) throws IOException {
        for (final String name : names) {
            write("projects/" + name + "/card", "name: " + name + "\nadmin: alice\n");
            commit("mia");
            write(
                    "projects/" + name + "/members.yml",
                    "members:\n  - login: alice\n    role: admin\n");
            commit("alice");
            write(
                    "projects/" + name + "/repository.yml",
                    "address: git@forge.example:acme/" + name + ".git\n");
            commit("alice");
        }
    }

    /** The number {@code porelo org} answered for a project. */
    private Map<Object, Object> number(final String project) {
        return ((List<?>) answer().get("projects"))
                .stream()
                        .filter(row -> project.equals(field(row, "project")))
                        .map(
                                row ->
                                        new HashMap<Object, Object>(
                                                (Map<?, ?>) field(row, "repositories")))
                        .findFirst()
                        .orElseThrow();
    }

    private Map<Object, Object> numberNow(final String project) {
        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();
        return number(project);
    }

    // Harm: a page of people, machines and roles waits on every project's forge.
    @Test
    void theOrganizationNamesTheNumbersReadBeforeAndAsksNoForgeForThem() throws Exception {
        openedProjects("other");
        opened();
        assertThat(numberNow("demo")).as("never read").containsEntry("cause", "not-read-yet");
        projectFile = readWithOneRepository();
        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();

        assertThat(numberNow("demo")).containsEntry("count", 1.0).containsEntry("cause", null);
        assertThat(number("other"))
                .containsEntry("count", null)
                .containsEntry("read_at", null)
                .containsEntry("cause", "not-read-yet");
    }

    // Harm: a number nobody may read any more stays on show, or one is lost with the network.
    @Test
    void aNumberStaysWhileTheForgeIsNotReachedAndGoesOnceItDeniesTheRead() throws Exception {
        opened();
        projectFile = readWithOneRepository();
        run("project", "show", "demo", "--json");
        final Object readAt = numberNow("demo").get("read_at");
        assertThat(readAt).isNotNull();

        projectFile = ProjectFile.Read.cannotSay(OrganizationUnreachable.Cause.NO_NETWORK);
        run("project", "show", "demo", "--json");
        assertThat(numberNow("demo"))
                .as("the number with the time it was read, not that of the failed read")
                .containsEntry("count", 1.0)
                .containsEntry("read_at", readAt)
                .containsEntry("cause", "no-network");

        for (final OrganizationUnreachable.Cause denied :
                List.of(
                        OrganizationUnreachable.Cause.NOT_ALLOWED,
                        OrganizationUnreachable.Cause.MISSING_OR_NOT_ALLOWED)) {
            projectFile = readWithOneRepository();
            run("project", "show", "demo", "--json");
            projectFile = ProjectFile.Read.cannotSay(denied);
            run("project", "show", "demo", "--json");
            assertThat(numberNow("demo"))
                    .containsEntry("count", null)
                    .containsEntry("read_at", null)
                    .containsEntry("cause", denied.word());
        }
        projectFile = new ProjectFile.Read(ProjectFile.REFUSED, null, null, "signed by nobody");
        run("project", "show", "demo", "--json");
        assertThat(numberNow("demo")).containsEntry("cause", "refused");
    }

    // Harm: the number of a repository the project no longer has is shown as its own.
    @Test
    void aNumberReadAtAnotherAddressIsNotUsed() throws Exception {
        opened();
        projectFile = readWithOneRepository();
        run("project", "show", "demo", "--json");
        assertThat(numberNow("demo")).containsEntry("count", 1.0);

        write("projects/demo/repository.yml", "address: git@forge.example:acme/moved.git\n");
        commit("alice");

        assertThat(numberNow("demo"))
                .containsEntry("count", null)
                .containsEntry("cause", "not-read-yet");
    }

    // Harm: one forge that hangs or fails takes every project's number, or the window, with it.
    @Test
    void oneProjectThatHangsOrFailsCostsOnlyItsOwnNumber() throws Exception {
        openedProjects("hangs", "breaks", "denied");
        opened();
        readsLimit = java.time.Duration.ofSeconds(2);
        projects =
                (machine, at, keys) -> {
                    if (at.contains("hangs")) {
                        try {
                            Thread.sleep(60_000);
                        } catch (InterruptedException ex) {
                            throw new IOException(ex);
                        }
                    }
                    if (at.contains("breaks")) {
                        throw new IllegalStateException("a fault of this one read");
                    }
                    return at.contains("denied")
                            ? ProjectFile.Read.cannotSay(OrganizationUnreachable.Cause.NOT_ALLOWED)
                            : readWithOneRepository();
                };

        final long start = System.nanoTime();
        assertThat(run("org", "--repositories", "--json")).as("what it said: %s", err).isZero();
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - start))
                .as("the reads end within their limit, not with the forge that hangs")
                .isLessThan(java.time.Duration.ofSeconds(12));

        assertThat(number("demo")).containsEntry("count", 1.0).containsEntry("cause", null);
        assertThat(number("denied")).containsEntry("cause", "not-allowed");
        assertThat(number("breaks")).containsEntry("cause", "unreachable");
        assertThat(number("hangs")).containsEntry("count", null).containsEntry("cause", "timeout");
    }

    // Harm: a key agent that asks at each use asks again with every look at the page.
    @Test
    void aProjectReadLatelyIsNotReadAgain() throws Exception {
        openedProjects("denied");
        opened();
        final List<String> read = java.util.Collections.synchronizedList(new ArrayList<>());
        projects =
                (machine, at, keys) -> {
                    read.add(at);
                    return at.contains("denied")
                            ? ProjectFile.Read.cannotSay(OrganizationUnreachable.Cause.NOT_ALLOWED)
                            : readWithOneRepository();
                };
        assertThat(run("org", "--repositories", "--json")).as("what it said: %s", err).isZero();
        assertThat(run("org", "--repositories", "--json")).as("what it said: %s", err).isZero();

        assertThat(read)
                .as("each once, the denied one too")
                .containsExactlyInAnyOrder(
                        "git@forge.example:acme/demo.git", "git@forge.example:acme/denied.git");
        assertThat(number("demo")).containsEntry("count", 1.0);
    }

    // Harm: two windows opened at once ask a key agent twice for each project.
    @Test
    void aSecondReadAtTheSameTimeTakesWhatTheFirstOneRead() throws Exception {
        opened();
        final java.util.concurrent.atomic.AtomicInteger read =
                new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.CountDownLatch reading =
                new java.util.concurrent.CountDownLatch(1);
        final ProjectReads reads = new ProjectReads();
        reads.through(
                (machine, at, keys) -> {
                    read.incrementAndGet();
                    reading.countDown();
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException ex) {
                        throw new IOException(ex);
                    }
                    return readWithOneRepository();
                },
                readsLimit);
        final OrganizationQuestions state = OrgAccess.refresh(context(), this::opened).answers();
        final java.util.concurrent.CompletableFuture<Void> first =
                java.util.concurrent.CompletableFuture.runAsync(() -> readAll(reads, state));
        assertThat(reading.await(60, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

        readAll(reads, state);
        first.get(60, java.util.concurrent.TimeUnit.SECONDS);

        assertThat(read).as("one read of the project for both").hasValue(1);
    }

    private void readAll(final ProjectReads reads, final OrganizationQuestions state) {
        try {
            reads.read(context(), state);
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    // Harm: a file signed by an admin removed since is judged with the keys kept from before.
    @Test
    void noProjectIsReadWithTheKeysOfAStaleOrganization() throws Exception {
        opened();
        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();
        Files.move(repo, dir.resolve("gone"));

        assertThat(run("org", "--repositories", "--json")).as("what it said: %s", err).isZero();

        assertThat(answer().get("stale")).isEqualTo(true);
        assertThat(number("demo")).as("nothing read").containsEntry("cause", "not-read-yet");
    }

    // Harm: another account of this computer reads which projects a person works on.
    @Test
    void theNumbersAreKeptForTheirOwnerAlone() throws Exception {
        opened();
        projectFile = readWithOneRepository();
        run("project", "show", "demo", "--json");
        final Path kept = dir.resolve("state/porelo/organization/project-repositories.json");

        assertThat(org.fuin.porelo.wire.OwnerOnlyPaths.holds(kept)).isTrue();

        Files.writeString(kept, "{\"demo\": {\"address\": 7}, ");
        assertThat(numberNow("demo"))
                .as("a record that does not read is an empty one, never a failure")
                .containsEntry("cause", "not-read-yet");
    }

    private static ProjectFile.Read readWithOneRepository() {
        return new ProjectFile.Read(
                ProjectFile.READ,
                "b".repeat(40),
                org.fuin.porelo.core.project.file.ProjectReader.read(
                        new java.io.StringReader(
                                LOCAL_PROJECT.replace("mine", "demo")
                                        + "\nrepositories:\n  app:\n    upstream:"
                                        + " git@forge.example:acme/app.git\n"),
                        "test"),
                null);
    }

    /** Shows demo with a copy of its file here, and answers what was asked to be taken anew. */
    private List<String> shownWithACopy() throws Exception {
        org.fuin.porelo.app.PlacedFixture.record(context(), "demo");
        final List<String> taken = new ArrayList<>();
        final ProjectShowCommand show =
                new ProjectShowCommand(
                        null,
                        project -> {
                            taken.add(project);
                            return null;
                        });
        show.setContext(context());
        final CommandLine line = new CommandLine(show);
        err.getBuffer().setLength(0);
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        wire(line);
        assertThat(line.execute("demo", "--refresh", "--json"))
                .as("what it said: %s", err)
                .isZero();
        return taken;
    }

    // Harm: a person reads the new file here while Porelo goes on refusing by the old one.
    @Test
    void aNewerFileShownIsTakenOnThisMachine() throws Exception {
        opened();
        projectFile = readWithOneRepository();

        assertThat(shownWithACopy()).containsExactly("demo");
    }

    @Test
    void aFileShownAsRefusedNamesTheRevisionThatStillCounts() throws Exception {
        opened();
        projectFile = new ProjectFile.Read(ProjectFile.REFUSED, null, null, "signed by nobody");

        assertThat(shownWithACopy()).isEmpty();

        assertThat(err.toString()).contains("Porelo still judges demo by revision c0");
    }

    @Test
    void theBuiltInProjectAnswersFromThisMachineWithNoOrganizationField() throws Exception {
        // An interface reads the null organization fields as "the settings are not an
        // organization's": it asks where they come from by this call.
        new DefaultProject(context()).add("https://example.org/acme/work.git", "work", "");

        assertThat(run("project", "show", DefaultProject.NAME, "--json"))
                .as("what it said: %s", err)
                .isZero();

        assertThat(answer().get("project")).isEqualTo(DefaultProject.NAME);
        assertThat(answer().containsKey("revision")).isTrue();
        assertThat(answer().get("revision")).isNull();
        assertThat(answer().get("host")).isNull();
        assertThat(answer().get("me")).isNull();
        assertThat(answer().get("address")).isNull();
        assertThat(answer().get("members")).isEqualTo(List.of());
        assertThat(field(answer().get("repositories"), "state")).isEqualTo("read");
        assertThat((List<?>) field(answer().get("repositories"), "names"))
                .as("the repositories added here")
                .singleElement()
                .satisfies(row -> assertThat(field(row, "name")).isEqualTo("work"));
    }

    @Test
    void theBuiltInProjectAnswersWithAnOrganizationNamed() throws Exception {
        // Every machine has it, whatever the organization holds or whether it can be reached.
        organizationYml(ORGANIZATION_YML);
        iAm("alice");

        assertThat(run("project", "show", DefaultProject.NAME, "--json"))
                .as("what it said: %s", err)
                .isZero();

        assertThat(answer().get("revision")).isNull();
    }

    @Test
    void aProjectNobodyKnowsIsNotFound() throws Exception {
        organizationYml(ORGANIZATION_YML);
        iAm("alice");

        assertThat(run("project", "show", "nothing", "--json")).isEqualTo(66);

        assertThat(answer().get("reason")).isEqualTo("not-found");
    }

    @Test
    void aProjectOfThisMachineAloneAnswersWhatItHas() throws Exception {
        final Path file = dir.resolve("mine.yml");
        Files.writeString(file, LOCAL_PROJECT);
        new ProjectRegistry(context().paths().projects().projectRegistry()).remember("mine", file);

        assertThat(run("project", "show", "mine", "--json")).as("what it said: %s", err).isZero();

        assertThat(answer().get("revision")).isNull();
        assertThat(answer().containsKey("me")).isTrue();
        assertThat(answer().get("members")).isEqualTo(List.of());
        assertThat(field(answer().get("repositories"), "state")).isEqualTo("read");
        assertThat(field(answer().get("repositories"), "review")).isEqualTo("optional");
        assertThat(field(answer().get("repositories"), "names"))
                .as("what its file says")
                .isEqualTo(
                        List.of(
                                Map.of(
                                        "review",
                                        "optional",
                                        "name",
                                        "mine",
                                        "upstream",
                                        "git@forge.example:example/mine.git")));
    }

    @Test
    void whatAFileHoldsCannotMoveATerminalsCursorButACardKeepsItsLines() {
        final Object safe = OrgOutput.safe(Map.of("people", List.of("Mal\u001b[2Jlory\nsecond")));

        assertThat(Json.write(safe))
                .as("a reader prints what it is given")
                .doesNotContain("u001b")
                .contains("lory\\nsecond");
    }

    private final List<OrganizationForge> setupAsked = new ArrayList<>();

    private int setup(final String... args) {
        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        final CommandLine line = PoreloCli.commandLine(context());
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        final CommandLine setup = line.getSubcommands().get("setup");
        final OrgSetup organization = (OrgSetup) setup.getMixins().get("organization");
        organization.given.at(terminal);
        organization.opener =
                takingAToken(
                        (machine, asked) -> {
                            setupAsked.add(asked);
                            return opened(machine, asked);
                        });
        return line.execute(args);
    }

    private static final String NAMED = "git@forge.example:acme/organization.git";

    private Path settings() {
        return dir.resolve("config/porelo/organization.yml");
    }

    @Test
    void setupWritesTheSettingsOnceTheOrganizationAnswersAndOrgThenReadsThem() throws Exception {
        assertThat(settings()).doesNotExist();

        assertThat(setup("setup", "--organization", NAMED, "--json"))
                .as("what it said: %s", err)
                .isZero();

        assertThat(answer().get("address"))
                .as("as org answers it, with nothing of who connects")
                .isEqualTo("forge.example:acme/organization.git");
        assertThat(answer().get("name")).isEqualTo("acme");
        assertThat(OrgAccess.repository(context())).contains(NAMED);
        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();
    }

    /** The address Porelo prints leaves the user out, and is what a person hands to setup. */
    @ParameterizedTest
    @ValueSource(strings = {NAMED, "ssh://git@forge.example:2222/acme/organization.git"})
    void setupTakesTheAddressAsItsAnswerPrintsIt(final String full) throws Exception {
        assertThat(setup("setup", "--organization", full, "--json"))
                .as("what it said: %s", err)
                .isZero();
        final String printed = (String) answer().get("address");
        assertThat(printed).doesNotContain("@");
        Files.delete(settings());

        assertThat(setup("setup", "--organization", printed, "--json"))
                .as("what it said: %s", err)
                .isZero();

        assertThat(OrgAccess.repository(context())).contains(full);
    }

    @Test
    void setupWithoutAKeyOfACardSaysWhatToDo() throws Exception {
        environment = Map.of("SSH_AUTH_SOCK", dir.resolve("nobody-here").toString());

        assertThat(setup("setup", "--organization", NAMED)).as("what it said: %s", err).isZero();

        assertThat(out.toString())
                .contains(
                        "No key in your agent has a card there: this machine only reads.\n"
                                + "If you have a card, open the KeePassXC database that holds its"
                                + " key, then run this again.\n");
    }

    @Test
    void setupOfAnOrganizationThatDoesNotAnswerWritesNothing() throws Exception {
        address = dir.resolve("gone").toString();

        assertThat(setup("setup", "--organization", NAMED, "--json"))
                .as("a machine pointed at nothing fails later, where it is harder to see")
                .isEqualTo(69);

        assertThat(answer().get("reason")).isEqualTo("cannot-say");
        assertThat(settings()).doesNotExist();
    }

    // Harm: a person who follows an organization on a computer without a vault hears that the check
    // waits, and no word of what it waits for or how to give it.
    @Test
    void aFirstReadWithoutATokenSaysThatItTakesOne() throws Exception {
        forge.asksForAToken = true;

        assertThat(setup("setup", "--organization", NAMED, "--json")).isEqualTo(77);
        assertThat(answer().get("reason")).isEqualTo("forge-token-needed");
        assertThat(settings()).doesNotExist();

        organizationYml(ORGANIZATION_YML);
        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();
        assertThat(answer().get("stale")).isEqualTo(true);
        assertThat(field(answer().get("stale_why"), "cause")).isEqualTo("forge-token-needed");
        assertThat(run("org")).isZero();
        assertThat(out.toString()).contains("--ask-token").contains("--token-from-keepassxc");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aTokenTypedOnceServesTheFirstReadAndIsKeptNowhere(final boolean atSetup) throws Exception {
        forge.asksForAToken = true;

        if (atSetup) {
            assertThat(setup("setup", "--organization", NAMED, "--ask-token", "--json"))
                    .as("what it said: %s", err)
                    .isZero();
        } else {
            organizationYml(ORGANIZATION_YML);
            assertThat(run("org", "--ask-token", "--json")).as("what it said: %s", err).isZero();
            assertThat(answer().get("stale")).isEqualTo(false);
        }
        assertThat(out.toString() + err).doesNotContain(TYPED);

        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();
        assertThat(forge.token).as("the next read was given none").isNull();
        assertThat(answer().get("stale")).as("and needs none").isEqualTo(false);
        try (java.util.stream.Stream<Path> files = Files.walk(dir)) {
            for (final Path file : files.filter(Files::isRegularFile).toList()) {
                assertThat(new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1))
                        .as(file.toString())
                        .doesNotContain(TYPED);
            }
        }
    }

    @Test
    void aTokenIsTakenOnlyAtATerminalAndForAReadThatAsksTheForge() throws Exception {
        assertThat(setup("setup", "--ask-token", "--json")).isEqualTo(64);
        assertThat(setup("org", "--ask-token", "--json")).as("without --refresh").isEqualTo(64);

        atATerminal = false;
        forge.asksForAToken = true;
        assertThat(setup("setup", "--organization", NAMED, "--ask-token", "--json")).isEqualTo(64);
        assertThat(settings()).doesNotExist();
        organizationYml(ORGANIZATION_YML);
        assertThat(run("org", "--ask-token", "--json")).isEqualTo(64);
        assertThat(answer().get("reason")).isEqualTo("usage");

        forge.asksForAToken = false;
        assertThat(run("org", "--ask-token", "--json"))
                .as("nothing is asked where the read needs no token: %s", err)
                .isZero();
    }

    // Harm: a computer without a vault is told to declare a token it has no place to keep.
    @Test
    void aRepositoryIsNotMadeWithoutAVaultToHoldTheToken() {
        assertThatThrownBy(
                        () ->
                                ProjectCreateRepositoryCommand.made(
                                        context(), new OrganizationForge(NAMED, null), "demo"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        ex -> {
                            assertThat(ex.reason()).isEqualTo(Refused.VAULT_SHUT);
                            assertThat(ex.getMessage()).contains("no Porelo-Vault");
                        });
    }

    // Harm: a window that hears "cannot be reached" sends its person to look at the network, where
    // the address is what has to change; one that is told a wrong address sends them there.
    @ParameterizedTest
    @CsvSource({
        "https://forge.example/acme/organization, git@forge.example:acme/organization.git",
        "https://forge.example/acme/organization.git/, git@forge.example:acme/organization.git",
        "https://forge.example:3000/acme/organization.git,",
    })
    void aPrivateHttpsAddressWithoutAVaultNamesTheOneForSsh(
            final String https, final @Nullable String ssh) throws Exception {
        wantsALogin();

        assertThat(setup("setup", "--organization", https, "--json")).isEqualTo(77);
        assertThat(answer().get("reason")).isEqualTo("address-needs-ssh");
        assertThat(answer().containsKey("address")).isTrue();
        assertThat(answer().get("address")).isEqualTo(ssh);
        assertThat(settings()).doesNotExist();

        organizationYml("adapter: git\nsettings:\n  repository: " + https + "\n");
        assertThat(run("org", "--json")).isEqualTo(77);
        assertThat(answer().get("reason")).isEqualTo("address-needs-ssh");
        assertThat(answer().get("address")).isEqualTo(ssh);

        organizationYml(ORGANIZATION_YML);
        assertThat(setup("setup", "--organization", https, "--json"))
                .as("before the organization this machine has already")
                .isEqualTo(77);
        assertThat(answer().get("reason")).isEqualTo("address-needs-ssh");
        assertThat(settings()).hasContent(ORGANIZATION_YML);
    }

    @Test
    void anAddressForSshAVaultOrAKeptStateLeavesTheAnswerAsItWas() throws Exception {
        final String https = "https://forge.example/acme/organization.git";
        wantsALogin();

        assertThat(setup("setup", "--organization", NAMED, "--json")).isEqualTo(69);
        assertThat(answer().get("reason")).isEqualTo("cannot-say");
        assertThat(answer().containsKey("address")).isFalse();

        organizationYml("adapter: git\nsettings:\n  repository: " + https + "\n");
        reader = runner;
        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();
        wantsALogin();
        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();
        assertThat(answer().get("stale")).isEqualTo(true);
        Files.delete(settings());

        context()
                .vault()
                .write(
                        Map.of("a", org.fuin.porelo.vault.VaultEntry.of("one")),
                        "correct horse".toCharArray());
        assertThat(setup("setup", "--organization", https, "--json")).isEqualTo(69);
        assertThat(answer().get("reason")).isEqualTo("cannot-say");
    }

    private void wantsALogin() {
        reader =
                command ->
                        command.arguments().contains("fetch")
                                        || command.arguments().contains("ls-remote")
                                ? new org.fuin.porelo.core.process.CommandResult(
                                        command,
                                        128,
                                        "",
                                        "fatal: could not read Username for"
                                                + " 'https://forge.example': terminal prompts"
                                                + " disabled\n")
                                : runner.run(command);
    }

    @Test
    void setupOfAnEmptyRepositorySaysSoAndWritesNothing() throws Exception {
        final Path empty = dir.resolve("empty.git");
        assertThat(
                        new ProcessBuilder("git", "init", "-q", "--bare", empty.toString())
                                .start()
                                .waitFor())
                .isZero();
        address = empty.toString();

        assertThat(setup("setup", "--organization", NAMED, "--json")).isEqualTo(69);

        assertThat(answer().get("words"))
                .as("it was reached, and sent looking for a network fault nobody finds it")
                .asString()
                .contains("empty")
                .contains("porelo org create")
                .doesNotContain("cannot be reached");
        assertThat(settings()).doesNotExist();
    }

    @Test
    void aSecondOrganizationTakesReplaceAndTheSameOneIsAskedAgainFreely() throws Exception {
        organizationYml(ORGANIZATION_YML);
        final String other = "git@forge.example:other/organization.git";

        assertThat(setup("setup", "--organization", other, "--json")).isEqualTo(65);
        assertThat(answer().get("reason")).isEqualTo("exists");
        assertThat(OrgAccess.repository(context()))
                .as("the machine has one organization")
                .isNotEqualTo(java.util.Optional.of(other));

        assertThat(setup("setup", "--organization", other, "--replace", "--json")).isZero();
        assertThat(OrgAccess.repository(context())).contains(other);
        assertThat(setup("setup", "--organization", other, "--json")).isZero();
    }

    private static final String OTHER = "git@forge.example:other/organization.git";

    /** The repositories the forge serves at their own addresses, so that a record names those. */
    private final Map<String, Path> served = new HashMap<>();

    private OrgAccess.Opened reached(final AccountContext machine, final OrganizationForge asked) {
        return new OrgAccess.Opened(
                GitTreeStore.open(
                        new OpeningRunner(
                                runner,
                                command ->
                                        runner.run(
                                                new Command(
                                                        command.arguments().stream()
                                                                .map(
                                                                        each ->
                                                                                served.containsKey(
                                                                                                each)
                                                                                        ? served.get(
                                                                                                        each)
                                                                                                .toString()
                                                                                        : each)
                                                                .toList(),
                                                        command.workingDirectory(),
                                                        command.environment(),
                                                        command.input()))),
                        asked.repository(),
                        FetchAccess.NONE,
                        machine.paths().xdg().state().resolve("organization")),
                forge);
    }

    private Path trustRecord() {
        return dir.resolve("state/porelo/organization/trust-record.json");
    }

    /** This machine has read one organization, and the forge serves another beside it. */
    private void twoOrganizations(final String settings) throws Exception {
        served.put(NAMED, repo);
        organizationYml(settings);
        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();
        assertThat(trustRecord()).content().contains(NAMED);
        repo = Files.createDirectory(dir.resolve("other"));
        served.put(OTHER, repo);
        git("init", "-q", "-b", "main");
        git("config", "user.name", "Organization");
        git("config", "user.email", "organization@example.org");
        git("config", "gpg.format", "ssh");
        write("owners.yml", "owners:\n  - login: mia\n    key: \"" + key("mia") + "\"\n");
        commit("mia");
        person("stranger");
    }

    // Harm: a person who replaced the organization is told that a file of theirs is damaged.
    @Test
    void theOrganizationPutInAnothersPlaceIsReadFromItsFirstCommitWithoutAWarning()
            throws Exception {
        twoOrganizations(ORGANIZATION_YML);

        assertThat(setup("setup", "--organization", OTHER, "--replace", "--json"))
                .as("what it said: %s", err)
                .isZero();
        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();

        assertThat(answer().get("name")).isEqualTo("other");
        assertThat(answer().get("warnings")).as("nothing is damaged").isEqualTo(List.of());
        assertThat(answer().get("owners").toString()).as("its first commit").contains("mia");
        assertThat(answer().get("people").toString())
                .as("its own people alone")
                .contains("stranger")
                .doesNotContain("alice");
        assertThat(trustRecord()).content().contains(OTHER).doesNotContain(NAMED);
    }

    // Harm: a replacement that fails takes the trusted history of the organization that stays.
    @Test
    void aReplacementTheSettingsRefuseLeavesTheOrganizationAndItsRecord() throws Exception {
        twoOrganizations("a: &x abc\nb: *x # alias note\n" + ORGANIZATION_YML);
        iAm("alice");
        final String record = Files.readString(trustRecord());
        final String settings = settingsText();

        assertThat(setup("setup", "--organization", OTHER, "--replace", "--json")).isEqualTo(64);

        assertThat(setupAsked).as("refused before anything here changes").isEmpty();
        assertThat(settingsText()).isEqualTo(settings);
        assertThat(trustRecord()).content().isEqualTo(record);
        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();
        assertThat(answer().get("name")).isEqualTo("acme");
        assertThat(answer().get("warnings")).isEqualTo(List.of());
    }

    private void opened() throws Exception {
        organizationYml(ORGANIZATION_YML);
        iAm("alice");
        write("projects/demo/repository.yml", "address: git@forge.example:acme/demo.git\n");
        commit("alice");
    }

    @Test
    void everyAnswerNamesTheProjectsOwnRepositoryAndDefaultHasNone() throws Exception {
        opened();
        projectFile =
                new ProjectFile.Read(
                        ProjectFile.READ,
                        "b".repeat(40),
                        org.fuin.porelo.core.project.file.ProjectReader.read(
                                new java.io.StringReader(
                                        LOCAL_PROJECT.replace("mine", "demo")
                                                + "\nrepositories:\n  app:\n    upstream: git@forge.example:acme/app.git\n"),
                                "test"),
                        null);
        assertThat(run("project", "show", "demo", "--json")).as("show: %s", err).isZero();
        assertThat(field(answer().get("repositories"), "own"))
                .as("the organization's answer names the project's own repository")
                .isEqualTo("demo");

        final Path file = dir.resolve("mine.yml");
        Files.writeString(file, LOCAL_PROJECT);
        new ProjectRegistry(context().paths().projects().projectRegistry()).remember("mine", file);
        assertThat(run("project", "show", "mine", "--json")).as("what it said: %s", err).isZero();
        assertThat(field(answer().get("repositories"), "own"))
                .as("the machine's own answer names the project's own repository")
                .isEqualTo("mine");

        assertThat(run("project", "show", DefaultProject.NAME, "--json"))
                .as("what it said: %s", err)
                .isZero();
        assertThat(
                        new java.util.LinkedHashMap<Object, Object>(
                                (Map<?, ?>) answer().get("repositories")))
                .as("'default' has no own repository: own is there, null")
                .containsEntry("own", null);
    }

    @Test
    void requiredReviewSaysItWaitsForASecondUnlockedAdmin() throws Exception {
        // Harm: a required review looks achievable while no other admin can approve it.
        opened();
        projectFile =
                new ProjectFile.Read(
                        ProjectFile.READ,
                        "b".repeat(40),
                        org.fuin.porelo.core.project.file.ProjectReader.read(
                                new java.io.StringReader(
                                        LOCAL_PROJECT
                                                        .replace("mine", "demo")
                                                        .replace(
                                                                "security_class:",
                                                                "review: required\n  security_class:")
                                                + "\nrepositories:\n  app:\n    upstream: git@forge.example:acme/app.git\n"
                                                + "  free:\n    upstream: git@forge.example:acme/free.git\n    review: optional\n"),
                                "test"),
                        null);
        for (final String second : List.of("developer", "admin\n    locked: true")) {
            write(
                    "projects/demo/members.yml",
                    "members:\n  - login: alice\n    role: admin\n"
                            + "  - login: bob\n    role: "
                            + second
                            + "\n");
            commit("alice");
            assertThat(run("project", "show", "demo", "--json")).as("show: %s", err).isZero();
            final Object repositories = answer().get("repositories");
            assertThat(field(repositories, "review_waits"))
                    .as("the project must explain why required review waits")
                    .isEqualTo("no second admin");
            final List<?> names = (List<?>) field(repositories, "names");
            for (final Object row : names) {
                assertThat(field(row, "review_waits"))
                        .as("each repository must explain only its own required review")
                        .isEqualTo(
                                "required".equals(field(row, "review")) ? "no second admin" : null);
            }
            assertThat(run("project", "show", "demo")).as("text: %s", err).isZero();
            assertThat(out.toString())
                    .as("the text names the repository no merge can be approved in, and only it")
                    .contains("Review: required for the project's own repository, app, but")
                    .contains("so no merge there can be approved")
                    .contains("run 'porelo project review demo optional' to change it")
                    .doesNotContain("free")
                    .doesNotContain("a merge waits");
            assertThat(out.toString().lines().filter(line -> line.startsWith("Review:")).count())
                    .as("the setting is said once, never as one waiting merge per repository")
                    .isEqualTo(1);
        }
        write(
                "projects/demo/members.yml",
                "members:\n  - login: alice\n    role: admin\n"
                        + "  - login: bob\n    role: admin\n");
        commit("alice");
        assertThat(run("project", "show", "demo", "--json")).as("show: %s", err).isZero();
        assertThat(field(answer().get("repositories"), "review_waits"))
                .as("two unlocked admins can review")
                .isNull();
        for (final Object row : (List<?>) field(answer().get("repositories"), "names")) {
            assertThat(field(row, "review_waits")).as("a row with two admins can review").isNull();
        }
    }

    @Test
    void anOpenedProjectAnswersItsFilesRepositoriesAtItsOwnRevision() throws Exception {
        opened();
        projectFile =
                new ProjectFile.Read(
                        ProjectFile.READ,
                        "b".repeat(40),
                        org.fuin.porelo.core.project.file.ProjectReader.read(
                                new java.io.StringReader(
                                        LOCAL_PROJECT.replace("mine", "demo")
                                                + "\nrepositories:\n  app:\n    upstream:"
                                                + " git@forge.example:acme/app.git\n"),
                                "test"),
                        null);

        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();

        final Object repositories = answer().get("repositories");
        assertThat(field(repositories, "state")).isEqualTo("read");
        assertThat(field(repositories, "review"))
                .as("an organization project naming no review lets the person merge alone")
                .isEqualTo("optional");
        assertThat(field(repositories, "review_waits"))
                .as("the optional default needs no second admin")
                .isNull();
        assertThat(field(repositories, "revision"))
                .as("the --base of project repository, and not the organization's")
                .isEqualTo("b".repeat(40));
        assertThat(answer().get("revision")).isNotEqualTo("b".repeat(40));
        assertThat(((List<?>) field(repositories, "names"))).hasSize(1);
    }

    // Harm: whoever reads the project's repositories reads the password in their addresses.
    @Test
    void anOpenedProjectsAddressesAreShownWithoutTheirPasswords() throws Exception {
        opened();
        projectFile =
                new ProjectFile.Read(
                        ProjectFile.READ,
                        "b".repeat(40),
                        org.fuin.porelo.core.project.file.ProjectReader.read(
                                new java.io.StringReader(
                                        LOCAL_PROJECT.replace("mine", "demo")
                                                + "\nrepositories:\n  app:\n    upstream:"
                                                + " https://me:marker-secret@f.example/app.git\n"
                                                + "  lib:\n    upstream:"
                                                + " https://me:pa/marker-secret@f.example/lib.git\n"),
                                "test"),
                        null);

        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();

        assertThat(out.toString())
                .contains("https://f.example/app.git")
                .doesNotContain("marker-secret");
    }

    @Test
    void aRowSaysItsCentralAndARowWithoutOneSaysThatToo() throws Exception {
        opened();
        projectFile =
                new ProjectFile.Read(
                        ProjectFile.READ,
                        "b".repeat(40),
                        org.fuin.porelo.core.project.file.ProjectReader.read(
                                new java.io.StringReader(
                                        LOCAL_PROJECT.replace("mine", "demo")
                                                + "\nrepositories:\n  app:\n    upstream:"
                                                + " git@forge.example:acme/app.git\n    central:"
                                                + " ssh://git@host.example/demo/app.git\n"
                                                + "  old:\n    upstream:"
                                                + " git@forge.example:acme/old.git\n"),
                                "test"),
                        null);

        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();

        final List<?> names = (List<?>) field(answer().get("repositories"), "names");
        assertThat(
                        names.stream()
                                .map(row -> String.valueOf(((Map<?, ?>) row).get("central")))
                                .toList())
                .as("an empty one is a row a host takes nothing from, which absent would not say")
                .containsExactly("ssh://git@host.example/demo/app.git", "");
    }

    @Test
    void aProjectsFileNamesTheAdminWhoseSignatureMakesItRead() throws Exception {
        opened();
        projectFile =
                new ProjectFile.Read(ProjectFile.READ, "b".repeat(40), null, null, key("alice"));

        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();
        assertThat(field(answer().get("repositories"), "file_signer")).isEqualTo("alice");

        for (final String signer : List.of(key("bob"), key("alice"), "someone gone")) {
            out.getBuffer().setLength(0);
            projectFile = new ProjectFile.Read(ProjectFile.REFUSED, null, null, "why", signer);

            assertThat(run("project", "show", "demo", "--json")).isZero();
            assertThat(field(answer().get("repositories"), "file_signer"))
                    .as("a file standing refused depends on nobody")
                    .isNull();
        }
    }

    @Test
    void aRefusedProjectFileIsSaidWithWhyAndNamesNothing() throws Exception {
        opened();
        projectFile = new ProjectFile.Read(ProjectFile.REFUSED, null, null, "signed by nobody");

        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();

        final Object repositories = answer().get("repositories");
        assertThat(field(repositories, "state")).isEqualTo("refused");
        assertThat(field(repositories, "why")).isEqualTo("signed by nobody");
        assertThat(((List<?>) field(repositories, "names"))).isEmpty();
        assertThat(answer().get("lent")).isEqualTo(Map.of());
    }

    @Test
    void onlyAnUnlockedAdminOfAnOpenedProjectMayChangeItsFile() throws Exception {
        opened();
        person("mia");
        write("organization-admins.yml", "admins:\n  - login: mia\n");
        commit("mia");
        final org.fuin.porelo.organization.OrganizationQuestions state =
                OrgAccess.read(
                                context(),
                                (machine, ignored) ->
                                        new OrgAccess.Opened(
                                                GitTreeStore.at(
                                                        runner,
                                                        address,
                                                        "acme",
                                                        "forge.example",
                                                        FetchAccess.NONE,
                                                        machine.paths()
                                                                .xdg()
                                                                .state()
                                                                .resolve("organization")),
                                                forge))
                        .answers();

        assertThat(ProjectRepositoryCommand.place(state, "demo", "alice").address())
                .isEqualTo("git@forge.example:acme/demo.git");
        assertThatThrownBy(() -> ProjectRepositoryCommand.place(state, "demo", "mia"))
                .as("the Organization Admin role grants no right to change the project's file")
                .isInstanceOfSatisfying(
                        Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(Refused.NOT_ALLOWED));
        assertThatThrownBy(() -> ProjectRepositoryCommand.place(state, "demo", "bob"))
                .as("a developer may not")
                .isInstanceOfSatisfying(
                        Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(Refused.NOT_ALLOWED));
        assertThatThrownBy(() -> ProjectRepositoryCommand.place(state, "demo", "stranger"))
                .isInstanceOfSatisfying(
                        Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(Refused.NOT_ALLOWED));
        assertThatThrownBy(() -> ProjectRepositoryCommand.place(state, "demo", "carol"))
                .as("carol is the fixture's locked member")
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.reason()).isEqualTo(Refused.LOCKED));
        assertThatThrownBy(() -> ProjectRepositoryCommand.place(state, "none", "alice"))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.reason()).isEqualTo(Refused.NOT_FOUND));
    }

    private org.fuin.porelo.organization.OrganizationQuestions read() throws Exception {
        return OrgAccess.read(
                        context(),
                        (machine, ignored) ->
                                new OrgAccess.Opened(
                                        GitTreeStore.at(
                                                runner,
                                                address,
                                                "acme",
                                                "forge.example",
                                                FetchAccess.NONE,
                                                machine.paths()
                                                        .xdg()
                                                        .state()
                                                        .resolve("organization")),
                                        forge))
                .answers();
    }

    @Test
    void aProjectNotOpenedHasNoFileToChange() throws Exception {
        organizationYml(ORGANIZATION_YML);
        iAm("alice");

        final org.fuin.porelo.organization.OrganizationQuestions state = read();

        assertThatThrownBy(() -> ProjectRepositoryCommand.place(state, "demo", "alice"))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.reason()).isEqualTo(Refused.NOT_OPENED));
    }

    @Test
    void whoMayChangeAProjectsFileIsNotDecidedByAStaleOrganization() throws Exception {
        opened();
        assertThat(run("org", "--json")).as("what it said: %s", err).isZero();
        Files.move(repo, dir.resolve("moved-away"));
        final CommandLine line = PoreloCli.commandLine(context());
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        wire(line);
        final CommandLine sign = line.getSubcommands().get("project").getSubcommands().get("sign");
        ((OrgWriting) sign.getCommand()).session =
                machine ->
                        new OrgWriting.Session(
                                (org.fuin.porelo.organization.OrganizationWrites)
                                        java.lang.reflect.Proxy.newProxyInstance(
                                                getClass().getClassLoader(),
                                                new Class<?>[] {
                                                    org.fuin.porelo.organization.OrganizationWrites
                                                            .class
                                                },
                                                (proxy, method, arguments) -> {
                                                    throw new AssertionError(
                                                            "the organization is not written to");
                                                }),
                                new org.fuin.porelo.organization.OrganizationWrites.Acting(
                                        "alice", key("alice")),
                                keys.get("alice"),
                                new ProjectFile(
                                        runner,
                                        FetchAccess.NONE,
                                        org.fuin.porelo.organization.access.CommitSigning.agent(""),
                                        dir.resolve("memory")));
        out.getBuffer().setLength(0);

        final int exit =
                line.execute(
                        "project",
                        "sign",
                        "demo",
                        "--yes",
                        "--base",
                        "b".repeat(40),
                        "--id",
                        "one",
                        "--json");

        assertThat(exit).as("what it said: %s", out).isEqualTo(69);
        assertThat(out.toString()).contains("who may");
    }

    @Test
    void aProjectFileWrittenByHandIsListedAsThisMachines() throws Exception {
        final Path written = context().paths().projects().defaultProjectFile("handwritten");
        Files.createDirectories(written.getParent());
        Files.writeString(written, LOCAL_PROJECT);

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        assertThat(((List<?>) answer().get("projects")).stream().map(row -> field(row, "project")))
                .containsExactly("handwritten", "default");
        assertThat(field(((List<?>) answer().get("projects")).getFirst(), "source"))
                .isEqualTo("local");
    }

    private OrgAccess.Opener opening() {
        return (machine, ignored) ->
                new OrgAccess.Opened(
                        GitTreeStore.at(
                                runner,
                                address,
                                "acme",
                                "forge.example",
                                FetchAccess.NONE,
                                machine.paths().xdg().state().resolve("organization")),
                        forge);
    }

    @Test
    void aWriteStandsOnTheRevisionReadNowAndAForgeGoneBackIsRefused() throws Exception {
        organizationYml(ORGANIZATION_YML);
        final String older = git("rev-parse", "HEAD");
        write("people/note.txt", "later");
        commit("alice");
        final String tip = git("rev-parse", "HEAD");

        assertThat(OrgWriting.current(context(), opening()))
                .as("without --base a write takes the revision read now")
                .isEqualTo(tip);

        git("reset", "-q", "--hard", older);

        assertThatThrownBy(() -> OrgWriting.current(context(), opening()))
                .as("a malicious forge must not get a change signed on an older state")
                .isInstanceOfSatisfying(
                        Refused.class,
                        ex -> assertThat(ex.reason()).isEqualTo(Refused.REFUSED_STATE));
    }

    @Test
    void aStaleOrganizationIsNoGroundForAWrite() throws Exception {
        organizationYml(ORGANIZATION_YML);
        OrgWriting.current(context(), opening());
        Files.move(repo, dir.resolve("moved-away"));

        assertThatThrownBy(() -> OrgWriting.current(context(), opening()))
                .isInstanceOfSatisfying(
                        Refused.class, ex -> assertThat(ex.reason()).isEqualTo(Refused.CANNOT_SAY));
    }

    @Test
    void aStaleReadingJudgesNoProjectFileThoughTheFileWouldRead() throws Exception {
        opened();
        projectFile =
                new ProjectFile.Read(
                        ProjectFile.READ,
                        "b".repeat(40),
                        org.fuin.porelo.core.project.file.ProjectReader.read(
                                new java.io.StringReader(LOCAL_PROJECT.replace("mine", "demo")),
                                "test"),
                        null);
        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();
        assertThat(field(answer().get("repositories"), "state")).isEqualTo("read");

        Files.move(repo, dir.resolve("gone"));

        assertThat(run("project", "show", "demo", "--json")).as("what it said: %s", err).isZero();
        assertThat(answer().get("stale")).isEqualTo(true);
        assertThat(field(answer().get("repositories"), "state"))
                .as("an admin removed since the keys were read could have signed it")
                .isEqualTo("cannot-say");
        assertThat(answer().get("lent")).isEqualTo(Map.of());
    }

    @Test
    void aPersonReadingTextIsToldOfAStaleStateAndOfAFileNotRead() throws Exception {
        opened();
        projectFile = new ProjectFile.Read(ProjectFile.REFUSED, null, null, "signed by nobody");

        assertThat(run("project", "show", "demo")).as("what it said: %s", err).isZero();
        assertThat(out.toString())
                .as("a refused file printing as a good one would be believed")
                .contains("refused")
                .contains("signed by nobody")
                .doesNotContain("Stale");

        Files.move(repo, dir.resolve("gone"));

        assertThat(run("project", "show", "demo")).as("what it said: %s", err).isZero();
        assertThat(out.toString()).contains("Stale").contains("cannot-say");
        assertThat(run("org", "card", "alice")).as("what it said: %s", err).isZero();
        assertThat(out.toString()).contains("Stale");
    }

    @Test
    void aTokenDeclaredForAnHttpsAddressIsLentToGit() throws Exception {
        final Path token = Files.writeString(dir.resolve("token"), "hunter2");
        declareToken("https://forge.example.org/acme/", token);

        try (var lease =
                OrganizationAccess.lent(context())
                        .lend("https://forge.example.org/acme/organization")) {
            assertThat(lease.arguments())
                    .as("a private repository could not be fetched or pushed to without it")
                    .isNotEmpty();
            assertThat(lease.arguments().toString())
                    .as("the token is never on git's command line")
                    .doesNotContain("hunter2");
            assertThat(lease.environment())
                    .as("it reaches git's helper under porelo's own name")
                    .containsEntry("PORELO_GIT_CREDENTIAL_TOKEN", "hunter2");
        }
    }

    @Test
    void aSetupThatCannotWriteItsSettingsFailsAndSaysSo() throws Exception {
        Files.createDirectories(settings().resolve("in-the-way"));

        final int exit = setup("setup", "--organization", NAMED, "--json");

        assertThat(exit).as("what it said: %s", err).isEqualTo(70);
        assertThat(out.toString()).contains("\"reason\":\"failed\"");
        assertThat(err.toString())
                .as("what failed goes through the handler that keeps it in the failure log")
                .isNotBlank();
    }

    private Path ownCardFile() {
        return dir.resolve("config/porelo/identity/card");
    }

    private int setupServing(final String... logins) throws Exception {
        final Path socket = dir.resolve("agent.sock");
        final List<SigningKey> served = java.util.Arrays.stream(logins).map(keys::get).toList();
        try (org.fuin.porelo.vault.SshAgentServer agent =
                new org.fuin.porelo.vault.SshAgentServer(socket, served)) {
            Thread.ofVirtual().start(agent);
            environment = Map.of("SSH_AUTH_SOCK", socket.toString());
            return setup("setup", "--organization", NAMED, "--json");
        }
    }

    @Test
    void aNewMachineKeepsTheCardOfThePersonWhoseKeyTheAgentServes() throws Exception {
        assertThat(setupServing("stranger", "alice")).as("what it said: %s", err).isZero();

        assertThat(ownCardFile())
                .as("a person on a second machine could otherwise only read")
                .hasContent(card("alice"));
        assertThat(dir.resolve("config/porelo/identity/key.pub"))
                .hasContent(key("alice") + " alice\n");
        assertThat(java.nio.file.Files.getPosixFilePermissions(ownCardFile()))
                .containsExactlyInAnyOrder(
                        java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                        java.nio.file.attribute.PosixFilePermission.OWNER_WRITE);
        assertThat(answer().get("login")).isEqualTo("alice");
    }

    @Test
    void aSetUpAgainReplacesACardMadeOldByARotationElsewhere() throws Exception {
        iAm("bob");

        assertThat(setupServing("alice")).as("what it said: %s", err).isZero();

        assertThat(ownCardFile())
                .as("the old card names a key the organization no longer takes from them")
                .hasContent(card("alice"));
    }

    @Test
    void anAgentServingNoKnownKeyLeavesTheMachineReadingAndItsCardAlone() throws Exception {
        assertThat(setupServing("stranger")).as("what it said: %s", err).isZero();

        assertThat(ownCardFile()).doesNotExist();
        assertThat(answer().get("login")).isNull();
        assertThat(settings()).as("reading is still worth setting up").exists();

        iAm("bob");
        assertThat(setupServing("stranger")).as("what it said: %s", err).isZero();
        assertThat(ownCardFile()).hasContent(card("bob"));
    }

    @Test
    void aMachineWithNoAgentStillSetsUp() throws Exception {
        environment = Map.of("SSH_AUTH_SOCK", dir.resolve("nobody-here").toString());

        assertThat(setup("setup", "--organization", NAMED, "--json"))
                .as("what it said: %s", err)
                .isZero();

        assertThat(ownCardFile()).doesNotExist();
        assertThat(settings()).exists();
    }

    @Test
    void aCardTheForgeDoesNotVouchForIsNotKept() throws Exception {
        forge.keys.remove("alice");

        assertThat(setupServing("alice")).as("what it said: %s", err).isZero();

        assertThat(ownCardFile())
                .as("anyone with write access can file a first card under any login")
                .doesNotExist();
    }

    @Test
    void aCardRefusedIsNotKept() throws Exception {
        forge.keys.put("alice", List.of(key("stranger")));

        assertThat(setupServing("alice")).as("what it said: %s", err).isZero();

        assertThat(ownCardFile()).doesNotExist();
    }

    @Test
    void aRevokedKeyIsNoCardToKeep() throws Exception {
        organizationYml(ORGANIZATION_YML);
        iAm("carol");
        revokeCarol();
        Files.deleteIfExists(ownCardFile());

        assertThat(setupServing("alice")).as("what it said: %s", err).isZero();

        assertThat(ownCardFile())
                .as("a key taken back must not make this machine act as that person")
                .doesNotExist();
    }

    @Test
    void aKeyOfTwoPersonsKeepsNeithersCard() throws Exception {
        forge.keys.put("carol", List.of(key("alice")));
        write(
                "people/carol.card",
                PersonCard.write(
                        "carol",
                        "carol",
                        "",
                        keys.get("alice"),
                        LocalDate.of(2026, 1, 1),
                        LocalDate.of(2030, 1, 1),
                        null));
        commit("alice");

        assertThat(setupServing("alice")).as("what it said: %s", err).isZero();

        assertThat(ownCardFile())
                .as("guessing could make this machine act as the other person")
                .doesNotExist();
    }

    // A service that read "none" for unknown would offer a hosted project's work to the wrong
    // place.
    @Test
    void aProjectsHostIsTheOneTheListAnswersAndUnknownIsNeverNone() throws Exception {
        organizationYml(ORGANIZATION_YML);
        host();
        iAm("alice");
        assertThat(hosts().of("demo")).as("no reading kept yet").isNull();
        assertThat(hosts().of("other")).as("nothing says it is on none").isNull();

        assertThat(run("project", "list", "--json")).as("what it said: %s", err).isZero();

        assertThat(hosts().of("demo"))
                .as("as the list answers it")
                .isEqualTo("build")
                .isEqualTo(field(((List<?>) answer().get("projects")).getFirst(), "host"));
        assertThat(hosts().of("other")).as("the organization places it on none").isEmpty();
        organizationYml("nothing that is settings");
        assertThat(hosts().of("other")).as("settings that do not read").isNull();
    }

    @Test
    void aProjectIsOnNoHostWhereThereIsNoOrganizationAndOnTheOneAHostFileNames() throws Exception {
        assertThat(hosts().of("mine")).as("a project of this machine alone").isEmpty();
        hostFile("demo", "build");
        hostFile("broken", "build");
        Files.writeString(hostFiles().resolve("broken.json"), "{");
        assertThat(hosts().of("demo")).as("as its host file names it").isEqualTo("build");
        hostFile("unnamed", null);
        assertThat(hosts().of("unnamed")).as("carried by a host it does not name").isNull();
        assertThat(hosts().of("broken")).as("a host file that does not read").isNull();
    }

    private OrgAccess.Opened opened(final AccountContext machine, final OrganizationForge asked) {
        if (served.containsKey(asked.repository())) {
            return reached(machine, asked);
        }
        return new OrgAccess.Opened(
                GitTreeStore.at(
                        reader,
                        address,
                        "acme",
                        "forge.example",
                        FetchAccess.NONE,
                        machine.paths().xdg().state().resolve("organization")),
                forge);
    }

    private ProjectHosts hosts() {
        return ProjectHosts.read(context(), this::opened, dir.resolve("host-files"));
    }

    private String settingsText() throws IOException {
        return Files.readString(settings());
    }

    // Harm: joining asks a question whose only answer is already known, or leaves the name out, so
    // a second adapter installed later stops everything at the organization's forge.
    @Test
    void setupNamesTheOneAdapterThatFitsWithoutAQuestion() throws Exception {
        InstalledForges.install(context(), dir, "forge-a", InstalledForges.ANY_HOST, true);

        assertThat(setup("setup", "--organization", NAMED, "--json"))
                .as("what it said: %s", err)
                .isZero();

        assertThat(setupAsked).containsExactly(new OrganizationForge(NAMED, "forge-a"));
        assertThat(OrganizationForge.stated(context()))
                .contains(new OrganizationForge(NAMED, "forge-a"));
    }

    // Harm: the organization is read through whichever adapter comes first, or a window that reads
    // the line cannot tell the person which names to choose from.
    @Test
    void setupWithSeveralAdaptersIsRefusedInOneLineWithTheirNamesAndNothingIsAsked()
            throws Exception {
        InstalledForges.two(context(), dir);

        assertThat(setup("setup", "--organization", NAMED, "--json")).isEqualTo(65);

        assertThat(out.toString().strip().lines()).hasSize(1);
        assertThat(answer().keySet().stream().map(String::valueOf))
                .containsExactlyInAnyOrder("reason", "words", "forge_adapters");
        assertThat(answer().get("reason")).isEqualTo("several-forge-adapters");
        assertThat(answer().get("forge_adapters")).isEqualTo(List.of("forge-a", "forge-b"));
        assertThat(answer().get("words")).asString().contains("--forge-adapter NAME");
        assertThat(setupAsked).isEmpty();
        assertThat(settings()).doesNotExist();
    }

    // Harm: settings that name no adapter stop the very command that names one.
    @Test
    void setupWithTheAdapterNamedSettlesItInSettingsThatNamedNone() throws Exception {
        InstalledForges.two(context(), dir);
        organizationYml("adapter: git\nsettings:\n  repository: " + NAMED + "\n");

        assertThat(setup("setup", "--organization", NAMED, "--forge-adapter", "forge-b", "--json"))
                .as("what it said: %s", err)
                .isZero();

        assertThat(setupAsked).containsExactly(new OrganizationForge(NAMED, "forge-b"));
        assertThat(OrganizationForge.stated(context()))
                .contains(new OrganizationForge(NAMED, "forge-b"));
        assertThat(setup("setup", "--organization", NAMED, "--json"))
                .as("the name kept is taken again")
                .isZero();
        assertThat(setupAsked.getLast()).isEqualTo(new OrganizationForge(NAMED, "forge-b"));
    }

    @Test
    void anAdapterNotInstalledOrWithoutAnOrganizationIsMisuseInOneLine() throws Exception {
        assertThat(setup("setup", "--organization", NAMED, "--forge-adapter", "forge-b", "--json"))
                .isEqualTo(64);
        assertThat(answer().get("reason")).isEqualTo("usage");
        assertThat(answer().get("words")).isNotNull();
        assertThat(setup("setup", "--forge-adapter", "forge-b", "--json")).isEqualTo(64);
        assertThat(answer().get("reason")).isEqualTo("usage");
        assertThat(settings()).doesNotExist();
    }

    // Harm: with nothing fitting installed yet, an organization cannot be joined at all; and the
    // name is never written once an adapter is there.
    @Test
    void withNoAdapterFittingSetupGoesOnAndTheFirstUseNamesTheOneInstalledLater() throws Exception {
        assertThat(setup("setup", "--organization", NAMED, "--json"))
                .as("what it said: %s", err)
                .isZero();
        assertThat(settingsText()).doesNotContain("forge_adapter");
        InstalledForges.install(context(), dir, "forge-a", InstalledForges.ANY_HOST, true);

        assertThat(OrgAccess.organization(context()))
                .contains(new OrganizationForge(NAMED, "forge-a"));

        assertThat(settingsText()).contains("forge_adapter: forge-a");
    }

    // Harm: a name found for the settings as they were read overwrites what a person changed since.
    @Test
    void theNameIsAddedOnlyToSettingsThatStillStateTheSameAddressAndNoAdapter() throws Exception {
        final OrganizationForge found = new OrganizationForge(NAMED, "forge-a");
        final String head = "adapter: git\nsettings:\n  repository: ";
        for (final String changed :
                List.of(
                        head + "git@forge.example:other/organization.git\n",
                        head + NAMED + "\n  forge_adapter: forge-b\n")) {
            organizationYml(changed);
            OrgAccess.nameAdapter(context(), found);
            assertThat(settingsText()).isEqualTo(changed);
        }
        Files.delete(settings());

        OrgAccess.nameAdapter(context(), found);

        assertThat(settings()).as("it creates no settings").doesNotExist();
    }

    // Harm: reading an organization whose settings name none picks one by order.
    @Test
    void aUseWithSeveralAdaptersIsRefusedAndTheSettingsStay() throws Exception {
        InstalledForges.two(context(), dir);
        final String before = "adapter: git\nsettings:\n  repository: " + NAMED + "\n";
        organizationYml(before);

        assertThat(run("org", "--json")).as("what it said: %s", err).isEqualTo(65);

        assertThat(answer().get("reason")).isEqualTo("several-forge-adapters");
        assertThat(answer().get("words"))
                .asString()
                .contains("porelo setup --organization " + NAMED + " --forge-adapter NAME");
        assertThat(settingsText()).isEqualTo(before);
    }

    // Harm: the settings change after they were read, and the token kept for one adapter goes to
    // another.
    @Test
    void theTokenAndTheForgeAreThoseOfTheSettingsAsTheyWereRead() throws Exception {
        final String at = "https://forge.example/acme/organization.git";
        final java.nio.file.Path first =
                InstalledForges.install(context(), dir, "forge-a", InstalledForges.ANY_HOST, true);
        final java.nio.file.Path second =
                InstalledForges.install(context(), dir, "forge-b", InstalledForges.ANY_HOST, true);
        environment = Map.of("VAR_A", "marker-a", "VAR_B", "marker-b");
        final List<Map<String, Object>> tokens = new ArrayList<>();
        for (final String each : List.of("a", "b")) {
            tokens.add(
                    new org.fuin.porelo.core.credential.Credential(
                                    "token-" + each,
                                    new org.fuin.porelo.core.credential.Credential.Instance(
                                            "forge-" + each, "https://forge.example/", null),
                                    null,
                                    org.fuin.porelo.app.account.NeedCredentials.PERSON,
                                    null,
                                    "token",
                                    Map.of(),
                                    Map.of(),
                                    org.fuin.porelo.core.credential.Credential.Source.ENVIRONMENT,
                                    "VAR_" + each.toUpperCase(java.util.Locale.ROOT),
                                    null,
                                    false)
                            .asMap());
        }
        final Path registry = context().paths().vault().credentialRegistry();
        Files.createDirectories(registry.getParent());
        Files.writeString(registry, Json.write(Map.of("credentials", tokens)));
        final String head = "adapter: git\nsettings:\n  repository: " + at + "\n";
        organizationYml(head + "  forge_adapter: forge-b\n");
        final OrgAccess.Opened opened =
                OrgAccess.real(context(), OrgAccess.organization(context()).orElseThrow());
        organizationYml(head + "  forge_adapter: forge-a\n");

        opened.identities().keys("alice");

        assertThat(opened.entries().forge()).contains("token-b");
        assertThat(second).exists();
        assertThat(first).doesNotExist();
    }
}
