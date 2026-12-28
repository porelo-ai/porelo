package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.fuin.porelo.app.InstalledForges;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.CredentialWords;
import org.fuin.porelo.app.account.IdentityStore;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.StandardInput;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.IdentityRun;
import org.fuin.porelo.build.api.DirectoryProtocol;
import org.fuin.porelo.build.api.RawForgeAdapter;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.organization.ForgeDirectory;
import org.fuin.porelo.organization.ForgeDirectory.TokenAccount;
import org.fuin.porelo.organization.ForgeDirectory.TokenState;
import org.fuin.porelo.organization.OrganizationQuestions.Refused;
import org.fuin.porelo.organization.OrganizationUnreachable;
import org.fuin.porelo.organization.forge.AdapterForgeDirectory;
import org.fuin.porelo.organization.forge.InstalledForgeAdapter;
import org.fuin.porelo.organization.gittree.GitTreeWrites;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;

/**
 * Tests for {@code org create --check}. Harm guarded: a need that looks ready and refuses at the
 * founding, or asking that changes something or says a token.
 */
class OrgCreateCheckTest {

    private static final String SSH = "git@forge.example:acme/organization.git";

    private static final String HTTPS = "https://forge.example/acme/organization";

    @TempDir Path dir;

    private RegistryCheckout registry;

    private String aliceKey;

    private boolean shut;

    private org.fuin.porelo.organization.access.RepositoryState state =
            org.fuin.porelo.organization.access.RepositoryState.EMPTY;

    private @Nullable IOException unreachable;

    private TokenAccount token = new TokenAccount(TokenState.ACCEPTED, "alice");

    private Optional<Boolean> owns = Optional.of(true);

    private List<ForgeDirectory.Reach> reach =
            List.of(
                    reach("members", "read:org", ForgeDirectory.ReachState.READY),
                    reach("administration", "repo", ForgeDirectory.ReachState.READY),
                    reach("contents", "repo", ForgeDirectory.ReachState.READY),
                    reach("workflows", "workflow", ForgeDirectory.ReachState.READY));

    private static ForgeDirectory.Reach reach(
            final String need, final String permission, final ForgeDirectory.ReachState state) {
        return new ForgeDirectory.Reach(need, permission, state);
    }

    private Optional<List<String>> authentication = Optional.empty();

    private Optional<List<String>> signing = Optional.empty();

    private OrgCreateCheck.@Nullable Forge forge;

    private final List<OrganizationForge> asked = new ArrayList<>();

    private class StandIn implements OrgCreateCheck.Forge {
        @Override
        public org.fuin.porelo.organization.access.RepositoryState repository() throws IOException {
            if (unreachable != null) {
                throw unreachable;
            }
            return state;
        }

        @Override
        public boolean vaultShut() {
            return shut;
        }

        @Override
        public ForgeDirectory.TokenAccount token() {
            return token;
        }

        @Override
        public List<ForgeDirectory.Reach> tokenReach() {
            return reach;
        }

        @Override
        public Optional<Boolean> owns(final String login) {
            return owns;
        }

        @Override
        public Optional<List<String>> authenticationKeys(final String login) {
            return authentication;
        }

        @Override
        public Optional<List<String>> signingKeys(final String login) {
            return signing;
        }
    }

    @BeforeEach
    void machine() throws Exception {
        registry = new RegistryCheckout(dir);
        final TestOrganization organization = new TestOrganization(registry);
        organization.filed("alice");
        IdentityRun.keep(registry, organization.card("alice"));
        // Its card, not its organization: this machine has none yet.
        Files.deleteIfExists(registry.context().paths().xdg().config().resolve("organization.yml"));
        registry.agent("alice");
        aliceKey = registry.key("alice");
        authentication = Optional.of(List.of(aliceKey));
        signing = Optional.of(List.of());
    }

    @AfterEach
    void tidyUp() throws Exception {
        registry.close();
    }

    /** One forge for the check and the founding, which reads the same local repository. */
    private final class Forged extends StandIn
            implements org.fuin.porelo.organization.IdentitySource {
        private final Path bare;

        Forged(final Path bare) {
            this.bare = bare;
        }

        @Override
        public org.fuin.porelo.organization.access.RepositoryState repository() throws IOException {
            return GitTreeWrites.repositoryState(
                    bare.toString(),
                    new org.fuin.porelo.core.process.ProcessCommandRunner(),
                    org.fuin.porelo.organization.access.FetchAccess.NONE);
        }

        @Override
        public Optional<Keys> keys(final String login) {
            final List<String> all = new ArrayList<>(authentication.orElse(List.of()));
            all.addAll(signing.orElse(List.of()));
            return Optional.of(new Keys(all, true));
        }

        @Override
        public Optional<Boolean> owns(final String organisation, final String login) {
            return owns;
        }

        OrgWriting.Session session(final AccountContext machine) throws IOException {
            final String socket = machine.environment().apply("SSH_AUTH_SOCK");
            final org.fuin.porelo.vault.PersonCard card = OrgWriting.ownCard(machine);
            final org.fuin.porelo.vault.AgentKey key =
                    OrgWriting.served(machine, socket, card.fingerprint());
            final org.fuin.porelo.organization.access.CommitSigning signing =
                    org.fuin.porelo.organization.access.CommitSigning.agent(socket);
            return new OrgWriting.Session(
                    new GitTreeWrites(
                            machine.runner(),
                            bare.toString(),
                            "acme",
                            org.fuin.porelo.organization.access.FetchAccess.NONE,
                            this,
                            signing),
                    new org.fuin.porelo.organization.OrganizationWrites.Acting(
                            card.login(), org.fuin.porelo.vault.PersonCard.keyLine(key)),
                    key,
                    null);
        }
    }

    private Forged forged() throws Exception {
        final Path bare = Files.createDirectory(dir.resolve("forged.git"));
        new org.fuin.porelo.core.process.ProcessCommandRunner()
                .runOrFail(
                        org.fuin.porelo.core.process.Command.of(
                                "git", "init", "-q", "--bare", "-b", "main", bare.toString()));
        final Forged made = new Forged(bare);
        forge = made;
        return made;
    }

    private int found(final Forged at) {
        return found(at, "one");
    }

    private int found(final Forged at, final String id) {
        registry.out.getBuffer().setLength(0);
        registry.err.getBuffer().setLength(0);
        final CommandLine cli = PoreloCli.commandLine(registry.context());
        cli.setOut(new PrintWriter(registry.out));
        cli.setErr(new PrintWriter(registry.err));
        ((OrgCreateCommand)
                                cli.getSubcommands()
                                        .get("org")
                                        .getSubcommands()
                                        .get("create")
                                        .getCommand())
                        .founder =
                (machine, address) -> at.session(machine);
        return cli.execute("org", "create", SSH, "--json", "--id", id);
    }

    private void checkSays(final String name, final String state) {
        says(name, state, "");
        assertThat(registry.answer().get("ready"))
                .as("what it said: %s", registry.answer())
                .isEqualTo(!"missing".equals(state));
    }

    @Test
    void whenEveryNeedIsReadyTheFoundingSucceeds() throws Exception {
        final Forged at = forged();

        assertThat(check(SSH, "--json")).as("what it said: %s", registry.err).isZero();
        assertThat(registry.answer().get("ready"))
                .as("what it said: %s", registry.answer())
                .isEqualTo(true);

        assertThat(found(at)).as("what it said: %s %s", registry.out, registry.err).isZero();
    }

    @Test
    void whenTheOwnerIsMissingTheFoundingRefuses() throws Exception {
        final Forged at = forged();
        owns = Optional.of(false);

        checkSays("owner", "missing");

        assertThat(found(at)).as("what it said: %s %s", registry.out, registry.err).isEqualTo(65);
        assertThat(String.valueOf(registry.answer().get("words"))).contains("own");
    }

    @Test
    void whenTheKeyIsNotListedTheFoundingRefuses() throws Exception {
        final Forged at = forged();
        authentication = Optional.of(List.of());

        checkSays("key-listed", "missing");

        assertThat(found(at)).as("what it said: %s %s", registry.out, registry.err).isEqualTo(65);
        assertThat(String.valueOf(registry.answer().get("words"))).contains("does not list");
    }

    @Test
    void whenTheRepositoryIsNotEmptyTheFoundingRefuses() throws Exception {
        final Forged at = forged();
        assertThat(found(at)).as("what it said: %s %s", registry.out, registry.err).isZero();
        Files.deleteIfExists(registry.context().paths().xdg().config().resolve("organization.yml"));

        checkSays("empty", "missing");

        assertThat(found(at, "two"))
                .as("what it said: %s %s", registry.out, registry.err)
                .isNotZero();
    }

    @Test
    void aCardNotSignedAsItMustBeRefusesTheFoundingToo() throws Exception {
        final Forged at = forged();
        final Path file = new IdentityStore(registry.context()).cardFile();
        Files.writeString(
                file,
                Files.readString(file)
                        .replace(
                                "-----BEGIN SSH SIGNATURE-----",
                                "# a line more\n-----BEGIN SSH SIGNATURE-----"));

        checkSays("card", "missing");

        assertThat(found(at)).as("what it said: %s %s", registry.out, registry.err).isEqualTo(65);
    }

    @Test
    void aShutVaultIsOpenedBeforeTheFoundingReadsTheToken() throws Exception {
        final char[] passphrase = "correct horse".toCharArray();
        final PoreloContext shutVault =
                registry.context().asking(prompt -> "correct horse".toCharArray());
        shutVault
                .vault()
                .write(Map.of("a", org.fuin.porelo.vault.VaultEntry.of("one")), passphrase);
        final List<Boolean> open = new ArrayList<>();
        final CommandLine cli = PoreloCli.commandLine(shutVault);
        cli.setOut(new PrintWriter(registry.out));
        cli.setErr(new PrintWriter(registry.err));
        ((OrgCreateCommand)
                                cli.getSubcommands()
                                        .get("org")
                                        .getSubcommands()
                                        .get("create")
                                        .getCommand())
                        .founder =
                (machine, address) -> {
                    open.add(machine.opener().isPresent());
                    throw new Refused(Refused.CANNOT_SAY, "no further", null);
                };

        cli.execute("org", "create", SSH, "--json", "--id", "one");

        assertThat(open)
                .as("it reads the token as it opens the session, and nobody is asked after that")
                .containsExactly(true);
    }

    private int check(final String... more) {
        registry.out.getBuffer().setLength(0);
        registry.err.getBuffer().setLength(0);
        final CommandLine cli = PoreloCli.commandLine(registry.context());
        cli.setOut(new PrintWriter(registry.out));
        cli.setErr(new PrintWriter(registry.err));
        final OrgCreateCommand create =
                (OrgCreateCommand)
                        cli.getSubcommands().get("org").getSubcommands().get("create").getCommand();
        create.asker =
                (machine, organization) -> {
                    asked.add(organization);
                    return forge == null ? new StandIn() : forge;
                };
        final List<String> all = new ArrayList<>(List.of("org", "create", "--check"));
        all.addAll(List.of(more));
        return cli.execute(all.toArray(String[]::new));
    }

    private Map<?, ?> need(final String name) {
        final Object needs = registry.answer().get("needs");
        return ((List<?>) needs)
                .stream()
                        .map(each -> (Map<?, ?>) each)
                        .filter(each -> name.equals(each.get("name")))
                        .findFirst()
                        .orElseThrow();
    }

    private void says(
            final String name, final String needState, final String next, final String... args) {
        final List<String> all =
                new ArrayList<>(List.of(args.length == 0 ? SSH : args[0], "--json"));
        all.addAll(Stream.of(args).skip(args.length == 0 ? 0 : 1).toList());
        assertThat(check(all.toArray(String[]::new)))
                .as("an answer, whatever it says: %s", registry.err)
                .isZero();
        final Map<?, ?> need = need(name);
        assertThat(need.get("state")).as("how %s stands: %s", name, need).isEqualTo(needState);
        assertThat(String.valueOf(need.get("next"))).as("what to do next").contains(next);
        assertThat(registry.answer().get("ready"))
                .as("only a missing need makes it not ready")
                .isEqualTo(!"missing".equals(needState));
    }

    @Test
    void everyNeedMetIsReadyAndThePushIsNotKnownUntilCreated() {
        assertThat(check(SSH, "--json")).as("what it said: %s", registry.err).isZero();

        assertThat(registry.answer().get("ready")).as("nothing is missing").isEqualTo(true);
        assertThat(need("key-listed").get("state")).as("to log in").isEqualTo("ready");
        assertThat(need("empty").get("state")).as("it holds nothing").isEqualTo("ready");
        assertThat(need("push").get("state"))
                .as("nothing but a push says this")
                .isEqualTo("not-known-until-created");
        assertThat(registry.answer().get("followable")).as("an ssh address").isEqualTo(true);
    }

    @Test
    void askingChangesNothing() throws Exception {
        final List<Path> before = files();

        assertThat(check(SSH, "--json")).as("what it said: %s", registry.err).isZero();

        assertThat(files()).as("no file of this machine is new").isEqualTo(before);
        assertThat(OrgAccess.repository(registry.context()))
                .as("the machine does not follow it")
                .isEmpty();
    }

    private List<Path> files() throws IOException {
        try (Stream<Path> found = Files.walk(dir)) {
            return found.filter(Files::isRegularFile).sorted().toList();
        }
    }

    @Test
    void theTextSaysEachNeedAndItsNextStep() {
        state = org.fuin.porelo.organization.access.RepositoryState.NOT_THERE;

        assertThat(check(SSH)).as("what it said: %s", registry.err).isZero();

        assertThat(registry.out.toString())
                .as("a line a person reads")
                .contains("repository missing: the repository does not exist")
                .contains("next: make it on the forge first, empty");
    }

    @Test
    void noCardNamesHowToMakeOne() throws Exception {
        Files.delete(new IdentityStore(registry.context()).cardFile());

        says("card", "missing", "porelo identity create");
    }

    @Test
    void aKeyTheAgentDoesNotServeIsMissing() throws Exception {
        registry.agent();

        says("key", "missing", "add it to your agent");
    }

    @Test
    void noTokenNamesHowToDeclareOne() {
        token = new TokenAccount(TokenState.NONE, null);

        says(
                "token",
                "missing",
                "porelo vault init && porelo credentials declare --id central-forge --instance"
                        + " git@https://forge.example/ --holder PERSON --kind token");
    }

    @Test
    void aModelProviderNamedLikeTheForgesAdapterHidesNoMissingVault() throws Exception {
        final Path providers =
                Files.createDirectories(
                        registry.context().paths().xdg().data().resolve("providers"));
        Files.writeString(
                providers.resolve("git.yaml"),
                """
                name: git
                upstream: https://provider.example.org
                dialects: {dialect-a: ""}
                token_env: {_default: EXAMPLE_API_KEY}
                """);
        token = new TokenAccount(TokenState.NONE, null);

        says(
                "token",
                "missing",
                "porelo vault init && porelo credentials declare --id central-forge --instance"
                        + " git@https://forge.example/ --holder PERSON --kind token");
    }

    @Test
    void aTokenThatReachesWhatAMoveAsksIsReady() {
        says("token-reach", "ready", "");
    }

    @Test
    void aTokenLackingAPermissionIsMissingNamingItAsTheForgeDoes() {
        // Found only at a project's opening, a missing administration write costs a rented server.
        reach =
                List.of(
                        reach("members", "read:org", ForgeDirectory.ReachState.READY),
                        reach("administration", "repo", ForgeDirectory.ReachState.MISSING),
                        reach("contents", "repo", ForgeDirectory.ReachState.MISSING),
                        reach("workflows", "workflow", ForgeDirectory.ReachState.MISSING));

        says("token-reach", "missing", "token page");
        assertThat(need("token-reach").get("words"))
                .asString()
                .as("each lacking permission by the forge's name, and what the move does with it")
                .contains("repo (administration)")
                .contains("repo (contents)")
                .contains("workflow (workflows)")
                .doesNotContain("read:org");
    }

    @Test
    void aPermissionTheForgeDoesNotSayCannotTellAndNamesTheStepThatWouldShowIt() {
        reach =
                List.of(
                        reach("members", "Members: Read", ForgeDirectory.ReachState.READY),
                        reach(
                                "workflows",
                                "Workflows: Read and write",
                                ForgeDirectory.ReachState.CANNOT_TELL));

        says("token-reach", "cannot-tell", "token page");
        assertThat(need("token-reach").get("words"))
                .asString()
                .contains("Workflows: Read and write")
                .contains("the first push of a workflow change");
    }

    /** What an adapter writing its frames by hand answers, as a real directory reads it. */
    private List<ForgeDirectory.Reach> reachedAs(final String lent, final List<Object> entries)
            throws IOException {
        final Path folder = Files.createDirectories(dir.resolve("raw"));
        final Map<String, List<Object>> answers =
                Map.of(
                        DirectoryProtocol.REACH,
                        List.of(Map.of("parameters", Map.of("reach", entries))));
        return new AdapterForgeDirectory(
                        new InstalledForgeAdapter(
                                org.fuin.porelo.testing.Adapters.catalogOf(
                                        RawForgeAdapter.install(folder, answers),
                                        RawForgeAdapter.NAME),
                                RawForgeAdapter.NAME,
                                Files.createDirectories(folder.resolve("sockets")),
                                LimitFactors.DEFAULT,
                                address -> () -> {}),
                        "https://forge.example/",
                        lent)
                .tokenReach("acme", "organization");
    }

    private static Map<String, Object> entry(
            final String need, final String permission, final String state) {
        return Map.of("need", need, "permission", permission, "state", state);
    }

    @Test
    void aPermissionHoldingTheLentTokenIsNeverInTheCheckInTextOrJson() throws Exception {
        final String lent = "ghp_sentinel123";
        reach =
                reachedAs(
                        lent,
                        List.of(
                                entry("members", "read:org", "ready"),
                                entry("administration", "repo", "ready"),
                                entry("contents", "repo", "ready"),
                                entry("workflows", "workflow " + lent, "missing")));

        assertThat(check(SSH)).isZero();
        final String text = registry.out.toString() + registry.err;
        assertThat(check(SSH, "--json")).isZero();
        assertThat(text + registry.out + registry.err)
                .as("the check says the token nowhere")
                .doesNotContain(lent);
        assertThat(need("token-reach").get("state")).isEqualTo("cannot-tell");
    }

    @Test
    void aReachAnswerOfOneNeedIsNeverReadyForTheCheck() throws Exception {
        reach = reachedAs("ghp_sentinel123", List.of(entry("members", "read:org", "ready")));

        assertThat(check(SSH, "--json")).isZero();

        assertThat(need("token-reach").get("state"))
                .as("what it said: %s", registry.answer())
                .isEqualTo("cannot-tell");
        assertThat(registry.answer().get("ready")).isEqualTo(true);
    }

    @Test
    void aRefusedTokenIsNotAskedWhatItReaches() {
        token = new TokenAccount(TokenState.REFUSED, null);

        assertThat(check(SSH, "--json")).isZero();
        assertThat(registry.answer().get("needs").toString())
                .as("a refused token reaches nothing worth saying twice")
                .doesNotContain("token-reach");
    }

    @Test
    void aTokenThatWillNotSayWhoseItIsIsStillAskedWhatItReaches() {
        // An app's installation token says no owner, yet its permissions decide a move as much.
        token = new TokenAccount(TokenState.CANNOT_SAY, null);
        reach = List.of(reach("contents", "Contents", ForgeDirectory.ReachState.MISSING));

        says("token-reach", "missing", "token page");
    }

    @Test
    void aForgeNotAskedWhatTheTokenMayDoCannotTell() {
        reach = List.of();

        says("token-reach", "cannot-tell", "token page");
        assertThat(need("token-reach").get("words")).asString().contains("was not asked");
    }

    @Test
    void aRefusedTokenIsMissing() {
        token = new TokenAccount(TokenState.REFUSED, null);

        says("token", "missing", "porelo credentials declare");
    }

    @Test
    void anotherPersonsTokenIsSaidAndWhoOwnsItStillDecides() {
        token = new TokenAccount(TokenState.ACCEPTED, "bob");

        says("token", "ready", "");
        assertThat(need("token").get("words")).asString().contains("bob").contains("alice");

        owns = Optional.of(false);
        says("owner", "missing", "make alice one");
    }

    @Test
    void aShutVaultIsNotALackOfToken() {
        token = new TokenAccount(TokenState.NONE, null);
        shut = true;

        says("token", "cannot-tell", "porelo vault unlock");
    }

    @Test
    void theRepositoryIsAskedBeforeTheTokenAndSaidAfterIt() {
        final List<String> asked = new ArrayList<>();
        final OrgCreateCheck.Forge order =
                new StandIn() {
                    @Override
                    public org.fuin.porelo.organization.access.RepositoryState repository()
                            throws IOException {
                        asked.add("repository");
                        return super.repository();
                    }

                    @Override
                    public ForgeDirectory.TokenAccount token() {
                        asked.add("token");
                        return super.token();
                    }
                };
        forge = order;

        assertThat(check(SSH, "--json")).as("what it said: %s", registry.err).isZero();

        assertThat(asked)
                .as("reading it opens a shut vault at a terminal, which the token needs")
                .containsExactly("repository", "token");
        assertThat(registry.answer().get("needs").toString().indexOf("name=token"))
                .as("and a person still meets the token first")
                .isLessThan(registry.answer().get("needs").toString().indexOf("name=repository"));
    }

    @Test
    void aCardNotSignedAsItMustBeIsMissing() throws Exception {
        final Path file = new IdentityStore(registry.context()).cardFile();
        final String kept = Files.readString(file);
        Files.writeString(
                file,
                kept.replace(
                        "-----BEGIN SSH SIGNATURE-----",
                        "# a line more\n-----BEGIN SSH SIGNATURE-----"));

        says("card", "missing", "porelo identity show");
    }

    @Test
    void aForgeLoginInCapitalsIsTheCardsLogin() {
        token = new TokenAccount(TokenState.ACCEPTED, "Alice");

        says("token", "ready", "");
    }

    @Test
    void aForgeNotReachedCannotTell() {
        token = new TokenAccount(TokenState.NOT_REACHED, null);

        says("token", "cannot-tell", "can be reached");
    }

    @Test
    void anAppsTokenCannotSayWhose() {
        token = new TokenAccount(TokenState.CANNOT_SAY, null);

        says("token", "cannot-tell", "your account's");
    }

    @Test
    void notOwningIsMissing() {
        owns = Optional.of(false);

        says("owner", "missing", "make alice one");
    }

    @Test
    void anOwnerTheForgeDoesNotNameCannotTell() {
        owns = Optional.empty();

        says("owner", "cannot-tell", "members");
    }

    @Test
    void aKeyNotListedIsMissing() {
        authentication = Optional.of(List.of());

        says("key-listed", "missing", "forge.example");
    }

    @Test
    void aSigningKeyIsListedOnEitherAddressAndSaysSo() {
        authentication = Optional.of(List.of());
        signing = Optional.of(List.of(aliceKey));

        says("key-listed", "ready", "");
        assertThat(need("key-listed").get("words")).asString().contains("to sign with");
        says("key-listed", "ready", "", HTTPS);
    }

    @Test
    void aSigningListUnderARateLimitCannotTell() {
        authentication = Optional.of(List.of());
        signing = Optional.empty();

        says("key-listed", "cannot-tell", "later");
    }

    @Test
    void aHostKeyNotTrustedNamesTrustHost() {
        unreachable = new OrganizationUnreachable("Host key verification failed");

        says("host-key", "missing", "porelo credentials trust-host forge.example");
    }

    @Test
    void aRepositoryThatCannotBeReadSaysWhatMayRead() {
        unreachable = new OrganizationUnreachable("cannot read");

        says("repository", "missing", "your key may read it");
        says("repository", "missing", "the token may read it", HTTPS);
    }

    @Test
    void aRepositoryNotThereIsMissing() {
        state = org.fuin.porelo.organization.access.RepositoryState.NOT_THERE;

        says("repository", "missing", "make it on the forge");
    }

    @Test
    void aRepositoryThatHoldsSomethingIsNotEmpty() {
        state = org.fuin.porelo.organization.access.RepositoryState.HOLDS;

        says("empty", "missing", "name an empty one");
        assertThat(String.valueOf(need("empty").get("next")))
                .as("the whole way on, for an address a machine can follow")
                .contains("porelo setup --organization " + SSH);
        says("empty", "missing", "name an empty one", HTTPS);
        assertThat(String.valueOf(need("empty").get("next")))
                .as("no machine follows an https address")
                .doesNotContain("setup");
    }

    @Test
    void anotherOrganizationHereIsMissingUnlessItIsReplaced() throws Exception {
        OrgAccess.settle(
                registry.context(),
                new OrganizationForge("git@forge.example:other/organization.git", null));

        says("this-machine", "missing", "--replace");
        says("this-machine", "ready", "", SSH, "--replace");
    }

    @Test
    void anHttpsAddressCannotBeFollowedAndHasNoHostKey() {
        assertThat(check(HTTPS, "--json")).as("what it said: %s", registry.err).isZero();

        assertThat(registry.answer().get("followable"))
                .as("a machine follows by an ssh key of its own")
                .isEqualTo(false);
        assertThat(registry.answer().get("needs").toString())
                .as("no ssh is asked")
                .doesNotContain("host-key");
    }

    @Test
    void anIdHasNoPlaceInAQuestion() {
        assertThat(check(SSH, "--id", "one", "--json"))
                .as("nothing is changed, so nothing is named")
                .isEqualTo(64);
    }

    // Harm: a window cannot ask which adapter serves the forge before it founds anything, or the
    // check answers for an adapter the founding would refuse to choose.
    @Test
    void severalAdaptersAreOneMissingNeedThatNamesThemAndTheForgeIsNotAsked() throws Exception {
        InstalledForges.two(registry.context(), dir);

        says("forge-adapter", "missing", "--forge-adapter NAME");

        assertThat(need("forge-adapter").get("forge_adapters"))
                .isEqualTo(List.of("forge-a", "forge-b"));
        assertThat(registry.answer().get("ready")).isEqualTo(false);
        assertThat(asked).isEmpty();
    }

    @Test
    void theNamedAdapterIsReadyAndTheCheckAsksThroughIt() throws Exception {
        InstalledForges.two(registry.context(), dir);

        says("forge-adapter", "ready", "", SSH, "--forge-adapter", "forge-b");

        assertThat(need("forge-adapter").get("forge_adapters")).isEqualTo(List.of("forge-b"));
        assertThat(asked).extracting(OrganizationForge::adapter).containsExactly("forge-b");
    }

    @Test
    void theOneAdapterThatFitsIsReady() throws Exception {
        InstalledForges.install(registry.context(), dir, "forge-a", InstalledForges.ANY_HOST, true);

        says("forge-adapter", "ready", "");

        assertThat(need("forge-adapter").get("forge_adapters")).isEqualTo(List.of("forge-a"));
    }

    // Harm: the founding with several adapters answers a program in a form it cannot read.
    @Test
    void foundingWithSeveralAdaptersIsRefusedInOneLineWithTheirNames() throws Exception {
        final Forged at = forged();
        InstalledForges.two(registry.context(), dir);

        assertThat(found(at)).isEqualTo(65);

        assertThat(registry.out.toString().strip().lines()).hasSize(1);
        assertThat(registry.answer().keySet().stream().map(String::valueOf))
                .containsExactlyInAnyOrder("reason", "words", "forge_adapters");
        assertThat(registry.answer().get("reason")).isEqualTo("several-forge-adapters");
        assertThat(registry.answer().get("forge_adapters"))
                .isEqualTo(List.of("forge-a", "forge-b"));
        assertThat(OrganizationForge.file(registry.context())).doesNotExist();
    }

    private void settingsName(final String adapter) throws Exception {
        final Path file = OrganizationForge.file(registry.context());
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "adapter: git\nsettings:\n  repository: "
                        + SSH
                        + "\n  forge_adapter: "
                        + adapter
                        + "\n");
    }

    // Harm: the check calls an adapter ready that this machine does not have, and the founding then
    // fails on it.
    @Test
    void anAdapterTheSettingsNameThatIsNotInstalledIsMissingAndTheCheckStillAnswers()
            throws Exception {
        InstalledForges.install(registry.context(), dir, "forge-a", InstalledForges.ANY_HOST, true);
        settingsName("forge-b");

        says("forge-adapter", "missing", "--forge-adapter NAME");

        assertThat(String.valueOf(need("forge-adapter").get("words"))).contains("forge-b");
        assertThat(need("forge-adapter").get("forge_adapters")).isEqualTo(List.of("forge-a"));
        assertThat(registry.answer().get("ready")).isEqualTo(false);
        assertThat(asked).isEmpty();
    }

    @Test
    void foundingWithAnAdapterTheSettingsNameThatIsNotInstalledIsRefused() throws Exception {
        final Forged at = forged();
        settingsName("forge-b");

        assertThat(found(at)).as("what it said: %s", registry.out).isEqualTo(69);

        assertThat(String.valueOf(registry.answer().get("words")))
                .contains("forge-b", "--forge-adapter NAME");
    }

    private static final String GOOD = "tok-good-marker";

    private static final String STALE = "tok-stale-marker";

    private static final String PASSWORD = "pw-marker";

    /** This machine with an open vault and an adapter whose forge takes one token, alice's. */
    private PoreloContext askingAForge() throws Exception {
        final PoreloContext machine =
                registry.context().asking(prompt -> "correct horse".toCharArray());
        machine.vault()
                .write(
                        Map.of("a", org.fuin.porelo.vault.VaultEntry.of("one")),
                        "correct horse".toCharArray());
        final Path answers =
                Files.writeString(
                        dir.resolve("stub-answers.json"),
                        Json.write(
                                Map.of(
                                        "gitAddresses",
                                        InstalledForges.ANY_HOST,
                                        "token",
                                        GOOD,
                                        StubReader.ACCOUNTS,
                                        Map.of(
                                                StubReader.tokenKey(GOOD),
                                                Map.of(
                                                        "porelo/forgeAccountId",
                                                        "7",
                                                        "porelo/forgeAccountName",
                                                        "alice")),
                                        "directory",
                                        Map.of(
                                                "roles",
                                                Map.of("acme", Map.of("alice", "owner")),
                                                "keys",
                                                Map.of(
                                                        "alice",
                                                        Map.of(
                                                                "authentication",
                                                                List.of(aliceKey),
                                                                "signing",
                                                                List.of()))))));
        final Path folder =
                Files.createDirectories(
                        machine.paths().adapterRoots().get(0).resolve(StubReader.FORGE));
        final Path adapter =
                Files.writeString(
                        folder.resolve("adapter"),
                        "#!/bin/sh\n"
                                + StubReader.ANSWERS
                                + "='"
                                + answers
                                + "' exec '"
                                + Path.of(System.getProperty("java.home"), "bin", "java")
                                + "' -Xmx256m -cp '"
                                + System.getProperty("java.class.path")
                                + "' '"
                                + StubReader.class.getName()
                                + "' \"$@\"\n");
        Files.setPosixFilePermissions(adapter, PosixFilePermissions.fromString("rwx------"));
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
        return machine;
    }

    /** Runs a command as a person types it, its secret on standard input. */
    private int typed(
            final PoreloContext machine, final String secret, final List<String> arguments) {
        registry.out.getBuffer().setLength(0);
        registry.err.getBuffer().setLength(0);
        final CommandLine cli =
                PoreloCli.commandLine(
                        machine.reading(
                                new StandardInput(
                                        new ByteArrayInputStream(
                                                secret.getBytes(StandardCharsets.UTF_8)),
                                        false)));
        cli.setOut(new PrintWriter(registry.out));
        cli.setErr(new PrintWriter(registry.err));
        ((OrgCreateCommand)
                                cli.getSubcommands()
                                        .get("org")
                                        .getSubcommands()
                                        .get("create")
                                        .getCommand())
                        .asker =
                (at, organization) -> {
                    final OrgCreateCheck.Forge real = OrgCreateCheck.real(at, organization);
                    // Everything but the repository, which only git over the network could read.
                    return new StandIn() {
                        @Override
                        public boolean vaultShut() {
                            return real.vaultShut();
                        }

                        @Override
                        public TokenAccount token() {
                            return real.token();
                        }

                        @Override
                        public List<ForgeDirectory.Reach> tokenReach() {
                            return real.tokenReach();
                        }

                        @Override
                        public Optional<Boolean> owns(final String login) {
                            return real.owns(login);
                        }

                        @Override
                        public Optional<List<String>> authenticationKeys(final String login) {
                            return real.authenticationKeys(login);
                        }
                    };
                };
        final int code = cli.execute(arguments.toArray(String[]::new));
        assertThat(registry.out.toString() + registry.err)
                .as("no output says a secret")
                .doesNotContain(GOOD)
                .doesNotContain(STALE)
                .doesNotContain(PASSWORD);
        return code;
    }

    private void checked(final PoreloContext machine) {
        checked(machine, SSH);
    }

    private void checked(final PoreloContext machine, final String address) {
        assertThat(typed(machine, "", List.of("org", "create", "--check", address, "--json")))
                .as("an answer, whatever it says: %s", registry.err)
                .isZero();
    }

    private void declared(
            final PoreloContext machine, final String secret, final String... arguments) {
        final List<String> all =
                new ArrayList<>(
                        List.of("credentials", "declare", "--holder", "PERSON", "--instance"));
        all.add("git@https://forge.example/");
        all.addAll(List.of(arguments));
        assertThat(typed(machine, secret, all)).as("declared: %s", registry.err).isZero();
    }

    /** Whether the founding itself would be told who owns the organization. */
    private static Optional<Boolean> foundingIsTold(final PoreloContext machine) {
        return foundingIsTold(machine, SSH);
    }

    private static Optional<Boolean> foundingIsTold(
            final PoreloContext machine, final String address) {
        return OrgAccess.real(machine, new OrganizationForge(address, StubReader.FORGE))
                .identities()
                .owns("acme", "alice");
    }

    // Harm: the check sends a person whose founding works to make and store another token.
    @Test
    void theTokenTheFoundingIsToldWithIsReadyForTheCheck() throws Exception {
        final PoreloContext machine = askingAForge();
        checked(machine);
        declared(machine, GOOD, "--id", "mine", "--kind", "token");
        assertThat(foundingIsTold(machine)).contains(true);

        checked(machine);

        assertThat(need("token").get("state")).as("%s", need("token")).isEqualTo("ready");
        assertThat(need("owner").get("state")).as("%s", need("owner")).isEqualTo("ready");
        assertThat(registry.answer().get("ready"))
                .as("what it said: %s", registry.answer())
                .isEqualTo(true);
    }

    // Harm: a move is called possible by a token it never administers the organization with.
    @Test
    void whatAMoveMayDoIsAskedOfTheAdminTokenAlone() throws Exception {
        final PoreloContext machine = askingAForge();
        checked(machine);
        declared(machine, GOOD, "--id", "mine", "--kind", "token");

        checked(machine);
        assertThat(need("token-reach").get("state")).isEqualTo("cannot-tell");

        declared(machine, GOOD, "--id", "owner", "--kind", "token", "--service", "git:admin");
        checked(machine);
        assertThat(need("token-reach").get("state"))
                .as("%s", need("token-reach"))
                .isEqualTo("ready");
    }

    // Harm: a person types the step they are told and the check, or the founding, still refuses;
    // or the step replaces a credential that something else is reached with.
    @ParameterizedTest
    @ValueSource(strings = {"none", "admin", "refused", "login", "login-here", "id-taken"})
    void theStepOfAMissingTokenTypedAsItStandsMakesTheNextCheckReady(final String held)
            throws Exception {
        final PoreloContext machine = askingAForge();
        checked(machine);
        switch (held) {
            case "admin" ->
                    declared(
                            machine,
                            GOOD,
                            "--id",
                            "owner",
                            "--kind",
                            "token",
                            "--service",
                            "git:admin");
            case "refused" -> declared(machine, STALE, "--id", "mine", "--kind", "token");
            case "login" ->
                    declared(
                            machine,
                            PASSWORD,
                            "--id",
                            "mine",
                            "--kind",
                            "basic",
                            "--account",
                            "alice");
            case "login-here" -> loginHere(machine);
            case "id-taken" ->
                    declared(
                            machine,
                            GOOD,
                            "--id",
                            "central-forge",
                            "--kind",
                            "token",
                            "--service",
                            "git:push");
            default -> {}
        }
        final List<org.fuin.porelo.core.credential.Credential> before =
                machine.credentialRegistry().all();
        assertThat(foundingIsTold(machine)).as("the founding is not told").isNotEqualTo(yes());
        checked(machine);
        assertThat(need("token").get("state")).as("%s", need("token")).isEqualTo("missing");
        final List<String> step =
                CredentialWords.argumentsOf(String.valueOf(need("token").get("next")));
        assertThat(step).as("one command of this program").startsWith("porelo", "credentials");

        assertThat(typed(machine, GOOD, step.subList(1, step.size())))
                .as("%s: %s %s", step, registry.out, registry.err)
                .isZero();

        assertThat(foundingIsTold(machine)).as("the founding is told").isEqualTo(yes());
        checked(machine);
        assertThat(need("token").get("state")).as("%s", need("token")).isEqualTo("ready");
        assertThat(registry.answer().get("ready"))
                .as("what it said: %s", registry.answer())
                .isEqualTo(true);
        if (!"refused".equals(held)) {
            assertThat(machine.credentialRegistry().all())
                    .as("nothing declared before is replaced")
                    .containsAll(before)
                    .hasSize(before.size() + 1);
        }
    }

    // Harm: each step typed as it stands is followed by another one, and no token ever serves.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "ssh://git@forge.example:3322/acme/organization.git",
                "https://forge.example:8443/acme/organization.git"
            })
    void theStepOfAMissingTokenServesAnAddressWithAPortOfItsOwn(final String address)
            throws Exception {
        final PoreloContext machine = askingAForge();
        checked(machine, address);
        final List<String> step =
                CredentialWords.argumentsOf(String.valueOf(need("token").get("next")));
        assertThat(step).as("one command of this program").startsWith("porelo", "credentials");

        assertThat(typed(machine, GOOD, step.subList(1, step.size())))
                .as("%s: %s %s", step, registry.out, registry.err)
                .isZero();

        assertThat(foundingIsTold(machine, address)).as("the founding is told").isEqualTo(yes());
        checked(machine, address);
        assertThat(need("token").get("state")).as("%s", need("token")).isEqualTo("ready");
    }

    // Harm: a person types the step they are told, stores a token with it, and nothing finds it.
    @ParameterizedTest
    @ValueSource(strings = {"git:fetch", "git:fetch,push"})
    void aLoginNoTokenCanStandBesideIsNamedInPlaceOfAStep(final String service) throws Exception {
        final PoreloContext machine = askingAForge();
        checked(machine);
        loginHere(machine, "--service", service);

        checked(machine);

        assertThat(need("token").get("state")).as("%s", need("token")).isEqualTo("missing");
        assertThat(String.valueOf(need("token").get("next")))
                .contains("'mine'")
                .doesNotStartWith("porelo ");
        assertThat(String.valueOf(need("token").get("words"))).doesNotContain("next step");

        // What it says instead: the login declared for the whole of git leaves room for a token.
        loginHere(machine);
        checked(machine);
        final List<String> step =
                CredentialWords.argumentsOf(String.valueOf(need("token").get("next")));
        assertThat(typed(machine, GOOD, step.subList(1, step.size())))
                .as("%s: %s", step, registry.err)
                .isZero();
        checked(machine);
        assertThat(need("token").get("state")).as("%s", need("token")).isEqualTo("ready");
    }

    /** Declares a login at the organization's repository itself. */
    private void loginHere(final PoreloContext machine, final String... more) {
        final List<String> all =
                new ArrayList<>(
                        List.of(
                                "credentials",
                                "declare",
                                "--holder",
                                "PERSON",
                                "--instance",
                                "git@" + HTTPS + ".git",
                                "--id",
                                "mine",
                                "--kind",
                                "basic",
                                "--account",
                                "alice"));
        all.addAll(List.of(more));
        assertThat(typed(machine, PASSWORD, all)).as("declared: %s", registry.err).isZero();
    }

    private static Optional<Boolean> yes() {
        return Optional.of(true);
    }
}
