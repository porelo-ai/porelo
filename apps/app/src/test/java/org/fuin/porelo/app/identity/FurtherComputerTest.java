package org.fuin.porelo.app.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.account.GivenToken;
import org.fuin.porelo.app.account.IdentityStore;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.organization.OrganizationQuestions.Trust;
import org.fuin.porelo.organization.access.KeptStore;
import org.fuin.porelo.vault.PersonCard;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Guards that a person whose card the organization accepted works on a further computer as the same
 * person with their key alone, and that no other card is taken for theirs there.
 */
class FurtherComputerTest {

    @TempDir Path dir;

    private RegistryCheckout registry;

    private TestOrganization organization;

    private String accepted;

    @BeforeEach
    void aliceHasACardMadeOnAnotherComputer() throws Exception {
        registry = new RegistryCheckout(dir);
        organization = new TestOrganization(registry);
        accepted = organization.filed("alice");
    }

    @AfterEach
    void tidyUp() throws Exception {
        registry.close();
    }

    private int identity(final String... args) {
        return IdentityRun.identity(organization, args);
    }

    private IdentityStore store() {
        return new IdentityStore(registry.context());
    }

    private Object reason() {
        return registry.answer().get("reason");
    }

    /** A card of alice's, of a key of the test's, ending on this day. */
    private String ending(final LocalDate day) {
        return PersonCard.write(
                "alice", "Alice", "", registry.keys.get("alice"), day.minusDays(30), day, null);
    }

    /** Leaves this account as a computer the person never used: no card, no change begun. */
    private void aFurtherComputer() throws IOException {
        for (final Path kept :
                List.of(
                        registry.paths.xdg().config().resolve("identity"),
                        registry.paths.xdg().state().resolve("identity"))) {
            if (Files.exists(kept)) {
                try (var files = Files.walk(kept)) {
                    for (final Path each : files.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(each);
                    }
                }
            }
        }
    }

    @Test
    void theKeyOfTheAcceptedCardKeepsThatCardHereAndFilesNothing() throws Exception {
        registry.agent("alice");
        final String tip = organization.tip();

        for (final String run : List.of("first", "asked again")) {
            assertThat(
                            identity(
                                    "create",
                                    "--login",
                                    "alice",
                                    "--key",
                                    registry.pin("alice"),
                                    "--id",
                                    "c1",
                                    "--json"))
                    .as("%s: %s", run, registry.err)
                    .isZero();
            final Map<?, ?> answer = registry.answer();
            assertThat(answer.get("again")).as(run).isEqualTo(true);
            assertThat(answer.get("id")).as(run).isEqualTo("c1");
            assertThat(answer.get("card")).as(run).isEqualTo(accepted);
            assertThat(answer.get("revision")).as(run).isEqualTo(tip);
            assertThat(store().cardFile()).as(run).hasContent(accepted);
            assertThat(organization.tip()).as("%s: nothing is filed", run).isEqualTo(tip);
        }
    }

    @Test
    void theNameAndMailOfTheAcceptedCardCountNotThoseTyped() throws Exception {
        registry.agent("alice");

        assertThat(
                        identity(
                                "create",
                                "--login",
                                "alice",
                                "--name",
                                "Somebody Else",
                                "--email",
                                "else@example.org",
                                "--key",
                                registry.pin("alice"),
                                "--json"))
                .as(registry.err.toString())
                .isZero();

        assertThat(store().card().orElseThrow().name()).isEqualTo("Alice");
        assertThat(store().cardFile()).hasContent(accepted);
    }

    @Test
    void aKeyWithoutAnAcceptedCardNeedsANameAndMakesNothingWithoutOne() throws Exception {
        registry.agent("bob");
        final String tip = organization.tip();

        assertThat(identity("create", "--login", "bob", "--key", registry.pin("bob"), "--json"))
                .isEqualTo(64);

        assertThat(registry.answer().get("words")).asString().contains("--name");
        assertThat(store().cardFile()).doesNotExist();
        assertThat(organization.tip()).isEqualTo(tip);
    }

    /**
     * A second key made for a person who has a card would lie in their database and never count.
     */
    @Test
    void noKeyIsMadeForALoginThatHasACard() throws Exception {
        registry.agent();
        registry.terminal(true);
        final KeePassXcStandIn keepass =
                new KeePassXcStandIn(
                        dir,
                        KeePassXcStandIn.Mode.SERVES,
                        registry.environment().apply("SSH_AUTH_SOCK"));

        final String[] create = {
            "create",
            "--login",
            "alice",
            "--name",
            "Alice Doe",
            "--keepassxc",
            keepass.database.toString(),
            "--json"
        };
        assertThat(
                        IdentityRun.identity(
                                organization, keepass.store(Duration.ofMillis(800)), create))
                .isEqualTo(65);

        assertThat(keepass.calls()).as("no entry is made").isEmpty();
        assertThat(reason()).isEqualTo("exists");
        assertThat(registry.answer().get("fingerprint")).isEqualTo(registry.pin("alice"));
        assertThat(registry.err.toString())
                .isEqualTo(
                        "porelo: alice has a card in this organization, with the key "
                                + registry.pin("alice")
                                + " . No new key was made.\n"
                                + "Open the KeePassXC database that holds this key, then run:"
                                + " porelo identity create --login alice --name 'Alice Doe' --key "
                                + registry.pin("alice")
                                + "\nIf no copy of that database is left, an organization admin"
                                + " must accept a new card: michael\n");
        assertThat(store().cardFile()).doesNotExist();
    }

    @Test
    void anotherKeyThanTheAcceptedCardsIsRefusedNamingThatCardsKey() throws Exception {
        registry.agent("alice-new");

        assertThat(
                        identity(
                                "create",
                                "--login",
                                "alice",
                                "--name",
                                "Alice",
                                "--key",
                                registry.pin("alice-new"),
                                "--json"))
                .isEqualTo(65);

        assertThat(reason()).isEqualTo("exists");
        assertThat(registry.answer().get("fingerprint")).isEqualTo(registry.pin("alice"));
        assertThat(store().cardFile()).doesNotExist();
    }

    /** Whoever knows a login and its public key is not that person: their agent must serve it. */
    @Test
    void withoutTheKeyInTheAgentNoCardIsKept() throws Exception {
        registry.agent("bob");

        assertThat(identity("create", "--login", "alice", "--key", registry.pin("alice"), "--json"))
                .isEqualTo(69);

        assertThat(reason()).isEqualTo("no-key");
        assertThat(store().cardFile()).doesNotExist();
    }

    /** Whoever can write the repository can file a first card under any login. */
    @Test
    void aCardNobodyVouchedForIsNotKept() throws Exception {
        registry.agent("alice");
        registry.forge.keys.remove("alice");

        assertThat(
                        identity(
                                "create",
                                "--login",
                                "alice",
                                "--name",
                                "Alice",
                                "--key",
                                registry.pin("alice"),
                                "--json"))
                .isNotZero();

        assertThat(store().cardFile()).doesNotExist();
    }

    @Test
    void aRevokedKeyKeepsNoCard() throws Exception {
        registry.agent("alice");
        IdentityRun.revoke(registry, "alice");

        assertThat(identity("create", "--login", "alice", "--key", registry.pin("alice"), "--json"))
                .isEqualTo(65);

        assertThat(reason()).isEqualTo("revoked");
        assertThat(store().cardFile()).doesNotExist();
    }

    @Test
    void aRenewalMadeOnAnotherComputerIsShownAndKeptHere() throws Exception {
        registry.agent("alice");
        store().keep(ending(LocalDate.now(ZoneOffset.UTC).minusDays(1)));

        assertThat(identity("show", "--json")).as(registry.err.toString()).isZero();

        final String end = PersonCard.read(accepted, "accepted").expires().toString();
        assertThat(registry.answer().get("expires")).isEqualTo(end);
        assertThat(registry.answer().get("renew_due")).isEqualTo(false);
        assertThat(store().cardFile()).hasContent(accepted);
    }

    /** What ends earlier in the organization is no renewal of the card kept here. */
    @Test
    void aCardEndingLaterHereIsKept() throws Exception {
        final String later = ending(PersonCard.read(accepted, "accepted").expires().plusDays(10));
        store().keep(later);

        assertThat(identity("show", "--json")).as(registry.err.toString()).isZero();

        assertThat(store().cardFile()).hasContent(later);
    }

    @Test
    void aRenewalHereRestsOnTheOneMadeElsewhere() throws Exception {
        registry.agent("alice");
        store().keep(
                        PersonCard.write(
                                "alice",
                                "Old Name",
                                "",
                                registry.keys.get("alice"),
                                LocalDate.of(2025, 1, 1),
                                LocalDate.of(2025, 2, 1),
                                null));

        assertThat(identity("renew", "--id", "r1", "--json")).as(registry.err.toString()).isZero();

        assertThat(store().card().orElseThrow().name())
                .as("the accepted card is the one renewed")
                .isEqualTo("Alice");
    }

    /** Both computers sign as the person until one of them changes the key. */
    @Test
    void aKeyChangedOnOneComputerIsSaidOnTheOtherWhoseNextChangeIsRefused() throws Exception {
        registry.agent("alice", "alice-new");
        store().keep(accepted);
        assertThat(identity("renew", "--id", "r1", "--json")).as("the first one writes").isZero();
        aFurtherComputer();
        store().keep(accepted);
        registry.account(
                AccountConfig.read(new StringReader("identity:\n  card_days: 60\n"), "test"));
        assertThat(identity("renew", "--id", "r2", "--json"))
                .as("so does the second: %s", registry.err)
                .isZero();
        final String second = Files.readString(store().cardFile());
        organization.listed("alice", "alice-new");
        assertThat(identity("rotate", "--key", registry.pin("alice-new"), "--id", "k1", "--json"))
                .as(registry.err.toString())
                .isZero();
        assertThat(identity("renew", "--id", "r3", "--json"))
                .as("a renewal after it, which names no earlier key: %s", registry.err)
                .isZero();
        final String tip = organization.tip();

        aFurtherComputer();
        store().keep(second);
        assertThat(identity("show", "--json")).as(registry.err.toString()).isZero();

        final Map<?, ?> filed =
                (Map<?, ?>) ((List<?>) registry.answer().get("organization")).getFirst();
        assertThat(filed.get("filed")).isEqualTo("key-changed");
        assertThat(filed.get("may_file")).as("nothing of it is to be filed").isEqualTo(false);
        assertThat(store().cardFile()).as("the card kept here stays").hasContent(second);
        assertThat(identity("renew", "--id", "r4", "--json")).isNotZero();
        assertThat(organization.tip()).isEqualTo(tip);
    }

    /** Harm: the card of an organization this computer left lies over that of the new one. */
    @Test
    void aRenewalReadWhileTheOrganizationIsReplacedIsNotKept() throws Exception {
        store().keep(ending(LocalDate.now(ZoneOffset.UTC).minusDays(1)));
        final String others = registry.card("bob", "bob");

        assertThat(
                        IdentityRun.identity(
                                organization,
                                afterTheRead(
                                        () -> {
                                            Files.writeString(
                                                    OrganizationForge.file(registry.context()),
                                                    "adapter: git\nsettings:\n  repository:"
                                                            + " ssh://git@forge.example.org/other/organization.git\n");
                                            store().keep(others);
                                        }),
                                "show",
                                "--json"))
                .as(registry.err.toString())
                .isZero();

        assertThat(store().cardFile()).hasContent(others);
    }

    /** Harm: a card kept here meanwhile, such as one of a new key, is lost. */
    @Test
    void aRenewalReadWhileAnotherCardIsKeptIsNotKept() throws Exception {
        store().keep(ending(LocalDate.now(ZoneOffset.UTC).minusDays(1)));
        final String later = ending(PersonCard.read(accepted, "accepted").expires().plusDays(10));

        assertThat(
                        IdentityRun.identity(
                                organization,
                                afterTheRead(() -> store().keep(later)),
                                "show",
                                "--json"))
                .as(registry.err.toString())
                .isZero();

        assertThat(store().cardFile()).hasContent(later);
    }

    /** What another program does once the organization was read. */
    @FunctionalInterface
    private interface Meanwhile {
        void happens() throws Exception;
    }

    private IdentityOrganization.Opener afterTheRead(final Meanwhile meanwhile) {
        return (context, asked) -> {
            final IdentityOrganization.Opened opened = organization.opener().open(context, asked);
            final KeptStore store =
                    (KeptStore)
                            Proxy.newProxyInstance(
                                    KeptStore.class.getClassLoader(),
                                    new Class<?>[] {KeptStore.class},
                                    (proxy, method, arguments) -> {
                                        final Object read =
                                                method.invoke(opened.store(), arguments);
                                        if (method.getName().equals("read")) {
                                            meanwhile.happens();
                                        }
                                        return read;
                                    });
            return new IdentityOrganization.Opened(
                    store, opened.identities(), opened.forge(), opened.writes());
        };
    }

    /** Harm: a card and a record are made of a key that is no longer the person's. */
    @Test
    void aRenewalOfAKeyChangedElsewhereSignsNothingAndKeepsNoOperation() throws Exception {
        registry.agent("alice", "alice-new");
        store().keep(accepted);
        organization.listed("alice", "alice-new");
        assertThat(identity("rotate", "--key", registry.pin("alice-new"), "--json"))
                .as(registry.err.toString())
                .isZero();
        final String tip = organization.tip();
        aFurtherComputer();
        store().keep(accepted);
        // Without the key in the agent nothing can be signed: the refusal comes before it is asked.
        registry.agent();

        assertThat(identity("renew", "--id", "r1", "--json")).isEqualTo(65);

        assertThat(reason()).isEqualTo("key-changed");
        assertThat(registry.answer().get("fingerprint")).isEqualTo(registry.pin("alice-new"));
        assertThat(record("r1")).doesNotExist();
        assertThat(store().cardFile()).hasContent(accepted);
        assertThat(organization.tip()).isEqualTo(tip);
    }

    private Path record(final String id) {
        return IdentityOperation.directory(registry.context()).resolve(id + ".json");
    }

    @Test
    void theAcceptedCardIsNotPutOverALaterOneOfTheSameKey() throws Exception {
        registry.agent("alice");
        final String later = ending(PersonCard.read(accepted, "accepted").expires().plusDays(10));
        store().keep(later);

        assertThat(identity("create", "--login", "alice", "--key", registry.pin("alice"), "--json"))
                .as(registry.err.toString())
                .isZero();

        assertThat(store().cardFile()).hasContent(later);
        assertThat(registry.answer().get("card")).isEqualTo(later);
    }

    @Test
    void theSameIdAnswersTheSameCardAfterARenewalElsewhere() throws Exception {
        registry.agent("alice");
        final String[] create = {
            "create", "--login", "alice", "--key", registry.pin("alice"), "--id", "c1", "--json"
        };
        assertThat(identity(create)).as(registry.err.toString()).isZero();
        final Object revision = registry.answer().get("revision");
        registry.account(
                AccountConfig.read(new StringReader("identity:\n  card_days: 60\n"), "test"));
        assertThat(identity("renew", "--json")).as(registry.err.toString()).isZero();
        final String renewed = Files.readString(store().cardFile());

        assertThat(identity(create)).as(registry.err.toString()).isZero();

        assertThat(registry.answer().get("card")).isEqualTo(accepted);
        assertThat(registry.answer().get("revision")).isEqualTo(revision);
        assertThat(registry.answer().get("again")).isEqualTo(true);
        assertThat(store().cardFile()).as("the renewed card stays").hasContent(renewed);
    }

    @Test
    void theSameIdAnswersACardWhoseKeyWasChangedBeforeItWasKeptHere() throws Exception {
        registry.agent("alice", "alice-new");
        store().keep(accepted);
        organization.listed("alice", "alice-new");
        assertThat(identity("rotate", "--key", registry.pin("alice-new"), "--json"))
                .as(registry.err.toString())
                .isZero();
        final String rotated = Files.readString(store().cardFile());
        aFurtherComputer();

        for (final String run : List.of("first", "asked again")) {
            assertThat(
                            identity(
                                    "create",
                                    "--login",
                                    "alice",
                                    "--key",
                                    registry.pin("alice-new"),
                                    "--id",
                                    "c1",
                                    "--json"))
                    .as("%s: %s", run, registry.err)
                    .isZero();
            assertThat(registry.answer().get("card")).as(run).isEqualTo(rotated);
        }
    }

    /** Harm: whoever repeats an id under another login is told that login's key is replaced. */
    @Test
    void aRepeatedReplacementOfAnotherLoginIsRefusedBeforeItIsFinished() throws Exception {
        registry.agent("alice-new");
        assertThat(lost("alice")).as(registry.err.toString()).isZero();
        Files.delete(store().cardFile());
        Files.writeString(
                record("l1"),
                Files.readString(record("l1")).replaceAll("\"kept\": ?true", "\"kept\":false"));
        final String kept = Files.readString(record("l1"));

        assertThat(lost("bob")).isEqualTo(64);

        assertThat(registry.answer().get("card")).isNull();
        assertThat(store().cardFile()).doesNotExist();
        assertThat(record("l1")).hasContent(kept);
    }

    private int lost(final String login) {
        return identity(
                "revoke",
                "--lost",
                "--login",
                login,
                "--key",
                registry.pin("alice-new"),
                "--id",
                "l1",
                "--json");
    }

    @Test
    void aLostKeyIsReplacedWhereNoCardIsKeptAndWaitsForAnAdmin() throws Exception {
        registry.agent("alice-new");
        organization.listed("alice", "alice-new");
        final String tip = organization.tip();

        assertThat(
                        identity(
                                "revoke",
                                "--lost",
                                "--login",
                                "alice",
                                "--key",
                                registry.pin("alice-new"),
                                "--json"))
                .as(registry.err.toString())
                .isZero();
        assertThat(registry.answer().get("predecessor")).isEqualTo(registry.pin("alice"));
        final String waiting = (String) registry.answer().get("card");
        assertThat(PersonCard.read(waiting, "waiting").name()).isEqualTo("Alice");

        assertThat(
                        identity(
                                "create",
                                "--login",
                                "alice",
                                "--key",
                                registry.pin("alice-new"),
                                "--json"))
                .as(registry.err.toString())
                .isZero();

        assertThat(registry.answer().get("card")).isEqualTo(waiting);
        assertThat(registry.answer().get("again")).isEqualTo(true);
        assertThat(organization.tip()).as("nothing is filed").isEqualTo(tip);
        assertThat(trusted("alice-new")).as("it counts for nothing yet").isNotEqualTo(Trust.YES);
        assertThat(trusted("alice")).isEqualTo(Trust.YES);
        assertThat(identity("show", "--json")).isZero();
        assertThat(((Map<?, ?>) ((List<?>) registry.answer().get("organization")).getFirst()))
                .extracting(entry -> entry.get("filed"))
                .isEqualTo("pending");

        organization
                .writes()
                .replaceCard(organization.change("michael", "michael", "r1"), "alice", waiting);
        assertThat(trusted("alice-new")).as("once an admin accepted it").isEqualTo(Trust.YES);
    }

    private String trusted(final String holder) throws Exception {
        return IdentityOrganization.required(
                        registry.context(), organization.opener(), new GivenToken())
                .answers()
                .trusts("alice", registry.key(holder))
                .answer();
    }

    /** The replacement is recorded before it is kept; a run stopped between them goes on. */
    @Test
    void aReplacementStoppedBeforeItsCardWasKeptGoesOnUnderItsId() throws Exception {
        registry.agent("alice-new");
        final String[] revoke = {
            "revoke",
            "--lost",
            "--login",
            "alice",
            "--key",
            registry.pin("alice-new"),
            "--id",
            "l1",
            "--json"
        };
        assertThat(identity(revoke)).as(registry.err.toString()).isZero();
        final String card = Files.readString(store().cardFile());
        Files.delete(store().cardFile());
        final Path record =
                registry.paths.xdg().state().resolve("identity").resolve("ops").resolve("l1.json");
        final String kept = Files.readString(record);
        assertThat(kept).containsPattern("\"kept\": ?true");
        Files.writeString(record, kept.replaceAll("\"kept\": ?true", "\"kept\":false"));

        assertThat(identity(revoke)).as(registry.err.toString()).isZero();

        assertThat(registry.answer().get("again")).isEqualTo(true);
        assertThat(store().cardFile()).hasContent(card);
    }

    @Test
    void aLostKeyWithNeitherACardNorALoginNamesTheOption() throws Exception {
        registry.agent("alice-new");

        assertThat(identity("revoke", "--lost", "--key", registry.pin("alice-new"), "--json"))
                .isEqualTo(65);

        assertThat(reason()).isEqualTo("no-identity");
        assertThat(registry.answer().get("words")).asString().contains("--login LOGIN");
    }

    /** Followed, it would throw away the card kept here for another person's. */
    @Test
    void anotherLoginThanTheKeptCardsIsRefused() throws Exception {
        registry.agent("alice-new");
        store().keep(accepted);

        assertThat(
                        identity(
                                "revoke",
                                "--lost",
                                "--login",
                                "bob",
                                "--key",
                                registry.pin("alice-new"),
                                "--json"))
                .isEqualTo(64);

        assertThat(store().cardFile()).hasContent(accepted);
    }

    @Test
    void aLostKeyOfALoginNobodyVouchedForMakesNoCard() throws Exception {
        registry.agent("alice-new");
        registry.forge.keys.remove("alice");

        assertThat(
                        identity(
                                "revoke",
                                "--lost",
                                "--login",
                                "alice",
                                "--key",
                                registry.pin("alice-new"),
                                "--json"))
                .isEqualTo(65);

        assertThat(reason()).isEqualTo("no-identity");
        assertThat(store().cardFile()).doesNotExist();
    }
}
