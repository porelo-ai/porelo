package org.fuin.porelo.app.vault;

import java.util.Locale;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code CredentialDeclare} asks: the readable half of a credential, never its
 * value.
 *
 * @param id The record's id.
 * @param instance The adapter's instance.
 * @param exception The service it is narrowed to, or {@code null} for none.
 * @param holder Whose it is.
 * @param account The account's login, or {@code null}: absent or empty.
 * @param kind The credential's kind.
 * @param parameters Its parameters, or {@code null} when none were sent.
 * @param source Where its value lives as sent, or {@code null} for the vault: absent or empty.
 * @param location Where a file or variable holds it, or {@code null}: absent or blank.
 * @param fromFile A file to take the record from, or {@code null}: absent or empty.
 * @param dryRun Whether only to say what would be recorded.
 */
public record CredentialDeclareRequest(
        String id,
        CredentialInstance instance,
        @Nullable CredentialScope exception,
        CredentialHolder holder,
        @Nullable String account,
        String kind,
        @Nullable Map<String, String> parameters,
        @Nullable String source,
        @Nullable String location,
        @Nullable String fromFile,
        @Nullable Boolean dryRun) {

    /** Why a source is refused. */
    static final String SOURCES = "source is VAULT, FILE, ENVIRONMENT or AGENT";

    /**
     * Reads a call, refusing a field that is missing or of another type first, in the order source,
     * instance, exception, parameters, holder, then the rest; then checks the source, the instance
     * and the holder in that order, which is the order their refusals answer in.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming the first field that is missing or of another type.
     * @throws CredentialException For a source, instance or holder no credential can have.
     */
    public static CredentialDeclareRequest from(final Map<String, Object> fields) {
        final String source = RequestFields.empty(fields, "source");
        final CredentialInstance instance =
                RequestFields.object(fields, "instance", CredentialInstance::read);
        final CredentialScope exception =
                RequestFields.optionalObject(fields, "exception", CredentialScope::read);
        final Map<String, String> parameters = RequestFields.optionalTexts(fields, "parameters");
        final CredentialHolder holder =
                RequestFields.object(fields, "holder", CredentialHolder::read);
        final CredentialDeclareRequest read =
                new CredentialDeclareRequest(
                        RequestFields.text(fields, "id"),
                        instance,
                        exception,
                        holder,
                        RequestFields.empty(fields, "account"),
                        RequestFields.text(fields, "kind"),
                        parameters,
                        source,
                        RequestFields.absent(fields, "location"),
                        RequestFields.empty(fields, "fromFile"),
                        RequestFields.optionalFlag(fields, "dryRun"));
        sourceOf(read.source());
        read.instance().credential();
        read.holder().credential();
        return read;
    }

    private static Credential.Source sourceOf(final @Nullable String source) {
        try {
            return source == null
                    ? Credential.Source.VAULT
                    : Credential.Source.valueOf(source.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new CredentialException(SOURCES);
        }
    }

    /**
     * Returns the credential the call proposes.
     *
     * @return It.
     * @throws org.fuin.porelo.core.credential.CredentialRefusal For an id or kind the record cannot
     *     hold, and the record's other refusals.
     * @throws CredentialException For a record that does not hold together.
     */
    public Credential credential() {
        return new Credential(
                id,
                instance.credential(),
                exception == null ? null : exception.credential(),
                holder.credential(),
                account == null ? null : new Credential.Account(null, account),
                kind,
                parameters == null ? Map.of() : parameters,
                Map.of(),
                sourceOf(source),
                location,
                null,
                false);
    }

    /**
     * Where the value lives, as the call named it.
     *
     * @return The source as sent, or {@code VAULT} when none was.
     */
    public String sourceNamed() {
        return source == null ? Credential.Source.VAULT.name() : source;
    }

    /**
     * The file to take the record from.
     *
     * @return It, "" for none.
     */
    public String file() {
        return fromFile == null ? "" : fromFile;
    }

    /**
     * Whether the call only asks what would be recorded.
     *
     * @return True only for a dryRun sent as {@code true}.
     */
    public boolean dry() {
        return Boolean.TRUE.equals(dryRun);
    }
}
