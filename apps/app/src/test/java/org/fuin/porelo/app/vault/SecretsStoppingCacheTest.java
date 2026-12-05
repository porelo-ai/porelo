package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Tests for how {@link SecretsStopping} keeps a verified passphrase in a keyring. */
class SecretsStoppingCacheTest {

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
}
