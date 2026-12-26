package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.FollowCredential;
import org.fuin.porelo.app.account.HostForgeSettings;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.VaultSession;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialAccountDiffers;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the first opening of a vault does with the forge entries an older Porelo kept in it: each
 * becomes a credential of its holder at its instance, or is deleted where nothing can say what it
 * is for, and every one is named in the log without its secret.
 */
class OldForgeEntriesTest {

    private static final String HOST = "forge.example.org";

    private static final char[] PASSPHRASE = "marker".toCharArray();

    private static final AdapterDescription STUB =
            AdapterDescription.of(
                    "testforge",
                    List.of("https://<host>/"),
                    new AdapterDescription.Service(
                            "review", "Review", 1, List.of("account"), List.of("token")));

    @TempDir Path dir;

    private FakeCommandRunner runner = new FakeCommandRunner();

    /** How often the adapters were asked to describe themselves. */
    private final AtomicInteger describes = new AtomicInteger();

    /** What the adapters describe. */
    private List<AdapterDescription> described = List.of(STUB);

    private PoreloContext context;

    /** What the log said. */
    private final List<String> logged = new ArrayList<>();

    /** What the settings name; none until a test says one. */
    private @Nullable OrganizationForge organization;

    /** The secrets whose account was asked. */
    private final List<String> asked = new ArrayList<>();

    /** Answers the account a secret opens: alice for any, or nobody. */
    private boolean answers = true;

    @BeforeEach
    void machine() {
        context =
                new PoreloContext(
                        runner,
                        new PoreloPaths(
                                XdgPaths.of(
                                        name ->
                                                switch (name) {
                                                    case "XDG_CONFIG_HOME" ->
                                                            dir.resolve("config").toString();
                                                    case "XDG_DATA_HOME" ->
                                                            dir.resolve("data").toString();
                                                    case "XDG_STATE_HOME" ->
                                                            dir.resolve("state").toString();
                                                    case "XDG_RUNTIME_DIR" ->
                                                            dir.resolve("run").toString();
                                                    default -> null;
                                                },
                                        dir),
                                dir.resolve("bin")),
                        args -> 0);
    }

    private void vaultHolds(final Map<String, String> entries) {
        final Map<String, VaultEntry> all = new LinkedHashMap<>();
        entries.forEach((name, secret) -> all.put(name, VaultEntry.of(secret)));
        new VaultFile(context.paths().vault().vaultFile()).write(all, PASSPHRASE.clone());
    }

    private Map<String, VaultEntry> vault() {
        return context.vault().read(VaultFile.Opener.passphrase(PASSPHRASE.clone()));
    }

    private CredentialDeclarations declarations() {
        return new CredentialDeclarations(
                context,
                (credential, value) -> {
                    asked.add(java.util.Objects.requireNonNull(value).value());
                    return answers ? new Credential.Account("7", "alice") : null;
                });
    }

    private OldForgeEntries moving(
            final @Nullable HostForgeSettings host, final List<String> centrals) {
        return new OldForgeEntries(
                context,
                declarations(),
                () -> {
                    describes.incrementAndGet();
                    return described;
                },
                () -> host,
                () -> centrals,
                () -> List.of("testforge"),
                () -> organization,
                logged::add);
    }

    private boolean moveOn() {
        return moving(null, List.of()).moveOn(VaultFile.Opener.passphrase(PASSPHRASE.clone()));
    }

    private List<Credential> records() {
        return org.fuin.porelo.core.credential.CredentialRegistry.read(
                        context.paths().vault().credentialRegistry())
                .all();
    }

    private String log() {
        return String.join("\n", logged);
    }

    @Test
    void eachFormMovesToItsInstanceAndKindWithHolderPerson() {
        vaultHolds(
                Map.of(
                        "git.token." + HOST,
                        "marker-token",
                        "git.ssh." + HOST,
                        "marker-key",
                        "git.author.other.example.org",
                        "marker-author",
                        "forge.person",
                        "marker-person",
                        "forge.central",
                        "marker-central"));
        answers = false;

        moving(
                        new HostForgeSettings("forge", "alice", 1, 3000, "forge-a"),
                        List.of("https://central.example"))
                .moveOn(VaultFile.Opener.passphrase(PASSPHRASE.clone()));

        assertThat(records())
                .extracting(
                        record -> record.instance().adapter() + "@" + record.instance().address(),
                        Credential::kind,
                        record -> record.holder().kind(),
                        record -> record.exception() == null ? "" : record.exception().service())
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                "testforge@https://forge.example.org/", "token", "PERSON", ""),
                        org.assertj.core.groups.Tuple.tuple(
                                "testforge@https://forge.example.org/", "ssh-key", "PERSON", "git"),
                        org.assertj.core.groups.Tuple.tuple(
                                "testforge@https://other.example.org/", "token", "PERSON", ""),
                        org.assertj.core.groups.Tuple.tuple(
                                "git@http://127.0.0.1:3000/", "token", "PERSON", ""),
                        org.assertj.core.groups.Tuple.tuple(
                                "testforge@https://central.example/", "token", "PERSON", ""));
        assertThat(vault().keySet())
                .as("every secret under its credential's entry and no old name")
                .containsExactlyInAnyOrderElementsOf(
                        records().stream().map(Credential::vaultName).toList());
        for (final Credential record : records()) {
            assertThat(vault().get(record.vaultName()).settings())
                    .as("the secret is bound to its fields")
                    .containsEntry(CredentialSecrets.CHECKSUM, record.checksum());
        }
        assertThat(records()).allMatch(record -> !record.confirmed());
    }

    @Test
    void anEntryThatNamesNoHostIsDeletedAndTheLogNamesItWithoutItsValue() {
        vaultHolds(
                Map.of(
                        "git.token",
                        "marker-plain",
                        "git.ssh",
                        "marker-plain-key",
                        "ssh.default",
                        "marker-default",
                        "git.token." + HOST,
                        "marker-token"));

        moveOn();

        assertThat(vault().keySet()).doesNotContain("git.token", "git.ssh", "ssh.default");
        assertThat(records()).hasSize(1);
        assertThat(logged)
                .filteredOn(line -> line.contains("deleted"))
                .hasSize(3)
                .anyMatch(line -> line.contains("'git.token'"))
                .anyMatch(line -> line.contains("'git.ssh'"))
                .anyMatch(line -> line.contains("'ssh.default'"));
        assertThat(log()).doesNotContain("marker-");
    }

    @Test
    void twoDifferentTokensForOneNeedAreBothDeletedAndBothNamed() {
        vaultHolds(Map.of("git.token." + HOST, "marker-one", "git.author." + HOST, "marker-two"));

        moveOn();

        assertThat(vault()).isEmpty();
        assertThat(records()).isEmpty();
        assertThat(logged).hasSize(2);
        assertThat(log()).contains("'git.token." + HOST + "'", "'git.author." + HOST + "'");
        assertThat(log()).doesNotContain("marker-");
        assertThat(asked).as("no secret that could not be chosen is asked about").isEmpty();
    }

    @Test
    void theSameTokenUnderTwoNamesBecomesOneCredentialWithItsAccountConfirmed() {
        vaultHolds(
                Map.of(
                        "git.token." + HOST,
                        "marker-same",
                        "git.author." + HOST,
                        "marker-same",
                        "git.ssh." + HOST,
                        "marker-key",
                        "git.token",
                        "marker-plain"));

        moveOn();

        assertThat(records())
                .extracting(Credential::id, Credential::kind, Credential::confirmed)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                "alice-forge-example-org", "token", true),
                        org.assertj.core.groups.Tuple.tuple(
                                "alice-forge-example-org-2", "ssh-key", true));
        assertThat(vault().keySet())
                .containsExactlyInAnyOrder(
                        "credential/alice-forge-example-org",
                        "credential/alice-forge-example-org-2");
        assertThat(vault().get("credential/alice-forge-example-org").value())
                .isEqualTo("marker-same");
        assertThat(logged)
                .as("one line per credential written, one for the deletion")
                .hasSize(3)
                .anyMatch(
                        line ->
                                line.contains("'git.author." + HOST + "'")
                                        && line.contains("'git.token." + HOST + "'")
                                        && line.contains("alice-forge-example-org"));
        assertThat(log()).doesNotContain("marker-");
    }

    @Test
    void anAccountThatCannotBeAskedIsWrittenNotConfirmedAndNamedFromTheHost() {
        vaultHolds(Map.of("git.token." + HOST, "marker-token"));
        answers = false;

        moveOn();

        assertThat(records())
                .singleElement()
                .satisfies(
                        record -> {
                            assertThat(record.id()).isEqualTo("forge-example-org");
                            assertThat(record.confirmed()).isFalse();
                            assertThat(record.account()).isNull();
                        });
        assertThat(log()).contains("not confirmed");
    }

    @Test
    void aFailureHalfwayLeavesTheVaultAsItWasAndTheNextOpeningMovesIt() throws IOException {
        vaultHolds(Map.of("git.token." + HOST, "marker-token", "git.token", "marker-plain"));
        final Map<String, VaultEntry> before = vault();
        final Path file = context.paths().vault().credentialRegistry();
        // A directory with something in it where the records go: they cannot be written.
        Files.createDirectories(file.resolve("blocked"));

        moveOn();

        assertThat(vault()).as("as it was").isEqualTo(before);
        assertThat(logged).singleElement().asString().contains("not moved").contains("as it was");
        assertThat(log()).doesNotContain("marker-");

        Files.delete(file.resolve("blocked"));
        Files.delete(file);
        logged.clear();
        moveOn();

        assertThat(vault().keySet()).containsExactly("credential/alice-forge-example-org");
        assertThat(records()).hasSize(1);
    }

    @Test
    void aVaultWithNothingOldIsLeftAlone() {
        vaultHolds(Map.of("provider.key", "marker-api"));

        moveOn();

        assertThat(vault().keySet()).containsExactly("provider.key");
        assertThat(logged).isEmpty();
        assertThat(asked).isEmpty();
    }

    @Test
    void theFirstOpeningMovesThemBeforeAnythingIsAnsweredAndTheNextOnesDoNotLookAgain() {
        vaultHolds(Map.of("git.token." + HOST, "marker-token", "git.token", "marker-plain"));
        final int[] runs = {0};
        context =
                VaultSession.opening(
                                (opened, opener) -> {
                                    runs[0]++;
                                    return moving(null, List.of()).moveOn(opener);
                                })
                        .heldBy(context);

        context.requireOpener(() -> Optional.of(PASSPHRASE.clone()));

        assertThat(vault().keySet()).containsExactly("credential/alice-forge-example-org");
        assertThat(records()).extracting(Credential::id).containsExactly("alice-forge-example-org");

        context.opener();
        context.requireOpener(() -> Optional.of(PASSPHRASE.clone()));

        assertThat(runs[0]).isEqualTo(1);
    }

    @Test
    void aCredentialNotConfirmedIsAskedAtItsFirstUseAndConfirmedOnAnAnswer() throws IOException {
        vaultHolds(Map.of("git.token." + HOST, "marker-token"));
        answers = false;
        moveOn();
        final Credential moved = records().get(0);
        assertThat(moved.confirmed()).isFalse();
        asked.clear();
        answers = true;
        context.requireOpener(() -> Optional.of(PASSPHRASE.clone()));

        final Credential used =
                declarations().confirmation().confirm(moved, vault().get(moved.vaultName()));

        assertThat(used.confirmed()).isTrue();
        assertThat(used.login()).isEqualTo("alice");
        assertThat(records().get(0).confirmed()).as("recorded").isTrue();
        assertThat(CredentialSecrets.release(records().get(0), vault().get(moved.vaultName())))
                .as("its secret is bound to the record with the account")
                .isNotNull();
        assertThat(asked).containsExactly("marker-token");
    }

    @Test
    void aCredentialNotConfirmedIsRefusedByNameWhenItsAccountThenDiffers() throws IOException {
        vaultHolds(Map.of());
        final Credential named =
                new Credential(
                        "bobs-token",
                        Credential.Instance.at("git", "https://" + HOST + "/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        new Credential.Account(null, "bob"),
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);

        assertThatThrownBy(
                        () ->
                                declarations()
                                        .confirmation()
                                        .confirm(named, VaultEntry.of("marker-token")))
                .isInstanceOf(CredentialAccountDiffers.class)
                .hasMessageContaining("bobs-token")
                .hasMessageContaining("alice")
                .hasMessageNotContaining("marker-token");
    }

    private static Credential token(final String id, final @Nullable String login) {
        return new Credential(
                id,
                Credential.Instance.at("testforge", "https://" + HOST + "/"),
                null,
                new Credential.Holder("PERSON", null),
                login == null ? null : new Credential.Account(null, login),
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                login != null);
    }

    /** A vault holding a credential with its secret, and old entries beside it. */
    private void vaultHoldsCredential(
            final Credential record, final String secret, final Map<String, String> old)
            throws IOException {
        final Map<String, VaultEntry> all = new LinkedHashMap<>();
        all.put(record.vaultName(), CredentialSecrets.bind(record, secret));
        old.forEach((name, value) -> all.put(name, VaultEntry.of(value)));
        new VaultFile(context.paths().vault().vaultFile()).write(all, PASSPHRASE.clone());
        declarations().recordOnly(record);
    }

    @Test
    void anExistingCredentialWinsOverAnOldEntryWithAnotherSecretAndIsKept() throws IOException {
        vaultHoldsCredential(
                token("alice-existing", "alice"),
                "marker-existing",
                Map.of("git.token." + HOST, "marker-other"));

        moveOn();

        assertThat(records()).containsExactly(token("alice-existing", "alice"));
        assertThat(vault().keySet()).containsExactly("credential/alice-existing");
        assertThat(vault().get("credential/alice-existing").value()).isEqualTo("marker-existing");
        assertThat(logged)
                .singleElement()
                .asString()
                .contains("'git.token." + HOST + "'", "a credential for that need exists")
                .doesNotContain("marker-");
    }

    @Test
    void anExistingCredentialWithTheSameSecretJustDeletesTheOldEntry() throws IOException {
        vaultHoldsCredential(
                token("alice-existing", "alice"),
                "marker-existing",
                Map.of("git.token." + HOST, "marker-existing"));

        moveOn();

        assertThat(records()).hasSize(1);
        assertThat(vault().keySet()).containsExactly("credential/alice-existing");
        assertThat(log()).contains("a credential for that need exists").doesNotContain("marker-");
    }

    @Test
    void anOldEntryForAnotherLoginMakesASecondRecordThatDoesNotCollide() throws IOException {
        vaultHoldsCredential(
                token("bob-existing", "bob"),
                "marker-existing",
                Map.of("git.token." + HOST, "marker-other"));

        moveOn();

        assertThat(records())
                .extracting(Credential::id)
                .contains("bob-existing", "alice-" + HOST.replace('.', '-'));
        assertThat(records()).hasSize(2);
        assertThat(records().get(0).collides(records().get(1))).isFalse();
    }

    @Test
    void anOldEntryWhoseAccountCouldNotBeAskedLeavesToTheExistingCredentialOfAnyLogin()
            throws IOException {
        vaultHoldsCredential(
                token("alice-existing", "alice"),
                "marker-existing",
                Map.of("git.token." + HOST, "marker-other"));
        answers = false;

        moveOn();

        assertThat(records()).hasSize(1);
        assertThat(vault().keySet()).containsExactly("credential/alice-existing");
    }

    /** What stays: the entries as they were, one line, and nothing again while unchanged. */
    private void staysAndSaysItOnce(
            final Map<String, String> entries,
            final @Nullable HostForgeSettings host,
            final List<String> centrals)
            throws IOException {
        vaultHolds(entries);
        final Map<String, VaultEntry> before = vault();
        final OldForgeEntries moving = moving(host, centrals);

        moving.moveOn(VaultFile.Opener.passphrase(PASSPHRASE.clone()));

        assertThat(vault()).as("kept as they were").isEqualTo(before);
        assertThat(records()).isEmpty();
        assertThat(logged).hasSize(entries.size()).allMatch(line -> line.contains("not moved"));
        final Path kept = context.paths().vault().vaultFile().resolveSibling("vault.bin.kept");
        assertThat(kept).exists();
        assertThat(Files.readString(kept))
                .contains(entries.keySet().iterator().next())
                .doesNotContain("marker-");
        final int described = describes.get();
        logged.clear();

        moving.moveOn(VaultFile.Opener.passphrase(PASSPHRASE.clone()));

        assertThat(logged).as("nothing again while unchanged").isEmpty();
        assertThat(describes.get()).as("and nobody is asked").isEqualTo(described);
    }

    @Test
    void aCentralEntryThatNamesNoCentralStaysAndIsSaidOnce() throws IOException {
        staysAndSaysItOnce(
                Map.of("forge.central", "marker-central"),
                new HostForgeSettings("forge", "alice", 1, 3000, "forge-a"),
                List.of());
    }

    @Test
    void aCentralEntryThatNamesTwoCentralsStays() throws IOException {
        staysAndSaysItOnce(
                Map.of("forge.central", "marker-central"),
                new HostForgeSettings("forge", "alice", 1, 3000, "forge-a"),
                List.of("https://one.example", "https://two.example"));
    }

    @Test
    void aPersonEntryOfAForgeWithAnInvalidPortStays() throws IOException {
        staysAndSaysItOnce(
                Map.of("forge.person", "marker-person"),
                new HostForgeSettings("forge", "alice", 1, 0, "forge-a"),
                List.of());
    }

    @Test
    void anEntryForAHostTwoAdaptersHostStays() throws IOException {
        described =
                List.of(
                        STUB,
                        AdapterDescription.of(
                                "otherforge",
                                List.of("https://<host>/"),
                                new AdapterDescription.Service(
                                        "review",
                                        "Review",
                                        1,
                                        List.of("account"),
                                        List.of("token"))));
        staysAndSaysItOnce(Map.of("git.token." + HOST, "marker-token"), null, List.of());
    }

    @Test
    void aKeptEntryThatChangesIsSaidAgain() throws IOException {
        vaultHolds(Map.of("forge.central", "marker-central"));
        final HostForgeSettings host = new HostForgeSettings("forge", "alice", 1, 3000, "forge-a");
        moving(host, List.of()).moveOn(VaultFile.Opener.passphrase(PASSPHRASE.clone()));
        logged.clear();

        moving(host, List.of("https://one.example", "https://two.example"))
                .moveOn(VaultFile.Opener.passphrase(PASSPHRASE.clone()));

        assertThat(logged).as("what places it changed").hasSize(1);
    }

    @Test
    void anAddressWithAUserPartAndANameWithControlCharactersStayAndTheLogHoldsNoneOfThem() {
        vaultHolds(
                Map.of(
                        "git.token.user@" + HOST,
                        "marker-one",
                        "git.token.fo\u001b[31m\no.example.org",
                        "marker-two"));

        moveOn();

        assertThat(records()).isEmpty();
        assertThat(vault()).hasSize(2);
        assertThat(logged).hasSize(2);
        assertThat(logged).allSatisfy(line -> assertThat(line).doesNotContainPattern("\\p{Cntrl}"));
        assertThat(log()).contains("a user part").doesNotContain("-null").doesNotContain("marker-");
    }

    @Test
    void aVaultWriteThatFailsLeavesNoRecordAndTheVaultAsItWas() throws IOException {
        vaultHolds(Map.of("git.token." + HOST, "marker-token"));
        final Map<String, VaultEntry> before = vault();
        final Path directory = context.paths().vault().vaultFile().getParent();
        Files.setPosixFilePermissions(
                directory, java.nio.file.attribute.PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            org.junit.jupiter.api.Assumptions.assumeFalse(
                    Files.isWritable(directory), "this account can write there anyway");

            final boolean done = moveOn();

            assertThat(done).isFalse();
        } finally {
            Files.setPosixFilePermissions(
                    directory,
                    java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        assertThat(vault()).isEqualTo(before);
        assertThat(records()).as("no record without its secret").isEmpty();
        assertThat(log()).contains("not moved").doesNotContain("marker-");
    }

    @Test
    void aFailedMoveIsTriedAgainByTheSameProcessButNotBeforeItsWaitIsOver() {
        vaultHolds(Map.of("git.token." + HOST, "marker-token"));
        final int[] runs = {0};
        final boolean[] fail = {true};
        final AtomicLong now = new AtomicLong();
        context =
                new VaultSession(
                                (opened, opener) -> {
                                    runs[0]++;
                                    return !fail[0] && moving(null, List.of()).moveOn(opener);
                                },
                                Duration.ofMinutes(1),
                                now::get)
                        .heldBy(context);

        context.requireOpener(() -> Optional.of(PASSPHRASE.clone()));
        context.opener();

        assertThat(runs[0]).as("not again within the wait").isEqualTo(1);

        now.addAndGet(Duration.ofMinutes(1).toNanos());
        fail[0] = false;
        context.opener();

        assertThat(runs[0]).isEqualTo(2);
        assertThat(vault().keySet()).containsExactly("credential/alice-forge-example-org");

        context.opener();

        assertThat(runs[0]).as("done, and not looked at again").isEqualTo(2);
    }

    @Test
    void aDryRunStoreOpensWithoutMovingAndARealOneMoves() throws IOException {
        vaultHolds(Map.of("git.token." + HOST, "marker-token"));
        final int[] runs = {0};
        final boolean[] armed = {false};
        // Not done at the opening below, and looked at again at once: only what follows counts.
        context =
                new VaultSession(
                                (opened, opener) -> {
                                    if (!armed[0]) {
                                        return false;
                                    }
                                    runs[0]++;
                                    return true;
                                },
                                Duration.ZERO,
                                System::nanoTime)
                        .heldBy(context);
        context.requireOpener(() -> Optional.of(PASSPHRASE.clone()));
        armed[0] = true;
        final Credential given =
                new Credential(
                        "dry-token",
                        Credential.Instance.at("git", "https://other.example/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);

        new CredentialDeclarations(context).store(given, "marker-new", true);

        assertThat(runs[0]).as("a dry run moves nothing").isZero();

        new CredentialDeclarations(context).store(given, "marker-new", false);

        assertThat(runs[0]).as("the first real opening moves").isEqualTo(1);
    }

    @Test
    void aCredentialWhoseAccountThenDiffersIsRefusedToTheCallerOfItsFirstUse() throws IOException {
        final Credential bobs =
                new Credential(
                        "bobs-key",
                        Credential.Instance.at("git", "ssh://" + HOST + "/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        new Credential.Account(null, "bob"),
                        "ssh-key",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);
        vaultHoldsCredential(bobs, "marker-key", Map.of());
        context.requireOpener(() -> Optional.of(PASSPHRASE.clone()));
        runner.answering("-T", "Hi alice!");

        assertThatThrownBy(
                        () ->
                                FollowCredential.open(
                                                context,
                                                "ssh://git@" + HOST + "/team/repo.git",
                                                "first-use",
                                                () -> new NeedCredentials(context))
                                        .close())
                .isInstanceOf(CredentialAccountDiffers.class)
                .hasMessageContaining("bobs-key")
                .hasMessageNotContaining("marker-key");
    }

    @Test
    void aFirstUseAtAnAddressNamingAUserAsksTheHostAsThatUser() throws IOException {
        final Credential cores =
                new Credential(
                        "cores-key",
                        Credential.Instance.at("git", "ssh://" + HOST + "/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        new Credential.Account(null, "core"),
                        "ssh-key",
                        Map.of(),
                        Map.of(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        false);
        vaultHoldsCredential(cores, "marker-key", Map.of());
        context.requireOpener(() -> Optional.of(PASSPHRASE.clone()));
        runner.answering("-T", "Hi core!");

        FollowCredential.open(
                        context,
                        "ssh://core@" + HOST + "/team/repo.git",
                        "first-use",
                        () -> new NeedCredentials(context))
                .close();

        assertThat(runner.lines())
                .as("the host is asked as the user the use's own address names")
                .anyMatch(line -> line.contains("-T core@" + HOST));
    }

    @Test
    void aConfirmThatFindsTheRecordOrItsSecretChangedDoesNothing() throws IOException {
        vaultHolds(Map.of("git.token." + HOST, "marker-token"));
        answers = false;
        moveOn();
        final Credential moved = records().get(0);
        final VaultEntry asked = vault().get(moved.vaultName());
        answers = true;
        context.requireOpener(() -> Optional.of(PASSPHRASE.clone()));
        final Map<String, VaultEntry> changed = new LinkedHashMap<>(vault());
        changed.put(moved.vaultName(), CredentialSecrets.bind(moved, "marker-replaced"));
        new VaultFile(context.paths().vault().vaultFile()).write(changed, PASSPHRASE.clone());

        final Credential used = declarations().confirmation().confirm(moved, asked);

        assertThat(used.confirmed()).as("its secret changed meanwhile").isFalse();
        assertThat(records().get(0).confirmed()).isFalse();
        assertThat(vault().get(moved.vaultName()).value()).isEqualTo("marker-replaced");
    }

    /** Every path is root's, as a host's are; a test's own files are not. */
    private static final org.fuin.porelo.wire.RootOwnedFile.Attributes ROOTS =
            path -> {
                if (!Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    throw new java.nio.file.NoSuchFileException(path.toString());
                }
                return Map.of(
                        "uid",
                        0,
                        "mode",
                        Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                ? 0040755
                                : 0100644);
            };

    @Test
    void theHostsForgeIsReadFromForgeConfAloneWithoutTheHostProgram() throws IOException {
        final Path conf = context.paths().hostDirectory().resolve("forge.conf");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, "name=" + HOST + "\naccount=porelo-forge\ngit_port=3001\n");
        assertThat(context.paths().hostProgram()).doesNotExist();
        final HostForgeSettings settings = OldForgeEntries.settings(context, ROOTS);
        assertThat(settings).as("forge.conf decides, not the host program").isNotNull();
        assertThat(settings.port()).isEqualTo(3001);
    }

    @Test
    void theHostProgramWithoutForgeConfIsNoHostsForge() throws IOException {
        Files.createDirectories(context.paths().hostProgram().getParent());
        Files.writeString(context.paths().hostProgram(), "");
        assertThat(OldForgeEntries.settings(context, ROOTS)).isNull();
    }

    private static AdapterDescription anyHost(final String name) {
        return AdapterDescription.of(
                name,
                List.of("https://<host>/"),
                new AdapterDescription.Service(
                        "review", "Review", 1, List.of("account"), List.of("token")));
    }

    // Harm: with a second adapter installed, the organization's stored token is left behind, and
    // every use at its forge says there is none.
    @Test
    void anEntryAtTheOrganizationsForgeGoesToTheAdapterItNames() {
        described = List.of(STUB, anyHost("otherforge"));
        organization =
                new OrganizationForge("https://central.example/acme/organization", "otherforge");
        vaultHolds(Map.of("forge.central", "marker-central"));

        moving(
                        new HostForgeSettings("forge", "alice", 1, 3000, "forge-a"),
                        List.of("https://central.example"))
                .moveOn(VaultFile.Opener.passphrase(PASSPHRASE.clone()));

        assertThat(records())
                .extracting(record -> record.instance().adapter())
                .containsExactly("otherforge");
        assertThat(vault()).doesNotContainKey("forge.central");
    }

    // Harm: an entry kept while the settings named no adapter is never looked at again once they
    // do.
    @Test
    void aKeptEntryIsTriedAgainOnceTheSettingsNameAnAdapter() {
        described = List.of(STUB, anyHost("otherforge"));
        organization = new OrganizationForge("https://" + HOST + "/acme/organization", null);
        vaultHolds(Map.of("git.token." + HOST, "marker-token"));
        moveOn();
        assertThat(records()).isEmpty();
        organization =
                new OrganizationForge("https://" + HOST + "/acme/organization", "otherforge");

        moveOn();

        assertThat(records())
                .extracting(record -> record.instance().adapter())
                .containsExactly("otherforge");
    }

    // Harm: a sign-in the person just granted is never stored, and its thread waits for ever.
    @Test
    @org.junit.jupiter.api.Timeout(
            value = 30,
            threadMode = org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD)
    void aVaultOpenedByWhoeverHoldsTheRecordsLockMovesItsEntriesAndGoesOn() throws IOException {
        vaultHolds(Map.of("git.token." + HOST, "marker-token"));
        final boolean[] armed = {false};
        context =
                new VaultSession(
                                (opened, opener) ->
                                        armed[0] && moving(null, List.of()).moveOn(opener),
                                Duration.ZERO,
                                System::nanoTime)
                        .heldBy(context);
        context.requireOpener(() -> Optional.of(PASSPHRASE.clone()));
        armed[0] = true;
        final CredentialDeclarations records = declarations();

        // As a sign-in stores what it was granted: the opening comes inside the lock.
        records.records().underRegistryLock(() -> context.opener().isPresent());

        assertThat(vault().keySet()).containsExactly("credential/alice-forge-example-org");
        assertThat(records()).hasSize(1);
    }

    // Harm: the vault is moved and the records are not, since the check that opened it was ended.
    @Test
    void aMoveIsWrittenAlthoughWhoeverOpenedTheVaultIsGone() {
        vaultHolds(Map.of("git.token." + HOST, "marker-token"));
        try {
            new OldForgeEntries(
                            context,
                            new CredentialDeclarations(
                                    context,
                                    (credential, value) -> {
                                        Thread.currentThread().interrupt();
                                        return new Credential.Account("7", "alice");
                                    }),
                            () -> described,
                            () -> null,
                            List::of,
                            () -> List.of("testforge"),
                            () -> organization,
                            logged::add)
                    .moveOn(VaultFile.Opener.passphrase(PASSPHRASE.clone()));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }

        assertThat(vault().keySet()).containsExactly("credential/alice-forge-example-org");
        assertThat(records()).hasSize(1);
    }
}
