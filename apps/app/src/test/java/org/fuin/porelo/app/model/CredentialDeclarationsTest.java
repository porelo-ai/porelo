package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.AfterEach;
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

    @AfterEach
    void forgetThePassphrase() {
        PoreloContext.forgetAsked();
    }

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
        assertThat(
                        writing.openerAsking(
                                false, new java.io.PrintWriter(java.io.Writer.nullWriter())))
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
                new NeedCredentials(holding(dir, java.util.Map.of()))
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
}
