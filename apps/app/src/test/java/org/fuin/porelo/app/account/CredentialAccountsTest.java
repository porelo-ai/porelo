package org.fuin.porelo.app.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.Map;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link CredentialAccounts}: how an instance's answer to the account question is read.
 */
class CredentialAccountsTest {

    @Test
    void aTokenTheInstanceRefusesIsRefusedAndAnInstanceThatCannotBeAskedIsNot() {
        final Throwable refused =
                catchThrowableOfType(
                        CredentialRefusal.class,
                        () ->
                                CredentialAccounts.accountFrom(
                                        () -> {
                                            throw new ForgeReviewRefused(
                                                    ForgeReviewRefused.Reason.CREDENTIAL_REFUSED);
                                        }));
        assertThat(refused)
                .as("a refused token is never stored as one that is merely not confirmed")
                .isInstanceOf(CredentialRefusal.class)
                .extracting(ex -> ((CredentialRefusal) ex).outcome())
                .isEqualTo("KEY_REFUSED");
        assertThat(
                        CredentialAccounts.accountFrom(
                                () -> {
                                    throw new ForgeReviewRefused(
                                            ForgeReviewRefused.Reason.UNREACHABLE);
                                }))
                .as("an unreachable instance cannot say")
                .isNull();
        assertThat(
                        CredentialAccounts.accountFrom(
                                () -> {
                                    throw ForgeReviewRefused.rateLimited(5);
                                }))
                .as("nor can one that limits the asking")
                .isNull();
        assertThat(
                        CredentialAccounts.accountFrom(
                                () -> {
                                    throw new BuildReaderException("no reader");
                                }))
                .as("nor one whose reader cannot be run")
                .isNull();
        assertThat(CredentialAccounts.accountFrom(() -> new ReviewAccount("7", "robin")))
                .as("the answer is the account")
                .isEqualTo(new Credential.Account("7", "robin"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {77, 75, 69})
    void aWithheldLoanLeavesTheAccountUnconfirmed(final int code) {
        assertThat(
                        CredentialAccounts.accountFrom(
                                () -> {
                                    throw new org.fuin.porelo.build.api.LendingRefused(
                                            "the forge loan is withheld", code);
                                }))
                .isNull();
    }

    @Test
    void anSshKeyAtAForgeIsAskedAtTheInstancesSshHost() {
        assertThat(
                        CredentialAccounts.sshAddress(
                                record(
                                        "key",
                                        "forge",
                                        "https://forge.example:8443/",
                                        Credential.Source.AGENT,
                                        null)))
                .as("the web address names the host, not its port")
                .isEqualTo("ssh://forge.example/");
        assertThat(
                        CredentialAccounts.sshAddress(
                                record(
                                        "key",
                                        "git",
                                        "ssh://forge.example:7999/",
                                        Credential.Source.AGENT,
                                        null)))
                .as("an ssh address is asked as it is")
                .isEqualTo("ssh://forge.example:7999/");
    }

    private static Credential record(
            final String id,
            final String adapter,
            final String address,
            final Credential.Source source,
            final String location) {
        return new Credential(
                id,
                Credential.Instance.at(adapter, address),
                null,
                new Credential.Holder("PERSON", null),
                new Credential.Account(null, "robin"),
                "token",
                Map.of(),
                Map.of(),
                source,
                location,
                null,
                false);
    }
}
