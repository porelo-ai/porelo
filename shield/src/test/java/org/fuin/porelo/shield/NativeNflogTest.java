package org.fuin.porelo.shield;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The netlink downcalls as an image makes them, built with porelo-shield's own metadata and nobody
 * else's: {@code socket}, {@code bind}, {@code send}, {@code recv} and {@code close}. A downcall
 * the jar does not register fails, and the test with it.
 *
 * <p>Binding an NFLOG group needs {@code CAP_NET_ADMIN}, which a test account lacks: the kernel
 * then answers the bind request with a refusal, which {@code recv} reads. Every downcall is made
 * either way, so a refusal proves the registrations as well as a bind does.
 */
class NativeNflogTest {

    /** A group no rule of this machine is expected to log to. */
    private static final int GROUP = 31_249;

    @Test
    void bindsAnNflogGroupOrReadsTheKernelsRefusal() {
        String outcome;
        try (NflogReader _ = new NflogReader(GROUP)) {
            outcome = "bound";
        } catch (NetlinkException refused) {
            outcome = refused.getMessage();
        }

        assertThat(outcome)
                .as("a bind, or the kernel's answer to it")
                .satisfiesAnyOf(
                        said -> assertThat(said).isEqualTo("bound"),
                        said ->
                                assertThat(said)
                                        .startsWith(
                                                "The kernel refused the NFLOG bind to group "
                                                        + GROUP));
    }
}
