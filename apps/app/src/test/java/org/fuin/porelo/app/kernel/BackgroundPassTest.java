package org.fuin.porelo.app.kernel;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Tests for {@link BackgroundPass}: the daemon's long-lived passes never take the carriers its
 * socket's calls need.
 */
class BackgroundPassTest {

    @Test
    void aPassRunsOnAPlatformDaemonThreadOfItsOwnByDefault() throws Exception {
        final Thread[] seen = new Thread[1];
        final Thread started =
                BackgroundPass.start("porelo-test-pass", () -> seen[0] = Thread.currentThread());
        started.join(5_000);

        assertThat(seen[0]).isNotNull();
        assertThat(seen[0].isVirtual()).isFalse();
        assertThat(seen[0].isDaemon()).isTrue();
        assertThat(seen[0].getName()).isEqualTo("porelo-test-pass");
    }
}
