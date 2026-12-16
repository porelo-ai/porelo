package org.fuin.porelo.vault;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The memory locking downcalls as an image makes them, built with the metadata of porelo-vault and
 * the jars it depends on: {@code getpagesize}, {@code mlock}, {@code madvise} and {@code munlock}.
 * A downcall no jar registers fails, and the test with it; porelo-core-process's registration of
 * {@code getuid} has getpagesize's shape, so porelo-ffm-check holds that entry rather than this
 * test.
 */
class NativeLockedSecretTest {

    @Test
    void locksASecretAndReleasesIt() {
        try (LockedSecret secret = new LockedSecret(new byte[] {1, 2, 3})) {
            assertThat(secret.copy()).containsExactly(1, 2, 3);
        }
    }
}
