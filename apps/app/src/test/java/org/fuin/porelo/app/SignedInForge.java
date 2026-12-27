package org.fuin.porelo.app;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.RecordLending;
import org.fuin.porelo.app.account.RecordLoan;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialSeams;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.jspecify.annotations.Nullable;

/** A person signed in at a forge: an account with an open vault, its records and the adapter. */
public final class SignedInForge {

    /** The instance a run names. */
    public static final String INSTANCE = "forge-a@https://forge.example/";

    /** The token the sign-in was granted. */
    public static final String TOKEN = "real-sign-in-marker";

    /** The token another account's sign-in was granted. */
    public static final String OTHER_TOKEN = "other-sign-in-marker";

    /** The refresh token beside it. */
    public static final String REFRESH = "real-refresh-marker";

    private static final char[] PASSPHRASE = "test passphrase".toCharArray();

    private final PoreloContext context;

    /**
     * Opens an account whose vault is empty.
     *
     * @param dir Its home.
     */
    public SignedInForge(final Path dir) {
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(TaskProcessFixture.inside(dir)::apply, dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN)
                        .asking(prompt -> PASSPHRASE.clone());
        context.vault().write(Map.of(), PASSPHRASE);
        context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
    }

    /** Returns the account. */
    public PoreloContext context() {
        return context;
    }

    /** Returns what lends its records, with the adapter's description given. */
    public RecordLending lending() {
        return lending(List.of(adapter("forge-a", true, true)));
    }

    /** Returns what lends its records, with the given adapters installed. */
    public RecordLending lending(final List<ForgeAdapters.Described> adapters) {
        final RecordLending.Parts parts = RecordLending.Parts.of(context);
        return new RecordLending(
                new RecordLending.Parts(
                        parts.records(),
                        () -> adapters,
                        parts.opener(),
                        parts.secrets(),
                        parts.unlock()));
    }

    /**
     * Describes a forge's adapter.
     *
     * @param name Its name.
     * @param serves Whether it offers what a record is lent for.
     * @param paired Whether it names the API host of the forge.
     * @return The row.
     */
    public static ForgeAdapters.Described adapter(
            final String name, final boolean serves, final boolean paired) {
        final AdapterDescription description =
                new AdapterDescription(
                        name,
                        serves
                                ? List.of(
                                        new AdapterDescription.Service(
                                                RecordLoan.SERVICE,
                                                "example",
                                                1,
                                                List.of(RecordLoan.FUNCTION, "comment"),
                                                List.of("token")))
                                : List.of(),
                        List.of(),
                        new ForgeFacts(
                                List.of(),
                                paired
                                        ? List.of(
                                                new ForgeFacts.ApiAlias(
                                                        "forge.example", "api.forge.example"))
                                        : List.of(),
                                null,
                                null,
                                List.of(),
                                null,
                                null,
                                null,
                                null,
                                null));
        return new ForgeAdapters.Described(name, false, description, null);
    }

    /** A record as a sign-in makes it, for the whole instance. */
    public static Credential record(final String id, final String address) {
        return record(id, address, null, "robin");
    }

    /** A record as a sign-in makes it, whose token is renewed at the address given. */
    public static Credential renewedAt(final String id, final String tokenUrl) {
        return record(id, "https://forge.example/", null, "robin", tokenUrl);
    }

    /** A record as a sign-in makes it, for a scope and an account. */
    public static Credential record(
            final String id,
            final String address,
            final Credential.@Nullable Scope scope,
            final String login) {
        return record(id, address, scope, login, "https://forge.example/token");
    }

    private static Credential record(
            final String id,
            final String address,
            final Credential.@Nullable Scope scope,
            final String login,
            final String tokenUrl) {
        return new Credential(
                id,
                Credential.Instance.at("forge-a", address),
                scope,
                NeedCredentials.PERSON,
                new Credential.Account("78", login),
                "token",
                Map.of(Credential.CLIENT_ID, "registered-client", Credential.TOKEN_URL, tokenUrl),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                true);
    }

    /** Writes a record alone; one of its id is replaced and the secret stays as it was. */
    public void recorded(final Credential record) throws IOException {
        CredentialSeams.recordOnly(new CredentialDeclarations(context), record);
    }

    /** Signs in: the record and its secret, bound to it. */
    public Credential signedIn(final Credential record) throws IOException {
        return signedIn(record, TOKEN, Instant.now().plusSeconds(3600));
    }

    /** Signs in as another account, whose token is {@link #OTHER_TOKEN}, under a record's id. */
    public Credential signedInAsAnother(final String id) throws IOException {
        return signedIn(
                record(id, "https://forge.example/", null, "someone"),
                OTHER_TOKEN,
                Instant.now().plusSeconds(3600));
    }

    /** Signs in with the token and its end given. */
    public Credential signedIn(final Credential record, final String token, final Instant ends)
            throws IOException {
        recorded(record);
        context.vault()
                .update(
                        VaultFile.Opener.passphrase(PASSPHRASE.clone()),
                        entries -> {
                            entries.put(
                                    record.vaultName(),
                                    CredentialSecrets.bind(
                                            record,
                                            Map.of(
                                                    CredentialSecrets.TOKEN,
                                                    token,
                                                    CredentialSecrets.REFRESH_TOKEN,
                                                    REFRESH,
                                                    CredentialSecrets.EXPIRES_AT,
                                                    ends.toString())));
                            return entries;
                        });
        return record;
    }

    /** Stores a plain vault entry. */
    public void entry(final String name, final String value) {
        context.vault()
                .update(
                        VaultFile.Opener.passphrase(PASSPHRASE.clone()),
                        entries -> {
                            entries.put(name, org.fuin.porelo.vault.VaultEntry.of(value));
                            return entries;
                        });
    }

    /** Forgets every record; the secrets stay in the vault. */
    public void forgetRecords() throws IOException {
        java.nio.file.Files.delete(context.paths().vault().credentialRegistry());
    }
}
