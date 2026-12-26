package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.vault.CredentialChange;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

/** Records are used one by one: a bad one stops nothing else, and secrets keep their own names. */
class CredentialRecordUseTest {

    private static final char[] PASSPHRASE = "correct horse battery staple".toCharArray();

    @TempDir Path dir;

    private PoreloContext context;

    @BeforeEach
    void open() {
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
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
    }

    private void vault(final Map<String, VaultEntry> entries) {
        context.vault().write(entries, PASSPHRASE);
        context.openerAsking(false, new PrintWriter(Writer.nullWriter()));
    }

    private static Credential record(
            final String id,
            final String adapter,
            final String address,
            final Credential.Source source,
            final String location) {
        return new Credential(
                id,
                Credential.Instance.at(adapter, address),
                null,
                new Credential.Holder("PERSON", null),
                new Credential.Account(null, "robin"),
                "token",
                Map.of(),
                Map.of(),
                source,
                location,
                null,
                false);
    }

    private static VaultEntry secretOf(final Credential record) {
        return CredentialSecrets.bind(record, "marker");
    }

    @Test
    void aPlainEntryNamedLikeARecordIsReadAsItselfWhateverTheRecordHolds() throws IOException {
        final Credential bound =
                record("bound", "git", "https://forge.example/", Credential.Source.VAULT, null);
        vault(Map.of("bound", VaultEntry.of("plain-value"), "credential/bound", secretOf(bound)));
        new CredentialDeclarations(context).recordOnly(bound);

        assertThat(context.readableCredentials())
                .as("the plain entry is lent as it is, and the record's secret is not listed")
                .isPresent()
                .get()
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsOnlyKeys("bound")
                .extractingByKey("bound")
                .extracting(entry -> ((VaultEntry) entry).value())
                .isEqualTo("plain-value");
    }

    @Test
    void oneBadRecordStopsNeitherTheVaultReadNorTheRecordsRead() throws IOException {
        vault(Map.of("plain", VaultEntry.of("plain-value")));
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(
                record("good", "git", "https://forge.example/", Credential.Source.VAULT, null));
        declarations.recordOnly(
                record("gone", "gone", "https://other.example/", Credential.Source.VAULT, null));

        assertThat(context.credentialRegistry().all())
                .as("both records are read; checking each is left to its use")
                .extracting(Credential::id)
                .containsExactly("good", "gone");
        assertThat(context.readableCredentials())
                .as("the vault is read whatever the records say")
                .isPresent()
                .get()
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsOnlyKeys("plain");
    }

    @Test
    void aRecordWhoseAdapterIsGoneIsRefusedWhereItIsUsedAndTheOthersAreReady() throws IOException {
        final Path key = Files.writeString(dir.resolve("token"), "marker");
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(
                record(
                        "good",
                        "git",
                        "https://forge.example/",
                        Credential.Source.FILE,
                        key.toString()));
        declarations.recordOnly(
                record("gone", "gone", "https://other.example/", Credential.Source.VAULT, null));

        assertThat(new NeedCredentials(context).checkGit("https://forge.example/x.git").outcome())
                .as("the record of an adapter that is there is used")
                .isEqualTo(CredentialDeclarations.Outcome.READY);
        final CredentialDeclarations.Check refused =
                new NeedCredentials(context).checkGit("https://other.example/x.git");
        assertThat(refused.outcome())
                .as("the record of an adapter that is not there answers nothing")
                .isEqualTo(CredentialDeclarations.Outcome.NO_CREDENTIAL);
        assertThat(refused.detail()).contains("nothing here reaches");
    }

    @Test
    void forgettingTakesTheLockStoringTakes() throws IOException {
        final CredentialDeclarations declarations = new CredentialDeclarations(context);
        declarations.recordOnly(
                record("good", "git", "https://forge.example/", Credential.Source.VAULT, null));
        final Path file = context.paths().vault().credentialRegistry().toAbsolutePath();

        try (FileChannel channel =
                        FileChannel.open(
                                file.resolveSibling(file.getFileName() + ".lock"),
                                StandardOpenOption.CREATE,
                                StandardOpenOption.WRITE);
                var ignored = channel.lock()) {
            assertThatThrownBy(() -> declarations.forget("good"))
                    .as("a store holds this lock while it changes the records")
                    .isInstanceOf(OverlappingFileLockException.class);
        }
        assertThat(declarations.forget("good")).as("forgotten once the lock is free").isNotNull();
    }

    @Test
    void theSecretOfAForgottenRecordCanBeRemovedAndOfAnExistingOneCannot() throws IOException {
        final Credential bound =
                record("bound", "git", "https://forge.example/", Credential.Source.VAULT, null);
        vault(Map.of("bound", VaultEntry.of("plain-value"), "credential/bound", secretOf(bound)));
        new CredentialDeclarations(context).recordOnly(bound);
        final CredentialChange change = new CredentialChange(context, List::of);

        assertThat(
                        catchThrowableOfType(
                                        CredentialChange.Refused.class,
                                        () -> change.remove("credential/bound"))
                                .reason())
                .as("while the record exists its secret stays")
                .isEqualTo(CredentialChange.Reason.RECORDED);
        assertThat(context.vault().read(PASSPHRASE)).containsKey("credential/bound");

        new CredentialDeclarations(context).forget("bound");
        change.remove("credential/bound");

        assertThat(context.vault().read(PASSPHRASE))
                .as("the secret goes with nothing else")
                .containsOnlyKeys("bound");
        assertThat(
                        catchThrowableOfType(
                                        CredentialChange.Refused.class,
                                        () -> change.remove("credential/bound"))
                                .reason())
                .as("nothing is there to remove twice")
                .isEqualTo(CredentialChange.Reason.NO_SUCH_CREDENTIAL);
    }

    @Test
    void vaultRemoveTakesTheSecretOfAForgottenRecordAndRefusesAnExistingOne() throws IOException {
        final Credential bound =
                record("bound", "git", "https://forge.example/", Credential.Source.VAULT, null);
        vault(Map.of("credential/bound", secretOf(bound)));
        new CredentialDeclarations(context).recordOnly(bound);
        final StringWriter out = new StringWriter();
        final CommandLine command = PoreloCli.commandLine(context);
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(out, true));

        assertThat(command.execute("vault", "remove", "credential/bound"))
                .as("refused while the record exists")
                .isEqualTo(64);
        assertThat(out.toString()).contains("porelo credentials forget bound");
        assertThat(context.vault().read(PASSPHRASE)).containsKey("credential/bound");

        new CredentialDeclarations(context).forget("bound");
        assertThat(command.execute("vault", "remove", "credential/bound")).isZero();
        assertThat(context.vault().read(PASSPHRASE)).isEmpty();
    }

    @Test
    void aTokenTheInstanceRefusesIsRefusedAndAnInstanceThatCannotBeAskedIsNot() {
        final Throwable refused =
                catchThrowableOfType(
                        CredentialRefusal.class,
                        () ->
                                CredentialDeclarations.accountFrom(
                                        () -> {
                                            throw new ForgeReviewRefused(
                                                    ForgeReviewRefused.Reason.CREDENTIAL_REFUSED);
                                        }));
        assertThat(refused)
                .as("a refused token is never stored as one that is merely not confirmed")
                .isInstanceOf(CredentialRefusal.class)
                .extracting(ex -> ((CredentialRefusal) ex).outcome())
                .isEqualTo("KEY_REFUSED");
        assertThat(
                        CredentialDeclarations.accountFrom(
                                () -> {
                                    throw new ForgeReviewRefused(
                                            ForgeReviewRefused.Reason.UNREACHABLE);
                                }))
                .as("an unreachable instance cannot say")
                .isNull();
        assertThat(
                        CredentialDeclarations.accountFrom(
                                () -> {
                                    throw ForgeReviewRefused.rateLimited(5);
                                }))
                .as("nor can one that limits the asking")
                .isNull();
        assertThat(
                        CredentialDeclarations.accountFrom(
                                () -> {
                                    throw new BuildReaderException("no reader");
                                }))
                .as("nor one whose reader cannot be run")
                .isNull();
        assertThat(CredentialDeclarations.accountFrom(() -> new ReviewAccount("7", "robin")))
                .as("the answer is the account")
                .isEqualTo(new Credential.Account("7", "robin"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {77, 75, 69})
    void aWithheldLoanLeavesTheAccountUnconfirmed(final int code) {
        assertThat(
                        CredentialDeclarations.accountFrom(
                                () -> {
                                    throw new org.fuin.porelo.build.api.LendingRefused(
                                            "the forge loan is withheld", code);
                                }))
                .isNull();
    }

    @Test
    void anSshKeyAtAPlainGitHostIsNotRefusedForAUserThatWasOnlyGuessed() throws IOException {
        final Path key = Files.writeString(dir.resolve("key"), "marker-not-a-key");
        final FakeCommandRunner runner =
                new FakeCommandRunner()
                        .failing("ssh", 255, "git@127.0.0.1: Permission denied (publickey).");
        context =
                new PoreloContext(runner, context.paths(), arguments -> 0)
                        .asking(prompt -> PASSPHRASE.clone());
        final Credential sshKey =
                new Credential(
                        "plain",
                        Credential.Instance.at("git", "ssh://me@127.0.0.1:2222/srv/repo.git"),
                        null,
                        new Credential.Holder("PERSON", null),
                        null,
                        "ssh-key",
                        Map.of(),
                        Map.of(),
                        Credential.Source.FILE,
                        key.toString(),
                        null,
                        false);

        final CredentialDeclarations.Stored stored =
                new CredentialDeclarations(context).store(sshKey, null, true);

        assertThat(stored.outcome())
                .as("the user is not in the record, so 'git' was a guess that no host owes")
                .isEqualTo("READY");
        assertThat(runner.lines())
                .as("a host that is no forge is asked nothing")
                .noneMatch(line -> line.startsWith("ssh "));
    }

    @Test
    void anSshKeyAtAForgeIsAskedAtTheInstancesSshHost() {
        assertThat(
                        CredentialDeclarations.sshAddress(
                                record(
                                        "key",
                                        "forge",
                                        "https://forge.example:8443/",
                                        Credential.Source.AGENT,
                                        null)))
                .as("the web address names the host, not its port")
                .isEqualTo("ssh://forge.example/");
        assertThat(
                        CredentialDeclarations.sshAddress(
                                record(
                                        "key",
                                        "git",
                                        "ssh://forge.example:7999/",
                                        Credential.Source.AGENT,
                                        null)))
                .as("an ssh address is asked as it is")
                .isEqualTo("ssh://forge.example:7999/");
    }

    @Test
    void theStdinTheStoreCommandExpectsIsSaidOneWay() {
        final Credential token =
                record("t", "git", "https://forge.example/", Credential.Source.VAULT, null);
        final Credential key =
                new Credential(
                        "k",
                        Credential.Instance.at("git", "ssh://forge.example/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        null,
                        "ssh-key",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);
        final List<String> command = List.of("porelo", "credentials", "declare");

        assertThat(CredentialDeclarations.stdinFor(token, command)).isEqualTo("the secret alone");
        assertThat(CredentialDeclarations.stdinFor(key, command)).isEqualTo("the private key file");
        assertThat(CredentialDeclarations.stdinFor(token, List.of()))
                .as("nothing to store, nothing on standard input")
                .isEmpty();
        assertThat(
                        CredentialDeclarations.stdinFor(
                                token, List.of("porelo", "--from-file", "/example/key")))
                .as("a file is named, so nothing is piped")
                .isEmpty();
        assertThat(
                        new CredentialDeclarations.Check(
                                        CredentialDeclarations.Outcome.MISSING_VALUE,
                                        token,
                                        CredentialDeclarations.storeCommandFor(token),
                                        "")
                                .storeStdin())
                .as("a check says what a declaration says")
                .isEqualTo("the secret alone");
    }

    @Test
    void declaringNeverEchoesALocationAndRefusesWhatCannotBeRead() {
        final StringWriter out = new StringWriter();
        final CommandLine command = PoreloCli.commandLine(context);
        command.setOut(new PrintWriter(out, true));
        command.setErr(new PrintWriter(out, true));
        final String[] base = {
            "credentials",
            "declare",
            "--id",
            "bound",
            "--instance",
            "git@https://forge.example/",
            "--holder",
            "PERSON",
            "--kind",
            "token"
        };

        assertThat(
                        command.execute(
                                concat(
                                        base,
                                        "--source",
                                        "environment",
                                        "--location",
                                        "not a variable marker")))
                .as("an environment source names a variable")
                .isEqualTo(64);
        assertThat(out.toString())
                .contains("variable")
                .as("a mistyped location may be a secret")
                .doesNotContain("marker");

        out.getBuffer().setLength(0);
        assertThat(
                        command.execute(
                                concat(
                                        base,
                                        "--source",
                                        "agent",
                                        "--location",
                                        "marker-not-a-fingerprint")))
                .isEqualTo(65);
        assertThat(out.toString()).doesNotContain("marker");

        out.getBuffer().setLength(0);
        assertThat(
                        command.execute(
                                concat(
                                        base,
                                        "--source",
                                        "file",
                                        "--location",
                                        "/example/key",
                                        "--from-file",
                                        "/example/key")))
                .as("a file to read goes only with the vault")
                .isEqualTo(64);
        assertThat(out.toString()).contains("--from-file");

        out.getBuffer().setLength(0);
        assertThat(command.execute(concat(base, "--from-file", dir.resolve("none").toString())))
                .as("a file that cannot be read is said so")
                .isEqualTo(70);
        assertThat(out.toString()).contains("cannot read").contains("--from-file");
    }

    private static String[] concat(final String[] base, final String... more) {
        final String[] all = java.util.Arrays.copyOf(base, base.length + more.length);
        System.arraycopy(more, 0, all, base.length, more.length);
        return all;
    }
}
