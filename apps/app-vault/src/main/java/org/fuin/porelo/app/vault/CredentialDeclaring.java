package org.fuin.porelo.app.vault;

import java.io.IOException;
import org.fuin.porelo.app.account.CredentialWords;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.jspecify.annotations.Nullable;

/**
 * Declares a credential whose value is already somewhere, or says what would happen without
 * writing.
 *
 * <p>No secret passes through here: a value still to be stored records nothing and answers with the
 * command that reads it on standard input.
 */
public final class CredentialDeclaring {
    /** The declaration, optional local source file and preview choice. */
    public record Request(Credential credential, String fromFile, boolean dryRun) {}

    /**
     * The declaration's state and the local action for supplying its value.
     *
     * @param record The record as it was or would be written, or the one proposed when refused.
     * @param outcome READY, MISSING_VALUE or the refusal's outcome name.
     * @param storeCommand The command that stores the value, or the empty string.
     * @param identity What the instance answered for the account, or the empty string.
     * @param detail One sentence for a person.
     * @param replaced Whether this replaced the record of the same id.
     * @param recorded Whether anything was written.
     * @param collidesWith The id of the colliding record, or {@code null}.
     */
    public record Result(
            Credential record,
            String outcome,
            String storeCommand,
            String identity,
            String detail,
            boolean replaced,
            boolean recorded,
            @Nullable String collidesWith) {}

    private final CredentialDeclarations declarations;

    /** Uses the machine's declarations and what its adapters answer. */
    public CredentialDeclaring(PoreloContext context) {
        this(new CredentialDeclarations(context));
    }

    /** Uses given declarations, whose account question a test may replace. */
    public CredentialDeclaring(CredentialDeclarations declarations) {
        this.declarations = declarations;
    }

    /** Previews without writing, or records one declaration whose value is already there. */
    public Result declare(Request request) throws IOException {
        final Credential proposed = request.credential();
        final String fromFile = request.fromFile().isEmpty() ? null : request.fromFile();
        try {
            final CredentialDeclarations.Stored stored =
                    declarations.store(proposed, null, request.dryRun());
            final String command =
                    stored.storeCommand().isEmpty()
                            ? ""
                            : CredentialWords.storeCommandFor(proposed, fromFile);
            return new Result(
                    stored.record(),
                    stored.outcome(),
                    command,
                    stored.identity(),
                    stored.detail(),
                    stored.replaced(),
                    stored.recorded(),
                    stored.collidesWith());
        } catch (CredentialRefusal refusal) {
            return new Result(
                    proposed,
                    refusal.outcome(),
                    "",
                    refusal.identity() == null ? "" : refusal.identity(),
                    String.valueOf(refusal.getMessage()),
                    false,
                    false,
                    refusal.collidesWith());
        }
    }
}
