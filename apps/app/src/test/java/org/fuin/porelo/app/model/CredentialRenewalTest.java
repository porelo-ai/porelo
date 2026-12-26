package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.account.CredentialRenewal;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialFieldsChanged;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A token a sign-in granted is renewed where it is used, as a provider's sign-in is renewed, and
 * the record that was given out is never rewritten by it.
 */
class CredentialRenewalTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    @TempDir Path dir;

    private HttpServer server;

    private final AtomicReference<String> tokenAnswer = new AtomicReference<>();

    private final AtomicReference<Integer> status = new AtomicReference<>(200);

    private final List<String> forms = new CopyOnWriteArrayList<>();

    private PoreloContext context;

    private Credential record;

    /** What happens while the forge has the request and has not answered. */
    private Runnable interrupting = () -> {};

    @BeforeEach
    void forgeAndSignedInCredential() throws Exception {
        tokenAnswer.set(
                "{\"access_token\":\"new-access\",\"refresh_token\":\"new-refresh\","
                        + "\"expires_in\":3600}");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", this::answer);
        server.start();
        final String address = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
        context.vault().write(Map.of(), PASSPHRASE);
        record =
                new Credential(
                        "robin-forge",
                        Credential.Instance.at("stub-forge", address),
                        null,
                        NeedCredentials.PERSON,
                        new Credential.Account("78", "robin"),
                        "token",
                        Map.of(
                                Credential.CLIENT_ID,
                                "registered-client",
                                Credential.TOKEN_URL,
                                address + "token"),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        true);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void answer(final HttpExchange exchange) throws IOException {
        interrupting.run();
        forms.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        final byte[] bytes = tokenAnswer.get().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status.get(), bytes.length);
        try (var body = exchange.getResponseBody()) {
            body.write(bytes);
        } finally {
            exchange.close();
        }
    }

    /** Stores the signed-in credential as a sign-in does, its token ending at the given instant. */
    private VaultFile.Opener stored(final Instant ends) throws Exception {
        assertThat(
                        context.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
                .as("the vault is open to the store")
                .isPresent();
        final Map<String, String> parts = new LinkedHashMap<>();
        parts.put(CredentialSecrets.TOKEN, "old-access");
        parts.put(CredentialSecrets.REFRESH_TOKEN, "old-refresh");
        parts.put(CredentialSecrets.EXPIRES_AT, ends.toString());
        final AdapterDescription description =
                AdapterDescription.of(
                        "stub-forge",
                        List.of(),
                        AdapterDescription.Service.of(
                                ForgeContracts.REVIEW, List.of("token"), "read", "account"));
        final CredentialDeclarations.Stored kept =
                new CredentialDeclarations(context, (credential, value) -> record.account())
                        .describedBy(
                                List.of(
                                        new ForgeAdapters.Described(
                                                "stub-forge", false, description, null)))
                        .store(record, parts, false);
        assertThat(kept.recorded()).as("stored: %s", kept.outcome()).isTrue();
        return VaultFile.Opener.passphrase(PASSPHRASE.clone());
    }

    /** Everything a lent entry hands to its user. */
    private static String everythingIn(final @Nullable VaultEntry lent) {
        assertThat(lent).as("something is lent").isNotNull();
        return lent.value() + " " + lent.type() + " " + lent.settings();
    }

    private Map<String, String> heldParts() {
        return CredentialSecrets.parts(context.vault().read(PASSPHRASE).get(record.vaultName()));
    }

    @Test
    void aTokenThatEndsIsRenewedWhereItIsUsedAndTheRecordGivenOutIsKept() throws Exception {
        final VaultFile.Opener opener = stored(Instant.now().minusSeconds(60));
        final byte[] before = Files.readAllBytes(context.paths().vault().credentialRegistry());

        final VaultEntry lent = new NeedCredentials(context).secretOf(record, opener);

        assertThat(lent).as("something is lent").isNotNull();
        assertThat(everythingIn(lent))
                .as("neither the spent nor the new refresh token leaves the renewal")
                .doesNotContain("old-refresh", "new-refresh");
        assertThat(lent.value())
                .as("the renewed token, and only the token")
                .isEqualTo("new-access");
        assertThat(forms)
                .as("renewed as the client the record names, with the refresh token")
                .singleElement()
                .asString()
                .contains("grant_type=refresh_token")
                .contains("refresh_token=old-refresh")
                .contains("client_id=registered-client");
        assertThat(Files.readAllBytes(context.paths().vault().credentialRegistry()))
                .as("the record that was given out is not rewritten")
                .isEqualTo(before);
        assertThat(heldParts())
                .as("the vault keeps the token, the rotated refresh token and the new end")
                .containsEntry(CredentialSecrets.TOKEN, "new-access")
                .containsEntry(CredentialSecrets.REFRESH_TOKEN, "new-refresh");
        assertThat(Instant.parse(heldParts().get(CredentialSecrets.EXPIRES_AT)))
                .as("a new end")
                .isAfter(Instant.now().plusSeconds(1800));
        assertThat(new NeedCredentials(context).value(record, opener))
                .as("the next use finds a good token and asks nobody")
                .isEqualTo("new-access");
        assertThat(forms).as("renewed once").hasSize(1);
    }

    @Test
    void aTokenThatHoldsIsLentWithoutAskingTheForge() throws Exception {
        final VaultFile.Opener opener = stored(Instant.now().plusSeconds(3600));

        assertThat(new NeedCredentials(context).value(record, opener))
                .as("the token as it is held")
                .isEqualTo("old-access");
        assertThat(everythingIn(new NeedCredentials(context).secretOf(record, opener)))
                .as("the refresh token beside it stays in the vault")
                .contains("old-access")
                .doesNotContain("old-refresh");
        assertThat(forms).as("nobody was asked").isEmpty();
    }

    @Test
    void aRenewalTheForgeRefusesIsRefusedByNameAndLeavesTheSecretAlone() throws Exception {
        final VaultFile.Opener opener = stored(Instant.now().minusSeconds(60));
        status.set(400);
        tokenAnswer.set("{\"error\":\"invalid_grant\"}");

        assertThatThrownBy(() -> new NeedCredentials(context).secretOf(record, opener))
                .as("said loudly, naming the credential and the way back")
                .isInstanceOfSatisfying(
                        CredentialRefusal.class,
                        refused -> {
                            assertThat(refused.outcome()).isEqualTo("CREDENTIAL_ENDED");
                            assertThat(refused.getMessage())
                                    .contains("'robin-forge'")
                                    .contains("porelo credentials sign-in --instance stub-forge@")
                                    .doesNotContain("old-access", "old-refresh");
                        });
        assertThat(heldParts())
                .as("nothing was written")
                .containsEntry(CredentialSecrets.TOKEN, "old-access")
                .containsEntry(CredentialSecrets.REFRESH_TOKEN, "old-refresh");
    }

    /** Another record under the same id, as a replacement leaves it, its secret bound to it. */
    private Credential replacedBy(final Instant ends) {
        final Credential other =
                new Credential(
                        record.id(),
                        record.instance(),
                        null,
                        NeedCredentials.PERSON,
                        new Credential.Account("99", "another"),
                        "token",
                        record.parameters(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        true);
        final Map<String, String> parts = new LinkedHashMap<>();
        parts.put(CredentialSecrets.TOKEN, "other-access");
        parts.put(CredentialSecrets.REFRESH_TOKEN, "other-refresh");
        parts.put(CredentialSecrets.EXPIRES_AT, ends.toString());
        context.vault()
                .update(
                        VaultFile.Opener.passphrase(PASSPHRASE.clone()),
                        entries -> {
                            entries.put(other.vaultName(), CredentialSecrets.bind(other, parts));
                            return entries;
                        });
        return other;
    }

    private void aReplacedRecordIsNeverLentRenewedOrWrittenOver(final Instant otherEnds)
            throws Exception {
        final VaultFile.Opener opener = stored(Instant.now().minusSeconds(60));
        final VaultEntry stale = context.vault().read(opener).get(record.vaultName());
        final Credential other = replacedBy(otherEnds);
        final VaultEntry theirs = context.vault().read(opener).get(other.vaultName());

        assertThatThrownBy(() -> new CredentialRenewal(context).usable(record, stale, opener))
                .as("what lies there is another record's")
                .isInstanceOf(CredentialFieldsChanged.class);
        assertThat(forms).as("never renewed with the other record's refresh token").isEmpty();
        assertThat(context.vault().read(opener).get(record.vaultName()))
                .as("never written over")
                .isEqualTo(theirs);
    }

    @Test
    void aRecordReplacedBetweenTheReadAndTheLockIsNeverTouchedWhenItsPartsAreDue()
            throws Exception {
        aReplacedRecordIsNeverLentRenewedOrWrittenOver(Instant.now().minusSeconds(60));
    }

    @Test
    void aRecordReplacedBetweenTheReadAndTheLockIsNeverLentWhenItsPartsAreNotDue()
            throws Exception {
        aReplacedRecordIsNeverLentRenewedOrWrittenOver(Instant.now().plusSeconds(3600));
    }

    @Test
    void twoRenewalsOfOneDueTokenSpendItOnceAndTheSecondFindsTheGoodToken() throws Exception {
        final VaultFile.Opener opener = stored(Instant.now().minusSeconds(60));
        final VaultEntry stale = context.vault().read(opener).get(record.vaultName());

        final VaultEntry first = new CredentialRenewal(context).usable(record, stale, opener);
        final VaultEntry second = new CredentialRenewal(context).usable(record, stale, opener);

        assertThat(first.value()).isEqualTo("new-access");
        assertThat(second.value())
                .as("the good token, not a second purchase")
                .isEqualTo("new-access");
        assertThat(forms).as("the refresh token was spent once").hasSize(1);
    }

    @Test
    void aForgeThatCannotBeAskedLendsTheTokenWhileItHasNotEndedAndRefusesAsTemporaryOnceItHas()
            throws Exception {
        status.set(503);
        tokenAnswer.set("{\"error\":\"temporarily_unavailable\"}");
        final VaultFile.Opener opener = stored(Instant.now().plusSeconds(30));

        assertThat(new NeedCredentials(context).value(record, opener))
                .as("due, not ended: the held token still holds")
                .isEqualTo("old-access");
        context.vaultSession().forgetAll();

        final PoreloContext later = context;
        final Credential ended = record;
        context.vault()
                .update(
                        opener,
                        entries -> {
                            final Map<String, String> parts = new LinkedHashMap<>();
                            parts.put(CredentialSecrets.TOKEN, "old-access");
                            parts.put(CredentialSecrets.REFRESH_TOKEN, "old-refresh");
                            parts.put(
                                    CredentialSecrets.EXPIRES_AT,
                                    Instant.now().minusSeconds(5).toString());
                            entries.put(ended.vaultName(), CredentialSecrets.bind(ended, parts));
                            return entries;
                        });
        assertThatThrownBy(() -> new NeedCredentials(later).secretOf(ended, opener))
                .isInstanceOfSatisfying(
                        CredentialRefusal.class,
                        refused -> {
                            assertThat(refused.outcome()).isEqualTo("CREDENTIAL_UNAVAILABLE");
                            assertThat(refused.getMessage()).contains("'robin-forge'");
                        });
        assertThat(heldParts())
                .as("nothing was written")
                .containsEntry(CredentialSecrets.REFRESH_TOKEN, "old-refresh");
    }

    @Test
    void aCallerOfAnEndedSignInGetsNoTokenAndNoUnexpectedException() throws Exception {
        final VaultFile.Opener opener = stored(Instant.now().minusSeconds(60));
        status.set(400);
        tokenAnswer.set("{\"error\":\"invalid_grant\"}");

        assertThat(BuildsNeed.token(new NeedCredentials(context), record))
                .as("an ended sign-in lends nothing")
                .isNull();
        assertThat(opener).isNotNull();
    }

    @Test
    void theEndOfARenewedTokenIsTheEndTheForgeNamedAndTheRefusalNamesTheAccount() throws Exception {
        final VaultFile.Opener opener = stored(Instant.now().minusSeconds(60));
        final Instant before = Instant.now();

        new NeedCredentials(context).secretOf(record, opener);

        assertThat(Instant.parse(heldParts().get(CredentialSecrets.EXPIRES_AT)))
                .as("expires_in is 3600: the real end, no margin taken off")
                .isBetween(before.plusSeconds(3590), Instant.now().plusSeconds(3601));
        status.set(400);
        tokenAnswer.set("{\"error\":\"invalid_grant\"}");
        new CredentialDeclarations(context).recordOnly(record);
        context.vault()
                .update(
                        opener,
                        entries -> {
                            final Map<String, String> parts = new LinkedHashMap<>();
                            parts.put(CredentialSecrets.TOKEN, "old-access");
                            parts.put(CredentialSecrets.REFRESH_TOKEN, "old-refresh");
                            parts.put(
                                    CredentialSecrets.EXPIRES_AT,
                                    Instant.now().minusSeconds(5).toString());
                            entries.put(record.vaultName(), CredentialSecrets.bind(record, parts));
                            return entries;
                        });
        assertThatThrownBy(() -> new NeedCredentials(context).secretOf(record, opener))
                .isInstanceOfSatisfying(
                        CredentialRefusal.class,
                        refused ->
                                assertThat(refused.getMessage())
                                        .contains("--id robin-forge --account robin"));
    }

    // Harm: the forge took the old token back, and the new one is lost with a check nobody waits
    // for.
    @Test
    void aRenewalIsWrittenAlthoughWhoeverAskedIsGone() throws Exception {
        final VaultFile.Opener opener = stored(Instant.now().minusSeconds(60));
        final Thread asking = Thread.currentThread();
        interrupting = asking::interrupt;
        try {
            assertThat(new NeedCredentials(context).secretOf(record, opener)).isNotNull();
            assertThat(Thread.currentThread().isInterrupted()).as("still called off").isTrue();
        } finally {
            Thread.interrupted();
        }

        assertThat(heldParts())
                .containsEntry(CredentialSecrets.TOKEN, "new-access")
                .containsEntry(CredentialSecrets.REFRESH_TOKEN, "new-refresh");
    }
}
