package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.vault.VaultAuthorizing;
import org.fuin.porelo.supervisor.DeviceGrant;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.Test;

/** Grant decisions without HTTP, a terminal or a kernel keyring. */
class VaultAuthorizingTest {

    @Test
    void declaringAProviderKeepsItsCompanionEntriesAndLeavesTheQuestionOpen() {
        final VaultPuttingTest.MemoryVault vault = new VaultPuttingTest.MemoryVault();
        final List<String> cleared = new ArrayList<>();
        final VaultEntry companion = VaultEntry.of(UUID.randomUUID().toString());
        final VaultEntry declared = VaultEntry.of(UUID.randomUUID().toString());
        vault.entries.put(TaskSecrets.CLIENT_SECRET_PREFIX + "service", companion);

        authorizing(vault, cleared).declare("service", declared);

        assertThat(vault.entries.keySet())
                .containsExactlyInAnyOrder("service", TaskSecrets.CLIENT_SECRET_PREFIX + "service");
        assertThat(vault.entries.get("service").sameAs(declared)).isTrue();
        assertThat(
                        vault.entries
                                .get(TaskSecrets.CLIENT_SECRET_PREFIX + "service")
                                .sameAs(companion))
                .as("the companion entry is as it was")
                .isTrue();
        assertThat(cleared).isEmpty();
    }

    @Test
    void theStaticDeclareStoresIntoTheAccountsVaultAndKeepsItsCompanionEntries(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final char[] passphrase = "correct horse battery staple".toCharArray();
        final PoreloContext context =
                new PoreloContext(
                                new org.fuin.porelo.testing.FakeCommandRunner(),
                                new PoreloPaths(
                                        org.fuin.porelo.core.config.XdgPaths.of(name -> null, dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> passphrase.clone());
        final VaultEntry companion = VaultEntry.of(UUID.randomUUID().toString());
        final VaultEntry declared = VaultEntry.of(UUID.randomUUID().toString());
        context.vault()
                .write(
                        java.util.Map.of(TaskSecrets.CLIENT_SECRET_PREFIX + "service", companion),
                        passphrase);
        try {
            VaultAuthorizing.declare(context, context.requireOpener(), "service", declared);

            final var held = context.vault().read(passphrase);
            assertThat(held.keySet())
                    .containsExactlyInAnyOrder(
                            "service", TaskSecrets.CLIENT_SECRET_PREFIX + "service");
            assertThat(held.get("service").sameAs(declared)).isTrue();
            assertThat(held.get(TaskSecrets.CLIENT_SECRET_PREFIX + "service").sameAs(companion))
                    .isTrue();
        } finally {
            PoreloContext.forgetAsked();
        }
    }

    @Test
    void aRefreshTokenIsKeptWithAuditFieldsBeforeItsQuestionIsCleared() {
        final VaultPuttingTest.MemoryVault vault = new VaultPuttingTest.MemoryVault();
        final List<String> cleared = new ArrayList<>();
        final String token = UUID.randomUUID().toString();
        final VaultAuthorizing authorizing = authorizing(vault, cleared);

        final VaultAuthorizing.Kept kept =
                authorizing.keepGranted(
                        "service",
                        new DeviceGrant.Outcome("granted", token, null, Duration.ofHours(1)));

        assertThat(kept.kept()).isTrue();
        final VaultEntry grant = vault.entries.get(TaskSecrets.GRANT_PREFIX + "service");
        assertThat(grant.value().equals(token)).isTrue();
        assertThat(grant.type()).isEqualTo("refresh-token");
        assertThat(grant.settings().keySet()).containsExactlyInAnyOrder("granted_by", "granted_at");
        assertThat(cleared).containsExactly("service");
    }

    @Test
    void anExpiringAccessTokenWithoutRenewalLeavesTheVaultAndQuestionAlone() {
        final VaultPuttingTest.MemoryVault vault = new VaultPuttingTest.MemoryVault();
        final List<String> cleared = new ArrayList<>();

        final VaultAuthorizing.Kept kept =
                authorizing(vault, cleared)
                        .keepGranted(
                                "service",
                                new DeviceGrant.Outcome(
                                        "granted",
                                        null,
                                        UUID.randomUUID().toString(),
                                        Duration.ofHours(1)));

        assertThat(kept.kept()).isFalse();
        assertThat(kept.detail()).contains("no refresh token");
        assertThat(vault.updates).isZero();
        assertThat(cleared).isEmpty();
    }

    @Test
    void aLastingAccessTokenIsKeptAsHeldAndSaysItCannotBeRevokedHere() {
        final VaultPuttingTest.MemoryVault vault = new VaultPuttingTest.MemoryVault();
        final String token = UUID.randomUUID().toString();

        final VaultAuthorizing.Kept kept =
                authorizing(vault, new ArrayList<>())
                        .keepGranted(
                                "service", new DeviceGrant.Outcome("granted", null, token, null));

        assertThat(kept.kept()).isTrue();
        assertThat(kept.detail()).contains("does not expire", "cannot revoke");
        final VaultEntry grant = vault.entries.get(TaskSecrets.GRANT_PREFIX + "service");
        assertThat(grant.type()).isEqualTo(CredentialLifetime.HELD);
        assertThat(grant.value().equals(token)).isTrue();
    }

    @Test
    void aFailedWriteDoesNotClearTheQuestion() {
        final VaultPuttingTest.MemoryVault vault = new VaultPuttingTest.MemoryVault();
        vault.failUpdate = true;
        final List<String> cleared = new ArrayList<>();

        assertThatThrownBy(
                        () ->
                                authorizing(vault, cleared)
                                        .keep("service", UUID.randomUUID().toString()))
                .isInstanceOf(VaultException.class);
        assertThat(cleared).isEmpty();
    }

    @Test
    void aProvidersRenewableGrantIsKeptAsAnOauthRecordWithItsRefreshTokenAndNoGrantEntry(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final PoreloContext context = GrantedProvider.open(dir, "http://127.0.0.1:9", true);
        try {
            final VaultAuthorizing.Kept kept =
                    VaultAuthorizing.of(context)
                            .keepGranted(
                                    GrantedProvider.NAME,
                                    new DeviceGrant.Outcome(
                                            "granted",
                                            "rt-marker",
                                            "at-marker",
                                            Duration.ofHours(1)));

            assertThat(kept.kept()).as(kept.detail()).isTrue();
            assertThat(GrantedProvider.records(context))
                    .as("one record of the provider's, of the sign-in kind")
                    .singleElement()
                    .satisfies(
                            record -> {
                                assertThat(record.kind()).isEqualTo(ProviderCredentials.OAUTH);
                                assertThat(record.parameters())
                                        .containsEntry(
                                                ProviderCredentials.CLIENT_ID, "porelo-client")
                                        .containsEntry(
                                                ProviderCredentials.TOKEN_URL,
                                                "http://127.0.0.1:9/token");
                                assertThat(record.expires()).isNotNull();
                                final ProviderViews.Lent lent =
                                        new ProviderCredentials(context).lend(record).orElseThrow();
                                assertThat(lent.refreshToken()).isEqualTo("rt-marker");
                                assertThat(lent.token()).isEqualTo("at-marker");
                            });
            assertThat(context.vault().read(GrantedProvider.PASSPHRASE).keySet())
                    .as("no grant entry beside the client any more")
                    .doesNotContain(TaskSecrets.GRANT_PREFIX + GrantedProvider.NAME);
        } finally {
            PoreloContext.forgetAsked();
        }
    }

    @Test
    void aProvidersGrantThatNeverEndsIsKeptAsAnAccessTokenRecordAndSaysItCannotBeRevoked(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final PoreloContext context = GrantedProvider.open(dir, "http://127.0.0.1:9", true);
        try {
            final VaultAuthorizing.Kept kept =
                    VaultAuthorizing.of(context)
                            .keepGranted(
                                    GrantedProvider.NAME,
                                    new DeviceGrant.Outcome("granted", null, "at-marker", null));

            assertThat(kept.kept()).isTrue();
            assertThat(kept.detail()).contains("does not expire", "cannot revoke");
            assertThat(GrantedProvider.records(context))
                    .singleElement()
                    .satisfies(
                            record -> {
                                assertThat(record.kind())
                                        .isEqualTo(ProviderCredentials.ACCESS_TOKEN);
                                assertThat(record.expires()).isNull();
                                assertThat(
                                                new ProviderCredentials(context)
                                                        .lend(record)
                                                        .orElseThrow()
                                                        .token())
                                        .isEqualTo("at-marker");
                            });
            assertThat(context.vault().read(GrantedProvider.PASSPHRASE).keySet())
                    .doesNotContain(TaskSecrets.GRANT_PREFIX + GrantedProvider.NAME);
        } finally {
            PoreloContext.forgetAsked();
        }
    }

    @Test
    void aProvidersGrantWithoutARefreshTokenThatEndsKeepsNothing(
            @org.junit.jupiter.api.io.TempDir final java.nio.file.Path dir) {
        final PoreloContext context = GrantedProvider.open(dir, "http://127.0.0.1:9", true);
        try {
            final VaultAuthorizing.Kept kept =
                    VaultAuthorizing.of(context)
                            .keepGranted(
                                    GrantedProvider.NAME,
                                    new DeviceGrant.Outcome(
                                            "granted", null, "at-marker", Duration.ofHours(1)));

            assertThat(kept.kept()).isFalse();
            assertThat(kept.detail()).contains("no refresh token");
            assertThat(GrantedProvider.records(context)).isEmpty();
        } finally {
            PoreloContext.forgetAsked();
        }
    }

    private static VaultAuthorizing authorizing(
            final VaultPuttingTest.MemoryVault vault, final List<String> cleared) {
        return new VaultAuthorizing(
                vault,
                () -> VaultFile.Opener.passphrase(new char[0]),
                name -> {
                    assertThat(vault.entries.containsKey(TaskSecrets.GRANT_PREFIX + name)).isTrue();
                    cleared.add(name);
                });
    }
}
