package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What this machine is configured to connect out with.
 *
 * <p><strong>The point of the file is what it can answer with the vault shut.</strong> A machine
 * whose only record of a credential is the credential itself cannot tell "a credential for this
 * host is configured, unlock the vault" from "nothing is configured, store one" - and those two
 * send a person to opposite places.
 */
class CredentialDeclarationsTest {

    private Path root;

    private PoreloContext context(final Path dir) {
        root = dir;
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                new FakeCommandRunner(), new PoreloPaths(xdg, dir.resolve("bin")), arguments -> 0);
    }

    @Test
    void writesARecordAndReadsItBack(@TempDir final Path dir) throws IOException {

        final PoreloContext context = context(dir);
        final CredentialDeclarations declarations = new CredentialDeclarations(context);

        declarations.recordOnly(
                TestCredentials.of(
                        "forge-work",
                        "ssh-key",
                        "ssh://forge.example",
                        null,
                        "git",
                        Credential.Source.VAULT));

        // Through the reader, not through the object it was given: the file is the interface.
        final Credential read =
                new NeedCredentials(context).git("git@forge.example:acme/x.git", null);
        assertThat(read).isNotNull();
        assertThat(read.id()).isEqualTo("forge-work");
        assertThat(read.kind()).isEqualTo("ssh-key");
        // git@host:path and ssh://host/path are one destination written two ways.
        assertThat(read.prefix()).isEqualTo("ssh://forge.example/");
    }

    @Test
    void aBackslashOrAQuoteInAValueLosesNoOtherDeclaration(@TempDir final Path dir)
            throws IOException {

        // A file that cannot be read is read as no declarations, so the next one written kept only
        // itself: a domain user 'CORP\jdoe' took every other record with it.
        final PoreloContext context = context(dir);
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(
                TestCredentials.of(
                        "forge",
                        "basic",
                        "https://forge.corp.example",
                        "CORP\\jdoe",
                        "git",
                        Credential.Source.VAULT));
        declarations.recordOnly(
                TestCredentials.of(
                        "quoted-name",
                        "token",
                        "https://other.example",
                        null,
                        "git",
                        Credential.Source.VAULT));
        declarations.recordOnly(
                TestCredentials.of(
                        "forge-work",
                        "ssh-key",
                        "ssh://forge.example",
                        null,
                        "git",
                        Credential.Source.VAULT));

        assertThat(context.credentialRegistry().all())
                .as("every record, through the reader")
                .extracting(Credential::id)
                .containsExactly("forge", "quoted-name", "forge-work");
        final Credential forge =
                new NeedCredentials(context).git("https://forge.corp.example/x.git", null);
        assertThat(forge).isNotNull();
        assertThat(forge.login()).as("the user as it was given").isEqualTo("CORP\\jdoe");
    }

    @Test
    void aFileThatCannotBeReadIsRefusedRatherThanWrittenOver(@TempDir final Path dir)
            throws IOException {

        // A lookup reads such a file as no declarations; a declaration that wrote it back from that
        // kept only itself, and a typo made by hand lost every record in the file.
        final PoreloContext context = context(dir);
        final Path file = context.paths().vault().credentialRegistry();
        Files.createDirectories(file.getParent());
        final String typed =
                """
                credentials:
                  - match: "https://forge.corp.example"
                    kind: token
                    vault: "forge
                """;
        Files.writeString(file, typed, StandardCharsets.UTF_8);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                new CredentialDeclarations(context)
                                        .recordOnly(
                                                TestCredentials.of(
                                                        "forge-work",
                                                        "ssh-key",
                                                        "ssh://forge.example",
                                                        null,
                                                        "git",
                                                        Credential.Source.VAULT)))
                .as("refused, naming the file")
                .isInstanceOf(org.fuin.porelo.core.credential.CredentialException.class)
                .hasMessageContaining(file.toString());
        assertThat(Files.readString(file, StandardCharsets.UTF_8))
                .as("the file as the person left it")
                .isEqualTo(typed);
    }

    @Test
    void theLongestMatchWins(@TempDir final Path dir) throws IOException {

        // One credential for a forge and another for one group on it, without an ordering rule
        // nobody can remember.
        final PoreloContext context = context(dir);
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(
                TestCredentials.of(
                        "forge",
                        "token",
                        "https://forge-b.example",
                        null,
                        "git",
                        Credential.Source.VAULT));
        declarations.recordOnly(
                TestCredentials.of(
                        "acme-only",
                        "token",
                        "https://forge-b.example/acme/",
                        null,
                        "git",
                        Credential.Source.VAULT));

        assertThat(
                        new NeedCredentials(context)
                                .git("https://forge-b.example/acme/x.git", null)
                                .id())
                .isEqualTo("acme-only");
        assertThat(
                        new NeedCredentials(context)
                                .git("https://forge-b.example/other/x.git", null)
                                .id())
                .isEqualTo("forge");
    }

    @Test
    void aKeyInTheUsersOwnDirectoryIsUsedWhereItIs(@TempDir final Path dir) throws IOException {

        // The case the operator named: somebody on their own computer has a key in ~/.ssh and no
        // wish to keep a second copy in a vault. It is READY, and it is not protected - both facts,
        // neither of them a refusal.
        final PoreloContext context = context(dir);
        final Path key = dir.resolve("id_ed25519");
        Files.writeString(key, "-----BEGIN OPENSSH PRIVATE KEY-----\n", StandardCharsets.UTF_8);
        new CredentialDeclarations(context)
                .recordOnly(
                        TestCredentials.of(
                                key.toString(),
                                "ssh-key",
                                "ssh://forge.example",
                                null,
                                "git",
                                Credential.Source.FILE));

        final CredentialDeclarations.Check check =
                new NeedCredentials(context).checkGit("git@forge.example:acme/x.git");

        assertThat(check.outcome()).isEqualTo(CredentialDeclarations.Outcome.READY);
        assertThat(check.credential().protectedHere()).isFalse();
        assertThat(check.detail()).contains("does not protect it");
        // And nothing is offered to store: telling somebody to store it would be telling them to
        // make the copy this record exists to avoid.
        assertThat(check.storeCommand()).isEmpty();
    }

    @Test
    void aDeclaredValueThatIsGoneIsNotTheSameAsNoneDeclared(@TempDir final Path dir)
            throws IOException {

        final PoreloContext context = context(dir);
        new CredentialDeclarations(context)
                .recordOnly(
                        TestCredentials.of(
                                dir.resolve("went-away").toString(),
                                "ssh-key",
                                "ssh://forge.example",
                                null,
                                "git",
                                Credential.Source.FILE));

        final CredentialDeclarations.Check check =
                new NeedCredentials(context).checkGit("git@forge.example:acme/x.git");

        assertThat(check.outcome()).isEqualTo(CredentialDeclarations.Outcome.MISSING_VALUE);
        assertThat(check.detail()).contains("cannot be read");
    }

    @Test
    void aPathOnThisMachineNeedsNothingAndIsToldSo(@TempDir final Path dir) {

        // Offering to store a credential for a directory would waste somebody's afternoon.
        final CredentialDeclarations.Check check =
                new NeedCredentials(context(dir)).checkGit(dir.toString());

        assertThat(check.outcome()).isEqualTo(CredentialDeclarations.Outcome.NOT_NEEDED);
        assertThat(check.storeCommand()).isEmpty();
    }

    @Test
    void forgettingARecordLeavesTheSecretAndSaysSo(@TempDir final Path dir) throws IOException {

        final PoreloContext context = context(dir);
        new CredentialDeclarations(context)
                .recordOnly(
                        TestCredentials.of(
                                "forge-work",
                                "ssh-key",
                                "ssh://forge.example",
                                null,
                                "git",
                                Credential.Source.VAULT));

        final String left = new CredentialDeclarations(context).forget("forge-work");

        assertThat(left).contains("still in the vault").contains("forge-work");
        assertThat(new NeedCredentials(context).git("git@forge.example:acme/x.git", null)).isNull();
        // Forgetting one that was never there is not an error, and says nothing was forgotten.
        assertThat(new CredentialDeclarations(context).forget("forge-work")).isNull();
    }

    @Test
    void anExpiredTokenIsRefusedHereRatherThanByTheForge(@TempDir final Path dir)
            throws IOException {

        // A 401 from a forge reads like a revoked account. This machine knows better and says so.
        final PoreloContext context = context(dir);
        new CredentialDeclarations(context)
                .recordOnly(
                        TestCredentials.of(
                                "oauth-token",
                                "token",
                                "https://forge.example",
                                null,
                                "git",
                                Credential.Source.VAULT,
                                "2020-01-01T00:00:00Z"));

        final CredentialDeclarations.Check check =
                new NeedCredentials(context).checkGit("https://forge.example/x.git");

        assertThat(check.outcome()).isEqualTo(CredentialDeclarations.Outcome.EXPIRED);
        assertThat(check.detail()).contains("nothing here can renew it without you");
    }

    @Test
    void anIdIsNeverMadeFromTheOtherFields(@TempDir final Path dir) {

        // The person names a credential; a blank id used to be filled in from the destination.
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                TestCredentials.of(
                                        "",
                                        "token",
                                        "https://forge.invalid/",
                                        null,
                                        "git",
                                        Credential.Source.VAULT))
                .as("a record without a given name is refused by its outcome")
                .isInstanceOfSatisfying(
                        org.fuin.porelo.core.credential.CredentialRefusal.class,
                        refusal -> assertThat(refusal.outcome()).isEqualTo("ID_INVALID"));
    }

    @Test
    void refusesToRecordADestinationWithNoHost() {

        // Nothing to say where the secret goes, and a path on this machine is nothing anything
        // connects to: no credential would ever be read for it.
        for (final String path : new String[] {"/a/path", "/home/me/git/acme"}) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () ->
                                    TestCredentials.of(
                                            "k",
                                            "ssh-key",
                                            path,
                                            null,
                                            "git",
                                            Credential.Source.FILE))
                    .as("an address needs a scheme and a host: %s", path)
                    .isInstanceOf(org.fuin.porelo.core.credential.CredentialException.class)
                    .hasMessageContaining("instance needs an address");
        }
    }

    @Test
    void refusesAKindThatCannotOpenThatDestination(@TempDir final Path dir) throws IOException {

        // git over https never asks an ssh agent anything, and an ssh destination never asks for a
        // password - so these records could only ever fail, at the moment somebody is trying to get
        // work done. The machine judges it, because an interface has no business working out which
        // combinations are possible.
        final Path key = dir.resolve("key");
        Files.writeString(key, "marker");
        final CredentialDeclarations declarations = new CredentialDeclarations(context(dir));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                declarations.store(
                                        TestCredentials.of(
                                                key.toString(),
                                                "ssh-key",
                                                "https://forge.example/acme/",
                                                null,
                                                "git",
                                                Credential.Source.FILE),
                                        null,
                                        true))
                .isInstanceOf(org.fuin.porelo.core.credential.CredentialRefusal.class)
                .hasMessageContaining("git over SSH needs ssh-key")
                .hasMessageContaining("HTTPS needs a token or basic");

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                declarations.store(
                                        TestCredentials.of(
                                                key.toString(),
                                                "token",
                                                "ssh://forge.example",
                                                null,
                                                "git",
                                                Credential.Source.FILE),
                                        null,
                                        true))
                .isInstanceOf(org.fuin.porelo.core.credential.CredentialRefusal.class)
                .hasMessageContaining("git over SSH needs ssh-key");
    }

    /** A context whose vault holds these entries, opened as a typed passphrase opens it. */
    private PoreloContext holding(final Path dir, final java.util.Map<String, VaultEntry> entries) {
        final char[] passphrase = "test-passphrase".toCharArray();
        final PoreloContext writing = context(dir).asking(prompt -> passphrase.clone());
        writing.vault().write(entries, passphrase);
        assertThat(writing.openerAsking(false, new PrintWriter(Writer.nullWriter())))
                .as("the fixture opens its own vault")
                .isPresent();
        return context(dir);
    }

    @Test
    void aFragmentBeforeAnAtNamesNoOtherHostsToken(@TempDir final Path dir) {
        // git connects to evil.example; read past the '#', this address took forge.example's token.
        final PoreloContext context =
                holding(
                        dir,
                        java.util.Map.of(
                                "git.token.forge.example", VaultEntry.of("forge-test-value"),
                                "git.token", VaultEntry.of("plain-test-value")));

        final CredentialDeclarations.Check check =
                new NeedCredentials(context).checkGit("https://evil.example#@forge.example/x");

        assertThat(check.outcome())
                .as("neither forge.example's token nor the plain one reaches evil.example")
                .isNotEqualTo(CredentialDeclarations.Outcome.READY);
        assertThat(check.credential()).as("no entry is chosen for it").isNull();
    }

    @Test
    void anSshAddressItsReadersTakeForTwoHostsIsReachedByNoKey(@TempDir final Path dir) {
        // ssh connects to forge.example; a key chosen for evil.example would be offered there.
        final PoreloContext context =
                holding(
                        dir,
                        java.util.Map.of(
                                "git.ssh.evil.example", VaultEntry.of("evil-test-value"),
                                "git.ssh.forge.example", VaultEntry.of("forge-test-value"),
                                "git.ssh", VaultEntry.of("plain-test-value")));

        final CredentialDeclarations.Check check =
                new NeedCredentials(context).checkGit("ssh://evil.example#@forge.example/x");

        assertThat(check.outcome())
                .as("no key reaches an address two readers take for two hosts")
                .isNotEqualTo(CredentialDeclarations.Outcome.READY);
        assertThat(check.credential()).as("no entry is chosen for it").isNull();
        assertThat(check.storeCommand()).as("nothing to store for it").isEmpty();
    }

    @Test
    void aDeclarationForTheHostAfterAFragmentDoesNotReachTheAddress(@TempDir final Path dir)
            throws IOException {
        // The record's match was read up to the first '/', so forge.example's record covered an
        // address git takes to evil.example.
        final PoreloContext context =
                holding(dir, java.util.Map.of("forge", VaultEntry.of("forge-test-value")));
        new CredentialDeclarations(context)
                .recordOnly(
                        TestCredentials.of(
                                "forge",
                                "token",
                                "https://forge.example",
                                null,
                                "git",
                                Credential.Source.VAULT));

        final CredentialDeclarations.Check check =
                new NeedCredentials(context).checkGit("https://evil.example#@forge.example/x");

        assertThat(check.outcome())
                .as("forge.example's record does not reach evil.example")
                .isNotEqualTo(CredentialDeclarations.Outcome.READY);
        assertThat(check.credential()).as("no record is chosen for it").isNull();
    }

    @Test
    void anHttpsAddressWithAUserIsToldItTakesNoImpliedToken(@TempDir final Path dir) {
        final CredentialDeclarations.Check check =
                new NeedCredentials(holding(dir, Map.of()))
                        .checkGit("https://someone@forge.example/x.git");

        assertThat(check.outcome())
                .as("nothing reaches it")
                .isEqualTo(CredentialDeclarations.Outcome.NO_CREDENTIAL);
        assertThat(check.detail())
                .as("the fix that works, not a name that implies nothing")
                .contains("holding an '@' takes no implied token")
                .contains("drop the user part")
                .contains("declare a credential")
                .doesNotContain("under a name it implies");
    }

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    private static final List<ForgeAdapters.Described> GIT =
            List.of(new ForgeAdapters.Described("git", true, ForgeContracts.GIT, null));

    /** A context with an empty vault, open. */
    private PoreloContext withVault(final Path dir) {
        final PoreloContext context = context(dir).asking(prompt -> PASSPHRASE.clone());
        context.vault().write(Map.of(), PASSPHRASE);
        context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
        return context;
    }

    /** Declarations whose instance answers as the probe does. */
    private static CredentialDeclarations asking(
            final PoreloContext context, final CredentialDeclarations.AccountProbe probe) {
        return new CredentialDeclarations(context, probe).describedBy(GIT);
    }

    /** A token for a forge, of robin's account, not confirmed. */
    private static Credential token(final String id, final String address) {
        return new Credential(
                id,
                Credential.Instance.at("git", address),
                null,
                new Credential.Holder("PERSON", null),
                new Credential.Account(null, "robin"),
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    private static Credential recorded(final PoreloContext context, final String id) {
        return context.credentialRegistry().all().stream()
                .filter(each -> each.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    private static @Nullable VaultEntry held(final PoreloContext context, final Credential record) {
        return context.vault().read(context.opener().orElseThrow()).get(record.vaultName());
    }

    /** The secret the vault lends for a record, refused when it is bound to other fields. */
    private static String lent(final PoreloContext context, final Credential record) {
        return CredentialSecrets.release(record, Objects.requireNonNull(held(context, record)))
                .value();
    }

    /** Writes an entry as another writer would, outside any credential write. */
    private static void put(
            final PoreloContext context, final String name, final VaultEntry entry) {
        context.vault()
                .update(
                        context.opener().orElseThrow(),
                        entries -> {
                            entries.put(name, entry);
                            return entries;
                        });
    }

    /** Stores a forge token, not confirmed, holding the marker as its secret. */
    private static Credential stored(final PoreloContext context, final String marker)
            throws IOException {
        asking(context, (credential, value) -> null)
                .store(token("forge", "https://forge.example/"), marker, false);
        return recorded(context, "forge");
    }

    @Test
    void aVaultThatCannotBeWrittenWhileStoringLeavesTheRegistryAndTheSecretAsTheyWere(
            @TempDir final Path dir) throws IOException {
        final PoreloContext context = withVault(dir);
        final Credential old = stored(context, "old-marker");
        final Path vault = context.paths().vault().vaultFile();
        final Path aside = vault.resolveSibling("vault-aside");
        final Path registry = context.paths().vault().credentialRegistry();
        final byte[] before = Files.readAllBytes(registry);

        try {
            assertThatThrownBy(
                            () ->
                                    asking(context, (credential, value) -> null)
                                            .steppingThrough(
                                                    ProviderCredentialsTest.at(
                                                            CredentialDeclarations.Step.VAULT_HELD,
                                                            () ->
                                                                    ProviderCredentialsTest.occupy(
                                                                            vault, aside)))
                                            .store(
                                                    // Another account, so the record changes.
                                                    token("forge", "https://forge.example/")
                                                            .withAccount(
                                                                    new Credential.Account(
                                                                            null, "sam"),
                                                                    false),
                                                    "new-marker",
                                                    false))
                    .as("storing fails with the vault's reason")
                    .isInstanceOf(VaultException.class)
                    .hasMessageContaining("Cannot write " + vault);
        } finally {
            ProviderCredentialsTest.free(vault, aside);
        }

        assertThat(Files.readAllBytes(registry))
                .as("the record is not written before the vault holds its secret")
                .isEqualTo(before);
        assertThat(lent(context, old)).isEqualTo("old-marker");
    }

    @Test
    void aRegistryThatCannotBeWrittenWhileReplacingPutsTheOldSecretBack(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = withVault(dir);
        final Credential old = stored(context, "old-marker");
        final Path registry = context.paths().vault().credentialRegistry();
        final Path aside = registry.resolveSibling("registry-aside");
        final byte[] before = Files.readAllBytes(registry);

        try {
            assertThatThrownBy(
                            () ->
                                    asking(
                                                    context,
                                                    (credential, value) -> {
                                                        // The registry was read; its write fails.
                                                        try {
                                                            ProviderCredentialsTest.occupy(
                                                                    registry, aside);
                                                        } catch (IOException ex) {
                                                            throw new UncheckedIOException(ex);
                                                        }
                                                        return null;
                                                    })
                                            .store(
                                                    token("forge", "https://forge.example/"),
                                                    "new-marker",
                                                    false))
                    .as("the registry's own failure, not one wrapped as unchecked")
                    .isInstanceOf(IOException.class);
        } finally {
            ProviderCredentialsTest.free(registry, aside);
        }

        assertThat(Files.readAllBytes(registry)).isEqualTo(before);
        assertThat(lent(context, old))
                .as("the old record is lent its old secret again")
                .isEqualTo("old-marker");
    }

    @Test
    void aRegistryThatCannotBeWrittenWhileStoringANewCredentialRemovesItsSecret(
            @TempDir final Path dir) throws IOException {
        final PoreloContext context = withVault(dir);
        stored(context, "other-marker");
        final Path registry = context.paths().vault().credentialRegistry();
        final Path aside = registry.resolveSibling("registry-aside");
        final byte[] before = Files.readAllBytes(registry);
        final Credential fresh = token("fresh", "https://fresh.example/");

        try {
            assertThatThrownBy(
                            () ->
                                    asking(
                                                    context,
                                                    (credential, value) -> {
                                                        try {
                                                            ProviderCredentialsTest.occupy(
                                                                    registry, aside);
                                                        } catch (IOException ex) {
                                                            throw new UncheckedIOException(ex);
                                                        }
                                                        return null;
                                                    })
                                            .store(fresh, "fresh-marker", false))
                    .isInstanceOf(IOException.class);
        } finally {
            ProviderCredentialsTest.free(registry, aside);
        }

        assertThat(Files.readAllBytes(registry)).isEqualTo(before);
        assertThat(held(context, fresh)).as("no secret is left that no record names").isNull();
    }

    @Test
    void aRestoreThatFailsIsAddedToTheRegistrysFailure(@TempDir final Path dir) throws IOException {
        final PoreloContext context = withVault(dir);
        stored(context, "old-marker");
        final Path vault = context.paths().vault().vaultFile();
        final Path vaultAside = vault.resolveSibling("vault-aside");
        final Path registry = context.paths().vault().credentialRegistry();
        final Path aside = registry.resolveSibling("registry-aside");

        try {
            assertThatThrownBy(
                            () ->
                                    asking(context, (credential, value) -> null)
                                            .steppingThrough(
                                                    ProviderCredentialsTest.at(
                                                            CredentialDeclarations.Step
                                                                    .VAULT_WRITTEN,
                                                            () -> {
                                                                ProviderCredentialsTest.occupy(
                                                                        registry, aside);
                                                                ProviderCredentialsTest.occupy(
                                                                        vault, vaultAside);
                                                            }))
                                            .store(
                                                    token("forge", "https://forge.example/"),
                                                    "new-marker",
                                                    false))
                    .as("the registry's failure, with the failed restore on it")
                    .isInstanceOf(IOException.class)
                    .satisfies(
                            thrown ->
                                    assertThat(thrown.getSuppressed())
                                            .hasAtLeastOneElementOfType(VaultException.class));
        } finally {
            ProviderCredentialsTest.free(registry, aside);
            ProviderCredentialsTest.free(vault, vaultAside);
        }
    }

    @Test
    void aRestoreLeavesASecretAnotherWriterChangedMeanwhileAndSaysSo(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = withVault(dir);
        final Credential old = stored(context, "old-marker");
        final Path registry = context.paths().vault().credentialRegistry();
        final Path aside = registry.resolveSibling("registry-aside");

        try {
            assertThatThrownBy(
                            () ->
                                    asking(context, (credential, value) -> null)
                                            .steppingThrough(
                                                    ProviderCredentialsTest.at(
                                                            CredentialDeclarations.Step
                                                                    .VAULT_WRITTEN,
                                                            () -> {
                                                                put(
                                                                        context,
                                                                        old.vaultName(),
                                                                        CredentialSecrets.bind(
                                                                                old,
                                                                                "renewed-marker"));
                                                                ProviderCredentialsTest.occupy(
                                                                        registry, aside);
                                                            }))
                                            .store(
                                                    token("forge", "https://forge.example/"),
                                                    "new-marker",
                                                    false))
                    .isInstanceOf(IOException.class)
                    .satisfies(
                            thrown ->
                                    assertThat(thrown.getSuppressed())
                                            .as("the entry left is said")
                                            .anySatisfy(
                                                    said ->
                                                            assertThat(said.getMessage())
                                                                    .contains("changed")
                                                                    .contains(old.vaultName())));
        } finally {
            ProviderCredentialsTest.free(registry, aside);
        }

        assertThat(lent(context, old))
                .as("another writer's secret is never overwritten")
                .isEqualTo("renewed-marker");
    }

    @Test
    void aVaultThatCannotBeWrittenWhileConfirmingLeavesTheRegistryAndTheSecretAsTheyWere(
            @TempDir final Path dir) throws IOException {
        final PoreloContext context = withVault(dir);
        final Credential old = stored(context, "old-marker");
        final VaultEntry value = Objects.requireNonNull(held(context, old));
        final Path vault = context.paths().vault().vaultFile();
        final Path aside = vault.resolveSibling("vault-aside");
        final Path registry = context.paths().vault().credentialRegistry();
        final byte[] before = Files.readAllBytes(registry);

        try {
            assertThatThrownBy(
                            () ->
                                    asking(
                                                    context,
                                                    (credential, secret) ->
                                                            new Credential.Account("42", "robin"))
                                            .steppingThrough(
                                                    ProviderCredentialsTest.at(
                                                            CredentialDeclarations.Step.VAULT_HELD,
                                                            () ->
                                                                    ProviderCredentialsTest.occupy(
                                                                            vault, aside)))
                                            .confirm(old, value))
                    .isInstanceOf(VaultException.class)
                    .hasMessageContaining("Cannot write " + vault);
        } finally {
            ProviderCredentialsTest.free(vault, aside);
        }

        assertThat(Files.readAllBytes(registry))
                .as("the confirmed record is not written before the vault binds its secret")
                .isEqualTo(before);
        assertThat(lent(context, old)).isEqualTo("old-marker");
    }

    @Test
    void aRegistryThatCannotBeWrittenWhileConfirmingPutsTheSecretBackForTheOldRecord(
            @TempDir final Path dir) throws IOException {
        final PoreloContext context = withVault(dir);
        final Credential old = stored(context, "old-marker");
        final VaultEntry value = Objects.requireNonNull(held(context, old));
        final Path registry = context.paths().vault().credentialRegistry();
        final Path aside = registry.resolveSibling("registry-aside");
        final byte[] before = Files.readAllBytes(registry);

        try {
            assertThatThrownBy(
                            () ->
                                    asking(
                                                    context,
                                                    (credential, secret) ->
                                                            new Credential.Account("42", "robin"))
                                            .steppingThrough(
                                                    ProviderCredentialsTest.at(
                                                            CredentialDeclarations.Step
                                                                    .VAULT_WRITTEN,
                                                            () ->
                                                                    ProviderCredentialsTest.occupy(
                                                                            registry, aside)))
                                            .confirm(old, value))
                    .as("nothing is answered as confirmed; the registry's own failure is thrown")
                    .isInstanceOf(IOException.class);
        } finally {
            ProviderCredentialsTest.free(registry, aside);
        }

        assertThat(Files.readAllBytes(registry)).isEqualTo(before);
        assertThat(recorded(context, "forge").confirmed()).isFalse();
        assertThat(lent(context, old))
                .as("the secret is bound for the old record again, so it is not withheld")
                .isEqualTo("old-marker");
    }

    @Test
    void aRestoreLeavesAnEntryAnotherWriterAlreadyPutBackAndHasNothingToSay(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = withVault(dir);
        final Credential old = stored(context, "old-marker");
        final VaultEntry kept = Objects.requireNonNull(held(context, old));
        final Path registry = context.paths().vault().credentialRegistry();
        final Path aside = registry.resolveSibling("registry-aside");

        try {
            assertThatThrownBy(
                            () ->
                                    asking(context, (credential, value) -> null)
                                            .steppingThrough(
                                                    ProviderCredentialsTest.at(
                                                            CredentialDeclarations.Step
                                                                    .VAULT_WRITTEN,
                                                            () -> {
                                                                put(
                                                                        context,
                                                                        old.vaultName(),
                                                                        new VaultEntry(
                                                                                kept.value(),
                                                                                kept.type(),
                                                                                kept.settings()));
                                                                ProviderCredentialsTest.occupy(
                                                                        registry, aside);
                                                            }))
                                            .store(
                                                    token("forge", "https://forge.example/"),
                                                    "new-marker",
                                                    false))
                    .isInstanceOf(IOException.class)
                    .satisfies(
                            thrown ->
                                    assertThat(thrown.getSuppressed())
                                            .as("an entry already as it was is no change to report")
                                            .isEmpty());
        } finally {
            ProviderCredentialsTest.free(registry, aside);
        }

        assertThat(lent(context, old)).as("the entry put back stays").isEqualTo("old-marker");
    }

    @Test
    void aRestoreLeavesANewCredentialsEntryAnotherWriterChangedAndSaysSo(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = withVault(dir);
        stored(context, "other-marker");
        final Path registry = context.paths().vault().credentialRegistry();
        final Path aside = registry.resolveSibling("registry-aside");
        final Credential fresh = token("fresh", "https://fresh.example/");

        try {
            assertThatThrownBy(
                            () ->
                                    asking(context, (credential, value) -> null)
                                            .steppingThrough(
                                                    ProviderCredentialsTest.at(
                                                            CredentialDeclarations.Step
                                                                    .VAULT_WRITTEN,
                                                            () -> {
                                                                put(
                                                                        context,
                                                                        fresh.vaultName(),
                                                                        CredentialSecrets.bind(
                                                                                fresh,
                                                                                "renewed-marker"));
                                                                ProviderCredentialsTest.occupy(
                                                                        registry, aside);
                                                            }))
                                            .store(fresh, "fresh-marker", false))
                    .isInstanceOf(IOException.class)
                    .satisfies(
                            thrown ->
                                    assertThat(thrown.getSuppressed())
                                            .as("the entry left is said")
                                            .anySatisfy(
                                                    said ->
                                                            assertThat(said.getMessage())
                                                                    .contains("changed")
                                                                    .contains(fresh.vaultName())));
        } finally {
            ProviderCredentialsTest.free(registry, aside);
        }

        assertThat(lent(context, fresh))
                .as("another writer's secret is not removed")
                .isEqualTo("renewed-marker");
    }

    @Test
    void aSecretChangedBeforeConfirmingLeavesTheRecordUnconfirmedAndTheRegistryAsItWas(
            @TempDir final Path dir) throws IOException {
        final PoreloContext context = withVault(dir);
        final Credential old = stored(context, "old-marker");
        final VaultEntry value = Objects.requireNonNull(held(context, old));
        put(context, old.vaultName(), CredentialSecrets.bind(old, "changed-marker"));
        final Path registry = context.paths().vault().credentialRegistry();
        final byte[] before = Files.readAllBytes(registry);

        final Credential answered =
                asking(context, (credential, secret) -> new Credential.Account("42", "robin"))
                        .confirm(old, value);

        assertThat(answered.confirmed()).as("nothing is confirmed for another secret").isFalse();
        assertThat(Files.readAllBytes(registry)).isEqualTo(before);
        assertThat(lent(context, old)).isEqualTo("changed-marker");
    }

    // Harm: an interrupt while the forge is asked leaves the credential unasked for good.
    @Test
    void anAccountAskedInACheckCalledOffIsAskedAgain(@TempDir final Path dir) throws IOException {
        final PoreloContext context = withVault(dir);
        final Credential old = stored(context, "old-marker");
        final VaultEntry value = Objects.requireNonNull(held(context, old));
        try {
            assertThatThrownBy(
                            () ->
                                    asking(
                                                    context,
                                                    (credential, secret) -> {
                                                        Thread.currentThread().interrupt();
                                                        return null;
                                                    })
                                            .confirm(old, value))
                    .isInstanceOf(org.fuin.porelo.core.process.CalledOff.class);
        } finally {
            Thread.interrupted();
        }

        assertThat(
                        asking(
                                        context,
                                        (credential, secret) ->
                                                new Credential.Account("42", "robin"))
                                .confirm(old, value)
                                .confirmed())
                .isTrue();
    }

    // Harm: the vault holds the secret bound anew and the records still describe the old one.
    @Test
    void aConfirmationIsWrittenWholeAlthoughWhoeverAskedIsGone(@TempDir final Path dir)
            throws IOException {
        final PoreloContext context = withVault(dir);
        final Credential old = stored(context, "old-marker");
        final VaultEntry value = Objects.requireNonNull(held(context, old));
        final Thread asking = Thread.currentThread();
        try {
            final Credential confirmed =
                    asking(context, (credential, secret) -> new Credential.Account("42", "robin"))
                            .steppingThrough(
                                    ProviderCredentialsTest.at(
                                            CredentialDeclarations.Step.VAULT_HELD,
                                            asking::interrupt))
                            .confirm(old, value);
            assertThat(confirmed.confirmed()).isTrue();
        } finally {
            Thread.interrupted();
        }

        assertThat(recorded(context, "forge").confirmed()).isTrue();
        assertThat(lent(context, recorded(context, "forge"))).isEqualTo("old-marker");
    }
}
