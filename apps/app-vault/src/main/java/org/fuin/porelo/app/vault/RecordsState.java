package org.fuin.porelo.app.vault;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.jspecify.annotations.Nullable;

/**
 * What tells one state of the credential records' file from another without opening the vault.
 * Every sign-in writes it after the vault, so a broker sees that there may be a new one.
 *
 * @param modified When it was written, or {@code null} while it cannot be read.
 * @param size Its size.
 * @param fileKey The file itself, which each write replaces.
 */
public record RecordsState(@Nullable FileTime modified, long size, @Nullable Object fileKey) {

    /**
     * Reads the state now.
     *
     * @param context The machine.
     * @return The state.
     */
    static RecordsState of(final PoreloContext context) {
        try {
            final BasicFileAttributes now =
                    Files.readAttributes(
                            context.paths().vault().credentialRegistry(),
                            BasicFileAttributes.class);
            return new RecordsState(now.lastModifiedTime(), now.size(), now.fileKey());
        } catch (final IOException ex) {
            return new RecordsState(null, 0, null);
        }
    }

    /**
     * Says whether the records still hold one of this id, though not as the broker was given it.
     *
     * @param context The machine.
     * @param record The record the broker was started with.
     * @return Whether they do.
     * @throws IOException When they cannot be read.
     */
    public static boolean replaced(final PoreloContext context, final Credential record)
            throws IOException {
        return CredentialRegistry.read(context.paths().vault().credentialRegistry()).all().stream()
                .filter(each -> each.id().equals(record.id()))
                .anyMatch(each -> !each.checksum().equals(record.checksum()));
    }

    /**
     * Says that a new sign-in is one the running broker cannot take, and what takes it.
     *
     * @param provider The provider's name.
     * @return The reason a request, or a start in the running task, is refused for.
     */
    public static String notTaken(final String provider) {
        return "the credential for '"
                + provider
                + "' was stored again for another account or with another way to renew it, which a"
                + " running task does not take; stop the task with 'porelo task stop' and start it"
                + " again with 'porelo task start'";
    }
}
