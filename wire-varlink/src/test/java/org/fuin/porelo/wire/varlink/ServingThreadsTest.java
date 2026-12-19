package org.fuin.porelo.wire.varlink;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Tests for {@link ServingThreads}. */
class ServingThreadsTest {

    // Harm: a connection on a virtual thread can lose its wake-up in a native image, and the daemon
    // answers no call.
    @Test
    void aDaemonServesOnPlatformDaemonThreads() throws InterruptedException {
        final Thread[] seen = new Thread[1];
        ServingThreads.start("porelo-test", () -> seen[0] = Thread.currentThread()).join(5_000);

        assertThat(seen[0].isVirtual()).isFalse();
        assertThat(seen[0].isDaemon()).isTrue();
        assertThat(seen[0].getName()).isEqualTo("porelo-test");
    }
}
