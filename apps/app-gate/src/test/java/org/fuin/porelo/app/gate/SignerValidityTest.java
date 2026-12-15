package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.fuin.porelo.app.signing.AllowedSigner;
import org.junit.jupiter.api.Test;

class SignerValidityTest {

    private AllowedSigner signer(String... options) {
        return new AllowedSigner("task:demo:*", "ssh-ed25519 AAAA comment", List.of(options));
    }

    @Test
    void acceptsOnlyACertifierInForceForGitAtTheArrival() {
        final Instant now = Instant.parse("2030-01-01T00:00:00Z");
        assertThat(SignerValidity.inForce(signer("cert-authority"), now)).isTrue();
        assertThat(SignerValidity.inForce(signer(), now)).isFalse();
        assertThat(SignerValidity.inForce(signer("cert-authority", "namespaces=\"git\""), now))
                .isTrue();
        assertThat(SignerValidity.inForce(signer("cert-authority", "namespaces=\"*,!git\""), now))
                .isFalse();
        assertThat(SignerValidity.inForce(signer("cert-authority", "valid-after=20300101"), now))
                .isTrue();
        assertThat(SignerValidity.inForce(signer("cert-authority", "valid-before=20300101"), now))
                .isFalse();
        assertThat(SignerValidity.inForce(signer("cert-authority", "valid-before=garbled"), now))
                .isFalse();
    }

    @Test
    void preservesOpenSshTimeRolloverAndTheInclusiveStart() {
        final AllowedSigner line = signer("cert-authority", "valid-after=20210229UTC");
        final Instant from = Instant.parse("2021-03-01T00:00:00Z");
        assertThat(SignerValidity.inForce(line, from)).isTrue();
        assertThat(SignerValidity.inForce(line, from.minusSeconds(1))).isFalse();
        assertThat(SignerValidity.inForce(signer("cert-authority", "valid-after=20200132"), from))
                .isFalse();
    }

    @Test
    void aNegatedPatternWinsAndKeysAreComparedWithoutComments() {
        assertThat(SignerValidity.permits("g?t,other", "git")).isTrue();
        assertThat(SignerValidity.permits("*,!git", "git")).isFalse();
        assertThat(SignerValidity.sameKey("ssh-ed25519 AAAA first", "ssh-ed25519 AAAA second"))
                .isTrue();
        assertThat(SignerValidity.sameKey("ssh-ed25519 AAAA", "ssh-ed25519 BBBB")).isFalse();
        assertThat(SignerValidity.line(signer("cert-authority", "namespaces=\"git\"")))
                .isEqualTo(
                        "\"task:demo:*\" cert-authority,namespaces=\"git\" ssh-ed25519 AAAA"
                                + " comment");
    }
}
