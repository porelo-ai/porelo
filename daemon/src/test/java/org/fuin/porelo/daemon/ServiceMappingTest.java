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
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.gate.GitGate;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.NotAHostVaultException;
import org.fuin.porelo.vault.OtherVaultKeyException;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** How the daemon says what its services refused or found, without a socket. */
class ServiceMappingTest {
    private static final String API = "org.fuin.porelo.Tasks1.";

    @TempDir Path dir;

    private PoreloContext context() {
        return new PoreloContext(
                new FakeCommandRunner(),
                new PoreloPaths(XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                args -> 0);
    }

    private static VarlinkException refused(Runnable call) {
        final Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(call::run);
        assertThat(thrown).isInstanceOf(VarlinkException.class);
        return (VarlinkException) thrown;
    }

    @Test
    void aBundleAnswersItsBytesAndSize() {
        final byte[] bytes = {1, 2, 3};

        assertThat(
                        GateMethods.pendingBundle(
                                request -> new PendingBundling.Result(bytes, 3), "task"))
                .containsEntry("bundle", java.util.Base64.getEncoder().encodeToString(bytes))
                .containsEntry("bytes", 3L);
    }

    @Test
    void anOversizedBundleIsBundleTooLargeWithItsSizeAndTheLimit() {
        final VarlinkException ex =
                refused(
                        () ->
                                GateMethods.pendingBundle(
                                        request -> {
                                            throw new PendingBundling.TooLarge(
                                                    GitGate.BUNDLE_LIMIT + 1);
                                        },
                                        "task"));

        assertThat(ex.getErrorName()).isEqualTo(API + "BundleTooLarge");
        assertThat(ex.getParameters())
                .containsEntry("bytes", GitGate.BUNDLE_LIMIT + 1)
                .containsEntry("limit", GitGate.BUNDLE_LIMIT)
                .hasSize(2);
    }

    @Test
    void noScratchSpaceIsFailedWithTheCauseSaid() {
        final IOException cause = new IOException("no space left");
        final VarlinkException ex =
                refused(
                        () ->
                                GateMethods.pendingBundle(
                                        request -> {
                                            throw new PendingBundling.NoScratch(cause);
                                        },
                                        "task"));

        assertThat(ex.getErrorName()).isEqualTo(API + "Failed");
        assertThat(ex.getParameters())
                .containsEntry(
                        "message",
                        FileFailure.said(
                                "no scratch directory for the pending work's bundle", cause));
    }

    @Test
    void anyOtherFailureIsFailedAndNamesThePendingWork() {
        final IOException cause = new IOException("git failed");
        final VarlinkException ex =
                refused(
                        () ->
                                GateMethods.pendingBundle(
                                        request -> {
                                            throw cause;
                                        },
                                        "task"));

        assertThat(ex.getErrorName()).isEqualTo(API + "Failed");
        assertThat(ex.getParameters())
                .containsEntry(
                        "message",
                        FileFailure.said("the pending work of task cannot be bundled", cause));
    }

    @Test
    void aShareThatIsNotBase64IsFailedWithItsReason() {
        final VarlinkException ex =
                refused(
                        () ->
                                VaultMethods.keeping(
                                        () -> {
                                            throw new HostVaultSharing.InvalidShare();
                                        }));

        assertThat(ex.getErrorName()).isEqualTo(API + "Failed");
        assertThat(ex.getParameters()).containsEntry("message", "A share must be base64");
    }

    @Test
    void aVaultThatIsNotAHostVaultIsNotAHostVault() {
        final VarlinkException ex =
                refused(
                        () ->
                                VaultMethods.keeping(
                                        () -> {
                                            throw new NotAHostVaultException();
                                        }));

        assertThat(ex.getErrorName()).isEqualTo(API + "NotAHostVault");
        assertThat(ex.getParameters()).isEmpty();
    }

    @Test
    void aShareNoKeyslotTakesIsOtherVaultKey() {
        final VarlinkException ex =
                refused(
                        () ->
                                VaultMethods.keeping(
                                        () -> {
                                            throw new OtherVaultKeyException("no slot");
                                        }));

        assertThat(ex.getErrorName()).isEqualTo(API + "OtherVaultKey");
        assertThat(ex.getParameters()).isEmpty();
    }

    @Test
    void aVaultPathThatCannotBeReadIsTheOtherVaultRefusal() {
        assertThatThrownBy(
                        () ->
                                VaultMethods.keepHostVaultShare(
                                        context(),
                                        org.fuin.porelo.app.vault.KeepHostVaultShareRequest.from(
                                                Map.of("vault", "a\0b", "share", "AAAA"))))
                .isInstanceOf(VaultException.class)
                .hasMessageContaining("porelod owns a different vault");
    }

    @Test
    void theBuiltInProjectIsNotAllowedToBeRemoved() {
        final VarlinkException ex =
                refused(
                        () -> {
                            try {
                                ProjectMethods.removeProject(
                                        context(),
                                        org.fuin.porelo.app.project.RemoveProjectRequest.from(
                                                Map.of("name", "default")));
                            } catch (IOException io) {
                                throw new UncheckedIOException(io);
                            }
                        });

        assertThat(ex.getErrorName()).isEqualTo(API + "NotAllowed");
        assertThat(ex.getParameters())
                .containsEntry("message", "'default' is always there and is never removed");
    }

    private static Map<String, Object> deleted(Exception failure, String detail) {
        return ProjectMethods.backupDeleted(
                new BackupDeleting.Result(
                        BackupDeleting.Outcome.FAILED, false, 2, detail, failure));
    }

    @Test
    void aBackupFailureIsSaidAsTheFileFailure() {
        final IOException denied = new IOException("denied");

        assertThat(deleted(denied, "ignored"))
                .containsEntry("outcome", "FAILED")
                .containsEntry("fileRemoved", false)
                .containsEntry("refs", 2)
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
                                        null)))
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
        final Map<String, Object> answer = VaultMethods.declared(context(), declaration(false));
        assertThat(answer)
                .containsEntry("outcome", "READY")
                .containsEntry("recorded", false)
                .containsEntry("storeStdin", "the secret alone");
        assertThat(answer.get("storeCommand"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .startsWith("porelo", "credentials", "declare");
        assertThat(VaultMethods.declared(context(), declaration(true)))
                .containsEntry("recorded", true)
                .containsEntry("detail", "the detail");
    }
}
