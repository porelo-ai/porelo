package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayDeque;
import java.util.List;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.vault.CredentialsCheckCommand;
import org.junit.jupiter.api.Test;

/**
 * Tests that a missing secret is offered to be stored where a refusal named 'porelo credentials
 * declare', run as that command itself - an ssh key from a path asked, a token or a key typed
 * without echo by the command.
 */
class StoreOfferTest {

    private final StringWriter said = new StringWriter();

    private Offer answering(final String... answers) {
        final ArrayDeque<String> left = new ArrayDeque<>(List.of(answers));
        return new Offer(question -> left.poll(), false, false, new PrintWriter(said, true));
    }

    private static org.fuin.porelo.core.credential.Credential record(final String kind) {
        return TestCredentials.of(
                "forge-key",
                kind,
                "ssh-key".equals(kind) ? "ssh://git.corp.example" : "https://git.corp.example",
                null,
                "git",
                org.fuin.porelo.core.credential.Credential.Source.VAULT);
    }

    @Test
    void anSshKeyIsStoredFromAPathTheTerminalGives() {
        assertThat(CredentialsCheckCommand.store(record("ssh-key"), answering("~/.ssh/id_ed25519")))
                .startsWith("credentials", "declare", "--id", "forge-key")
                .containsSequence("--from-file", "~/.ssh/id_ed25519");
        assertThat(CredentialsCheckCommand.store(record("ssh-key"), answering("")))
                .as("no path given")
                .isNull();
    }

    @Test
    void aTokenIsTypedIntoTheCommandItself() {
        assertThat(CredentialsCheckCommand.store(record("token"), answering("")))
                .startsWith("credentials", "declare", "--id", "forge-key")
                .doesNotContain("--from-file");
        assertThat(CredentialsCheckCommand.store(record("token"), answering("n"))).isNull();
    }

    @Test
    void nobodyToAskIsTheRefusalAsBefore() {
        assertThat(CredentialsCheckCommand.store(record("token"), Offer.NOBODY)).isNull();
    }

    @Test
    void aTextAnswerIsAskedOnceAndRefusedWithTheCommandWhenNoneComes() {
        assertThat(
                        answering("  /tmp/key  ")
                                .text("no key", "Path of the private key:", "porelo vault put x"))
                .isEqualTo("/tmp/key");
        assertThat(answering("").text("no key", "Path:", "porelo vault put x")).isNull();
        assertThat(said.toString()).contains("run 'porelo vault put x'");
    }
}
