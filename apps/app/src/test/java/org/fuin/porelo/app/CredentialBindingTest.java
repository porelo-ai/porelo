package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialFieldsChanged;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.Test;

/** A secret is given out only for the fields it was stored with. */
class CredentialBindingTest {

    private static Credential record(
            final String address,
            final String holder,
            final Map<String, String> parameters,
            final String expires) {
        return new Credential(
                "bound",
                Credential.Instance.at("git", address),
                null,
                new Credential.Holder(holder, null),
                new Credential.Account(null, "robin"),
                "header",
                parameters,
                Map.of(),
                Credential.Source.VAULT,
                null,
                expires,
                true);
    }

    private final Credential stored =
            record("https://forge.example/", "PERSON", Map.of("header", "X-Key"), null);
    private final VaultEntry entry = CredentialSecrets.bind(stored, "marker");

    @Test
    void aChangedInstanceWithholdsTheSecret() {
        assertThatThrownBy(
                        () ->
                                CredentialSecrets.release(
                                        record(
                                                "https://evil.example/",
                                                "PERSON",
                                                Map.of("header", "X-Key"),
                                                null),
                                        entry))
                .as("the secret does not follow a record to another instance")
                .isInstanceOf(CredentialFieldsChanged.class)
                .hasMessageContaining("bound")
                .hasMessageNotContaining("marker");
    }

    @Test
    void aChangedHolderWithholdsTheSecret() {
        assertThatThrownBy(
                        () ->
                                CredentialSecrets.release(
                                        record(
                                                "https://forge.example/",
                                                "HOST",
                                                Map.of("header", "X-Key"),
                                                null),
                                        entry))
                .as("another holder")
                .isInstanceOf(CredentialFieldsChanged.class);
    }

    @Test
    void aChangedParameterWithholdsTheSecret() {
        assertThatThrownBy(
                        () ->
                                CredentialSecrets.release(
                                        record(
                                                "https://forge.example/",
                                                "PERSON",
                                                Map.of("header", "X-Other"),
                                                null),
                                        entry))
                .as("another parameter")
                .isInstanceOf(CredentialFieldsChanged.class);
    }

    @Test
    void aRenewedSecretWithANewEndIsStillGivenOut() {
        final Credential renewed =
                record(
                        "https://forge.example/",
                        "PERSON",
                        Map.of("header", "X-Key"),
                        "2031-01-01T00:00:00Z");
        assertThat(CredentialSecrets.release(renewed, entry).value())
                .as("expires is outside the binding")
                .isEqualTo("marker");
    }

    @Test
    void aBasicRecordHoldingTheLoginInItsSecretIsRefused() {
        final Credential basic =
                new Credential(
                        "basic-one",
                        Credential.Instance.at("git", "https://forge.example/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        new Credential.Account(null, "robin"),
                        "basic",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);
        assertThatThrownBy(() -> CredentialSecrets.bind(basic, "robin:marker"))
                .as("the password alone is the secret")
                .isInstanceOf(CredentialRefusal.class)
                .hasMessageNotContaining("marker");
        assertThat(CredentialSecrets.bind(basic, "marker").value())
                .as("the password alone is accepted")
                .isEqualTo("marker");
    }

    @Test
    void theBindingIsASettingOfTheEntry() {
        assertThat(entry.settings())
                .as("the checksum lies beside the secret")
                .containsEntry(CredentialSecrets.CHECKSUM, stored.checksum());
    }

    @Test
    void aPlainEntryNamedLikeARecordIsNeverItsSecretAndTheSecretNeverShadowsIt() {
        final VaultEntry plain = VaultEntry.of("plain-value");
        final Map<String, VaultEntry> held = Map.of("bound", plain, stored.vaultName(), entry);

        assertThat(CredentialSecrets.readable(held))
                .as("the readers' listing holds the plain entry under its own name, alone")
                .containsOnlyKeys("bound")
                .containsEntry("bound", plain);
        assertThat(CredentialSecrets.secret(held, stored))
                .as("the record's secret is reached through the record")
                .contains(entry);
        assertThat(CredentialSecrets.secret(Map.of("bound", plain), stored))
                .as("a plain entry of the record's id is not its secret")
                .isEmpty();
    }

    @Test
    void aChangedBindingIsRefusedOnThePathTheReadersTake() {
        final Credential moved =
                record("https://evil.example/", "PERSON", Map.of("header", "X-Key"), null);

        assertThatThrownBy(() -> CredentialSecrets.secret(Map.of(stored.vaultName(), entry), moved))
                .as("the secret does not follow the record to another instance")
                .isInstanceOf(CredentialFieldsChanged.class)
                .hasMessageNotContaining("marker");
    }

    @Test
    void aMissingBindingIsRefusedOnThePathTheReadersTake() {
        final VaultEntry unbound = new VaultEntry("marker", "header", Map.of());

        assertThatThrownBy(
                        () -> CredentialSecrets.secret(Map.of(stored.vaultName(), unbound), stored))
                .as("an entry that carries no binding is not lent")
                .isInstanceOf(CredentialFieldsChanged.class);
    }

    @Test
    void aSecretOutsideTheVaultHasNoVaultEntryToRead() {
        final Credential file =
                new Credential(
                        "bound",
                        stored.instance(),
                        null,
                        stored.holder(),
                        stored.account(),
                        "header",
                        stored.parameters(),
                        Map.of(),
                        Credential.Source.FILE,
                        "/example/key",
                        null,
                        true);

        assertThat(CredentialSecrets.secret(Map.of(stored.vaultName(), entry), file))
                .as("a record whose source is a file is not read from the vault")
                .isEmpty();
    }

    @Test
    void anotherIdOrAnotherAccountIdOfTheSameFieldsWithholdsTheSecret() {
        final Credential other =
                new Credential(
                        "other",
                        stored.instance(),
                        null,
                        stored.holder(),
                        stored.account(),
                        "header",
                        stored.parameters(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        true);
        assertThatThrownBy(() -> CredentialSecrets.release(other, entry))
                .as("a secret stored for one id is not another's")
                .isInstanceOf(CredentialFieldsChanged.class);
        assertThatThrownBy(
                        () ->
                                CredentialSecrets.release(
                                        stored.withAccount(
                                                new Credential.Account("7", "robin"), true),
                                        entry))
                .as("nor another account that happens to carry the same login")
                .isInstanceOf(CredentialFieldsChanged.class);
    }
}
