package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.gate.PendingBundling;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.project.BackupDeleting;
import org.fuin.porelo.app.vault.CredentialDeclaring;
import org.fuin.porelo.app.vault.HostVaultSharing;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.NotAHostVaultException;
import org.fuin.porelo.vault.OtherVaultKeyException;
import org.fuin.porelo.vault.VaultException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** How the daemon says what its services refused or found, without a socket. */
class ServiceMappingTest {
    @TempDir Path dir;

    private PoreloContext context() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                args -> 0);
    }

    private static ContractException refused(Runnable call) {
        final Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(call::run);
        assertThat(thrown).isInstanceOf(ContractException.class);
        return (ContractException) thrown;
    }

    @Test
    void aBundleAnswersItsBytesAndSize() {
        final byte[] bytes = {1, 2, 3};

        assertThat(
                        GateMethods.pendingBundle(
                                        request -> new PendingBundling.Result(bytes, 3), "task")
                                .toDocument())
                .containsEntry("bundle", java.util.Base64.getEncoder().encodeToString(bytes))
                .containsEntry("bytes", 3L);
    }

    @Test
    void anOversizedBundleIsBundleTooLargeWithItsSizeAndTheLimit() {
        final ContractException ex =
                refused(
                        () ->
                                GateMethods.pendingBundle(
                                        request -> {
                                            throw new PendingBundling.TooLarge(
                                                    GitGate.BUNDLE_LIMIT + 1);
                                        },
                                        "task"));

        assertThat(ex.error()).isEqualTo("BundleTooLarge");
        assertThat(ex.parameters())
                .containsEntry("bytes", GitGate.BUNDLE_LIMIT + 1)
                .containsEntry("limit", GitGate.BUNDLE_LIMIT)
                .hasSize(2);
    }

    @Test
    void noScratchSpaceIsFailedWithTheCauseSaid() {
        final IOException cause = new IOException("no space left");
        final ContractException ex =
                refused(
                        () ->
                                GateMethods.pendingBundle(
                                        request -> {
                                            throw new PendingBundling.NoScratch(cause);
                                        },
                                        "task"));

        assertThat(ex.error()).isEqualTo("Failed");
        assertThat(ex.parameters())
                .containsEntry(
                        "message",
                        FileFailure.said(
                                "no scratch directory for the pending work's bundle", cause));
    }

    @Test
    void anyOtherFailureIsFailedAndNamesThePendingWork() {
        final IOException cause = new IOException("git failed");
        final ContractException ex =
                refused(
                        () ->
                                GateMethods.pendingBundle(
                                        request -> {
                                            throw cause;
                                        },
                                        "task"));

        assertThat(ex.error()).isEqualTo("Failed");
        assertThat(ex.parameters())
                .containsEntry(
                        "message",
                        FileFailure.said("the pending work of task cannot be bundled", cause));
    }

    @Test
    void aShareThatIsNotBase64IsFailedWithItsReason() {
        final ContractException ex =
                refused(
                        () ->
                                VaultMethods.keeping(
                                        () -> {
                                            throw new HostVaultSharing.InvalidShare();
                                        }));

        assertThat(ex.error()).isEqualTo("Failed");
        assertThat(ex.parameters()).containsEntry("message", "A share must be base64");
    }

    @Test
    void aVaultThatIsNotAHostVaultIsNotAHostVault() {
        final ContractException ex =
                refused(
                        () ->
                                VaultMethods.keeping(
                                        () -> {
                                            throw new NotAHostVaultException();
                                        }));

        assertThat(ex.error()).isEqualTo("NotAHostVault");
        assertThat(ex.parameters()).isEmpty();
    }

    @Test
    void aShareNoKeyslotTakesIsOtherVaultKey() {
        final ContractException ex =
                refused(
                        () ->
                                VaultMethods.keeping(
                                        () -> {
                                            throw new OtherVaultKeyException("no slot");
                                        }));

        assertThat(ex.error()).isEqualTo("OtherVaultKey");
        assertThat(ex.parameters()).isEmpty();
    }

    @Test
    void aVaultPathThatCannotBeReadIsTheOtherVaultRefusal() {
        assertThatThrownBy(
                        () ->
                                VaultMethods.keepHostVaultShare(
                                        context(),
                                        ContractCalls.read(
                                                org.fuin.porelo.contracts.daemon.vault
                                                                .KeepHostVaultShareRequest
                                                        ::read,
                                                Map.of("vault", "a\0b", "share", "AAAA"))))
                .isInstanceOf(VaultException.class)
                .hasMessageContaining("porelod owns a different vault");
    }

    @Test
    void theBuiltInProjectIsNotAllowedToBeRemoved() {
        final ContractException ex =
                refused(
                        () -> {
                            try {
                                ProjectMethods.removeProject(
                                        context(),
                                        org.fuin.porelo.contracts.daemon.projects
                                                .RemoveProjectRequest.builder()
                                                .name("default")
                                                .build());
                            } catch (IOException io) {
                                throw new UncheckedIOException(io);
                            }
                        });

        assertThat(ex.error()).isEqualTo("NotAllowed");
        assertThat(ex.parameters())
                .containsEntry("message", "'default' is always there and is never removed");
    }

    private static Map<String, Object> deleted(Exception failure, String detail) {
        return ProjectMethods.backupDeleted(
                        new BackupDeleting.Result(
                                BackupDeleting.Outcome.FAILED, false, 2, detail, failure))
                .toDocument();
    }

    @Test
    void aBackupFailureIsSaidAsTheFileFailure() {
        final IOException denied = new IOException("denied");

        assertThat(deleted(denied, "ignored"))
                .containsEntry("outcome", "FAILED")
                .containsEntry("fileRemoved", false)
                .containsEntry("refs", 2L)
                .containsEntry("detail", FileFailure.said("the backup cannot be removed", denied));
        assertThat(deleted(new UncheckedIOException(denied), "ignored"))
                .containsEntry("detail", FileFailure.said("the backup cannot be removed", denied));
        assertThat(deleted(new IllegalStateException("boom"), "ignored"))
                .containsEntry("detail", "boom");
    }

    @Test
    void aBackupWithoutAFailureKeepsTheServicesDetail() {
        assertThat(
                        ProjectMethods.backupDeleted(
                                        new BackupDeleting.Result(
                                                BackupDeleting.Outcome.NO_SUCH_BACKUP,
                                                false,
                                                0,
                                                "no backup of 'p' at /b",
                                                null))
                                .toDocument())
                .containsEntry("outcome", "NO_SUCH_BACKUP")
                .containsEntry("detail", "no backup of 'p' at /b");
    }

    private static CredentialDeclaring.Result declaration(boolean recorded) {
        return new CredentialDeclaring.Result(
                new org.fuin.porelo.core.credential.Credential(
                        "forge",
                        org.fuin.porelo.core.credential.Credential.Instance.at(
                                "git", "https://forge.example.org/"),
                        null,
                        new org.fuin.porelo.core.credential.Credential.Holder("PERSON", null),
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        org.fuin.porelo.core.credential.Credential.Source.VAULT,
                        null,
                        null,
                        false),
                "READY",
                "porelo credentials declare --id forge --instance git@https://forge.example.org/"
                        + " --holder PERSON --kind token",
                "",
                "the detail",
                false,
                recorded,
                null);
    }

    @Test
    void aDeclarationIsAnsweredWithItsRecordItsOutcomeAndTheCommandThatStoresIt() {
        final Map<String, Object> answer =
                ContractCalls.document(VaultMethods.declared(context(), declaration(false)));
        assertThat(answer)
                .containsEntry("outcome", "READY")
                .containsEntry("recorded", false)
                .containsEntry("storeStdin", "the secret alone");
        assertThat(answer.get("storeCommand"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .startsWith("porelo", "credentials", "declare");
        assertThat(ContractCalls.document(VaultMethods.declared(context(), declaration(true))))
                .containsEntry("recorded", true)
                .containsEntry("detail", "the detail");
    }
}
