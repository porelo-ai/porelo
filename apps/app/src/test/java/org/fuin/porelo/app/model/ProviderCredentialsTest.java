package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.fuin.porelo.agent.api.ProviderDefinition;
import org.fuin.porelo.app.account.CredentialRecords;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialKindUnsaid;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A model provider's credential is a record found by what a call needs: a key and a subscription of
 * one provider side by side, each answered by its kind, a renewal that keeps the record given out,
 * and no answer from an agent's name.
 */
class ProviderCredentialsTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final Map<String, String> CLIENT =
            Map.of(
                    ProviderCredentials.TOKEN_URL, "https://provider.example.org/token",
                    ProviderCredentials.CLIENT_ID, "client-one");

    @TempDir Path dir;

    private PoreloContext context;

    private ProviderDefinition provider;

    private ProviderCredentials credentials;

    @BeforeEach
    void open() throws IOException {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
        final Path providers = Files.createDirectories(xdg.data().resolve("providers"));
        Files.writeString(
                providers.resolve("example.yaml"),
                """
                name: example
                upstream: https://provider.example.org
                dialects: {dialect-a: ""}
                token_env: {_default: EXAMPLE_API_KEY}
                """);
        context.vault().write(Map.of(), PASSPHRASE);
        context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
        provider = context.providers().get("example");
        credentials = new ProviderCredentials(context);
    }

    private static ProviderCredentials.Signed key(final String value) {
        return new ProviderCredentials.Signed(
                ProviderCredentials.API_KEY, value, null, null, Map.of(), Map.of(), null, null);
    }

    private static ProviderCredentials.Signed signIn(final String token, final String refresh) {
        return new ProviderCredentials.Signed(
                ProviderCredentials.OAUTH,
                token,
                refresh,
                "client-secret-one",
                CLIENT,
                Map.of("account-id", "acct-1"),
                null,
                Instant.parse("2030-01-01T00:00:00Z"));
    }

    private static final Instant LATER = Instant.parse("2040-01-01T00:00:00Z");

    private boolean renew(
            final Credential record, final String token, final String refresh, final Instant ends)
            throws Exception {
        return credentials
                .renew(
                        record,
                        LATER,
                        context.opener().orElseThrow(),
                        held -> new ProviderCredentials.Renewal(token, refresh, ends))
                .renewedNow();
    }

    private String lent(final Credential record) {
        return credentials.lend(record).orElseThrow().token();
    }

    @Test
    void aKeyAndASubscriptionOfOneProviderAreKeptSideBySideAndEachAnsweredByItsKind()
            throws IOException {
        credentials.store(provider, key("key-marker"));
        credentials.store(provider, signIn("subscription-marker", "refresh-marker"));

        final Credential asked = credentials.answer(provider, "api-key", List.of());
        final Credential subscription = credentials.answer(provider, "oauth", List.of());

        assertThat(asked.kind())
                .as("the key answers the need that names a key")
                .isEqualTo("api-key");
        assertThat(lent(asked)).as("the key's secret is sent").isEqualTo("key-marker");
        assertThat(subscription.kind())
                .as("the subscription answers the need that names it")
                .isEqualTo("oauth");
        assertThat(lent(subscription)).isEqualTo("subscription-marker");
        assertThat(asked.id()).as("two records, not one entry").isNotEqualTo(subscription.id());
        assertThat(asked.instance().adapter()).isEqualTo("example");
        assertThat(asked.instance().address()).isEqualTo("https://provider.example.org/");
    }

    @Test
    void noKindWithTwoCandidatesIsRefusedNamingBothAndTheAgentsPreferenceSettlesIt()
            throws IOException {
        credentials.store(provider, key("key-marker"));
        credentials.store(provider, signIn("subscription-marker", "refresh-marker"));

        assertThatThrownBy(() -> credentials.answer(provider, null, List.of()))
                .as("two kinds without a preference are refused")
                .isInstanceOf(CredentialKindUnsaid.class)
                .hasMessageContaining("example-api-key")
                .hasMessageContaining("example-oauth")
                .hasMessageContaining("name the kind");
        assertThat(credentials.answer(provider, null, List.of("oauth", "api-key")).kind())
                .as("an agent that prefers a subscription before a key gets the subscription")
                .isEqualTo("oauth");
        assertThat(credentials.answer(provider, null, List.of("api-key")).kind())
                .as("an agent that prefers a key gets the key")
                .isEqualTo("api-key");
        assertThatThrownBy(() -> credentials.answer(provider, null, List.of("access-token")))
                .as("a preference no record meets settles nothing")
                .isInstanceOf(CredentialKindUnsaid.class);
    }

    @Test
    void oneRecordAnswersAStartThatNamesNoKind() throws IOException {
        credentials.store(provider, key("key-marker"));

        assertThat(lent(credentials.answer(provider, null, List.of())))
                .as("one candidate needs no preference")
                .isEqualTo("key-marker");
        assertThatThrownBy(() -> credentials.answer(provider, "oauth", List.of()))
                .as("a kind the vault holds none of is not answered by another")
                .isInstanceOf(NoCredential.class);
    }

    @Test
    void theAgentsNameAndAPlainEntryAnswerNothingForAProvider() throws IOException {
        context.vault()
                .update(
                        context.opener().orElseThrow(),
                        entries -> {
                            entries.put("example", VaultEntry.of("plain-marker"));
                            entries.put("some-agent", VaultEntry.of("plain-marker"));
                            return entries;
                        });

        assertThatThrownBy(() -> credentials.answer(provider, null, List.of()))
                .as("entries under the provider's or the agent's name are no records")
                .isInstanceOf(NoCredential.class);
    }

    @Test
    void aRenewalKeepsTheRecordGivenOutAndRewritesTheSecretAndTheEndTogether() throws Exception {
        credentials.store(provider, signIn("old-marker", "refresh-old"));
        final Credential before = credentials.answer(provider, "oauth", List.of());
        final Instant next = Instant.parse("2031-02-03T04:05:06Z");

        final boolean written = renew(before, "new-marker", "refresh-new", next);

        final Credential after = credentials.answer(provider, "oauth", List.of());
        assertThat(written).isTrue();
        assertThat(after.id()).as("the record given out is the same").isEqualTo(before.id());
        assertThat(after.checksum())
                .as("the checksum leaves the end out, so the binding holds")
                .isEqualTo(before.checksum());
        assertThat(after.expires()).isEqualTo(next.toString());
        final ProviderViews.Lent lent = credentials.lend(after).orElseThrow();
        assertThat(lent.token())
                .as("the next call goes out with the new token")
                .isEqualTo("new-marker");
        assertThat(lent.refreshToken()).isEqualTo("refresh-new");
        assertThat(lent.clientSecret())
                .as("the client secret is kept by a renewal")
                .isEqualTo("client-secret-one");
        assertThat(lent.carried()).as("a call's fields stay").containsEntry("account-id", "acct-1");
    }

    @Test
    void aRenewalWithoutANewRefreshTokenKeepsTheHeldOne() throws Exception {
        credentials.store(provider, signIn("old-marker", "refresh-old"));
        final Credential before = credentials.answer(provider, "oauth", List.of());

        renew(before, "new-marker", null, Instant.parse("2031-02-03T04:05:06Z"));

        assertThat(credentials.lend(before).orElseThrow().refreshToken())
                .as("a provider that does not rotate leaves the refresh token as it is")
                .isEqualTo("refresh-old");
    }

    @Test
    void aRenewalOfARecordThatIsNoLongerTheOneRenewedWritesNothing() throws Exception {
        credentials.store(provider, signIn("old-marker", "refresh-old"));
        final Credential before = credentials.answer(provider, "oauth", List.of());
        // A newer sign-in replaced it, with another client, while the renewal was out.
        credentials.store(
                provider,
                new ProviderCredentials.Signed(
                        ProviderCredentials.OAUTH,
                        "newer-marker",
                        "refresh-newer",
                        null,
                        Map.of(
                                ProviderCredentials.TOKEN_URL,
                                "https://provider.example.org/other",
                                ProviderCredentials.CLIENT_ID,
                                "client-two"),
                        Map.of(),
                        null,
                        null));

        assertThatThrownBy(
                        () ->
                                renew(
                                        before,
                                        "stale-marker",
                                        "stale-refresh",
                                        Instant.parse("2031-02-03T04:05:06Z")))
                .as("a renewal of the replaced record is refused")
                .isInstanceOf(CredentialRefusal.class);
        assertThat(lent(credentials.answer(provider, "oauth", List.of())))
                .as("the newer sign-in is not overwritten by a renewal of the old one")
                .isEqualTo("newer-marker");
    }

    @Test
    void aTokenAnotherBrokerRenewedIsTakenAndNotBoughtAgain() throws Exception {
        credentials.store(provider, signIn("old-marker", "refresh-old"));
        final Credential before = credentials.answer(provider, "oauth", List.of());

        final ProviderCredentials.Renewed taken =
                credentials.renew(
                        before,
                        Instant.parse("2029-01-01T00:00:00Z"),
                        context.opener().orElseThrow(),
                        held -> {
                            throw new IllegalStateException("bought again");
                        });

        assertThat(taken.renewedNow())
                .as("the end is still ahead, so nothing was bought")
                .isFalse();
        assertThat(taken.lent().token()).isEqualTo("old-marker");
    }

    @Test
    void aRefusedRenewalWritesNothing() throws Exception {
        credentials.store(provider, signIn("old-marker", "refresh-old"));
        final Credential before = credentials.answer(provider, "oauth", List.of());

        assertThatThrownBy(
                        () ->
                                credentials.renew(
                                        before,
                                        LATER,
                                        context.opener().orElseThrow(),
                                        held -> {
                                            throw new java.io.IOException("the service said no");
                                        }))
                .isInstanceOf(ProviderCredentials.RenewalFailed.class)
                .hasMessageContaining("the service said no");
        final Credential after = credentials.answer(provider, "oauth", List.of());
        assertThat(lent(after)).as("the token as it was").isEqualTo("old-marker");
        assertThat(after.expires()).isEqualTo("2030-01-01T00:00:00Z");
    }

    /**
     * Puts a directory that is not empty where a file stood, keeping the file aside: no rename
     * replaces such a directory, for root neither, so the next write of that file fails.
     */
    static void occupy(final Path file, final Path aside) throws IOException {
        Files.move(file, aside);
        Files.createDirectories(file.resolve("occupied"));
    }

    /** Puts the file kept aside back where {@link #occupy} put the directory. */
    static void free(final Path file, final Path aside) throws IOException {
        Files.delete(file.resolve("occupied"));
        Files.delete(file);
        Files.move(aside, file);
    }

    /** Does something at one step of a credential write, and nothing at the others. */
    static Consumer<CredentialRecords.Step> at(
            final CredentialRecords.Step at, final CredentialRecords.Doing what) {
        return step -> {
            if (step == at) {
                try {
                    what.run();
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }
        };
    }

    @Test
    void aVaultThatCannotBeWrittenWhileForgettingLeavesTheRegistryAndTheSecretAsTheyWere()
            throws Exception {
        credentials.store(provider, key("key-marker"));
        final Path vault = context.paths().vault().vaultFile();
        final Path aside = vault.resolveSibling("vault-aside");
        final Path registry = context.paths().vault().credentialRegistry();
        final byte[] registryBefore = Files.readAllBytes(registry);

        try {
            assertThatThrownBy(
                            () ->
                                    credentials.forget(
                                            provider,
                                            context.opener().orElseThrow(),
                                            new CredentialDeclarations(context)
                                                    .steppingThrough(
                                                            at(
                                                                    CredentialRecords.Step
                                                                            .VAULT_HELD,
                                                                    () -> occupy(vault, aside)))))
                    .as("forgetting fails with the vault's reason")
                    .isInstanceOf(VaultException.class)
                    .hasMessageContaining("Cannot write " + vault);
        } finally {
            free(vault, aside);
        }

        assertThat(Files.readAllBytes(registry))
                .as("the records are not written before the vault lost the secrets")
                .isEqualTo(registryBefore);
        final Credential kept =
                credentials.answer(provider, ProviderCredentials.API_KEY, List.of());
        assertThat(lent(kept)).as("the record still names its secret").isEqualTo("key-marker");
    }

    @Test
    void aRegistryThatCannotBeWrittenWhileForgettingLeavesARecordWithoutASecretForgottenAgain()
            throws Exception {
        credentials.store(provider, key("key-marker"));
        final Credential record =
                credentials.answer(provider, ProviderCredentials.API_KEY, List.of());
        final Path registry = context.paths().vault().credentialRegistry();
        final Path aside = registry.resolveSibling("registry-aside");

        try {
            assertThatThrownBy(
                            () ->
                                    credentials.forget(
                                            provider,
                                            context.opener().orElseThrow(),
                                            new CredentialDeclarations(context)
                                                    .steppingThrough(
                                                            at(
                                                                    CredentialRecords.Step
                                                                            .VAULT_WRITTEN,
                                                                    () ->
                                                                            occupy(
                                                                                    registry,
                                                                                    aside)))))
                    .as("the failed registry write is said as it is")
                    .isInstanceOf(IOException.class);
        } finally {
            free(registry, aside);
        }

        assertThat(credentials.kept(provider, ProviderCredentials.API_KEY))
                .as("the record stays")
                .isTrue();
        assertThat(credentials.lend(record))
                .as("its secret is gone, which reads as a missing secret")
                .isEmpty();
        assertThat(credentials.forget(provider, context.opener().orElseThrow()))
                .as("forgetting again finds the record")
                .isEqualTo(1);
        assertThat(credentials.kept(provider, ProviderCredentials.API_KEY)).isFalse();
    }

    @Test
    void aVaultThatCannotBeWrittenAfterARenewalLeavesTheRegistryAndTheSecretAsTheyWere()
            throws Exception {
        credentials.store(provider, signIn("old-marker", "refresh-old"));
        final Credential before = credentials.answer(provider, "oauth", List.of());
        final Path vault = context.paths().vault().vaultFile();
        final Path aside = vault.resolveSibling("vault-aside");
        final Path registry = context.paths().vault().credentialRegistry();
        final byte[] registryBefore = Files.readAllBytes(registry);

        try {
            assertThatThrownBy(
                            () ->
                                    credentials.renew(
                                            before,
                                            LATER,
                                            context.opener().orElseThrow(),
                                            held -> {
                                                // The service has rotated the refresh token by
                                                // now; the vault write that follows fails.
                                                occupy(vault, aside);
                                                return new ProviderCredentials.Renewal(
                                                        "new-marker",
                                                        "refresh-new",
                                                        Instant.parse("2031-02-03T04:05:06Z"));
                                            }))
                    .as("the renewal fails with the vault's reason")
                    .isInstanceOf(VaultException.class)
                    .hasMessageContaining("Cannot write " + vault);
        } finally {
            free(vault, aside);
        }

        assertThat(Files.readAllBytes(registry))
                .as("the registry is not written before the vault holds the renewal")
                .isEqualTo(registryBefore);
        final Credential after = credentials.answer(provider, "oauth", List.of());
        assertThat(after.expires()).isEqualTo("2030-01-01T00:00:00Z");
        final ProviderViews.Lent lent = credentials.lend(after).orElseThrow();
        assertThat(lent.token()).as("the vault holds the secret as it was").isEqualTo("old-marker");
        assertThat(lent.refreshToken()).isEqualTo("refresh-old");
        try (var left = Files.list(vault.getParent())) {
            assertThat(left.map(each -> each.getFileName().toString()))
                    .as("the failed vault write leaves no second copy of the secrets")
                    .noneMatch(name -> name.endsWith(".tmp"));
        }
    }

    @Test
    void aRegistryThatCannotBeWrittenAfterARenewalLeavesTheRotatedRefreshTokenForTheNext()
            throws Exception {
        credentials.store(provider, signIn("old-marker", "refresh-old"));
        final Credential before = credentials.answer(provider, "oauth", List.of());
        final Path registry = context.paths().vault().credentialRegistry();
        final Path aside = registry.resolveSibling("registry-aside");

        try {
            assertThatThrownBy(
                            () ->
                                    credentials.renew(
                                            before,
                                            LATER,
                                            context.opener().orElseThrow(),
                                            held -> {
                                                occupy(registry, aside);
                                                return new ProviderCredentials.Renewal(
                                                        "new-marker",
                                                        "refresh-new",
                                                        Instant.parse("2031-02-03T04:05:06Z"));
                                            }))
                    .as("the failed registry write is said, naming the registry")
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining(registry.toString())
                    .hasCauseInstanceOf(IOException.class);
        } finally {
            free(registry, aside);
        }

        final Credential stale = credentials.answer(provider, "oauth", List.of());
        assertThat(stale.expires())
                .as("the registry keeps the old end")
                .isEqualTo("2030-01-01T00:00:00Z");
        final List<String> spent = new ArrayList<>();
        final ProviderCredentials.Renewed again =
                credentials.renew(
                        stale,
                        LATER,
                        context.opener().orElseThrow(),
                        held -> {
                            spent.add(String.valueOf(held.refreshToken()));
                            return new ProviderCredentials.Renewal(
                                    "newer-marker",
                                    "refresh-newer",
                                    Instant.parse("2032-02-03T04:05:06Z"));
                        });

        assertThat(spent)
                .as("the next renewal spends the rotated refresh token the vault holds")
                .containsExactly("refresh-new");
        assertThat(again.renewedNow()).isTrue();
        final Credential after = credentials.answer(provider, "oauth", List.of());
        assertThat(after.expires()).isEqualTo("2032-02-03T04:05:06Z");
        assertThat(lent(after)).isEqualTo("newer-marker");
    }

    @Test
    void aChangedRenewalClientWithholdsTheSecret() throws IOException {
        credentials.store(provider, signIn("subscription-marker", "refresh-marker"));
        final Credential stored = credentials.answer(provider, "oauth", List.of());
        final Credential redirected =
                new Credential(
                        stored.id(),
                        stored.instance(),
                        stored.exception(),
                        stored.holder(),
                        stored.account(),
                        stored.kind(),
                        Map.of(
                                ProviderCredentials.TOKEN_URL,
                                "https://elsewhere.example.net/token",
                                ProviderCredentials.CLIENT_ID,
                                "client-one"),
                        stored.carried(),
                        stored.source(),
                        stored.location(),
                        stored.expires(),
                        stored.confirmed());
        new CredentialDeclarations(context).recordOnly(redirected);

        assertThat(credentials.lend(credentials.answer(provider, "oauth", List.of())))
                .as("the refresh token never goes to a client the sign-in was not made for")
                .isEmpty();
    }

    @Test
    void theRegistryHoldsNoSecretAndTheRecordIsNotConfirmedWhereNoAccountIsNamed()
            throws IOException {
        credentials.store(provider, signIn("subscription-marker", "refresh-marker"));

        final String file = Files.readString(context.paths().vault().credentialRegistry());
        final Credential record =
                CredentialRegistry.read(context.paths().vault().credentialRegistry())
                        .all()
                        .getFirst();

        assertThat(file)
                .doesNotContain(
                        "subscription-marker", "refresh-marker", "client-secret-one", "acct-1")
                .contains("account-id");
        assertThat(record.confirmed()).isFalse();
        assertThat(record.parameters()).containsAllEntriesOf(CLIENT);
        assertThat(record.carried()).containsOnlyKeys("account-id");
        assertThat(record.holder()).isEqualTo(NeedCredentials.PERSON);
        assertThat(record.expires()).isEqualTo("2030-01-01T00:00:00Z");
    }

    @Test
    void anAccountTheSignInNamesIsKeptAndStaysUnconfirmedUntilTheInstanceSaysIt()
            throws IOException {
        credentials.store(
                provider,
                new ProviderCredentials.Signed(
                        ProviderCredentials.ACCESS_TOKEN,
                        "token-marker",
                        null,
                        null,
                        Map.of(),
                        Map.of(),
                        new Credential.Account("id-1", "someone"),
                        null));

        final Credential record = credentials.answer(provider, "access-token", List.of());

        assertThat(record.confirmed()).isFalse();
        assertThat(record.login()).isEqualTo("someone");
    }

    @Test
    void whatCannotBeKeptIsRefusedByName() {
        assertThatThrownBy(
                        () ->
                                new ProviderCredentials.Signed(
                                        "token", "marker", null, null, Map.of(), Map.of(), null,
                                        null))
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageContaining("oauth");
        assertThatThrownBy(
                        () ->
                                new ProviderCredentials.Signed(
                                        ProviderCredentials.OAUTH,
                                        "marker",
                                        "refresh",
                                        null,
                                        Map.of(),
                                        Map.of(),
                                        null,
                                        null))
                .as("a token that is renewed names where")
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageContaining(ProviderCredentials.TOKEN_URL);
        assertThatThrownBy(
                        () ->
                                new ProviderCredentials.Signed(
                                        ProviderCredentials.API_KEY,
                                        "marker",
                                        null,
                                        null,
                                        Map.of(),
                                        Map.of("refresh", "x"),
                                        null,
                                        null))
                .as("a carried value never takes a secret part's name")
                .isInstanceOf(CredentialRefusal.class);
        assertThat(key("marker").toString())
                .as("no line holds the secret")
                .doesNotContain("marker");
    }

    @Test
    void anImportSaysThatItIsNotRenewedAndNamesTheLoginThatWould() {
        assertThat(ProviderCredentials.notRenewed("access-token", "some-agent"))
                .contains("not renewed")
                .contains("porelo vault login some-agent");
        assertThat(ProviderCredentials.notRenewed("api-key", "some-agent"))
                .as("a key does not end")
                .isEmpty();
        assertThat(ProviderCredentials.notRenewed("oauth", null))
                .as("no login to name where the agent signs in nowhere here")
                .isEmpty();
    }
}
