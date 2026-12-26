package org.fuin.porelo.app.task;

import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshCertificate;

/** A task's issued certificate, built whole in memory for a test of a step. */
final class IssuedFixture {

    /** The principal the certificate names. */
    static final String PRINCIPAL = "task:demo:fix";

    private IssuedFixture() {}

    /**
     * Builds a certificate and key without anyone's signature, as a stand-in a step only passes on.
     *
     * @return The issued certificate.
     */
    static TaskCertification.Issued issued() {
        final SigningKey key = SigningKey.generate("task");
        final String line = "ssh-ed25519 " + Base64.getEncoder().encodeToString(key.keyBlob());
        final SshCertificate certificate =
                new SshCertificate(
                        new byte[] {1, 2, 3},
                        line,
                        "porelo task fix by alice",
                        List.of(PRINCIPAL),
                        Instant.EPOCH,
                        Instant.EPOCH.plusSeconds(60),
                        line,
                        Map.of());
        return new TaskCertification.Issued(key, certificate, PRINCIPAL, "signers");
    }
}
