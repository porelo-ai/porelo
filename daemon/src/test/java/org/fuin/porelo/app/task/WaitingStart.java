package org.fuin.porelo.app.task;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** A start waiting in a set of certificate waits, as a start the person certifies waits. */
public final class WaitingStart {

    private WaitingStart() {}

    /**
     * Starts a wait for a certificate in the waits, on a thread of its own.
     *
     * @param waits The waits.
     * @param asked Completed with the id the wait asks by.
     * @return The certificate line the wait is given.
     */
    public static CompletableFuture<String> waiting(
            final CertificateWaits waits, final CompletableFuture<String> asked) {
        final CertificateWaits.Asker asker =
                new CertificateWaits.Asker() {
                    @Override
                    public void ask(final Map<String, Object> reply) {
                        asked.complete(
                                String.valueOf(
                                        ((Map<?, ?>) reply.get(StdinCertifier.REQUEST))
                                                .get("start")));
                    }

                    @Override
                    public boolean open() {
                        return true;
                    }
                };
        return CompletableFuture.supplyAsync(
                () ->
                        waits.certifier(asker, List.of("ssh-ed25519 BBBB"))
                                .certify(
                                        "ssh-ed25519 AAAA",
                                        "task:foo:first",
                                        "porelo task first by alice",
                                        Instant.parse("2026-11-11T00:00:00Z")));
    }
}
