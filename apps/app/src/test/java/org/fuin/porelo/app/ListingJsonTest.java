package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.CredentialSecrets;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.wire.Json;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** Tests for the JSON form of the two listings: the same entries, never a value or a length. */
class ListingJsonTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final String SECRET = "secret-marker-0123456789";

    private final StringWriter out = new StringWriter();

    private final StringWriter err = new StringWriter();

    @AfterEach
    void forgetThePassphrase() {
        PoreloContext.forgetAsked();
    }

    private int execute(final PoreloContext context, final String... args) {
        final CommandLine cmd = PoreloCli.commandLine(context);
        cmd.setOut(new PrintWriter(out));
        cmd.setErr(new PrintWriter(err));
        return cmd.execute(args);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> parsed(final String json) {
        return (List<Map<String, Object>>) Json.parseExact(json);
    }

    private static Map<String, Object> named(
            final List<Map<String, Object>> entries, final String name) {
        return entries.stream()
                .filter(each -> name.equals(each.get("name")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(name + " is not listed"));
    }

    private static Credential record(
            final String id,
            final String address,
            final Credential.Holder holder,
            final String kind,
            final Credential.Source source,
            final String location,
            final String expires,
            final boolean confirmed) {
        return new Credential(
                id,
                Credential.Instance.at("git", address),
                null,
                holder,
                null,
                kind,
                Map.of(),
                Map.of(),
                source,
                location,
                expires,
                confirmed);
    }

    private static List<Credential> records() {
        return List.of(
                new Credential(
                        "forge-token",
                        Credential.Instance.at("forge", "https://github.com/porelo-ai/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        new Credential.Account(null, "michael-schnell"),
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        true),
                record(
                        "forge-fuinorg-ssh",
                        "ssh://forge.example/fuinorg/",
                        new Credential.Holder("PERSON", null),
                        "ssh-key",
                        Credential.Source.FILE,
                        "~/.ssh/forge.example/michael-schnell/id_rsa",
                        null,
                        false),
                new Credential(
                        "vault-missing",
                        Credential.Instance.at("git", "https://missing.example.org/"),
                        new Credential.Scope("git", List.of("push")),
                        new Credential.Holder("TASK", "t-1"),
                        null,
                        "header",
                        Map.of("header", "X-Api-Key"),
                        Map.of("account-id", "carried-secret-marker"),
                        Credential.Source.VAULT,
                        null,
                        "2020-01-01T00:00:00Z",
                        false),
                record(
                        "agent-named",
                        "ssh://agent.example.org/",
                        new Credential.Holder("HOST", null),
                        "ssh-key",
                        Credential.Source.AGENT,
                        "SHA256:fingerprint",
                        null,
                        false),
                record(
                        "agent-bare",
                        "ssh://bare.example.org/",
                        new Credential.Holder("PROJECT", "porelo"),
                        "ssh-key",
                        Credential.Source.AGENT,
                        null,
                        "2099-01-01T00:00:00Z",
                        false),
                record(
                        "env-token",
                        "https://env.example.org/",
                        new Credential.Holder("ORGANIZATION", null),
                        "token",
                        Credential.Source.ENVIRONMENT,
                        "PORELO_LISTING_TOKEN",
                        null,
                        false));
    }

    private static PoreloContext machine(final Path dir, final boolean asking) throws IOException {
        final XdgPaths xdg = XdgPaths.of(name -> null, dir);
        PoreloContext context =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(xdg, dir.resolve("bin")),
                        arguments -> 0,
                        name -> null);
        if (asking) {
            context = context.asking(prompt -> PASSPHRASE.clone());
        }
        final List<Credential> records = records();
        final Path registry = context.paths().vault().credentialRegistry();
        Files.createDirectories(registry.getParent());
        Files.writeString(
                registry,
                Json.write(Map.of("credentials", records.stream().map(Credential::asMap).toList()))
                        + "\n");
        final Map<String, VaultEntry> held = new LinkedHashMap<>();
        held.put("legacy", new VaultEntry(SECRET, null, Map.of()));
        held.put("team/key", new VaultEntry(SECRET, "token", Map.of()));
        held.put(
                "provider-a",
                new VaultEntry(SECRET, "oauth", Map.of("expires_at", "2026-11-20T00:00:00Z")));
        final Credential vaultHeld = records.get(0);
        held.put(vaultHeld.vaultName(), CredentialSecrets.bind(vaultHeld, SECRET));
        context.vault().write(held, PASSPHRASE);
        if (asking) {
            context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
        }
        return context;
    }

    @Test
    void credentialsListGivesEveryRecordFieldForField(@TempDir final Path dir) throws Exception {
        final PoreloContext context = machine(dir, true);

        assertThat(execute(context, "credentials", "list", "--json")).as(err.toString()).isZero();

        final List<Map<String, Object>> entries = parsed(out.toString());
        assertThat(entries.stream().map(each -> each.get("name")))
                .containsExactly(
                        "forge-token",
                        "forge-fuinorg-ssh",
                        "vault-missing",
                        "agent-named",
                        "agent-bare",
                        "env-token");
        assertThat(named(entries, "forge-token"))
                .isEqualTo(
                        Map.of(
                                "name",
                                "forge-token",
                                "type",
                                "token",
                                "for",
                                Map.of(
                                        "adapter",
                                        "forge",
                                        "address",
                                        "https://github.com/porelo-ai/"),
                                "holder",
                                "Person",
                                "account",
                                "michael-schnell",
                                "confirmed",
                                true,
                                "source",
                                Map.of("place", "vault")));
        assertThat(named(entries, "forge-fuinorg-ssh"))
                .containsEntry(
                        "source",
                        Map.of(
                                "place",
                                "file",
                                "path",
                                "~/.ssh/forge.example/michael-schnell/id_rsa"))
                .containsEntry("confirmed", false)
                .doesNotContainKeys(
                        "account", "expires", "expired", "parameters", "carried", "only");
        assertThat(named(entries, "vault-missing"))
                .containsEntry("source", Map.of("place", "vault", "missing", true))
                .containsEntry("only", "git: push")
                .containsEntry("holder", "Task t-1")
                .containsEntry("type", "header")
                .containsEntry("parameters", Map.of("header", "X-Api-Key"))
                .containsEntry("carried", List.of("account-id"))
                .containsEntry("expires", "2020-01-01")
                .containsEntry("expired", true);
        assertThat(named(entries, "agent-named"))
                .containsEntry(
                        "source", Map.of("place", "ssh-agent", "fingerprint", "SHA256:fingerprint"))
                .containsEntry("holder", "Host");
        assertThat(named(entries, "agent-bare"))
                .containsEntry("source", Map.of("place", "ssh-agent"))
                .containsEntry("expires", "2099-01-01")
                .containsEntry("expired", false)
                .containsEntry("holder", "Project porelo");
        assertThat(named(entries, "env-token"))
                .containsEntry(
                        "source",
                        Map.of("place", "environment", "variable", "PORELO_LISTING_TOKEN"))
                .containsEntry("holder", "Organization");
        assertThat(out.toString())
                .doesNotContain(SECRET)
                .doesNotContain("carried-secret-marker")
                .doesNotContain("length")
                .doesNotContain("characters");
    }

    @Test
    void vaultListGivesThePlainEntriesAndTheProvidersRecords(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = GrantedProvider.open(dir, "http://127.0.0.1:9", false);
        final Map<String, VaultEntry> plain = new LinkedHashMap<>();
        plain.put("legacy", new VaultEntry(SECRET, null, Map.of()));
        plain.put("team/key", new VaultEntry(SECRET, "token", Map.of()));
        plain.put(
                "provider-a",
                new VaultEntry(SECRET, "oauth", Map.of("expires_at", "2026-11-20T00:00:00Z")));
        context.vault().write(plain, GrantedProvider.PASSPHRASE);
        new ProviderCredentials(context)
                .store(
                        GrantedProvider.provider(context),
                        new ProviderCredentials.Signed(
                                ProviderCredentials.OAUTH,
                                SECRET,
                                "refresh-marker",
                                null,
                                Map.of(
                                        ProviderCredentials.TOKEN_URL,
                                        "https://provider.example.org/token",
                                        ProviderCredentials.CLIENT_ID,
                                        "client-one"),
                                Map.of("account-id", "acct-marker"),
                                null,
                                Instant.parse("2031-01-01T00:00:00Z")));

        assertThat(execute(context, "vault", "list", "--json")).as(err.toString()).isZero();

        final String vaultJson = out.toString();
        final List<Map<String, Object>> entries = parsed(vaultJson);
        assertThat(named(entries, "legacy"))
                .isEqualTo(
                        Map.of(
                                "name",
                                "legacy",
                                "type",
                                "unknown",
                                "source",
                                Map.of("place", "vault")));
        assertThat(named(entries, "team/key"))
                .isEqualTo(
                        Map.of(
                                "name",
                                "team/key",
                                "type",
                                "token",
                                "source",
                                Map.of("place", "vault")));
        assertThat(named(entries, "provider-a"))
                .isEqualTo(
                        Map.of(
                                "name",
                                "provider-a",
                                "type",
                                "oauth",
                                "source",
                                Map.of("place", "vault"),
                                "expires",
                                "2026-11-20",
                                "expired",
                                true));
        assertThat(named(entries, "example-oauth"))
                .isEqualTo(
                        Map.of(
                                "name",
                                "example-oauth",
                                "type",
                                "oauth",
                                "source",
                                Map.of("place", "vault"),
                                "expires",
                                "2031-01-01",
                                "expired",
                                false,
                                "parameters",
                                Map.of(
                                        "tokenUrl",
                                        "https://provider.example.org/token",
                                        "clientId",
                                        "client-one")));
        final Object fromVault = named(entries, "example-oauth").get("parameters");
        out.getBuffer().setLength(0);
        assertThat(execute(context, "credentials", "list", "--json")).as(err.toString()).isZero();
        assertThat(named(parsed(out.toString()), "example-oauth"))
                .as("the same record from both commands")
                .containsEntry("parameters", fromVault);
        assertThat(vaultJson)
                .contains("\"name\":\"team/key\"")
                .doesNotContain("\\/")
                .doesNotContain(SECRET)
                .doesNotContain("refresh-marker")
                .doesNotContain("acct-marker")
                .doesNotContain("length")
                .doesNotContain("characters");
    }

    @Test
    void aShutVaultFailsTheVaultListAndStillListsTheRecords(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = machine(dir, false);

        assertThat(execute(context, "vault", "list", "--json")).isEqualTo(70);
        assertThat(out.toString()).isEmpty();
        assertThat(err.toString()).contains("porelo vault unlock");
        err.getBuffer().setLength(0);

        assertThat(execute(context, "credentials", "list", "--json")).isZero();
        final List<Map<String, Object>> entries = parsed(out.toString());
        assertThat(entries).hasSize(6);
        assertThat(named(entries, "vault-missing"))
                .containsEntry("source", Map.of("place", "vault"));
        assertThat(err.toString()).contains("porelo vault unlock");
    }

    @Test
    void aPlainEntryAndAProvidersRecordOfOneNameAreListedOnceAsTheTextListsThem(
            @TempDir final Path dir) throws Exception {
        final PoreloContext context = GrantedProvider.open(dir, "http://127.0.0.1:9", false);
        context.vault()
                .write(
                        Map.of("example-oauth", new VaultEntry(SECRET, "token", Map.of())),
                        GrantedProvider.PASSPHRASE);
        new ProviderCredentials(context)
                .store(
                        GrantedProvider.provider(context),
                        new ProviderCredentials.Signed(
                                ProviderCredentials.OAUTH,
                                SECRET,
                                "refresh-marker",
                                null,
                                Map.of(
                                        ProviderCredentials.TOKEN_URL,
                                        "https://provider.example.org/token",
                                        ProviderCredentials.CLIENT_ID,
                                        "client-one"),
                                Map.of(),
                                null,
                                Instant.parse("2031-01-01T00:00:00Z")));

        assertThat(execute(context, "vault", "list", "--json")).as(err.toString()).isZero();

        final List<Map<String, Object>> entries = parsed(out.toString());
        assertThat(entries.stream().filter(each -> "example-oauth".equals(each.get("name"))))
                .hasSize(1)
                .allSatisfy(each -> assertThat(each).containsEntry("type", "oauth"));
    }

    @Test
    void anEndThatIsNoInstantIsWrittenAsItWasAndJudgedNotAtAll(@TempDir final Path dir)
            throws Exception {
        final PoreloContext context = machine(dir, true);
        context.vault()
                .write(
                        Map.of(
                                "odd-end",
                                new VaultEntry(SECRET, "token", Map.of("expires_at", "soon"))),
                        PASSPHRASE);

        assertThat(execute(context, "vault", "list", "--json")).as(err.toString()).isZero();

        assertThat(named(parsed(out.toString()), "odd-end"))
                .containsEntry("expires", "soon")
                .doesNotContainKey("expired");
    }

    @Test
    void noVaultAndAnEmptyVaultGiveAnEmptyArray(@TempDir final Path dir) throws Exception {
        final PoreloContext none =
                new PoreloContext(
                        new FakeCommandRunner(),
                        new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                        arguments -> 0,
                        name -> null);
        assertThat(execute(none, "vault", "list", "--json")).as(err.toString()).isZero();
        assertThat(out.toString().strip()).isEqualTo("[]");

        out.getBuffer().setLength(0);
        final PoreloContext empty =
                GrantedProvider.open(dir.resolve("empty"), "http://127.0.0.1:9", false);
        assertThat(execute(empty, "vault", "list", "--json")).as(err.toString()).isZero();
        assertThat(out.toString().strip()).isEqualTo("[]");
    }
}
