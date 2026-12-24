package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.agent.api.Credential;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.LoginCredentials;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.vault.AgentLogin;
import org.fuin.porelo.app.vault.VaultLoginCommand;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/**
 * Tests for keeping an agent's sign-in read from a directory: kept as a sign-in made here is, for a
 * test against a stand-in token endpoint, without a person.
 */
class AgentLoginFromDirectoryTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static Credential signIn() {
        return new Credential(
                "oauth",
                "at-1",
                Map.of(
                        Credential.REFRESH_TOKEN,
                        "rt-1",
                        Credential.EXPIRES_AT,
                        "1790000000000",
                        Credential.TOKEN_URL,
                        "https://auth.example.com/oauth/token",
                        Credential.CLIENT_ID,
                        "the-agents-client"));
    }

    private static PoreloContext machine(final Path dir) {
        final PoreloContext machine =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        arguments -> 0);
        machine.vault().write(new java.util.LinkedHashMap<>(), PASSPHRASE);
        return machine;
    }

    private static AgentLogin.Result keep(
            final PoreloContext machine, final Optional<Credential> found, final String tokenUrl) {
        return AgentLogin.keepFrom(
                machine,
                VaultFile.Opener.passphrase(PASSPHRASE),
                "provider-a",
                found,
                tokenUrl,
                Set.of(),
                Path.of("/run/kit/credentials"),
                new org.fuin.porelo.forge.http.Http(
                        java.net.http.HttpClient.newHttpClient(),
                        org.fuin.porelo.forge.http.HttpObserver.NONE));
    }

    @Test
    void aSignInReadFromADirectoryIsKeptRenewableAsAfterASignInMadeHere(@TempDir Path dir) {
        final PoreloContext machine = machine(dir);
        final VaultFile vault = machine.vault();

        final AgentLogin.Result result = keep(machine, Optional.of(signIn()), null);

        final Map<String, VaultEntry> entries = vault.read(PASSPHRASE);
        assertThat(result.outcome()).as("it was kept").isEqualTo(AgentLogin.Outcome.STORED);
        assertThat(LoginCredentials.renewable(entries.get("provider-a")))
                .as("renewable on the host, unlike an import of the host agent's own files")
                .isTrue();
        assertThat(entries.get(TaskSecrets.GRANT_PREFIX + "provider-a").value())
                .as("the refresh token is hidden beside the entry")
                .isEqualTo("rt-1");
        assertThat(entries.get("provider-a").settings())
                .as("the agent's own endpoint, when no stand-in is named")
                .containsEntry("token_url", "https://auth.example.com/oauth/token");
    }

    @Test
    void aStandInsTokenEndpointReplacesTheAgents(@TempDir Path dir) {
        final PoreloContext machine = machine(dir);
        final VaultFile vault = machine.vault();

        keep(machine, Optional.of(signIn()), "http://127.0.0.1:8017/oauth/token");

        assertThat(vault.read(PASSPHRASE).get("provider-a").settings())
                .as("the renewal goes to the stand-in, never to the endpoint the file named")
                .containsEntry("token_url", "http://127.0.0.1:8017/oauth/token");
    }

    @Test
    void aSignInWhoseClientIsStillToBePickedIsAskedForFirstAndNothingIsKeptWithoutIt(
            @TempDir Path dir) {

        // A sign-in naming candidates instead of its client is kept only once the service has
        // answered one pair; a service that cannot be reached leaves nothing in the vault.
        final PoreloContext machine = machine(dir);
        final VaultFile vault = machine.vault();
        final Credential candidates =
                new Credential(
                        "oauth",
                        "at-1",
                        java.util.Map.of(
                                Credential.REFRESH_TOKEN,
                                "rt-1",
                                Credential.CLIENT_ID_CANDIDATES,
                                "1-a.apps.googleusercontent.com",
                                Credential.CLIENT_SECRET_CANDIDATES,
                                "secret-one"));

        final AgentLogin.Result result =
                keep(machine, Optional.of(candidates), "http://127.0.0.1:9/token");

        assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.FAILED);
        assertThat(result.detail()).contains("could not be matched").contains("nothing was kept");
        assertThat(vault.read(PASSPHRASE)).isEmpty();
    }

    @Test
    void aDirectoryWithNoSignInKeepsNothing(@TempDir Path dir) {
        final PoreloContext machine = machine(dir);
        final VaultFile vault = machine.vault();

        final AgentLogin.Result result = keep(machine, Optional.empty(), null);

        assertThat(result.outcome())
                .as("nothing found is said, not taken for a sign-in")
                .isEqualTo(AgentLogin.Outcome.NOTHING_TO_COLLECT);
        assertThat(result.detail()).as("it names the directory").contains("/run/kit/credentials");
        assertThat(vault.read(PASSPHRASE)).as("nothing was kept").isEmpty();
    }

    @Test
    void aStandInIsPlainHttpOnALiteralLoopbackAddress() {
        for (final String good : new String[] {"http://127.0.0.1:8080/token", "http://[::1]:9/t"}) {
            assertThat(AgentLogin.standInTokenUrl(good)).as("'%s'", good).isNull();
        }
        for (final String bad :
                new String[] {
                    "https://127.0.0.1/token",
                    "http://localhost/token",
                    "http://example.com/token",
                    "http://10.0.0.1/token",
                    "http://user@127.0.0.1/token",
                    "ftp://127.0.0.1/token",
                    "http://127.0.0.2/token",
                    "http://[0:0:0:0:0:0:0:1]/token",
                    "not a url"
                }) {
            assertThat(AgentLogin.standInTokenUrl(bad))
                    .as("'%s' would send the refresh token off this machine or to a name", bad)
                    .isNotNull();
        }
    }

    private static VaultLoginCommand loginCommand(final Path dir) {
        final VaultLoginCommand command = new VaultLoginCommand();
        command.setContext(
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        arguments -> 0));
        return command;
    }

    @Test
    void aTokenEndpointWithoutADirectoryOrOffThisMachineIsRefusedBeforeAnythingIsKept(
            @TempDir Path dir) {
        final StringWriter err = new StringWriter();

        final int alone =
                new CommandLine(loginCommand(dir))
                        .setErr(new PrintWriter(err))
                        .execute("an-agent", "--token-url", "http://127.0.0.1:9/token");
        final int offMachine =
                new CommandLine(loginCommand(dir))
                        .setErr(new PrintWriter(err))
                        .execute(
                                "an-agent",
                                "--credentials-from",
                                dir.toString(),
                                "--token-url",
                                "https://example.com/token");

        assertThat(alone).as("a stand-in without a directory to read").isEqualTo(64);
        assertThat(offMachine).as("a stand-in off this machine").isEqualTo(64);
        assertThat(err.toString())
                .as("each refusal says nothing was kept or what is missing")
                .contains("give --credentials-from")
                .contains("nothing was kept");
    }

    @Test
    void aSignInWithoutARefreshTokenIsKeptAndSaidNotRenewable(@TempDir Path dir) {
        final PoreloContext machine = machine(dir);
        final VaultFile vault = machine.vault();

        final AgentLogin.Result result =
                keep(machine, Optional.of(new Credential("oauth", "at-1", Map.of())), null);

        assertThat(result.outcome()).as("it is kept").isEqualTo(AgentLogin.Outcome.STORED);
        assertThat(result.detail())
                .as("never said renewable when nothing renews it")
                .contains("not renewable");
    }

    @Test
    void aStandInOffThisMachineIsRefusedByTheKeepingItselfNotOnlyByTheCommand(@TempDir Path dir) {
        final PoreloContext machine = machine(dir);
        final VaultFile vault = machine.vault();

        final AgentLogin.Result result =
                keep(machine, Optional.of(signIn()), "https://example.com/token");

        assertThat(result.outcome())
                .as("a caller that skips the command's check is refused too")
                .isEqualTo(AgentLogin.Outcome.FAILED);
        assertThat(vault.read(PASSPHRASE)).as("nothing was kept").isEmpty();
    }

    @Test
    void aDryRunOrForceBesideADirectoryIsRefusedRatherThanWrittenAnyway(@TempDir Path dir) {
        final StringWriter err = new StringWriter();

        final int code =
                new CommandLine(loginCommand(dir))
                        .setErr(new PrintWriter(err))
                        .execute("an-agent", "--credentials-from", dir.toString(), "--dry-run");

        assertThat(code).as("a dry run that would write is refused").isEqualTo(64);
        assertThat(err.toString()).as("it says why").contains("--dry-run");
    }

    /** A stand-in token endpoint on a loopback port that answers every request as given. */
    private static com.sun.net.httpserver.HttpServer standIn(
            final int status, final String body, final java.util.List<String> asked)
            throws java.io.IOException {
        final com.sun.net.httpserver.HttpServer server =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress(
                                java.net.InetAddress.getLoopbackAddress(), 0),
                        0);
        server.createContext(
                "/token",
                exchange -> {
                    asked.add(
                            new String(
                                    exchange.getRequestBody().readAllBytes(),
                                    java.nio.charset.StandardCharsets.UTF_8));
                    final byte[] answer = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status, answer.length);
                    exchange.getResponseBody().write(answer);
                    exchange.close();
                });
        server.start();
        return server;
    }

    private static Credential ended(final boolean withRefresh) {
        final Map<String, String> attributes = new java.util.LinkedHashMap<>();
        if (withRefresh) {
            attributes.put(Credential.REFRESH_TOKEN, "rt-1");
        }
        attributes.put(Credential.EXPIRES_AT, Long.toString(System.currentTimeMillis() - 60_000));
        attributes.put(Credential.CLIENT_ID, "the-agents-client");
        return new Credential("oauth", "at-ended", attributes);
    }

    private static AgentLogin.Result keepProvider(
            final PoreloContext machine, final Credential found, final String tokenUrl) {
        return AgentLogin.keepFrom(
                machine,
                VaultFile.Opener.passphrase(GrantedProvider.PASSPHRASE),
                GrantedProvider.NAME,
                Optional.of(found),
                tokenUrl,
                Set.of(),
                Path.of("/run/kit/credentials"),
                new org.fuin.porelo.forge.http.Http(
                        java.net.http.HttpClient.newHttpClient(),
                        org.fuin.porelo.forge.http.HttpObserver.NONE));
    }

    @Test
    void aProvidersSignInWhoseTokenEndedIsRenewedOnceBeforeItIsKept(@TempDir Path dir)
            throws Exception {
        final java.util.List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
        final com.sun.net.httpserver.HttpServer server =
                standIn(
                        200,
                        "{\"access_token\":\"at-2\",\"refresh_token\":\"rt-2\",\"expires_in\":3600}",
                        asked);
        try {
            final String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/token";
            final PoreloContext machine = GrantedProvider.open(dir, "http://127.0.0.1:9", false);

            final AgentLogin.Result result = keepProvider(machine, ended(true), url);

            assertThat(result.outcome()).as(result.detail()).isEqualTo(AgentLogin.Outcome.STORED);
            assertThat(asked).as("renewed once").hasSize(1);
            final org.fuin.porelo.core.credential.Credential record =
                    GrantedProvider.records(machine).get(0);
            final ProviderViews.Lent lent =
                    new ProviderCredentials(machine).lend(record).orElseThrow();
            assertThat(lent.token()).isEqualTo("at-2");
            assertThat(lent.refreshToken()).as("the rotated one is kept").isEqualTo("rt-2");
            assertThat(Instant.parse(record.expires())).isAfter(Instant.now());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aRefusedRenewalOfAnEndedProviderSignInKeepsNothingAndSaysSo(@TempDir Path dir)
            throws Exception {
        final java.util.List<String> asked = new java.util.concurrent.CopyOnWriteArrayList<>();
        final com.sun.net.httpserver.HttpServer server =
                standIn(400, "{\"error\":\"invalid_grant\"}", asked);
        try {
            final String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/token";
            final PoreloContext machine = GrantedProvider.open(dir, "http://127.0.0.1:9", false);

            final AgentLogin.Result result = keepProvider(machine, ended(true), url);

            assertThat(result.outcome()).isEqualTo(AgentLogin.Outcome.FAILED);
            assertThat(result.detail()).contains("nothing was kept");
            assertThat(GrantedProvider.records(machine)).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anEndedProviderSignInWithNoRefreshTokenIsStillRefusedAsExpired(@TempDir Path dir) {
        final PoreloContext machine = GrantedProvider.open(dir, "http://127.0.0.1:9", false);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> keepProvider(machine, ended(false), "http://127.0.0.1:9/token"))
                .hasMessageContaining("has expired");
        assertThat(GrantedProvider.records(machine)).isEmpty();
    }
}
