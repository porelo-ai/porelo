package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.base.AccountConfig;
import org.fuin.porelo.app.base.CredentialSecrets;
import org.fuin.porelo.app.base.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialIds;
import org.fuin.porelo.app.model.CredentialSeams;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A sign-in at a forge instance stores a confirmed credential of the person, and stores nothing
 * when it ends any other way. The instance's authorization server is a loopback stand-in; the
 * tokens are made-up values. The real account probe, the adapter's own {@code account} function, is
 * not run here: the acceptance suite covers it against the stub adapter.
 */
class CredentialSignInTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final String ACCESS = "test-access-value";

    private static final String REFRESH = "test-refresh-value";

    @TempDir Path dir;

    private HttpServer server;

    private String endpoint;

    /** What the token endpoint answers a device code with. */
    private final AtomicReference<String> tokenAnswer = new AtomicReference<>();

    /** The forms the authorization server was sent, as text. */
    private final List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Where the adapter answers the token address, or {@code null} for the instance's own. */
    private @Nullable String tokenAddress;

    private final AtomicInteger contacts = new AtomicInteger();

    @BeforeEach
    void authorizationServer() throws IOException {
        tokenAnswer.set(
                "{\"access_token\":\""
                        + ACCESS
                        + "\",\"refresh_token\":\""
                        + REFRESH
                        + "\",\"expires_in\":3600}");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/device",
                exchange ->
                        reply(
                                exchange,
                                200,
                                "{\"device_code\":\"device-for-this-test\",\"user_code\":\"WXYZ-1234\","
                                        + "\"verification_uri\":\"https://forge.example/login/device\","
                                        + "\"expires_in\":60,\"interval\":1}"));
        server.createContext(
                "/token",
                exchange ->
                        reply(
                                exchange,
                                tokenAnswer.get().contains("error") ? 400 : 200,
                                tokenAnswer.get()));
        server.start();
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        PoreloContext.forgetAsked();
    }

    private void reply(final HttpExchange exchange, final int status, final String json)
            throws IOException {
        contacts.incrementAndGet();
        asked.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        final byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var body = exchange.getResponseBody()) {
            body.write(bytes);
        } finally {
            exchange.close();
        }
    }

    private String instance() {
        return "stub-forge@http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    /** The account's settings name a client for the instance, as an administrator's app. */
    private PoreloContext context(final boolean withClient) {
        final PoreloContext context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
        context.vault().write(Map.of(), PASSPHRASE);
        return withClient
                ? context.withAccount(
                        AccountConfig.read(
                                new java.io.StringReader(
                                        "sign_in:\n  clients:\n    \""
                                                + "http://127.0.0.1:"
                                                + server.getAddress().getPort()
                                                + "/\": registered-client\n"),
                                "test"))
                : context;
    }

    private static AdapterDescription described(final String... functions) {
        return AdapterDescription.of(
                "stub-forge",
                List.of(),
                AdapterDescription.Service.of(ForgeContracts.REVIEW, List.of("token"), functions));
    }

    /** An adapter that ships no client of its own: it answers the one it was given. */
    private CredentialSignIn.Forge adapter(final AdapterDescription description) {
        return new CredentialSignIn.Forge() {
            @Override
            public List<ForgeAdapters.Described> described() {
                return List.of(new ForgeAdapters.Described("stub-forge", false, description, null));
            }

            @Override
            public SignInGrant grant(
                    final String adapter, final String address, final @Nullable String clientId) {
                return new SignInGrant(
                        SignInGrant.Kind.DEVICE,
                        endpoint + "/device",
                        tokenAddress == null ? endpoint + "/token" : tokenAddress,
                        clientId,
                        "repo");
            }
        };
    }

    private CredentialSignIn signIn(final PoreloContext context, final @Nullable String login) {
        return signIn(context, login, described("read", "account", "sign-in"));
    }

    /** A sign-in whose declarations read the adapters as {@code stored} describes them. */
    private CredentialSignIn signIn(
            final PoreloContext context,
            final @Nullable String login,
            final AdapterDescription stored) {
        final CredentialSignIn signIn =
                new CredentialSignIn(
                        context,
                        adapter(described("read", "account", "sign-in")),
                        (credential, value) ->
                                login == null ? null : new Credential.Account("78", login),
                        VaultAuthorizing.http(context));
        signIn.reading =
                declarations ->
                        CredentialSeams.describedBy(
                                declarations,
                                List.of(
                                        new ForgeAdapters.Described(
                                                "stub-forge", false, stored, null)));
        return signIn;
    }

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    private Credential run(final CredentialSignIn signIn, final String id, final String account)
            throws Exception {
        return signIn.run(instance(), id, account, new PrintWriter(out), new PrintWriter(err));
    }

    private Path registry(final PoreloContext context) {
        return context.paths().vault().credentialRegistry();
    }

    @Test
    void aSignInStoresAConfirmedCredentialOfThePersonNamedByItsLoginAndHost() throws Exception {
        final PoreloContext context = context(true);

        final Credential stored = run(signIn(context, "robin"), null, null);

        assertThat(stored.id()).as("named <login>-<host>").isEqualTo("robin-127-0-0-1");
        assertThat(stored.holder()).as("the person's").isEqualTo(NeedCredentials.PERSON);
        assertThat(stored.confirmed()).as("confirmed by the sign-in itself").isTrue();
        assertThat(stored.account())
                .as("whose it is, as the instance said")
                .isEqualTo(new Credential.Account("78", "robin"));
        assertThat(stored.parameters())
                .as("where and as which client it is renewed")
                .containsEntry(Credential.CLIENT_ID, "registered-client")
                .containsEntry(Credential.TOKEN_URL, endpoint + "/token");
        assertThat(context.credentialRegistry().all()).as("recorded once").containsExactly(stored);
        assertThat(asked.get(0))
                .as("the grant was started as the client the settings name")
                .contains("client_id=registered-client");
        final VaultEntry held = context.vault().read(PASSPHRASE).get(stored.vaultName());
        assertThat(CredentialSecrets.parts(held))
                .as("the refresh token is a part of the secret")
                .containsEntry(CredentialSecrets.TOKEN, ACCESS)
                .containsEntry(CredentialSecrets.REFRESH_TOKEN, REFRESH);
        assertThat(
                        new NeedCredentials(context)
                                .secretOf(
                                        stored,
                                        org.fuin.porelo.vault.VaultFile.Opener.passphrase(
                                                PASSPHRASE.clone()))
                                .value())
                .as("a use is lent the token alone")
                .isEqualTo(ACCESS);
        assertThat(out.toString())
                .as("the person is shown the code and where to type it")
                .contains("WXYZ-1234")
                .contains("https://forge.example/login/device");
        assertThat(out.toString() + err + Files.readString(registry(context)))
                .as("no token in any line, and none in the readable record")
                .doesNotContain(ACCESS, REFRESH, "device-for-this-test");
    }

    @Test
    void aSignInIsNotStoredWhenTheAdapterChangedWhileItWasGranted() {
        final PoreloContext context = context(true);
        final CredentialSignIn signIn =
                signIn(context, "robin", described("read", "account", "sign-in", "write"));

        assertThatThrownBy(() -> run(signIn, null, null))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> {
                            assertThat(stop.code())
                                    .as("refused")
                                    .isEqualTo(CredentialSignIn.REFUSED);
                            assertThat(stop.getMessage())
                                    .as("because the adapter the grant came from changed")
                                    .contains("nothing was stored")
                                    .contains("'stub-forge' changed");
                        });
        assertThat(context.credentialRegistry().all())
                .as("no record of a sign-in another adapter would check")
                .isEmpty();
    }

    @Test
    void aSignInWithAnIdKeepsItAndAnotherWithTheSameIdReplacesIt() throws Exception {
        final PoreloContext context = context(true);

        run(signIn(context, "robin"), "my-forge", null);
        final Credential again = run(signIn(context, "robin"), "my-forge", null);

        assertThat(again.id()).as("the id the person gave").isEqualTo("my-forge");
        assertThat(context.credentialRegistry().all()).as("replaced, not added").hasSize(1);
    }

    @Test
    void aTokenWithoutARefreshTokenIsKeptAsItIsAndNamesItsEnd() throws Exception {
        tokenAnswer.set("{\"access_token\":\"" + ACCESS + "\",\"expires_in\":3600}");
        final PoreloContext context = context(true);

        final Credential stored = run(signIn(context, "robin"), null, null);

        assertThat(stored.parameters()).as("nothing to renew it with").isEmpty();
        assertThat(stored.expires()).as("the end the instance named").isNotNull();
        assertThat(context.vault().read(PASSPHRASE).get(stored.vaultName()).value())
                .as("the token alone")
                .isEqualTo(ACCESS);
    }

    @Test
    void anAdapterWithoutSignInIsRefusedByNameAndThePasteIsNamed() {
        final PoreloContext context = context(true);
        final CredentialSignIn signIn =
                new CredentialSignIn(
                        context,
                        adapter(described("read", "account")),
                        null,
                        VaultAuthorizing.http(context));

        assertThatThrownBy(() -> run(signIn, null, null))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> {
                            assertThat(stop.code())
                                    .as("refused")
                                    .isEqualTo(CredentialSignIn.REFUSED);
                            assertThat(stop.getMessage())
                                    .as("by name, with the way that is left")
                                    .contains("'stub-forge'")
                                    .contains("serves no sign-in")
                                    .contains("porelo credentials declare");
                        });
        assertThat(contacts).as("nobody was asked for a grant").hasValue(0);
    }

    @Test
    void aSignInAtAnInstanceWithoutAClientIdIsRefusedNamingTheSetting() {
        final PoreloContext context = context(false);

        assertThatThrownBy(() -> run(signIn(context, "robin"), null, null))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> {
                            assertThat(stop.code()).isEqualTo(CredentialSignIn.REFUSED);
                            assertThat(stop.getMessage())
                                    .as("the setting that holds it")
                                    .contains("sign_in.clients")
                                    .contains(
                                            "http://127.0.0.1:"
                                                    + server.getAddress().getPort()
                                                    + "/");
                        });
        assertThat(contacts).as("no grant was started").hasValue(0);
    }

    @Test
    void aDeniedGrantStoresNothing() {
        tokenAnswer.set("{\"error\":\"access_denied\"}");
        final PoreloContext context = context(true);

        assertThatThrownBy(() -> run(signIn(context, "robin"), null, null))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> {
                            assertThat(stop.code()).isEqualTo(CredentialSignIn.NOT_GRANTED);
                            assertThat(stop.getMessage())
                                    .contains("refused")
                                    .contains("nothing was stored");
                        });
        assertNothingStored(context);
    }

    @Test
    void anAccountThatDiffersFromTheOneNamedStoresNothing() {
        final PoreloContext context = context(true);

        assertThatThrownBy(() -> run(signIn(context, "someone-else"), null, "robin"))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> {
                            assertThat(stop.code()).isEqualTo(CredentialSignIn.REFUSED);
                            assertThat(stop.getMessage())
                                    .as("both logins, and what was not done")
                                    .contains("someone-else")
                                    .contains("robin")
                                    .contains("nothing was stored")
                                    .doesNotContain(ACCESS, REFRESH);
                        });
        assertNothingStored(context);
    }

    @Test
    void aTokenTheInstanceCannotSayWhoseItIsStoresNothing() {
        final PoreloContext context = context(true);

        assertThatThrownBy(() -> run(signIn(context, null), null, null))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> {
                            assertThat(stop.code()).isEqualTo(CredentialSignIn.REFUSED);
                            assertThat(stop.getMessage()).contains("did not say whose");
                        });
        assertNothingStored(context);
    }

    @Test
    void anotherCredentialAnsweringTheSameNeedIsRefusedBeforeAnyoneIsAskedToSignIn()
            throws Exception {
        final PoreloContext context = context(true);
        final Credential first = run(signIn(context, "robin"), "first", null);
        contacts.set(0);

        assertThatThrownBy(() -> run(signIn(context, "robin"), "second", "robin"))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> {
                            assertThat(stop.code()).isEqualTo(CredentialSignIn.REFUSED);
                            assertThat(stop.getMessage())
                                    .as("names the one that answers it")
                                    .contains("'" + first.id() + "'");
                        });
        assertThat(contacts).as("the person was not made to sign in for nothing").hasValue(0);
        assertThat(context.credentialRegistry().all())
                .as("the first stays alone")
                .containsExactly(first);
    }

    @Test
    void aSignInThatTurnsOutToBeAnAccountAnotherCredentialAnswersStoresNothing() throws Exception {
        final PoreloContext context = context(true);
        final Credential first = run(signIn(context, "robin"), "first", null);

        assertThatThrownBy(() -> run(signIn(context, "robin"), "second", null))
                .as("the account is known only once the instance has said it")
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> {
                            assertThat(stop.code()).isEqualTo(CredentialSignIn.REFUSED);
                            assertThat(stop.getMessage())
                                    .contains("nothing was stored")
                                    .contains("first")
                                    .doesNotContain(ACCESS, REFRESH);
                        });
        assertThat(context.credentialRegistry().all())
                .as("the first stays alone")
                .containsExactly(first);
        assertThat(context.vault().read(PASSPHRASE).keySet())
                .as("and no second secret")
                .containsOnly(first.vaultName());
    }

    @Test
    void gitSignsNobodyIn() {
        final PoreloContext context = context(true);

        assertThatThrownBy(
                        () ->
                                signIn(context, "robin")
                                        .run(
                                                "git@https://forge.example/",
                                                null,
                                                null,
                                                new PrintWriter(out),
                                                new PrintWriter(err)))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> assertThat(stop.getMessage()).contains("git signs nobody in"));
    }

    @Test
    void anIdThatRepeatsIsNumbered() {
        assertThat(
                        CredentialIds.fresh(
                                "robin", "forge.example", java.util.Set.of("robin-forge-example")))
                .as("numbered where it would repeat")
                .isEqualTo("robin-forge-example-2");
        assertThat(CredentialIds.fresh("Robin", "git.example.org", java.util.Set.of()))
                .as("lower case, one dash between")
                .isEqualTo("robin-git-example-org");
    }

    @Test
    void aGrantWhoseAddressesLieElsewhereThanTheInstanceIsRefusedBeforeAnythingStarts() {
        tokenAddress = "https://elsewhere.example/token";
        final PoreloContext context = context(true);

        assertThatThrownBy(() -> run(signIn(context, "robin"), null, null))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> {
                            assertThat(stop.code()).isEqualTo(CredentialSignIn.REFUSED);
                            assertThat(stop.getMessage())
                                    .contains("https://elsewhere.example/token")
                                    .contains("not at that instance");
                        });
        assertThat(contacts.get()).as("nobody was contacted").isZero();
        assertNothingStored(context);
    }

    @Test
    void anIdThatNamesACredentialOfAnotherInstanceIsRefused() throws Exception {
        final PoreloContext context = context(true);
        run(signIn(context, "robin"), "mine", null);
        final Credential other =
                new Credential(
                        "mine",
                        Credential.Instance.at("stub-forge", "https://other.example/"),
                        null,
                        NeedCredentials.PERSON,
                        new Credential.Account("1", "robin"),
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        true);
        CredentialSeams.recordOnly(new CredentialDeclarations(context), other);

        assertThatThrownBy(() -> run(signIn(context, "robin"), "mine", null))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> {
                            assertThat(stop.code()).isEqualTo(CredentialSignIn.REFUSED);
                            assertThat(stop.getMessage()).contains("another instance's");
                        });
        assertThat(context.credentialRegistry().all())
                .as("the credential is as it was")
                .containsExactly(other);
    }

    @Test
    void aSignInAsAnotherAccountDoesNotReplaceTheCredentialTheIdNames() throws Exception {
        final PoreloContext context = context(true);
        final Credential first = run(signIn(context, "robin"), "mine", null);
        final byte[] before = Files.readAllBytes(registry(context));
        final VaultEntry held = context.vault().read(PASSPHRASE).get(first.vaultName());

        assertThatThrownBy(() -> run(signIn(context, "someone-else"), "mine", null))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop -> {
                            assertThat(stop.code()).isEqualTo(CredentialSignIn.REFUSED);
                            assertThat(stop.getMessage())
                                    .contains("someone-else")
                                    .contains("robin");
                        });
        assertThat(Files.readAllBytes(registry(context))).as("the record").isEqualTo(before);
        assertThat(context.vault().read(PASSPHRASE).get(first.vaultName()))
                .as("the secret")
                .isEqualTo(held);
    }

    @Test
    void aTokenGrantedAndThenRefusedSaysItStaysValidAtTheInstance() {
        final PoreloContext context = context(true);

        assertThatThrownBy(() -> run(signIn(context, "someone-else"), null, "robin"))
                .isInstanceOfSatisfying(
                        CredentialSignIn.Stop.class,
                        stop ->
                                assertThat(stop.getMessage())
                                        .contains("stays valid")
                                        .contains("revoke")
                                        .doesNotContain(ACCESS, REFRESH));
        assertNothingStored(context);
    }

    private void assertNothingStored(final PoreloContext context) {
        assertThat(Files.exists(registry(context))).as("no record").isFalse();
        assertThat(context.vault().read(PASSPHRASE).keySet())
                .as("no secret in the vault")
                .noneMatch(name -> name.startsWith("credential/"));
    }
}
