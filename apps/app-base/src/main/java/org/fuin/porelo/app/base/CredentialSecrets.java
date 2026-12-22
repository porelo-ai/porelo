package org.fuin.porelo.app.base;

import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.app.kernel.VaultNames;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialFieldsChanged;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.vault.VaultEntry;

/** The only release of a credential's vault value checks its readable fields first. */
public final class CredentialSecrets {
    /** The checksum setting is versioned by the canonical document it hashes. */
    public static final String CHECKSUM = "credential_sha256";

    /** Carries the readable fields with an encrypted entry between vaults. */
    public static final String RECORD = "credential_record";

    /** The part of a renewable token's secret that is the token a use presents. */
    public static final String TOKEN = "token";

    /** The part of a renewable token's secret that renews it. */
    public static final String REFRESH_TOKEN = "refresh_token";

    /**
     * The part of a renewable token's secret that says when the token ends, an RFC 3339 instant.
     */
    public static final String EXPIRES_AT = "expires_at";

    private CredentialSecrets() {}

    /**
     * Tells whether a bound entry holds named parts rather than one value.
     *
     * @param entry What the vault holds for a record.
     * @return Whether its secret is parts.
     */
    public static boolean isParts(VaultEntry entry) {
        return "parts".equals(entry.settings().get("secret_form"));
    }

    /**
     * Reads the parts of a bound entry.
     *
     * @param entry What the vault holds for a record, in the form of parts.
     * @return The parts by name.
     * @throws CredentialRefusal When the entry holds no parts.
     */
    public static Map<String, String> parts(VaultEntry entry) {
        if (!isParts(entry))
            throw new CredentialRefusal("MISSING_VALUE", "the secret is one value, not parts");
        return org.fuin.porelo.core.credential.CredentialRegistry.values(
                Json.parseExact(entry.value()));
    }

    /**
     * Returns the token a use presents: the value of a one-value secret, the {@value #TOKEN} part
     * of parts. Nothing else of the parts leaves.
     *
     * @param entry What the vault holds for a record.
     * @return The token.
     * @throws CredentialRefusal When parts hold no token.
     */
    public static String token(VaultEntry entry) {
        if (!isParts(entry)) return entry.value();
        final String token = parts(entry).get(TOKEN);
        if (token == null || token.isBlank())
            throw new CredentialRefusal("MISSING_VALUE", "the secret holds no " + TOKEN + " part");
        return token;
    }

    /** Binds a scalar or named secret parts to the record. */
    public static VaultEntry bind(Credential credential, Object secret) {
        final boolean parts = secret instanceof Map<?, ?>;
        if (!(secret instanceof String) && !parts)
            throw new CredentialRefusal(
                    "KIND_REFUSED", "a secret is one value or named string parts");
        if (parts) org.fuin.porelo.core.credential.CredentialRegistry.values(secret);
        final String value = parts ? Json.write(secret) : (String) secret;
        if (value.isBlank()) throw new CredentialRefusal("MISSING_VALUE", "the secret is empty");
        if ("basic".equals(credential.kind())
                && (parts || value.contains(":") || value.contains("\n") || value.contains("\r"))) {
            throw new CredentialRefusal(
                    "KIND_REFUSED", "basic stores a password alone; its login belongs in account");
        }
        return new VaultEntry(
                value,
                credential.kind(),
                Map.of(
                        CHECKSUM,
                        credential.checksum(),
                        RECORD,
                        Json.write(credential.asMap()),
                        "secret_form",
                        parts ? "parts" : "value"));
    }

    /** Checks the binding before giving out any value or secret parts. */
    public static VaultEntry release(Credential credential, VaultEntry entry) {
        if (!credential.checksum().equals(entry.settings().get(CHECKSUM)))
            throw new CredentialFieldsChanged(credential.id());
        return entry;
    }

    /**
     * Presents the vault's plain entries to the readers that list or choose a credential by name.
     *
     * <p>A credential record's secret is not among them, whatever its id: the two name spaces stay
     * apart, so a plain entry named like a record id is never read as that record's secret and a
     * record's secret never replaces a plain entry. The secret is reached through {@link
     * #secret(Map, Credential)} alone.
     */
    public static Map<String, VaultEntry> readable(Map<String, VaultEntry> entries) {
        return VaultNames.credentialsOnly(entries);
    }

    /**
     * Returns the secret a record's binding allows, or nothing when the vault holds none.
     *
     * @param entries Everything the vault holds.
     * @param credential The record.
     * @return The entry stored under the record's reserved name, once its binding is checked.
     * @throws CredentialFieldsChanged If the record's fields differ from those the secret was
     *     stored for.
     */
    public static Optional<VaultEntry> secret(
            Map<String, VaultEntry> entries, Credential credential) {
        if (credential.source() != Credential.Source.VAULT) return Optional.empty();
        final VaultEntry entry = entries.get(credential.vaultName());
        return entry == null ? Optional.empty() : Optional.of(release(credential, entry));
    }
}
