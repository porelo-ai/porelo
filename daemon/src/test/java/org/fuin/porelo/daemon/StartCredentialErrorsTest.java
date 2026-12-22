package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.Map;
import org.fuin.porelo.app.task.TaskLaunch;
import org.fuin.porelo.contracts.http.ContractException;
import org.junit.jupiter.api.Test;

/** Clients decide what to offer from error values, never a terminal's sentence or exit code. */
class StartCredentialErrorsTest {
    @Test
    void aMissingModelCredentialNamesTheAgentAndTheRunningSignIn() {
        // A client must attach to the existing sign-in rather than authorize another one.
        final ContractException refused =
                catchThrowableOfType(
                        () ->
                                TaskStart.credentialRefused(
                                        new TaskLaunch.CredentialRefusal(
                                                "example", false, "porelo-login-1000000000001")),
                        ContractException.class);
        assertThat(refused).as("a missing model credential must be a typed refusal").isNotNull();
        assertThat(refused.error())
                .as("the client can offer sign-in without parsing a sentence")
                .isEqualTo("SignInNeeded");
        assertThat(refused.parameters())
                .as("the refusal identifies the agent and the existing sign-in")
                .isEqualTo(Map.of("agent", "example", "running", "porelo-login-1000000000001"));
    }

    @Test
    void aLockedVaultNeverAsksTheClientToSignInAgain() {
        // A locked vault must offer unlocking instead of risking another authorization.
        final ContractException refused =
                catchThrowableOfType(
                        () ->
                                TaskStart.credentialRefused(
                                        new TaskLaunch.CredentialRefusal("example", true, null)),
                        ContractException.class);
        assertThat(refused).as("a locked vault must be a typed refusal").isNotNull();
        assertThat(refused.error())
                .as("unlocking is distinct from signing in")
                .isEqualTo("VaultLocked");
        assertThat(refused.parameters())
                .as("VaultLocked carries no guessed agent or sign-in")
                .isEmpty();
    }
}
