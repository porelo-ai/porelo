package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.organization.Organization;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.OrganizationWrites;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.organization.gittree.ProjectFile;
import org.fuin.porelo.vault.HostCard;
import org.fuin.porelo.vault.PersonCard;
import org.fuin.porelo.vault.SigningKey;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import picocli.CommandLine;

/**
 * The commands that change the organization. Harm guarded: a command that makes another change than
 * it names, or that hides that a change may have been made.
 */
class OrgWritingCommandsTest {

    private static final java.util.List<HostCard.Service> HELD_SERVICES =
            java.util.List.of(
                    new HostCard.Service("forge-web", 3000, "browser"),
                    new HostCard.Service("forge-git", 2222, "git"),
                    new HostCard.Service("chat", 8448, "messaging"));

    private static final java.util.List<org.fuin.porelo.organization.Organization.Service>
            HELD_SERVICES_ORG =
                    HELD_SERVICES.stream()
                            .map(
                                    each ->
                                            new org.fuin.porelo.organization.Organization.Service(
                                                    each.name(), each.port(), each.opens()))
                            .toList();

    private static final String REVISION = "a".repeat(40);

    private static final SigningKey KEY = SigningKey.generate("mia");

    @TempDir private Path dir;

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private final List<String> calls = new ArrayList<>();

    private final List<OrganizationWrites.Change> changes = new ArrayList<>();

    private @Nullable RuntimeException refusing;

    private @Nullable IOException failing;

    private boolean again;
    private boolean terminal;

    private OrgWriting.Ground standing = (machine, opener) -> null;

    private OrganizationWrites writes() {
        return (OrganizationWrites)
                Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[] {OrganizationWrites.class},
                        (proxy, method, arguments) -> {
                            if (refusing != null) {
                                throw refusing;
                            }
                            if (failing != null) {
                                throw failing;
                            }
                            changes.add((OrganizationWrites.Change) arguments[0]);
                            calls.add(
                                    method.getName()
                                            + Arrays.asList(arguments)
                                                    .subList(1, arguments.length));
                            return new OrganizationWrites.Written(
                                    REVISION, changes.getLast().id(), again);
                        });
    }

    /**
     * What this test's process knows about opening the vault, shared by every context it builds.
     */
    private final org.fuin.porelo.app.base.VaultSession session =
            new org.fuin.porelo.app.base.VaultSession();

    private PoreloContext context() {
        return contextWith(Map.of());
    }

    private PoreloContext contextWith(final Map<String, String> environment) {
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
        return session.heldBy(
                        new PoreloContext(
                                new ProcessCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0,
                                environment::get))
                .reading(new StandardInput(java.io.InputStream.nullInputStream(), terminal));
    }

    private CommandLine line() {
        final CommandLine line = PoreloCli.commandLine(context());
        line.setOut(new PrintWriter(out));
        line.setErr(new PrintWriter(err));
        return line;
    }

    private void seam(final CommandLine line, final OrgWriting.Opener opener) {
        if (line.getCommand() instanceof OrgWriting writing) {
            writing.session = opener;
            writing.ground = standing;
        }
        if (line.getCommand() instanceof OrgCreateCommand create) {
            create.founder = (machine, address) -> opener.open(machine);
        }
        if (line.getCommand() instanceof ProjectRepositoryCommand.Changing changing) {
            changing.places =
                    (machine, project, login) -> {
                        if ("unknown".equals(project)) {
                            throw new Refused(Refused.NOT_FOUND, "no such project", REVISION);
                        }
                        return new ProjectRepositoryCommand.Place("/nowhere/" + project, List.of());
                    };
        }
        if (line.getCommand() instanceof ProjectSignCommand sign) {
            sign.looks = (machine, at, place) -> look;
        }
        if (line.getCommand() instanceof ProjectAddressCommand address) {
            address.filed = (machine, project) -> !"new".equals(project);
        }
        if (line.getCommand() instanceof OrgHostCommand.Change change) {
            change.reader =
                    (machine, host) ->
                            "fresh".equals(host)
                                    ? null
                                    : new Organization.Card(
                                            "held.example.org",
                                            2022,
                                            PersonCard.keyLine(KEY),
                                            HELD_SERVICES_ORG,
                                            "");
        }
        line.getSubcommands().values().forEach(each -> seam(each, opener));
    }

    private int run(final String... arguments) {
        final CommandLine line = line();
        seam(
                line,
                machine ->
                        new OrgWriting.Session(
                                writes(),
                                new OrganizationWrites.Acting("mia", PersonCard.keyLine(KEY)),
                                KEY,
                                new org.fuin.porelo.organization.gittree.ProjectFile(
                                        new ProcessCommandRunner(),
                                        org.fuin.porelo.organization.access.FetchAccess.NONE,
                                        org.fuin.porelo.organization.access.CommitSigning.agent(""),
                                        dir.resolve("memory"))));
        return line.execute(arguments);
    }

    private Map<?, ?> answer() {
        return (Map<?, ?>) Json.parse(out.toString().strip());
    }

    static Stream<Arguments> everyCommand() {
        return Stream.of(
                Arguments.of("org admin add alice", "addOrganizationAdmin[alice]"),
                Arguments.of("org admin remove alice", "removeOrganizationAdmin[alice]"),
                Arguments.of("org owner add alice", "addOrganizationOwner[alice]"),
                Arguments.of("org owner remove alice", "removeOrganizationOwner[alice]"),
                Arguments.of("org person revoke alice", "revokeCard[alice]"),
                Arguments.of("org project add demo --admin alice", "addProject[demo, alice]"),
                Arguments.of("org project remove demo", "removeProject[demo]"),
                Arguments.of("org project admin demo alice", "changeProjectAdmin[demo, alice]"),
                Arguments.of("org host add build --admin alice", "addHost[build, alice]"),
                Arguments.of("org host remove build", "removeHost[build]"),
                Arguments.of("org host admin add build alice", "addHostAdmin[build, alice]"),
                Arguments.of("org host admin remove build alice", "removeHostAdmin[build, alice]"),
                Arguments.of("org host carry build demo", "addProjectToHost[build, demo, []]"),
                Arguments.of(
                        "org host carry build demo --repository api --repository web --repository api",
                        "addProjectToHost[build, demo, [api, web]]"),
                Arguments.of(
                        "org host uncarry build demo", "removeProjectFromHost[build, demo, []]"),
                Arguments.of(
                        "org host uncarry build demo --repository web",
                        "removeProjectFromHost[build, demo, [web]]"),
                Arguments.of(
                        "project member add demo alice --role developer",
                        "addProjectMember[demo, alice, developer]"),
                Arguments.of(
                        "project member remove demo alice", "removeProjectMember[demo, alice]"),
                Arguments.of(
                        "project member role demo alice admin",
                        "changeProjectMemberRole[demo, alice, admin]"),
                Arguments.of("project member lock demo alice", "lockProjectMember[demo, alice]"),
                Arguments.of(
                        "project member unlock demo alice", "unlockProjectMember[demo, alice]"),
                Arguments.of(
                        "project address demo ssh://git@forge.example/acme/demo",
                        "changeProjectRepository[demo, ssh://git@forge.example/acme/demo]"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("everyCommand")
    void everyCommandMakesTheChangeItNames(final String command, final String made) {
        final List<String> all = new ArrayList<>(List.of(command.split(" ")));
        all.addAll(List.of("--json", "--id", "one", "--base", REVISION));

        assertThat(run(all.toArray(String[]::new))).as("what it said: %s", err).isZero();

        assertThat(calls).containsExactly(made);
        assertThat(changes.getFirst().base()).isEqualTo(REVISION);
        assertThat(changes.getFirst().id()).isEqualTo("one");
        assertThat(changes.getFirst().acting().login()).isEqualTo("mia");
        assertThat(answer().get("revision")).isEqualTo(REVISION);
        assertThat(answer().get("id")).isEqualTo("one");
        assertThat(answer().get("again")).isEqualTo(false);
        assertThat(answer().get("of"))
                .as("whose revision this is, which a project's own commit answers differently")
                .isEqualTo("organization");
    }

    @Test
    void carryAnswersTheRepositoriesItPutOnTheHostAndRefusesANameNoRepositoryHas() {
        assertThat(
                        run(
                                "org",
                                "host",
                                "carry",
                                "build",
                                "demo",
                                "--repository",
                                "api",
                                "--json",
                                "--id",
                                "one",
                                "--base",
                                REVISION))
                .as("what it said: %s", err)
                .isZero();
        assertThat(answer().get("project")).isEqualTo("demo");
        assertThat(answer().get("repositories")).isEqualTo(List.of("api"));

        assertThat(run("org", "host", "carry", "build", "demo", "--repository", "No_Name"))
                .isEqualTo(64);
        assertThat(calls).as("nothing asked of the organization").hasSize(1);
    }

    static Stream<Arguments> everyReason() {
        return Stream.of(
                Arguments.of(Refused.USAGE, 64),
                Arguments.of(Refused.NOT_ALLOWED, 65),
                Arguments.of(Refused.MOVED_ON, 65),
                Arguments.of(Refused.LOCKED, 65),
                Arguments.of(Refused.EXISTS, 65),
                Arguments.of(Refused.LAST_OF_ITS_KIND, 65),
                Arguments.of(Refused.RESERVED_NAME, 65),
                Arguments.of(Refused.ON_ANOTHER_HOST, 65),
                Arguments.of(Refused.NO_CARD, 65),
                Arguments.of(Refused.REFUSED_STATE, 65),
                Arguments.of(Refused.NOT_FOUND, 66),
                Arguments.of(Refused.NOT_OPENED, 66),
                Arguments.of(Refused.NO_REPOSITORY, 66),
                Arguments.of(Refused.CANNOT_SAY, 69),
                Arguments.of(Refused.NO_KEY, 69),
                Arguments.of(Refused.VAULT_SHUT, 77),
                Arguments.of(Refused.NO_ORGANIZATION, 78));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("everyReason")
    void everyReasonEndsAtTheExitTheContractGivesIt(final String reason, final int exit) {
        refusing = new Refused(reason, "said", REVISION);

        assertThat(run("org", "owner", "add", "alice", "--json"))
                .as("a script acts on the exit alone")
                .isEqualTo(exit);
        assertThat(answer().get("reason")).isEqualTo(reason);
    }

    @Test
    void withoutBaseAChangeStandsOnWhatAReadTrustedSoAForgeGoneBackIsNotSignedOn() {
        standing = (machine, opener) -> REVISION;

        assertThat(run("org", "owner", "add", "alice", "--json", "--id", "one"))
                .as("what it said: %s", err)
                .isZero();

        assertThat(changes.getFirst().base()).isEqualTo(REVISION);
    }

    @Test
    void aStateThatWentBackMakesNoChange() {
        standing =
                (machine, opener) -> {
                    throw new Refused(Refused.REFUSED_STATE, "an older state", null);
                };

        assertThat(run("org", "owner", "add", "alice", "--json", "--id", "one")).isEqualTo(65);

        assertThat(calls).isEmpty();
    }

    @Test
    void anUnexpectedFailureIsFailedAndNeverARefusal() {
        failing = new IOException("disk full");

        assertThat(run("org", "owner", "add", "alice", "--json")).isEqualTo(70);
    }

    @Test
    void withNoIdANewOneIsMadeAndAnswered() {
        assertThat(run("org", "owner", "add", "alice", "--json")).isZero();
        final String first = String.valueOf(answer().get("id"));
        out.getBuffer().setLength(0);
        assertThat(run("org", "owner", "add", "alice", "--json")).isZero();

        assertThat(first).as("the id to ask again with").isNotBlank();
        assertThat(answer().get("id")).isNotEqualTo(first);
        assertThat(changes.getFirst().base()).as("a store's revision read now").isNull();
    }

    @Test
    void anIdNoChangeMayCarryIsUsage() {
        assertThat(run("org", "owner", "add", "alice", "--json", "--id", "no spaces"))
                .isEqualTo(64);

        assertThat(calls).isEmpty();
    }

    @Test
    void askedAgainTheAnswerSaysSo() {
        again = true;

        assertThat(run("org", "owner", "add", "alice", "--json", "--id", "one")).isZero();

        assertThat(answer().get("again")).isEqualTo(true);
    }

    @Test
    void aRefusalIsAnsweredByItsReason() {
        refusing = new Refused(Refused.MOVED_ON, "it moved", REVISION);

        assertThat(run("org", "owner", "add", "alice", "--json")).isEqualTo(65);

        assertThat(answer().get("reason")).isEqualTo("moved-on");
    }

    @Test
    void aFoundingWithoutATokenOnAComputerWithoutAVaultNamesTheTwoOptions() throws Exception {
        ownCard();
        refusing =
                new Refused(
                        Refused.CANNOT_SAY,
                        org.fuin.porelo.organization.access.Refusals.COULD_NOT_JUDGE
                                + "say who owns the organization",
                        null);

        assertThat(run("org", "create", ADDRESS, "--json")).isEqualTo(77);

        assertThat(answer().get("reason")).isEqualTo("forge-token-needed");
        assertThat(String.valueOf(answer().get("words")))
                .contains("--ask-token", "--token-from-keepassxc");
    }

    @Test
    @org.junit.jupiter.api.Timeout(5)
    void aChangeThatCouldNotBeJudgedWithTheVaultShutNamesTheVault() throws Exception {
        // A person told to check a token that sits in a shut vault cannot act; opening it is the
        // way on.
        shutVault();
        refusing =
                new Refused(
                        Refused.CANNOT_SAY,
                        org.fuin.porelo.organization.access.Refusals.COULD_NOT_JUDGE
                                + "judge this change: see whether this person's forge token is"
                                + " set",
                        REVISION);

        assertThat(run("org", "owner", "add", "alice", "--json"))
                .as("a shut vault ends where the contract puts it")
                .isEqualTo(77);

        assertThat(answer().get("reason")).as("the shut vault is named").isEqualTo("vault-shut");
        assertThat(out.toString())
                .as("the way on is to open the vault")
                .contains("porelo vault unlock --passphrase-command");
    }

    @Test
    void anotherRefusalThatCannotSayKeepsItsWordsWithTheVaultShut() throws Exception {
        // A half-made change names the id to ask again with; a shut vault must not take that away.
        shutVault();
        refusing =
                new Refused(
                        Refused.CANNOT_SAY,
                        "project demo is added, and its repository is not: ask again with --id one",
                        REVISION);

        assertThat(run("org", "owner", "add", "alice", "--json")).isEqualTo(69);

        assertThat(answer().get("reason")).as("not the vault's").isEqualTo("cannot-say");
        assertThat(out.toString()).as("its way on is kept").contains("--id one");
    }

    @Test
    void aChangeThatCouldNotBeJudgedWithTheVaultOpenKeepsItsReason() throws Exception {
        // An open vault lent what it holds: opening it again is no way on.
        final PoreloContext machine = shutVault();
        assertThat(
                        machine.asking(prompt -> "test passphrase".toCharArray())
                                .openerAsking(false, new PrintWriter(err)))
                .as("opened for this command, as a person who typed it")
                .isPresent();
        try {
            refusing =
                    new Refused(
                            Refused.CANNOT_SAY,
                            org.fuin.porelo.organization.access.Refusals.COULD_NOT_JUDGE
                                    + "judge this change: see whether this person's forge token"
                                    + " is set",
                            REVISION);

            assertThat(run("org", "owner", "add", "alice", "--json")).isEqualTo(69);

            assertThat(answer().get("reason")).as("the forge's").isEqualTo("cannot-say");
        } finally {
            new org.fuin.porelo.vault.KernelKeyring(machine.paths().vault().vaultKeyringKey())
                    .forget();
        }
    }

    private PoreloContext shutVault() throws IOException {
        final PoreloContext machine = context();
        Files.createDirectories(machine.vault().path().getParent());
        new org.fuin.porelo.vault.VaultFile(machine.vault().path())
                .write(Map.of(), "test passphrase".toCharArray());
        return machine;
    }

    @Test
    void aChangeThatCouldNotBeJudgedWithNoVaultKeepsItsReason() {
        // Without a vault there is nothing to open, so the forge's words stand.
        refusing = new Refused(Refused.CANNOT_SAY, "the forge could not say enough", REVISION);

        assertThat(run("org", "owner", "add", "alice", "--json")).isEqualTo(69);

        assertThat(answer().get("reason")).as("the refusal is unchanged").isEqualTo("cannot-say");
    }

    @Test
    void aStoreThatCannotBeReachedSaysTheIdToAskAgainWith() throws Exception {
        failing = unreachable();

        assertThat(run("org", "owner", "add", "alice", "--json", "--id", "keep-me")).isEqualTo(69);

        assertThat(answer().get("reason")).isEqualTo("cannot-say");
        assertThat(out.toString()).as("the change may have been made").contains("keep-me");
    }

    @Test
    void gitsWordsInARefusalNeverCarryTheUserInformationOfAnAddress() throws Exception {
        // The command leaves user information out itself, whatever the adapter's words hold.
        final String said =
                "fatal: unable to access 'https://alice:hunter2@forge.example/org.git/':"
                        + " The requested URL returned error: 403";
        failing =
                new OrganizationUnreachable(
                        "cannot read the organization's repository: " + said,
                        OrganizationUnreachable.Cause.KEY_REFUSED,
                        said);

        assertThat(run("org", "owner", "add", "alice", "--json", "--id", "keep-me")).isEqualTo(69);

        assertThat(out.toString())
                .as("the address is named, its user information left out")
                .contains("forge.example/org.git")
                .doesNotContain("hunter2");
    }

    @Test
    void aStoreThatCannotBeReachedSaysWhichStepFailedAndWhatGitSaid() throws Exception {
        // Without git's words a person cannot tell a missing right to push from a forge that did
        // not answer, and asking again with the same id fails alike.
        final String said =
                "fatal: could not read Username for 'https://forge.example': terminal prompts"
                        + " disabled";
        failing =
                new OrganizationUnreachable(
                        "cannot read the organization's repository: " + said,
                        OrganizationUnreachable.Cause.KEY_REFUSED,
                        said);

        assertThat(run("org", "owner", "add", "alice", "--json", "--id", "keep-me")).isEqualTo(69);

        assertThat(answer().get("reason")).isEqualTo("cannot-say");
        assertThat(out.toString())
                .as("the refusal names the step, git's words and the id to ask again with")
                .contains("cannot read the organization's repository")
                .contains("could not read Username")
                .contains("the change may have been made: ask again with --id keep-me");
    }

    private IOException unreachable() {
        try {
            org.fuin.porelo.organization.gittree.GitTreeStore.at(
                            new ProcessCommandRunner(),
                            dir.resolve("gone").toString(),
                            "acme",
                            "forge.example",
                            org.fuin.porelo.organization.access.FetchAccess.NONE,
                            dir.resolve("gone-state"))
                    .read(new NoForge());
        } catch (IOException ex) {
            return ex;
        }
        throw new AssertionError("that address must not answer");
    }

    private static final class NoForge implements org.fuin.porelo.organization.IdentitySource {
        @Override
        public java.util.Optional<Keys> keys(final String login) {
            return java.util.Optional.empty();
        }

        @Override
        public java.util.Optional<Boolean> owns(final String organisation, final String login) {
            return java.util.Optional.empty();
        }
    }

    @Test
    void aPersonsReplacementCarriesTheFilesCardAndAFileThatIsNoneIsUsage() throws Exception {
        final Path card = Files.writeString(dir.resolve("card"), "the card's text");

        assertThat(run("org", "person", "replace", "alice", "--card", card.toString(), "--json"))
                .isZero();
        assertThat(calls).containsExactly("replaceCard[alice, the card's text]");

        assertThat(run("org", "person", "replace", "alice", "--card", dir.toString(), "--json"))
                .isEqualTo(64);
    }

    @Test
    void anAddressOfAProjectNeverOpenedIsNotOpened() {
        assertThat(run("project", "address", "new", "ssh://git@forge.example/acme/new", "--json"))
                .isEqualTo(66);

        assertThat(answer().get("reason")).isEqualTo("not-opened");
        assertThat(calls).as("only project create-repository opens a project").isEmpty();
    }

    // Harm: a person who changed the project's repository is shown the number of the one before.
    @Test
    void aProjectsNumberIsDroppedWhereItsRepositoryIsChangedHere() throws Exception {
        final String at = "ssh://git@forge.example/acme/demo";
        ProjectNumbers.of(context())
                .keep(
                        Map.of(
                                "demo",
                                new ProjectNumbers.Outcome(at, java.time.Instant.now(), 4, null),
                                "other",
                                new ProjectNumbers.Outcome(at, java.time.Instant.now(), 2, null)));
        assertThat(ProjectNumbers.of(context()).kept().tried("demo", at)).isNotNull();

        assertThat(run("project", "address", "demo", at, "--json")).isZero();

        assertThat(ProjectNumbers.of(context()).kept().tried("demo", at)).isNull();
        assertThat(ProjectNumbers.of(context()).kept().tried("other", at))
                .as("no other project's")
                .isNotNull();
    }

    // Harm: a read that ends late brings back the old repository's number, or a refusal just
    // mended.
    @Test
    void aReadBegunBeforeAChangeOrANewerReadIsNotKept() throws Exception {
        final String old = "ssh://git@forge.example/acme/old";
        final String now = "ssh://git@forge.example/acme/demo";
        final java.time.Instant began = java.time.Instant.now().minusSeconds(5);
        final ProjectNumbers numbers = ProjectNumbers.of(context());

        numbers.drop("demo");
        numbers.keep(Map.of("demo", new ProjectNumbers.Outcome(now, began, null, "refused")));
        assertThat(numbers.kept().tried("demo", now)).as("begun before the change").isNull();

        numbers.keep(
                Map.of("demo", new ProjectNumbers.Outcome(now, java.time.Instant.now(), 4, null)));
        numbers.keep(Map.of("demo", new ProjectNumbers.Outcome(old, began, 2, null)));
        assertThat(numbers.kept().tried("demo", now)).as("the newer read stays").isNotNull();
    }

    // Harm: a command that hangs with the record in hand holds up every look at the organization.
    @Test
    @org.junit.jupiter.api.Timeout(
            value = 60,
            threadMode = org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD)
    void aRecordHeldByAnotherCommandIsNotWaitedForWithoutEnd() throws Exception {
        final Path lock = dir.resolve("state/porelo/organization/project-repositories.lock");
        Files.createDirectories(lock.getParent());
        final java.util.concurrent.CountDownLatch held = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        final Thread other =
                Thread.ofPlatform()
                        .daemon(true)
                        .start(
                                () -> {
                                    try {
                                        org.fuin.porelo.app.account.FileLocks.holding(
                                                lock,
                                                () -> {
                                                    held.countDown();
                                                    try {
                                                        go.await();
                                                    } catch (InterruptedException ex) {
                                                        throw new java.io.IOException(ex);
                                                    }
                                                    return List.of();
                                                });
                                    } catch (java.io.IOException ex) {
                                        throw new java.io.UncheckedIOException(ex);
                                    }
                                });
        try {
            assertThat(held.await(60, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> ProjectNumbers.of(context()).drop("demo"))
                    .isInstanceOf(java.io.IOException.class)
                    .hasMessageContaining("another command holds");
        } finally {
            go.countDown();
            other.join(60_000);
        }
    }

    /** A lost key's address is refused for a new reader, and filing it again is the way back. */
    @Test
    void anAddressStandingRefusedMayBeFiledAgainAndOneNeverFiledMayNot() {
        final org.fuin.porelo.organization.OrganizationQuestions.Project project =
                new org.fuin.porelo.organization.OrganizationQuestions.Project(
                        "demo", List.of(), List.of(), "alice", false, null);
        final List<org.fuin.porelo.organization.Organization.Refusal> refusals =
                new java.util.ArrayList<>();
        final org.fuin.porelo.organization.OrganizationQuestions state =
                (org.fuin.porelo.organization.OrganizationQuestions)
                        java.lang.reflect.Proxy.newProxyInstance(
                                org.fuin.porelo.organization.OrganizationQuestions.class
                                        .getClassLoader(),
                                new Class<?>[] {
                                    org.fuin.porelo.organization.OrganizationQuestions.class
                                },
                                (self, method, args) ->
                                        method.getName().equals("getProjects")
                                                ? List.of(project)
                                                : refusals);

        assertThat(ProjectAddressCommand.mayBeFiled(state, "demo")).isFalse();

        refusals.add(
                new org.fuin.porelo.organization.Organization.Refusal(
                        "abc", "projects/demo/repository.yml", "signed by someone, not its admin"));

        assertThat(ProjectAddressCommand.mayBeFiled(state, "demo")).isTrue();
    }

    @Test
    void aForgeWhoseHostKeyIsUnknownSaysSoAndNamesTheWayToTrustIt() {
        final Exception refused =
                new java.io.IOException(
                        "cannot read the organization's repository: Host key verification failed.");

        final var scp =
                OrgAccess.unreached(refused, "other", "git@forge.example:acme/organization.git");
        final var port =
                OrgAccess.unreached(refused, "other", "ssh://git@forge.example:2222/acme/o");

        assertThat(scp.reason()).isEqualTo("unknown-host-key");
        assertThat(scp.getMessage())
                .contains("ssh host key", "porelo credentials trust-host forge.example")
                .doesNotContain("other");
        assertThat(port.getMessage()).contains("porelo credentials trust-host forge.example:2222");
    }

    @Test
    void anyOtherFailureToReachTheForgeKeepsItsWordsAndItsReason() {
        final Exception down = new java.io.IOException("cannot read: Connection refused");

        final var refused =
                OrgAccess.unreached(down, "the words given", "git@forge.example:acme/o.git");

        assertThat(refused.reason()).isEqualTo("cannot-say");
        assertThat(refused.getMessage()).isEqualTo("the words given");
    }

    private HostCard filedCard() {
        final String text = calls.getLast();
        return HostCard.read(
                text.substring(text.indexOf(", ") + 2, text.length() - 1), "the card filed");
    }

    @Test
    void aHostsCardKeepsWhatIsNotNamedAndIsSignedByTheActingKey() {
        assertThat(run("org", "host", "change", "build", "--address", "new.example.org", "--json"))
                .as("what it said: %s", err)
                .isZero();

        final HostCard card = filedCard();
        assertThat(card.address()).isEqualTo("new.example.org");
        assertThat(card.sshPort()).as("not named, so kept").isEqualTo(2022);
        assertThat(card.services()).as("not named, so kept").isEqualTo(HELD_SERVICES);
    }

    @Test
    void theServicesNamedReplaceTheWholeListAndNoServicesClearsIt() {
        assertThat(
                        run(
                                "org",
                                "host",
                                "change",
                                "build",
                                "--service",
                                "forge-web=3000:browser",
                                "--json"))
                .as("what it said: %s", err)
                .isZero();
        assertThat(filedCard().services())
                .containsExactly(new HostCard.Service("forge-web", 3000, "browser"));
        assertThat(filedCard().address()).as("not named, so kept").isEqualTo("held.example.org");

        assertThat(run("org", "host", "change", "build", "--no-services", "--json"))
                .as("what it said: %s", err)
                .isZero();
        assertThat(filedCard().services()).isEmpty();
    }

    @Test
    void aServiceThatIsNoneIsUsageAndAFirstCardNamesWhereTheHostIs() {
        assertThat(
                        run(
                                "org",
                                "host",
                                "change",
                                "build",
                                "--service",
                                "chat=99999:messaging",
                                "--json"))
                .isEqualTo(64);
        assertThat(run("org", "host", "change", "build", "--service", "chat", "--json"))
                .isEqualTo(64);
        assertThat(
                        run(
                                "org",
                                "host",
                                "change",
                                "build",
                                "--no-services",
                                "--service",
                                "chat=8448:messaging",
                                "--json"))
                .as("--no-services and --service together")
                .isEqualTo(64);
        assertThat(run("org", "host", "change", "fresh", "--address", "a.example.org", "--json"))
                .isEqualTo(64);
        assertThat(calls).isEmpty();
    }

    @Test
    void aProjectsRepositoryOnTheOrganizationsForgeIsReachedOverSshAsTheOrganizationIs()
            throws Exception {
        // Over https only a forge token is lent: a person who reaches the organization by key
        // alone could not sign a project's file filed at its https clone address.
        organization();

        assertThat(OrgAccess.reached(context(), "https://git.example/acme/foo-project.git"))
                .as("the organization is named over ssh on the same forge")
                .isEqualTo("git@git.example:acme/foo-project.git");
        assertThat(OrgAccess.reached(context(), "https://forge.example/acme/foo-project.git"))
                .as("another forge is reached as filed")
                .isEqualTo("https://forge.example/acme/foo-project.git");
        assertThat(OrgAccess.reached(context(), "git@git.example:acme/foo-project.git"))
                .isEqualTo("git@git.example:acme/foo-project.git");
    }

    @Test
    void aLookalikeHostIsNeverReachedAsTheOrganizationsForge() {
        // 'ı' (dotless i) is 'i' to equalsIgnoreCase, but another host to IDNA and to DNS.
        assertThat(
                        OrganizationAccess.reached(
                                "git@git.example:acme/org.git",
                                "https://g\u0131t.example/acme/p.git"))
                .isEqualTo("https://g\u0131t.example/acme/p.git");
        assertThat(
                        OrganizationAccess.reached(
                                "git@GIT.example:acme/org.git", "https://git.EXAMPLE/acme/p.git"))
                .as("ASCII case is no other host")
                .isEqualTo("git@GIT.example:acme/p.git");
    }

    @Test
    void aProjectsRepositoryKeepsItsHttpsAddressWhenTheOrganizationIsNamedOverHttps() {
        assertThat(
                        OrgAccess.reached(
                                "https://git.example/acme/organization.git",
                                "https://git.example/acme/foo-project.git"))
                .isEqualTo("https://git.example/acme/foo-project.git");
        assertThat(
                        OrgAccess.reached(
                                "ssh://git@forge.example:2222/acme/organization.git",
                                "https://forge.example/acme/foo-project.git"))
                .as("the organization's own ssh port goes with it")
                .isEqualTo("ssh://git@forge.example:2222/acme/foo-project.git");
        assertThat(
                        OrgAccess.reached(
                                "git@git.example:acme/organization.git",
                                "https://git.example:8443/acme/foo-project.git"))
                .as("an address with a port of its own names another server")
                .isEqualTo("https://git.example:8443/acme/foo-project.git");
    }

    private void organization() throws IOException {
        final Path file = dir.resolve("config/porelo/organization.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "adapter: git\nsettings:\n  repository: git@git.example:acme/organization.git\n");
    }

    private int runReal(final String... arguments) {
        return line().execute(arguments);
    }

    @Test
    void aMachineWithNoOrganizationIsTold() {
        assertThat(runReal("org", "owner", "add", "alice", "--json")).isEqualTo(78);

        assertThat(out.toString()).contains("no-organization");
    }

    @Test
    void aMachineWithNoCardOfItsOwnIsTold() throws Exception {
        organization();

        assertThat(runReal("org", "owner", "add", "alice", "--json")).isEqualTo(65);

        assertThat(out.toString()).contains("no-card");
    }

    @Test
    void anAgentNotServingTheCardsKeyIsNoKey() throws Exception {
        organization();
        final Path card = dir.resolve("config/porelo/identity/card");
        Files.createDirectories(card.getParent());
        Files.writeString(
                card,
                PersonCard.write(
                        "mia",
                        "mia",
                        "",
                        KEY,
                        java.time.LocalDate.of(2026, 1, 1),
                        java.time.LocalDate.of(2030, 1, 1),
                        null));

        assertThat(runReal("org", "owner", "add", "alice", "--json")).isEqualTo(69);

        assertThat(out.toString()).contains("no-key");
    }

    @Test
    void anAgentServingOnlyAnotherKeyIsNoKey() throws Exception {
        organization();
        final Path card = dir.resolve("config/porelo/identity/card");
        Files.createDirectories(card.getParent());
        Files.writeString(
                card,
                PersonCard.write(
                        "mia",
                        "mia",
                        "",
                        KEY,
                        java.time.LocalDate.of(2026, 1, 1),
                        java.time.LocalDate.of(2030, 1, 1),
                        null));
        final Path socket = dir.resolve("agent.sock");
        try (org.fuin.porelo.vault.SshAgentServer agent =
                new org.fuin.porelo.vault.SshAgentServer(
                        socket, List.of(SigningKey.generate("someone")))) {
            Thread.ofVirtual().start(agent);
            final CommandLine line =
                    PoreloCli.commandLine(contextWith(Map.of("SSH_AUTH_SOCK", socket.toString())));
            line.setOut(new PrintWriter(out));
            line.setErr(new PrintWriter(err));

            assertThat(line.execute("org", "owner", "add", "alice", "--json"))
                    .as("signing with whatever key the agent holds would act as someone else")
                    .isEqualTo(69);
        }

        assertThat(out.toString()).contains("no-key");
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "settled,65,false", "card,65,false", "id,64,false", "agent,69,false", "token,69,false",
                "retry,0,false",
        "settled,65,true", "card,65,true", "id,64,true", "agent,69,true", "token,69,true",
                "retry,0,true"
    })
    void aShutVaultDoesNotChangeAnEarlierFoundingAnswer(
            String state, int expected, boolean atTerminal) throws Exception {
        terminal = atTerminal;
        context().vault().write(Map.of(), "test passphrase".toCharArray());
        if (state.equals("settled")) {
            organization();
            assertThat(run("org", "create", "git@git.example:other/organization.git", "--json"))
                    .isEqualTo(expected);
            return;
        }
        if (!state.equals("card")) ownCard();
        if (state.equals("id")) {
            assertThat(run("org", "create", ADDRESS, "--id", "bad id", "--json"))
                    .isEqualTo(expected);
        } else if (state.equals("agent")) {
            // Real card validation, followed by an absent agent, precedes any forge token lookup.
            final Path card = context().paths().xdg().config().resolve("identity/card");
            Files.writeString(
                    card,
                    PersonCard.write(
                            "mia",
                            "Mia",
                            "",
                            KEY,
                            java.time.LocalDate.of(2026, 1, 1),
                            java.time.LocalDate.of(2030, 1, 1),
                            null));
            assertThat(runReal("org", "create", ADDRESS, "--json")).isEqualTo(expected);
        } else {
            if (state.equals("token"))
                refusing = new Refused(Refused.CANNOT_SAY, "could not judge", null);
            again = state.equals("retry");
            assertThat(run("org", "create", ADDRESS, "--id", "one", "--json")).isEqualTo(expected);
        }
    }

    private static final String ADDRESS = "git@git.example:acme/organization.git";

    private void ownCard() throws IOException {
        final Path card = dir.resolve("config/porelo/identity/card");
        Files.createDirectories(card.getParent());
        Files.writeString(card, "mia's card");
    }

    private Path settings() {
        return dir.resolve("config/porelo/organization.yml");
    }

    @Test
    void foundingAtHttpsIsAllowedAndSaysNoMachineCanFollowIt() throws Exception {
        ownCard();

        assertThat(run("org", "create", "https://git.example/acme/organization", "--id", "one"))
                .as("what it said: %s", err)
                .isZero();

        assertThat(calls).containsExactly("createOrganization[mia's card]");
        assertThat(out.toString())
                .as("what it means, and the way to ssh")
                .contains("none can follow")
                .contains("porelo setup --organization");
    }

    @Test
    void foundingAtAnSshAddressSaysNothingOfFollowing() throws Exception {
        ownCard();

        assertThat(run("org", "create", ADDRESS, "--id", "one"))
                .as("what it said: %s", err)
                .isZero();

        assertThat(out.toString()).doesNotContain("none can follow");
    }

    @Test
    void creatingFilesTheOwnCardAndPointsThisMachineAtIt() throws Exception {
        ownCard();

        assertThat(run("org", "create", ADDRESS, "--json", "--id", "one"))
                .as("what it said: %s", err)
                .isZero();

        assertThat(calls).containsExactly("createOrganization[mia's card]");
        assertThat(changes.getFirst().base()).as("nothing was accepted yet").isNull();
        assertThat(answer().get("address"))
                .as("as org answers it, with nothing of who connects")
                .isEqualTo("git.example:acme/organization.git");
        assertThat(answer().get("of")).isEqualTo("organization");
        assertThat(OrgAccess.repository(context())).contains(ADDRESS);
    }

    @Test
    void creatingWithNoTokenSaysToDeclareOneAndHow() throws Exception {
        ownCard();
        shutVault();
        refusing = new Refused(Refused.CANNOT_SAY, "could not say enough", "");

        assertThat(run("org", "create", ADDRESS, "--json")).isEqualTo(69);

        assertThat(answer().get("words"))
                .as("the forge is asked who owns it with a token, and none is declared")
                .asString()
                .contains(
                        "porelo credentials declare --id central-forge --instance git@https://git.example/ --holder PERSON --kind token");
        assertThat(answer().get("revision"))
                .as("an empty repository has no revision, and a script reads null as none")
                .isNull();
    }

    @Test
    void creatingWithATokenKeepsWhatTheStoreSaid() throws Exception {
        ownCard();
        final Path token = dir.resolve("token");
        Files.writeString(token, "tok");
        final Path declared = context().paths().vault().credentialRegistry();
        Files.createDirectories(declared.getParent());
        Files.writeString(
                declared,
                TestCredentials.yaml(
                        "https://git.example", "token", "file", String.valueOf(token)));
        refusing = new Refused(Refused.CANNOT_SAY, "could not say enough", "");

        assertThat(run("org", "create", ADDRESS, "--json")).isEqualTo(69);

        assertThat(answer().get("words"))
                .as("declaring a token again would not help someone who has one")
                .isEqualTo("could not say enough");
        assertThat(answer().get("revision"))
                .as("an empty repository has no revision, and a script reads null as none")
                .isNull();
    }

    @Test
    void creatingSaysToKeepASecondOwnerOrABackupKey() throws Exception {
        ownCard();

        assertThat(run("org", "create", ADDRESS)).isZero();

        assertThat(out.toString()).contains("second owner").contains("backup key");
    }

    @Test
    void askedAgainForTheSameAddressCreatingReachesTheStore() throws Exception {
        ownCard();
        organization();
        again = true;

        assertThat(run("org", "create", ADDRESS, "--json", "--id", "one"))
                .as("a run that got as far as the settings has to be answered: %s", err)
                .isZero();

        assertThat(answer().get("again")).isEqualTo(true);
    }

    @Test
    void aMachineWithAnotherOrganizationIsNotPointedElsewhere() throws Exception {
        ownCard();
        organization();
        final String before = Files.readString(settings());

        assertThat(run("org", "create", "git@git.example:other/organization.git", "--json"))
                .isEqualTo(65);

        assertThat(answer().get("reason")).isEqualTo("exists");
        assertThat(calls).as("nothing is filed for a machine that cannot use it").isEmpty();
        assertThat(Files.readString(settings())).isEqualTo(before);
    }

    @Test
    void anotherOrganizationIsCreatedInThePlaceOfTheOneHeldWhenAskedTo() throws Exception {
        ownCard();
        organization();
        final String other = "git@git.example:other/organization.git";

        assertThat(run("org", "create", other, "--replace", "--json", "--id", "one")).isZero();

        assertThat(OrgAccess.repository(context())).contains(other);
    }

    @Test
    void aFailedCreationWritesNoSettingsAndNamesTheIdToAskAgainWith() throws Exception {
        ownCard();
        failing = unreachable();

        assertThat(run("org", "create", ADDRESS, "--json", "--id", "keep-me")).isEqualTo(69);

        assertThat(out.toString()).contains("keep-me");
        assertThat(settings()).doesNotExist();
    }

    @Test
    void creatingWithNoCardOfOurOwnIsNoCard() {
        assertThat(run("org", "create", ADDRESS, "--json")).isEqualTo(65);

        assertThat(answer().get("reason")).isEqualTo("no-card");
    }

    @Test
    void anAddressCarryingASecretIsRefusedBeforeItCanBeKept() throws Exception {
        ownCard();

        for (final String secret :
                List.of(
                        "https://mia:hunter2@git.example/acme/organization.git",
                        "https://hunter2@git.example/acme/organization.git",
                        "ssh://mia:hunter2@git.example/acme/organization.git")) {
            out.getBuffer().setLength(0);
            assertThat(run("org", "create", secret, "--json"))
                    .as("settings are handed to hosts, so the secret would travel")
                    .isEqualTo(64);
            assertThat(out.toString()).doesNotContain("hunter2");
        }
        assertThat(calls).isEmpty();
    }

    @Test
    void aSshAddressWithItsGitUserAndPortIsNoSecret() {
        assertThat(OrgAccess.settable("ssh://git@git.example:22/acme/organization.git"))
                .isNotBlank();
    }

    @Test
    void aChangeNamingNothingIsUsageBeforeAnythingIsOpened() {
        assertThat(run("project", "repository", "change", "demo", "app", "--json"))
                .as("nothing to change, and no agent or forge is asked")
                .isEqualTo(64);
        assertThat(calls).as("nothing is written").isEmpty();
    }

    @Test
    void aReviewThatIsNoWordIsUsageBeforeAnythingIsOpened() {
        assertThat(
                        run(
                                "project",
                                "repository",
                                "change",
                                "unknown",
                                "app",
                                "--review",
                                "maybe",
                                "--json"))
                .as("wrong use, whatever the project is")
                .isEqualTo(64);
        assertThat(calls).as("nothing is written").isEmpty();
    }

    @Test
    void namingARepositoryChangesNoProjectFileAndShowsTheEntryAPersonWrites() {
        assertThat(run("project", "repository", "add", "demo", "app", "--upstream", ADDRESS))
                .as("refused: the file is the project admins', signed by them")
                .isEqualTo(65);
        assertThat(calls).as("nothing is opened or written").isEmpty();
        assertThat(err.toString())
                .contains("Porelo changes no project file")
                .contains("project 'demo'")
                .contains("add this entry:\nrepositories:\n  app:\n    central: " + ADDRESS + "\n")
                .doesNotContain("?");
    }

    @Test
    void aRepositoryNamedAsItsProjectIsNoEntryToWrite() {
        assertThat(run("project", "repository", "add", "demo", "demo", "--upstream", ADDRESS))
                .as("the reader would refuse the file the entry makes")
                .isEqualTo(64);
        assertThat(err.toString())
                .contains("named as its project")
                .doesNotContain("add this entry");
    }

    @Test
    void changingARowShowsOnlyTheKeysThatChange() {
        assertThat(
                        run(
                                "project",
                                "repository",
                                "change",
                                "demo",
                                "app",
                                "--review",
                                "optional",
                                "--json"))
                .isEqualTo(65);
        assertThat(calls).as("nothing is opened or written").isEmpty();
        assertThat(out.toString())
                .contains("by-hand")
                .contains("keep the others:\\nrepositories:\\n  app:\\n    review: optional");
        // A program reads the entry on its own, never cut out of the words.
        final Map<?, ?> answer = answer();
        assertThat(answer.get("reason")).isEqualTo("by-hand");
        assertThat(answer.get("entry")).isEqualTo("repositories:\n  app:\n    review: optional\n");
    }

    @Test
    void takingARepositoryOutSaysWhichEntryAndWritesNothing() {
        assertThat(run("project", "repository", "remove", "demo", "app"))
                .as("whether it is there is the file's to say, not a fetch's")
                .isEqualTo(65);
        assertThat(calls).isEmpty();
        assertThat(err.toString()).contains("take the entry 'app' out of repositories");
    }

    @Test
    void aReviewIsTheKeyAPersonWritesForTheProjectOrForOneRepository() {
        assertThat(run("project", "review", "demo", "optional")).isEqualTo(65);
        assertThat(err.toString()).contains("keep the others:\nproject:\n  review: optional\n");

        err.getBuffer().setLength(0);
        assertThat(run("project", "review", "demo", "app", "required")).isEqualTo(65);
        assertThat(err.toString()).contains("repositories:\n  app:\n    review: required\n");
        assertThat(calls).as("nothing is opened or written").isEmpty();
    }

    @Test
    void aCentralOfAnotherNameIsUsageAndNoEntry() {
        assertThat(
                        run(
                                "project",
                                "repository",
                                "add",
                                "demo",
                                "app",
                                "--upstream",
                                "ssh://git@host.example/foo/app.git",
                                "--central",
                                "ssh://git@host.example/foo/other.git"))
                .isEqualTo(64);
        assertThat(err.toString()).contains("must end in").doesNotContain("repositories:");
    }

    private ProjectFile.Look look =
            new ProjectFile.Look(
                    new ProjectFile.Read(
                            ProjectFile.REFUSED, null, null, "signed by someone gone", "their-key"),
                    "b".repeat(40),
                    "project:\n  name: \"demo\"\n# \u001b[2Jhidden\n",
                    null,
                    new ProjectFiles.Comparison.NotFound());

    /** The same file, two lines of it changed since its signed version. */
    private ProjectFile.Look changed() {
        return new ProjectFile.Look(
                look.read(),
                look.revision(),
                look.text(),
                null,
                new ProjectFiles.Comparison.Changed(
                        "c".repeat(40),
                        List.of(
                                new ProjectFiles.Block(
                                        12,
                                        List.of(
                                                new ProjectFiles.Line(
                                                        ProjectFiles.Kind.KEPT, "egress:"),
                                                new ProjectFiles.Line(
                                                        ProjectFiles.Kind.REMOVED,
                                                        "  - old.example.org"),
                                                new ProjectFiles.Line(
                                                        ProjectFiles.Kind.ADDED,
                                                        "  - n\u200bew.example.org\u001b[2J"))))));
    }

    private void readableCard() throws IOException {
        final Path card = dir.resolve("config/porelo/identity/card");
        Files.createDirectories(card.getParent());
        Files.writeString(
                card,
                PersonCard.write(
                        "mia",
                        "mia",
                        "",
                        KEY,
                        java.time.LocalDate.of(2026, 1, 1),
                        java.time.LocalDate.of(2030, 1, 1),
                        null));
    }

    @Test
    void aSigningWithoutTheRevisionReadIsWrongUseAndWritesNothing() {
        assertThat(run("project", "sign", "demo", "--yes", "--json")).isEqualTo(64);
        assertThat(run("project", "sign", "demo", "--base", "b".repeat(40), "--json"))
                .isEqualTo(64);
        assertThat(calls).isEmpty();
    }

    @Test
    void aLookAtAProjectsFileShowsItAndWhyAndNeedsNoAgent() throws Exception {
        readableCard();

        assertThat(run("project", "sign", "demo", "--json")).as("what it said: %s", err).isZero();

        final Map<?, ?> answer = answer();
        assertThat(answer.get("state")).isEqualTo("refused");
        assertThat(answer.get("why")).isEqualTo("signed by someone gone");
        assertThat(answer.get("revision")).isEqualTo("b".repeat(40));
        assertThat(answer.get("signer")).isEqualTo("their-key");
        assertThat(answer.get("of")).isEqualTo("project");
        assertThat((String) answer.get("file")).contains("name: \"demo\"");
        assertThat(calls).isEmpty();
    }

    @Test
    void aLookForAPersonShowsTheFileWithNothingThatMovesTheTerminal() throws Exception {
        readableCard();

        assertThat(run("project", "sign", "demo")).as("what it said: %s", err).isZero();

        assertThat(out.toString())
                .contains("signed by someone gone")
                .contains("name: \"demo\"")
                .contains("porelo project sign demo --yes --base " + "b".repeat(40))
                .doesNotContain("\u001b");
    }

    // Harm: a person signs a line they were not shown, or one that hid what it holds.
    @Test
    void aLookShowsTheChangesWithUnseenCharactersByNumberAndNoColorInAPipe() throws Exception {
        readableCard();
        look = changed();

        assertThat(run("project", "sign", "demo")).as("what it said: %s", err).isZero();

        assertThat(out.toString().lines().skip(4))
                .containsExactly(
                        "Compared with the last signed version, " + "c".repeat(40) + ":",
                        "@@ line 12 @@",
                        "   egress:",
                        "-    - old.example.org",
                        "+    - n<U+200B>ew.example.org<U+001B>[2J",
                        "Having read it: porelo project sign demo --yes --base " + "b".repeat(40));
        assertThat(out.toString()).doesNotContain("\u001b");
    }

    // Harm: a person who asks for the whole file, or has nothing to compare it with, gets a part.
    @Test
    void theWholeFileIsShownWhenAskedForAndWhereThereIsNothingToCompareWith() throws Exception {
        readableCard();
        final ProjectFile.Look first = look;
        assertThat(run("project", "sign", "demo")).isZero();
        assertThat(out.toString())
                .contains("No earlier version with a valid signature was found")
                .contains("# ?[2Jhidden");

        out.getBuffer().setLength(0);
        look = changed();
        assertThat(run("project", "sign", "demo", "--full")).as("said: %s", err).isZero();
        assertThat(out.toString())
                .contains("The file, as signing would take it on:")
                .contains("name: \"demo\"")
                .contains("# ?[2Jhidden")
                .doesNotContain("@@ line");

        out.getBuffer().setLength(0);
        look =
                new ProjectFile.Look(
                        first.read(),
                        first.revision(),
                        first.text(),
                        null,
                        new ProjectFiles.Comparison.Unreadable("c".repeat(40), "why \u001b[2J"));
        assertThat(run("project", "sign", "demo")).isZero();
        assertThat(out.toString())
                .contains("c".repeat(40) + ", could not be read, so the whole file is shown")
                .contains("name: \"demo\"")
                .doesNotContain("\u001b");
    }

    // Harm: a program that reads the whole file loses it, or takes "not compared" for "no change".
    @Test
    void jsonKeepsTheWholeFileAndAddsTheRevisionAndTheChanges() throws Exception {
        readableCard();
        assertThat(run("project", "sign", "demo", "--json")).as("said: %s", err).isZero();
        assertThat(answer().containsKey("changes")).isTrue();
        assertThat(answer().get("changes")).as("nothing was compared").isNull();
        assertThat(answer().get("compared_with")).isNull();

        out.getBuffer().setLength(0);
        look = changed();
        assertThat(run("project", "sign", "demo", "--json")).isZero();
        assertThat((String) answer().get("file")).contains("name: \"demo\"").contains("hidden");
        assertThat(answer().get("compared_with")).isEqualTo("c".repeat(40));
        assertThat(answer().get("changes"))
                .isEqualTo(
                        List.of(
                                "@@ line 12 @@",
                                "   egress:",
                                "-    - old.example.org",
                                "+    - n<U+200B>ew.example.org<U+001B>[2J"));
        assertThat(answer().containsKey("not_compared")).isTrue();
        assertThat(answer().get("not_compared")).isNull();
    }

    // Harm: a program takes a history that could not be read for a file nobody signed yet.
    @Test
    void jsonSaysWhyNothingWasCompared() throws Exception {
        readableCard();
        final ProjectFile.Look first = look;
        final Map<ProjectFiles.Comparison, String> reasons =
                Map.of(
                        new ProjectFiles.Comparison.NotFound(),
                        "no earlier version with a valid signature was found",
                        new ProjectFiles.Comparison.Unreadable(null, "git \u001b[2Jfailed"),
                        "git ?[2Jfailed");
        for (final Map.Entry<ProjectFiles.Comparison, String> each : reasons.entrySet()) {
            out.getBuffer().setLength(0);
            look =
                    new ProjectFile.Look(
                            first.read(), first.revision(), first.text(), null, each.getKey());

            assertThat(run("project", "sign", "demo", "--json")).isZero();

            assertThat(answer().get("not_compared")).isEqualTo(each.getValue());
            assertThat(answer().get("compared_with")).isNull();
            assertThat(answer().get("changes")).isNull();
        }

        out.getBuffer().setLength(0);
        look = new ProjectFile.Look(first.read(), first.revision(), null, "no text", null);
        assertThat(run("project", "sign", "demo", "--json")).isZero();
        assertThat(answer().get("not_compared")).as("nothing to show").isEqualTo("no text");
    }

    @Test
    void aLookNamesWhatASignatureWouldNotChangeAndDoesNotOfferOne() throws Exception {
        readableCard();
        look =
                new ProjectFile.Look(
                        new ProjectFile.Read(ProjectFile.REFUSED, null, null, "why", null),
                        "b".repeat(40),
                        null,
                        "it does not read",
                        null);

        assertThat(run("project", "sign", "demo")).as("what it said: %s", err).isZero();
        assertThat(out.toString()).contains("it does not read").doesNotContain("--yes");

        out.getBuffer().setLength(0);
        assertThat(run("project", "sign", "demo", "--json")).isZero();
        assertThat(answer().get("blocked")).isEqualTo("it does not read");
    }

    @Test
    void aLookAtAFileThatReadsHereStillOffersASigningForAMachineThatRefusesIt() throws Exception {
        readableCard();
        look =
                new ProjectFile.Look(
                        new ProjectFile.Read(ProjectFile.READ, "b".repeat(40), null, null, "k"),
                        "b".repeat(40),
                        "text",
                        null,
                        new ProjectFiles.Comparison.Unchanged("c".repeat(40)));

        assertThat(run("project", "sign", "demo")).as("what it said: %s", err).isZero();
        assertThat(out.toString())
                .contains("c".repeat(40) + ": the text is unchanged.")
                .contains("another machine")
                .contains("porelo project sign demo --yes --base " + "b".repeat(40));
    }

    @Test
    void anIdWithoutSigningIsWrongUse() {
        assertThat(run("project", "sign", "demo", "--id", "one", "--json")).isEqualTo(64);
    }

    @Test
    void aLookWithNoCardOfOnesOwnIsNotAllowed() {
        assertThat(run("project", "sign", "demo", "--json")).isEqualTo(65);
    }

    @Test
    void aLookAtWhatCannotBeReachedCannotSay() throws Exception {
        readableCard();
        look = ProjectFile.Look.cannotSay();

        assertThat(run("project", "sign", "demo", "--json")).isEqualTo(69);
    }

    @Test
    void aSigningGoesToTheRepositoryAndAnswersThatItsRevisionIsTheProjects() {
        assertThat(
                        run(
                                "project",
                                "sign",
                                "demo",
                                "--yes",
                                "--base",
                                "b".repeat(40),
                                "--id",
                                "one",
                                "--json"))
                .as("nowhere to fetch from, so it cannot say and asks for the id")
                .isEqualTo(69);
        assertThat(out.toString()).contains("one");
        assertThat(new ProjectSignCommand().of()).isEqualTo("project");
    }

    @Test
    void aPushIsLentTheAgentThatSigns() throws Exception {
        try (var lease =
                OrganizationAccess.lent(context(), "/run/agent.sock")
                        .lend("git@git.example:acme/organization.git")) {
            assertThat(lease.environment())
                    .as("over ssh a push has no other way to the person's key")
                    .containsEntry("SSH_AUTH_SOCK", "/run/agent.sock");
        }
    }
}
