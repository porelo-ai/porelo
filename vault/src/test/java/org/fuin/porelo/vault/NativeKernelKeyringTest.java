package org.fuin.porelo.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The kernel keyring downcalls as an image makes them, built with porelo-vault's own metadata and
 * nobody else's: {@code request_key}, {@code keyctl_link}, {@code add_key}, {@code keyctl_setperm},
 * {@code keyctl_set_timeout}, {@code keyctl_search}, {@code keyctl_read} and {@code keyctl_unlink}.
 * A downcall the jar does not register fails, and the test with it.
 *
 * <p>The key is the test's own, holds a harmless value, is bounded to a few minutes by the kernel
 * and is removed after.
 */
class NativeKernelKeyringTest {

    private final KernelKeyring keyring =
            new KernelKeyring("porelo-native-test-" + UUID.randomUUID());

    @AfterEach
    void removeTheKey() {
        keyring.forget();
    }

    @Test
    void storesReadsAndForgetsAKeyOfItsOwn() {
        // Skipped on the JVM where the keyring is closed, as in a task's container; never in an
        // image, where a test that does not make the calls proves nothing.
        if (!"runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"))) {
            assumeTrue(
                    KernelKeyring.unavailable().isEmpty(),
                    () -> "kernel keyring unavailable: " + KernelKeyring.unavailable());
        }
        assertThat(KernelKeyring.unavailable()).as("why the keyring cannot be used here").isEmpty();

        keyring.store("marker".toCharArray(), Duration.ofMinutes(5));

        assertThat(keyring.read())
                .hasValueSatisfying(
                        value -> assertThat(value).containsExactly("marker".toCharArray()));
        assertThat(keyring.forget()).isEqualTo(KernelKeyring.Forgotten.CLEARED);
        assertThat(keyring.forget()).isEqualTo(KernelKeyring.Forgotten.NOTHING_CACHED);
    }
}
