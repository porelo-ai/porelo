package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.Test;

/** Vault writes and caching without the stop command or a kernel keyring. */
class SecretsStoppingTest {

    @Test
    void aFailedInitializationNeverCachesThePassphrase() {
        final VaultPuttingTest.MemoryVault vault = new VaultPuttingTest.MemoryVault();
        vault.failWrite = true;
        final AtomicInteger calls = new AtomicInteger();
        final SecretsStopping stopping =
                new SecretsStopping(
                        vault,
                        passphrase -> {
                            calls.incrementAndGet();
                            return true;
                        });

        assertThatThrownBy(() -> stopping.initialize(new char[0]))
                .isInstanceOf(org.fuin.porelo.vault.VaultException.class);
        assertThat(calls.get()).isZero();
    }

    @Test
    void initializationCreatesAnEmptyVaultBeforeCachingAndReportsACacheFailure() {
        final VaultPuttingTest.MemoryVault vault = new VaultPuttingTest.MemoryVault();
        final AtomicInteger calls = new AtomicInteger();
        final SecretsStopping stopping =
                new SecretsStopping(
                        vault,
                        passphrase -> {
                            assertThat(vault.present).isTrue();
                            assertThat(vault.entries.isEmpty()).isTrue();
                            calls.incrementAndGet();
                            return false;
                        });

        assertThat(stopping.initialize(new char[0])).isFalse();
        assertThat(vault.writes).isEqualTo(1);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void unlockingCachesOnlyAnAcceptedPassphraseAndDoesNotWriteTheVault() {
        final VaultPuttingTest.MemoryVault vault = new VaultPuttingTest.MemoryVault();
        final AtomicInteger calls = new AtomicInteger();
        final SecretsStopping stopping =
                new SecretsStopping(
                        vault,
                        passphrase -> {
                            calls.incrementAndGet();
                            return true;
                        });

        assertThat(stopping.unlock(new char[0])).isFalse();
        vault.present = true;
        vault.accepted = false;
        assertThat(stopping.unlock(new char[0])).isFalse();
        assertThat(calls.get()).isZero();
        vault.accepted = true;
        assertThat(stopping.unlock(new char[0])).isTrue();
        assertThat(calls.get()).isEqualTo(1);
        assertThat(vault.writes).isZero();
    }

    @Test
    void preparedKeysAreStoredTogetherWithStaleClientSecretsRemoved() {
        final VaultPuttingTest.MemoryVault vault = new VaultPuttingTest.MemoryVault();
        final var entry =
                org.fuin.porelo.vault.VaultEntry.of(java.util.UUID.randomUUID().toString());
        vault.entries.put(TaskSecrets.CLIENT_SECRET_PREFIX + "first", entry);

        new SecretsStopping(vault, passphrase -> true)
                .store(
                        VaultFile.Opener.passphrase(new char[0]),
                        Map.of("first", entry, "second", entry));

        assertThat(vault.entries.keySet()).containsExactlyInAnyOrder("first", "second");
        assertThat(vault.updates).isEqualTo(1);
    }

    @Test
    void aKeyringThatRefusesThePassphraseGivesFalse() {
        final AtomicInteger stores = new AtomicInteger();

        final boolean cached =
                SecretsStopping.cache(
                        () -> true,
                        passphrase -> {
                            stores.incrementAndGet();
                            throw new org.fuin.porelo.vault.VaultException("keyring refused");
                        },
                        new char[0]);

        assertThat(cached).isFalse();
        assertThat(stores.get()).isEqualTo(1);
    }

    @Test
    void anUnavailableKeyringGivesFalseAndIsNeverWrittenTo() {
        final AtomicInteger stores = new AtomicInteger();

        assertThat(
                        SecretsStopping.cache(
                                () -> false, passphrase -> stores.incrementAndGet(), new char[0]))
                .isFalse();
        assertThat(stores.get()).isZero();
    }

    @Test
    void anAvailableKeyringThatStoresGivesTrue() {
        final AtomicInteger stores = new AtomicInteger();

        assertThat(
                        SecretsStopping.cache(
                                () -> true, passphrase -> stores.incrementAndGet(), new char[0]))
                .isTrue();
        assertThat(stores.get()).isEqualTo(1);
    }

    @Test
    void aFailingUpdateLeavesTheVaultAsItWas() {
        final VaultPuttingTest.MemoryVault vault = new VaultPuttingTest.MemoryVault();
        final var kept =
                org.fuin.porelo.vault.VaultEntry.of(java.util.UUID.randomUUID().toString());
        vault.entries.put("kept", kept);
        vault.failUpdate = true;
        final var entry =
                org.fuin.porelo.vault.VaultEntry.of(java.util.UUID.randomUUID().toString());

        assertThatThrownBy(
                        () ->
                                new SecretsStopping(vault, passphrase -> true)
                                        .store(
                                                VaultFile.Opener.passphrase(new char[0]),
                                                Map.of("first", entry, "second", entry)))
                .isInstanceOf(org.fuin.porelo.vault.VaultException.class);

        assertThat(vault.entries.keySet()).containsExactly("kept");
        assertThat(vault.entries.get("kept").sameAs(kept)).isTrue();
        assertThat(vault.writes).isZero();
    }
}
