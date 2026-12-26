package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.account.HostVaultAccess;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Prevents a locked vault from sending its owner to replace an unread credential. */
class CredentialVaultReadinessTest {
    @TempDir private Path dir;

    private PoreloContext context() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                command -> 0);
    }

    private Credential credential() {
        return TestCredentials.of(
                "forge",
                "token",
                "https://forge.example.org",
                null,
                "git",
                Credential.Source.VAULT);
    }

    @Test
    void declaringACredentialIntoAShutVaultSendsItsOwnerToUnlockAndRecordsNothing() {
        final PoreloContext context = context();
        context.vault().write(Map.of(), "unit-test-passphrase".toCharArray());
        final var cli = PoreloCli.commandLine(context);
        final var errors = new java.io.StringWriter();
        cli.setErr(new java.io.PrintWriter(errors, true));

        assertThat(
                        cli.execute(
                                "credentials",
                                "declare",
                                "--id",
                                "forge",
                                "--instance",
                                "git@https://forge.example.org/",
                                "--holder",
                                "PERSON",
                                "--kind",
                                "token"))
                .as("nothing is stored into a shut vault")
                .isNotZero();
        assertThat(errors.toString())
                .as("unlock before deciding whether to store")
                .contains("VAULT_LOCKED")
                .contains("porelo vault unlock")
                .doesNotContain("porelo vault put");
        assertThat(context.credentialRegistry().all())
                .as("a record whose secret could not be stored is not recorded")
                .isEmpty();
    }

    @Test
    void aPassphraseVaultMustBeUnlockedBeforeTheCredentialCanBeJudged() throws Exception {
        final PoreloContext context = context();
        context.vault().write(Map.of(), "unit-test-passphrase".toCharArray());
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(credential());

        final var check =
                new NeedCredentials(context).checkGit("https://forge.example.org/repo.git");

        assertThat(check.outcome())
                .as("an unread vault proves no entry is missing")
                .isEqualTo(CredentialDeclarations.Outcome.VAULT_LOCKED);
        assertThat(check.storeArguments())
                .as("unlock before judging or replacing the credential")
                .containsExactly("porelo", "vault", "unlock");
        assertThat(declarations.wouldDeclare(credential()).storeArguments())
                .as("the proposed declaration has the same unlock action")
                .isEqualTo(check.storeArguments());
    }

    @Test
    void aHostVaultSendsThePersonToTheirClientComputer() throws Exception {
        final PoreloContext context =
                context()
                        .withHostVault(
                                new HostVaultAccess() {
                                    public void keep(byte[] share) {
                                        throw new AssertionError("no share is sent");
                                    }

                                    public boolean isOpen() {
                                        return false;
                                    }

                                    public byte[] share() {
                                        throw new AssertionError("no share is read");
                                    }

                                    public boolean forget() {
                                        throw new AssertionError("nothing is locked");
                                    }
                                });
        context.vault().write(Map.of(), new byte[32]);
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(credential());

        final var check =
                new NeedCredentials(context).checkGit("https://forge.example.org/repo.git");

        assertThat(check.outcome())
                .as("the owner's share is absent")
                .isEqualTo(CredentialDeclarations.Outcome.VAULT_LOCKED);
        assertThat(check.storeCommand())
                .as("the host cannot run an incomplete client command")
                .isEmpty();
        assertThat(check.detail())
                .as("a host vault cannot take a passphrase")
                .contains("client computer", "porelo host unlock", "--host-key", "--login");
    }
}
