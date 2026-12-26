package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.certify.KeyRelease;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.testing.FakeCommandRunner;
import org.fuin.porelo.vault.VaultEntry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link KeyStock}: task keys the person certified ahead are kept per project and
 * purpose, each valid only until the end the person chose, and nothing but the person's own
 * certifier makes one usable.
 */
class KeyStockTest {

    private static final String PROJECT = "demo";

    private static final String PURPOSE = "nightly build";

    /** The repository the stock's keys are released for, and that its starts work on. */
    private static final String REPOSITORY = "app";

    private static final KeyRelease RELEASE =
            new KeyRelease(PURPOSE, "", List.of(REPOSITORY), false);

    private static final KeyStock.Need NEED = KeyStock.Need.of(REPOSITORY);

    @TempDir Path dir;

    private PoreloContext context;

    private final Now now = new Now(Instant.now());

    private String certifier;

    private String stranger;

    /** The login of this machine's person, who fills the stock and starts its tasks. */
    private static final String LOGIN = System.getProperty("user.name", "");

    private KeyStock stock;

    @BeforeEach
    void machine() throws Exception {
        context =
                new PoreloContext(
                                new FakeCommandRunner(),
                                new PoreloPaths(
                                        XdgPaths.of(
                                                name ->
                                                        "XDG_RUNTIME_DIR".equals(name)
                                                                ? dir.resolve("run").toString()
                                                                : null,
                                                dir.resolve("home")),
                                        dir.resolve("bin")),
                                args -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        context.vault().write(Map.of(), "passphrase".toCharArray());
        unlock();
        certifier = keygen("certifier");
        stranger = keygen("stranger");
        stock = new KeyStock(context, now, project -> List.of(certifier));
    }

    @Test
    void aCertificateForAnotherPrincipalFromANonCertifierPastItsEndOrTooFarIsRefused()
            throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(2));
        final KeyStock.Wanted wanted =
                stock.keyStock(PROJECT, PURPOSE, RELEASE, 1, until).wanted().get(0);
        final String start = "-1m";
        final String end = stamp(until);

        assertRefused(
                sign("certifier", wanted.key(), "task:" + PROJECT + ":ahead-00000000", start, end),
                wanted.name(),
                "must name exactly");
        assertRefused(
                sign("stranger", wanted.key(), wanted.principal(), start, end),
                wanted.name(),
                "not a certifier");
        assertRefused(
                sign(
                        "certifier",
                        wanted.key(),
                        wanted.principal(),
                        start,
                        stamp(until.plusSeconds(3600))),
                wanted.name(),
                "longer than the key's end");
        assertRefused(
                sign(
                        "certifier",
                        wanted.key(),
                        wanted.principal(),
                        "-3d",
                        stamp(now.instant().minus(Duration.ofDays(1)))),
                wanted.name(),
                "not valid now");
        now.set(now.instant().minus(Duration.ofDays(6)));
        assertRefused(
                sign("certifier", wanted.key(), wanted.principal(), "-30d", stamp(until)),
                wanted.name(),
                "valid longer than 7 days");
        now.set(Instant.now());
        assertThat(stock.left(PROJECT, PURPOSE)).as("nothing of those was kept").isEmpty();
        assertThat(
                        stock.certify(
                                PROJECT,
                                PURPOSE,
                                List.of(
                                        sign(
                                                "certifier",
                                                wanted.key(),
                                                wanted.principal(),
                                                start,
                                                end))))
                .as("the same key, certified as it should be, is taken")
                .isEqualTo(1);
    }

    @Test
    void aCertificateWhoseKeyIdIsNotTheTasksIsRefused() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(2));
        final KeyStock.Wanted wanted =
                stock.keyStock(PROJECT, PURPOSE, RELEASE, 1, until).wanted().get(0);

        assertRefused(
                signAs(
                        "certifier",
                        wanted.key(),
                        wanted.principal(),
                        wanted.name(),
                        "-1m",
                        stamp(until)),
                wanted.name(),
                "key id must be porelo task " + wanted.name() + " by " + LOGIN);
        assertThat(stock.left(PROJECT, PURPOSE)).isEmpty();
    }

    @Test
    void keyStockAnswersTheKeysThatMayCertifyAsAStartGivesThem() {
        final Instant until = now.instant().plus(Duration.ofDays(1));

        assertThat(stock.keyStock(PROJECT, PURPOSE, RELEASE, 2, until).certifiers())
                .containsExactly(certifier);
        assertThat(
                        new KeyStock(context, now, project -> List.of())
                                .keyStock(PROJECT, PURPOSE, RELEASE, 2, until)
                                .certifiers())
                .as("empty for a project that names none")
                .isEmpty();
    }

    @Test
    void aKeyWhoseVaultEntryIsGoneIsReplacedAndAPurposeWithASurrogateIsRefused() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        final KeyStock.Wanted lost =
                stock.keyStock(PROJECT, PURPOSE, RELEASE, 1, until).wanted().get(0);
        context.vault()
                .update(
                        context.opener().orElseThrow(),
                        entries -> {
                            final Map<String, VaultEntry> kept =
                                    new java.util.LinkedHashMap<>(entries);
                            kept.keySet().removeIf(name -> name.startsWith("task/stock-"));
                            return kept;
                        });

        final List<KeyStock.Wanted> wanted =
                stock.keyStock(PROJECT, PURPOSE, RELEASE, 1, until).wanted();

        assertThat(wanted).hasSize(1);
        assertThat(wanted.get(0).name())
                .as("a replacement, not the lost key")
                .isNotEqualTo(lost.name());
        assertThat(vaultStockEntries()).hasSize(1);
        assertThat(KeyStock.purposeRefusal("\uD800")).contains("surrogate");
        assertThat(KeyStock.purposeRefusal("\uDC00x")).isNotNull();
        assertThat(KeyStock.purposeRefusal("smile \uD83D\uDE00")).isNull();
    }

    @Test
    void theStockDirectoriesAreClosedToEveryoneButTheAccountAndStrayEntriesAreSkipped()
            throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        final Path root = context.paths().xdg().state().resolve("task-key-stocks");
        final Path other = Files.createDirectories(dir.resolve("elsewhere"));
        Files.writeString(other.resolve("ahead-deadbeef.json"), "{}");
        Files.createDirectories(root.resolve(PROJECT));
        Files.writeString(root.resolve(PROJECT).resolve("stray"), "x");
        Files.createSymbolicLink(root.resolve(PROJECT).resolve("link"), other);

        stock.keyStock(PROJECT, PURPOSE, RELEASE, 1, until);

        try (Stream<Path> walked = Files.walk(root)) {
            for (final Path each :
                    walked.filter(
                                    path ->
                                            Files.isDirectory(
                                                    path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                            .toList()) {
                if (each.getParent().equals(root.resolve(PROJECT))
                        && !each.getFileName().toString().equals("link")) {
                    assertThat(
                                    java.nio.file.attribute.PosixFilePermissions.toString(
                                            Files.getPosixFilePermissions(each)))
                            .as(each.toString())
                            .isEqualTo("rwx------");
                }
            }
        }
        assertThat(Files.readString(other.resolve("ahead-deadbeef.json"))).isEqualTo("{}");
    }

    @Test
    void aKeyCertifiedAlreadyIsRefusedSayingAnotherCallMayHaveDoneIt() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        final KeyStock.Wanted wanted =
                stock.keyStock(PROJECT, PURPOSE, RELEASE, 1, until).wanted().get(0);
        final String line =
                sign("certifier", wanted.key(), wanted.principal(), "-1m", stamp(until));
        stock.certify(PROJECT, PURPOSE, List.of(line));

        assertRefused(line, wanted.name(), "perhaps by another call");
    }

    @Test
    void aCallWithOneCertificateThatDoesNotHoldKeepsNoneOfItsCertificates() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(2));
        final List<KeyStock.Wanted> wanted =
                stock.keyStock(PROJECT, PURPOSE, RELEASE, 2, until).wanted();

        assertThatThrownBy(
                        () ->
                                stock.certify(
                                        PROJECT,
                                        PURPOSE,
                                        List.of(
                                                sign(
                                                        "certifier",
                                                        wanted.get(0).key(),
                                                        wanted.get(0).principal(),
                                                        "-1m",
                                                        stamp(until)),
                                                sign(
                                                        "stranger",
                                                        wanted.get(1).key(),
                                                        wanted.get(1).principal(),
                                                        "-1m",
                                                        stamp(until)))))
                .isInstanceOf(KeyStock.CertificateRefused.class);
        assertThat(stock.left(PROJECT, PURPOSE)).isEmpty();
        assertThat(stock.keyStock(PROJECT, PURPOSE, RELEASE, 2, until).wanted())
                .as("both still lack their certificate")
                .hasSize(2);
    }

    @Test
    void anEmptyPurposeOneOf201CharactersAndOneWithAControlCharacterAreRefusedByEveryMethod() {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        for (final String purpose : List.of("", "a".repeat(201), "line\nbreak", "tab\there")) {
            assertThatThrownBy(() -> stock.keyStock(PROJECT, purpose, release(purpose), 1, until))
                    .as("KeyStock %s", purpose.length())
                    .isInstanceOfSatisfying(
                            KeyStock.BadParameter.class,
                            ex -> assertThat(ex.parameter()).isEqualTo("purpose"));
            assertThatThrownBy(() -> stock.certify(PROJECT, purpose, List.of()))
                    .as("CertifyStock %s", purpose.length())
                    .isInstanceOf(KeyStock.BadParameter.class);
            assertThatThrownBy(() -> stock.end(PROJECT, purpose))
                    .as("EndStock %s", purpose.length())
                    .isInstanceOf(KeyStock.BadParameter.class);
            assertThatThrownBy(() -> stock.left(PROJECT, purpose))
                    .as("StockLeft %s", purpose.length())
                    .isInstanceOf(KeyStock.BadParameter.class);
        }
        assertThat(KeyStock.purposeRefusal("a".repeat(200)))
                .as("200 characters are as many as are taken")
                .isNull();
        assertThat(KeyStock.purposeRefusal("an opaque: purpose/with $ signs")).isNull();
    }

    @Test
    void aHigherCountAddsKeysTheSameCountAddsNoneAndANewEndHoldsForNewKeysOnly() {
        final Instant first = now.instant().plus(Duration.ofDays(1));
        final Instant second = now.instant().plus(Duration.ofDays(3));

        final List<KeyStock.Pending> two = stock.pending(PROJECT, PURPOSE, RELEASE, 2, first);
        final List<KeyStock.Pending> again = stock.pending(PROJECT, PURPOSE, RELEASE, 2, second);
        now.set(now.instant().plusSeconds(1));
        final List<KeyStock.Pending> three = stock.pending(PROJECT, PURPOSE, RELEASE, 3, second);

        assertThat(two).hasSize(2);
        assertThat(again).as("the same count adds none").isEqualTo(two);
        assertThat(three).as("a higher count adds one").hasSize(3).containsAll(two);
        assertThat(three.stream().map(each -> each.until()).toList())
                .as("the new end is the new key's alone")
                .containsExactly(first, first, second);
        assertThat(two.stream().map(each -> each.wanted().name()).toList())
                .allSatisfy(name -> assertThat(name).matches("ahead-[0-9a-f]{8}"));
        assertThat(two.get(0).wanted().principal())
                .isEqualTo("task:" + PROJECT + ":" + two.get(0).wanted().name());
    }

    @Test
    void aSecondPurposeAndAnotherProjectKeepStocksOfTheirOwn() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        final KeyStock.Wanted wanted =
                stock.keyStock(PROJECT, PURPOSE, RELEASE, 1, until).wanted().get(0);
        stock.certify(
                PROJECT,
                PURPOSE,
                List.of(sign("certifier", wanted.key(), wanted.principal(), "-1m", stamp(until))));

        assertThat(stock.left(PROJECT, PURPOSE)).hasSize(1);
        assertThat(stock.left(PROJECT, "another purpose")).isEmpty();
        assertThat(stock.left("other", PURPOSE)).isEmpty();
        assertThat(
                        stock.keyStock(
                                        PROJECT,
                                        "another purpose",
                                        release("another purpose"),
                                        1,
                                        until)
                                .left())
                .isZero();
    }

    @Test
    void endingAStockLeavesNothingAndItsPrivateHalvesGoFromTheVault() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(2, until);
        assertThat(stock.left(PROJECT, PURPOSE)).hasSize(2);
        assertThat(vaultStockEntries()).hasSize(2);

        stock.end(PROJECT, PURPOSE);

        assertThat(stock.left(PROJECT, PURPOSE)).isEmpty();
        assertThat(stock.pending(PROJECT, PURPOSE, RELEASE, 1, until))
                .as("nothing was left to be asked for again")
                .hasSize(1);
        assertThat(vaultStockEntries()).as("only the new key's").hasSize(1);
    }

    @Test
    void aKeyPastItsEndIsDroppedAndCountsAsMissing() throws Exception {
        final Instant until = now.instant().plus(Duration.ofHours(2));
        certifyAll(2, until);
        final List<String> before =
                stock.left(PROJECT, PURPOSE).stream().map(KeyStock.Left::name).toList();
        assertThat(before).hasSize(2);

        now.set(until.plusSeconds(1));

        assertThat(stock.left(PROJECT, PURPOSE)).as("not answered past its end").isEmpty();
        final KeyStock.Wants wants =
                stock.keyStock(
                        PROJECT, PURPOSE, RELEASE, 2, now.instant().plus(Duration.ofHours(1)));
        assertThat(wants.left()).isZero();
        assertThat(wants.wanted())
                .as("asked for a certificate again, by keys of their own")
                .hasSize(2)
                .noneMatch(each -> before.contains(each.name()));
        assertThat(vaultStockEntries()).as("the ended keys' private halves are gone").hasSize(2);
    }

    @Test
    void withTheVaultLockedKeyStockAndCertifyStockAnswerVaultLockedAndStockLeftStillAnswers()
            throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        final KeyStock.Wanted wanted =
                stock.keyStock(PROJECT, PURPOSE, RELEASE, 1, until).wanted().get(0);
        final String line =
                sign("certifier", wanted.key(), wanted.principal(), "-1m", stamp(until));
        stock.certify(PROJECT, PURPOSE, List.of(line));
        context.vaultSession().forgetAll();

        assertThatThrownBy(() -> stock.keyStock(PROJECT, PURPOSE, RELEASE, 2, until))
                .isInstanceOf(KeyStock.VaultLocked.class);
        assertThatThrownBy(() -> stock.certify(PROJECT, PURPOSE, List.of(line)))
                .isInstanceOf(KeyStock.VaultLocked.class);
        assertThat(stock.left(PROJECT, PURPOSE))
                .extracting(KeyStock.Left::name)
                .containsExactly(wanted.name());
        stock.end(PROJECT, PURPOSE);
        assertThat(stock.left(PROJECT, PURPOSE)).as("ended without the vault").isEmpty();
    }

    @Test
    void noPrivateHalfLiesBesideTheVaultAndEveryFileHoldsOnlyWhatIsPublic() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(1, until);
        final String seed = vaultStockEntries().get(0).value();

        try (Stream<Path> files = Files.walk(dir.resolve("home"))) {
            for (final Path file : files.filter(Files::isRegularFile).toList()) {
                if (file.equals(context.vault().path())) {
                    continue;
                }
                assertThat(new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1))
                        .as(file.toString())
                        .doesNotContain(seed)
                        .doesNotContain("PRIVATE KEY");
            }
        }
        assertThat(
                        Files.readString(context.vault().path(), StandardCharsets.ISO_8859_1)
                                .contains(seed))
                .as("the vault is encrypted")
                .isFalse();
    }

    @Test
    void anUntilThatIsPastOrFurtherThanTheCertificateDaysIsNotTaken() {
        for (final Instant until :
                List.of(now.instant().minusSeconds(1), now.instant().plus(Duration.ofDays(8)))) {
            assertThatThrownBy(() -> stock.keyStock(PROJECT, PURPOSE, RELEASE, 1, until))
                    .isInstanceOfSatisfying(
                            KeyStock.BadParameter.class,
                            ex -> assertThat(ex.parameter()).isEqualTo("until"));
        }
        assertThatThrownBy(
                        () ->
                                stock.keyStock(
                                        PROJECT,
                                        PURPOSE,
                                        RELEASE,
                                        0,
                                        now.instant().plusSeconds(60)))
                .isInstanceOfSatisfying(
                        KeyStock.BadParameter.class,
                        ex -> assertThat(ex.parameter()).isEqualTo("count"));
        assertThatThrownBy(
                        () ->
                                stock.keyStock(
                                        "a,root",
                                        PURPOSE,
                                        RELEASE,
                                        1,
                                        now.instant().plusSeconds(60)))
                .isInstanceOfSatisfying(
                        KeyStock.BadParameter.class,
                        ex -> assertThat(ex.parameter()).isEqualTo("project"));
    }

    @Test
    void aDrawTakesTheOldestKeyOfExactlyItsPurposeOnceAndNoOther() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(2, until);
        final List<KeyStock.Left> before = stock.left(PROJECT, PURPOSE);

        final Optional<KeyStock.Drawn> other =
                stock.draw(PROJECT, "another purpose", before.get(0).name(), "porelo-demo-x", NEED);
        final Optional<KeyStock.Drawn> first =
                stock.draw(PROJECT, PURPOSE, before.get(0).name(), "porelo-demo-x", NEED);
        final Optional<KeyStock.Drawn> again =
                stock.draw(PROJECT, PURPOSE, before.get(0).name(), "porelo-demo-x", NEED);

        assertThat(other).as("another purpose's stock holds no such key").isEmpty();
        assertThat(first).isPresent();
        assertThat(first.orElseThrow().name()).isEqualTo(before.get(0).name());
        assertThat(first.orElseThrow().toString()).doesNotContain(first.orElseThrow().seed());
        assertThat(again).as("a key is used once").isEmpty();
        assertThat(stock.left(PROJECT, PURPOSE))
                .extracting(KeyStock.Left::name)
                .containsExactly(before.get(1).name());
    }

    @Test
    void aDrawOfAKeyPastItsEndOrWithTheVaultLockedTakesNothing() throws Exception {
        final Instant until = now.instant().plus(Duration.ofHours(2));
        certifyAll(1, until);
        final String name = stock.left(PROJECT, PURPOSE).get(0).name();
        context.vaultSession().forgetAll();

        assertThatThrownBy(() -> stock.draw(PROJECT, PURPOSE, name, "porelo-demo-x", NEED))
                .isInstanceOf(KeyStock.VaultLocked.class);
        assertThat(stock.left(PROJECT, PURPOSE)).as("still there").hasSize(1);

        unlock();
        now.set(until.plusSeconds(1));
        assertThat(stock.draw(PROJECT, PURPOSE, name, "porelo-demo-x", NEED)).isEmpty();
    }

    @Test
    void aKeyStockAfterADrawKeepsTheTasksOwnCopyOfTheKey() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(1, until);
        final String name = stock.left(PROJECT, PURPOSE).get(0).name();
        final String container = "porelo-demo-" + name;
        final KeyStock.Drawn drawn =
                stock.draw(PROJECT, PURPOSE, name, container, NEED).orElseThrow();

        stock.keyStock(PROJECT, PURPOSE, RELEASE, 1, until);

        final Map<String, VaultEntry> entries =
                context.vault().read(context.opener().orElseThrow());
        assertThat(entries.get("task/" + container + "/signing-key"))
                .as("the key the task holds is not an orphan of the stock")
                .isNotNull();
        assertThat(entries.get("task/" + container + "/signing-key").value())
                .isEqualTo(drawn.seed());
        assertThat(entries.get("task/" + container + "/certificate").value())
                .isEqualTo(drawn.certificate());
    }

    @Test
    void anEndStockAfterADrawLeavesTheDrawingTasksCertificateValid() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(1, until);
        final String name = stock.left(PROJECT, PURPOSE).get(0).name();
        final String container = "porelo-demo-" + name;
        final KeyStock.Drawn drawn =
                stock.draw(PROJECT, PURPOSE, name, container, NEED).orElseThrow();

        stock.end(PROJECT, PURPOSE);

        final TaskCertification.Issued issued =
                KeyStock.fromStock(
                        drawn,
                        LOGIN,
                        PROJECT,
                        PURPOSE,
                        NEED,
                        List.of(certifier),
                        Duration.ofDays(7),
                        now);
        assertThat(issued.principal()).isEqualTo("task:" + PROJECT + ":" + name);
        assertThat(issued.certificate().validAt(now.instant())).isTrue();
        assertThat(
                        context.vault()
                                .read(context.opener().orElseThrow())
                                .get("task/" + container + "/signing-key"))
                .isNotNull();
        assertThat(stock.left(PROJECT, PURPOSE)).as("a second start has none").isEmpty();
    }

    @Test
    void aKeyGivenBackIsInItsOldPlaceAndTheTasksCopyIsGone() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(2, until);
        final String first = stock.left(PROJECT, PURPOSE).get(0).name();
        final String container = "porelo-demo-" + first;
        final KeyStock.Drawn drawn =
                stock.draw(PROJECT, PURPOSE, first, container, NEED).orElseThrow();

        stock.giveBack(PROJECT, PURPOSE, drawn, container);

        assertThat(stock.left(PROJECT, PURPOSE).get(0).name()).isEqualTo(first);
        assertThat(
                        context.vault().read(context.opener().orElseThrow()).keySet().stream()
                                .filter(each -> each.startsWith("task/" + container + "/")))
                .isEmpty();
        assertThat(stock.draw(PROJECT, PURPOSE, first, container, NEED)).isPresent();
    }

    @Test
    void aKeyGivenBackAfterTheStockWasEndedIsDroppedAndTheStockStaysEnded() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(1, until);
        final String name = stock.left(PROJECT, PURPOSE).get(0).name();
        final String container = "porelo-demo-" + name;
        final KeyStock.Drawn drawn =
                stock.draw(PROJECT, PURPOSE, name, container, NEED).orElseThrow();

        stock.end(PROJECT, PURPOSE);
        stock.giveBack(PROJECT, PURPOSE, drawn, container);

        assertThat(stock.left(PROJECT, PURPOSE)).as("the person ended it").isEmpty();
        assertThat(vaultStockEntries()).as("and nothing of it is kept").isEmpty();
    }

    @Test
    void aGiveBackRemovesOnlyTheTwoEntriesTheDrawWroteAndOnlyWhileTheyAreTheDrawnOnes()
            throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(1, until);
        final String name = stock.left(PROJECT, PURPOSE).get(0).name();
        final String container = "porelo-demo-" + name;
        final KeyStock.Drawn drawn =
                stock.draw(PROJECT, PURPOSE, name, container, NEED).orElseThrow();
        context.vault()
                .update(
                        context.opener().orElseThrow(),
                        entries -> {
                            final Map<String, VaultEntry> updated =
                                    new java.util.LinkedHashMap<>(entries);
                            updated.put(
                                    "task/" + container + "/signing-key", VaultEntry.of("theirs"));
                            updated.put("task/" + container + "/gate-token", VaultEntry.of("gate"));
                            return updated;
                        });

        stock.giveBack(PROJECT, PURPOSE, drawn, container);

        final Map<String, VaultEntry> entries =
                context.vault().read(context.opener().orElseThrow());
        assertThat(entries.get("task/" + container + "/signing-key"))
                .as("another key under that name is not the draw's to remove")
                .isNotNull();
        assertThat(entries.get("task/" + container + "/signing-key").value()).isEqualTo("theirs");
        assertThat(entries.get("task/" + container + "/gate-token"))
                .as("and no other entry of the namespace")
                .isNotNull();
    }

    @Test
    void aStockCertificateOfAnotherKeyIdOrAForeignSeedIsRefusedWhenATaskTakesIt() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(2, until);
        final List<String> names =
                stock.left(PROJECT, PURPOSE).stream().map(KeyStock.Left::name).toList();
        final KeyStock.Drawn first =
                stock.draw(PROJECT, PURPOSE, names.get(0), "c-1", NEED).orElseThrow();
        final KeyStock.Drawn second =
                stock.draw(PROJECT, PURPOSE, names.get(1), "c-2", NEED).orElseThrow();

        final KeyStock.Drawn foreignSeed =
                new KeyStock.Drawn(
                        first.name(),
                        first.principal(),
                        first.key(),
                        first.until(),
                        first.made(),
                        first.certificate(),
                        second.seed());
        final KeyStock.Drawn otherId =
                new KeyStock.Drawn(
                        first.name(),
                        first.principal(),
                        first.key(),
                        first.until(),
                        first.made(),
                        signAs(
                                "certifier",
                                first.key(),
                                first.principal(),
                                "some-other-id",
                                "-1m",
                                stamp(until)),
                        first.seed());

        assertThatThrownBy(() -> fromStock(foreignSeed))
                .as("the seed is not the key's")
                .isInstanceOf(TaskCertification.Refused.class);
        assertThatThrownBy(() -> fromStock(otherId))
                .as("the key id is not the one a task's certificate carries")
                .isInstanceOf(TaskCertification.Refused.class);
        assertThat(fromStock(first).principal()).isEqualTo(first.principal());
    }

    @Test
    void aStockCertificateOfAForeignSignerAPrincipalOrPastItsEndIsRefusedWhenATaskTakesIt()
            throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(1, until);
        final KeyStock.Drawn drawn =
                stock.draw(
                                PROJECT,
                                PURPOSE,
                                stock.left(PROJECT, PURPOSE).get(0).name(),
                                "c-1",
                                NEED)
                        .orElseThrow();

        for (final String line :
                List.of(
                        sign("stranger", drawn.key(), drawn.principal(), "-1m", stamp(until)),
                        sign(
                                "certifier",
                                drawn.key(),
                                "task:" + PROJECT + ":ahead-00000000",
                                "-1m",
                                stamp(until)),
                        sign(
                                "certifier",
                                drawn.key(),
                                drawn.principal(),
                                "-3d",
                                stamp(now.instant().minus(Duration.ofDays(1)))))) {
            final KeyStock.Drawn bad =
                    new KeyStock.Drawn(
                            drawn.name(),
                            drawn.principal(),
                            drawn.key(),
                            drawn.until(),
                            drawn.made(),
                            line,
                            drawn.seed());
            assertThatThrownBy(() -> fromStock(bad)).isInstanceOf(TaskCertification.Refused.class);
        }
    }

    @Test
    void aDiscardedKeyIsNotInTheStockAgainAndLeavesNoCopyBehind() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(2, until);
        final String name = stock.left(PROJECT, PURPOSE).get(0).name();
        final String container = "porelo-demo-" + name;
        final KeyStock.Drawn drawn =
                stock.draw(PROJECT, PURPOSE, name, container, NEED).orElseThrow();

        stock.discard(PROJECT, drawn, container);

        assertThat(stock.left(PROJECT, PURPOSE))
                .extracting(KeyStock.Left::name)
                .as("only the other key is left")
                .doesNotContain(name)
                .hasSize(1);
        assertThat(
                        context.vault().read(context.opener().orElseThrow()).keySet().stream()
                                .filter(each -> each.contains(name)))
                .isEmpty();
    }

    private TaskCertification.Issued fromStock(KeyStock.Drawn drawn) {
        return KeyStock.fromStock(
                drawn, LOGIN, PROJECT, PURPOSE, NEED, List.of(certifier), Duration.ofDays(7), now);
    }

    @Test
    void aStockKeyIsCertifiedWithTheKeyIdAHostChecksAndATaskTakesIt() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        final List<String> asked = new ArrayList<>();
        final TaskCertification.Certifier person =
                (key, principal, keyId, validBefore) -> {
                    asked.add(keyId);
                    try {
                        return signAs("certifier", key, principal, keyId, "-1m", stamp(until));
                    } catch (IOException | InterruptedException ex) {
                        throw new IllegalStateException(ex);
                    }
                };

        assertThat(stock.fill(PROJECT, PURPOSE, RELEASE, 1, until, person, signed -> {}))
                .isEqualTo(1);

        final String name = stock.left(PROJECT, PURPOSE).get(0).name();
        assertThat(asked)
                .as("the key id a host's check-certificate demands of the task's certificate")
                .containsExactly("porelo task " + name + " by " + LOGIN);
        final KeyStock.Drawn drawn =
                stock.draw(PROJECT, PURPOSE, name, "porelo-demo-" + name, NEED).orElseThrow();
        assertThat(fromStock(drawn).principal()).isEqualTo("task:" + PROJECT + ":" + name);
    }

    // Harm: a stock that took a key without a release, with one it cannot read or for another
    // purpose would hand out keys the person never released for a repository.
    @Test
    void aCertificateWithNoReleaseOneThatDoesNotReadOrOfAnotherPurposeIsRefusedAndNoneIsKept()
            throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        final List<KeyStock.Wanted> wanted =
                stock.keyStock(PROJECT, PURPOSE, RELEASE, 2, until).wanted();
        final KeyStock.Wanted first = wanted.get(0);
        final KeyStock.Wanted second = wanted.get(1);
        final String good = sign("certifier", first.key(), first.principal(), "-1m", stamp(until));
        final Map<String, String> bad =
                Map.of(
                        "carries no release",
                        signReleased(second, until, null),
                        "release cannot be read",
                        signReleased(second, until, "=garbage"),
                        "another purpose",
                        signReleased(
                                second,
                                until,
                                "="
                                        + new KeyRelease(
                                                        "other purpose",
                                                        "",
                                                        List.of(REPOSITORY),
                                                        false)
                                                .value()));

        for (final Map.Entry<String, String> each : bad.entrySet()) {
            assertThatThrownBy(
                            () -> stock.certify(PROJECT, PURPOSE, List.of(good, each.getValue())))
                    .as(each.getKey())
                    .isInstanceOfSatisfying(
                            KeyStock.CertificateRefused.class,
                            ex -> {
                                assertThat(ex.name()).isEqualTo(second.name());
                                assertThat(ex.reason()).contains(each.getKey());
                            });
        }
        assertThat(stock.left(PROJECT, PURPOSE)).as("none of the calls was kept").isEmpty();
    }

    // Harm: keys certified before releases must keep working until they end, and a key whose
    // release does not read must never be taken as one without a release.
    @Test
    void aKeyWithoutAReleaseCoversEveryStartAndOneWhoseReleaseDoesNotReadCoversNone()
            throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        final KeyStock.Wanted wanted =
                stock.keyStock(PROJECT, PURPOSE, RELEASE, 1, until).wanted().get(0);

        final KeyStock.Cover none = KeyStock.cover(signReleased(wanted, until, null), PURPOSE);
        final KeyStock.Cover garbled =
                KeyStock.cover(signReleased(wanted, until, "=garbage"), PURPOSE);
        final KeyStock.Cover other =
                KeyStock.cover(
                        signReleased(
                                wanted,
                                until,
                                "="
                                        + new KeyRelease("other", "", List.of(REPOSITORY), true)
                                                .value()),
                        PURPOSE);
        final KeyStock.Cover unsigned =
                KeyStock.cover("ssh-ed25519-cert-v01@openssh.com AAAA", PURPOSE);

        assertThat(none).isInstanceOf(KeyStock.Cover.Unreleased.class);
        assertThat(none.covers(KeyStock.Need.of("any"))).isTrue();
        assertThat(none.covers(KeyStock.Need.WHOLE_PROJECT)).isTrue();
        for (final KeyStock.Cover nothing : List.of(garbled, other, unsigned)) {
            assertThat(nothing).isInstanceOf(KeyStock.Cover.Unreadable.class);
            assertThat(nothing.covers(KeyStock.Need.of(REPOSITORY))).isFalse();
            assertThat(nothing.covers(KeyStock.Need.WHOLE_PROJECT)).isFalse();
            assertThat(nothing.covers(RELEASE)).isFalse();
        }
    }

    @Test
    void aReleaseCoversItsRepositoriesExactlyAndTheWholeProjectOnlyForReading() {
        final KeyStock.Cover both =
                new KeyStock.Cover.Released(new KeyRelease(PURPOSE, "", List.of("a", "b"), true));
        final KeyStock.Cover own =
                new KeyStock.Cover.Released(new KeyRelease(PURPOSE, "", List.of("a"), false));

        assertThat(both.covers(KeyStock.Need.of("a"))).isTrue();
        assertThat(both.covers(KeyStock.Need.of("c")))
                .as("the whole project never lets a start work outside the list")
                .isFalse();
        assertThat(both.covers(KeyStock.Need.WHOLE_PROJECT)).isTrue();
        assertThat(own.covers(KeyStock.Need.WHOLE_PROJECT)).isFalse();
        assertThat(own.covers(KeyStock.Need.of("A"))).as("compared exactly").isFalse();
        assertThat(both.covers(new KeyRelease("x", "other words", List.of("b"), false)))
                .as("a release asking less is covered, whatever its words")
                .isTrue();
        assertThat(own.covers(new KeyRelease(PURPOSE, "", List.of("a", "b"), false))).isFalse();
        assertThat(own.covers(new KeyRelease(PURPOSE, "", List.of("a"), true))).isFalse();
    }

    // Harm: counting keys of another repository as this release's would leave its starts with no
    // key while the stock looks full.
    @Test
    void theCountOfAReleaseTakesOnlyTheKeysThatCoverIt() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(3, until);
        final KeyRelease elsewhere = new KeyRelease(PURPOSE, "", List.of("web"), false);

        final KeyStock.Wants wants = stock.keyStock(PROJECT, PURPOSE, elsewhere, 2, until);

        assertThat(wants.left()).as("none of the three covers web").isZero();
        assertThat(wants.wanted()).as("two are made for it").hasSize(2);
        final KeyStock.Wants otherWords =
                stock.keyStock(
                        PROJECT,
                        PURPOSE,
                        new KeyRelease(
                                PURPOSE, "plan \u201cRound 14\u201d", List.of(REPOSITORY), false),
                        3,
                        until);
        assertThat(otherWords.left()).as("the words for the work are not compared").isEqualTo(3);
        assertThat(otherWords.wanted()).isEmpty();
        assertThat(stock.keyStock(PROJECT, PURPOSE, elsewhere, 1, until).wanted())
                .as("only as many as the count still needs are answered")
                .hasSize(1);
        assertThat(stock.keyStock(PROJECT, PURPOSE, elsewhere, 2, until).wanted())
                .as("and the same count makes none")
                .hasSize(2);
    }

    @Test
    void startsInTwoRepositoriesOneReleaseNamesEachDrawAKeyOfTheirOwn() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        final KeyRelease both = new KeyRelease(PURPOSE, "", List.of("app", "web"), false);
        final List<String> lines = new ArrayList<>();
        for (final KeyStock.Wanted each :
                stock.keyStock(PROJECT, PURPOSE, both, 2, until).wanted()) {
            lines.add(signReleased(each, until, "=" + both.value()));
        }
        stock.certify(PROJECT, PURPOSE, lines);
        final List<String> names =
                stock.left(PROJECT, PURPOSE).stream().map(KeyStock.Left::name).toList();

        assertThat(stock.draw(PROJECT, PURPOSE, names.get(0), "c-1", KeyStock.Need.of("other")))
                .as("a repository the release does not name gets none")
                .isEmpty();
        assertThat(stock.draw(PROJECT, PURPOSE, names.get(0), "c-1", KeyStock.Need.of("app")))
                .isPresent();
        assertThat(stock.draw(PROJECT, PURPOSE, names.get(1), "c-2", KeyStock.Need.of("web")))
                .isPresent();
        assertThat(stock.left(PROJECT, PURPOSE)).isEmpty();
    }

    // Harm: a stock file exchanged between a start's listing and its draw must not hand the start
    // a key released for another repository.
    @Test
    void aStockFileExchangedBeforeTheDrawGivesNothing() throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        certifyAll(1, until);
        final KeyStock.Left listed = stock.left(PROJECT, PURPOSE).get(0);
        assertThat(listed.cover().covers(NEED)).isTrue();
        final Path file;
        try (Stream<Path> files = Files.walk(context.paths().xdg().state())) {
            file =
                    files.filter(
                                    each ->
                                            each.getFileName()
                                                    .toString()
                                                    .equals(listed.name() + ".json"))
                            .findFirst()
                            .orElseThrow();
        }
        final String record = Files.readString(file);
        final String key =
                (String) ((Map<?, ?>) org.fuin.porelo.contracts.base.Json.parse(record)).get("key");
        final String elsewhere =
                signAs(
                        "certifier",
                        key,
                        "task:" + PROJECT + ":" + listed.name(),
                        "porelo task " + listed.name() + " by " + LOGIN,
                        "-1m",
                        stamp(until),
                        "=" + new KeyRelease(PURPOSE, "", List.of("web"), false).value());
        final String old =
                (String)
                        ((Map<?, ?>) org.fuin.porelo.contracts.base.Json.parse(record))
                                .get("certificate");
        Files.writeString(file, record.replace(old, elsewhere));

        assertThat(stock.draw(PROJECT, PURPOSE, listed.name(), "c-1", NEED))
                .as("judged under the lock, on the file as it is then")
                .isEmpty();
        final KeyStock.Drawn drawn =
                stock.draw(PROJECT, PURPOSE, listed.name(), "c-1", KeyStock.Need.of("web"))
                        .orElseThrow();
        assertThatThrownBy(
                        () ->
                                KeyStock.fromStock(
                                        drawn,
                                        LOGIN,
                                        PROJECT,
                                        PURPOSE,
                                        NEED,
                                        List.of(certifier),
                                        Duration.ofDays(7),
                                        now))
                .as("the drawn certificate is judged once more")
                .isInstanceOf(TaskCertification.Refused.class)
                .hasMessageContaining("release");
    }

    @Test
    void aFillWhoseCertificatesAreReleasedForLessThanAskedKeepsNoneAndSaysTheCountFirst()
            throws Exception {
        final Instant until = now.instant().plus(Duration.ofDays(1));
        final List<Integer> told = new ArrayList<>();
        final List<String> signed = new ArrayList<>();
        final TaskCertification.Certifier narrower =
                (key, principal, keyId, validBefore) -> {
                    signed.add(principal);
                    try {
                        return signAs(
                                "certifier",
                                key,
                                principal,
                                keyId,
                                "-1m",
                                stamp(until),
                                "=" + new KeyRelease(PURPOSE, "", List.of("web"), false).value());
                    } catch (IOException | InterruptedException ex) {
                        throw new IllegalStateException(ex);
                    }
                };

        assertThatThrownBy(
                        () ->
                                stock.fill(
                                        PROJECT,
                                        PURPOSE,
                                        RELEASE,
                                        2,
                                        until,
                                        narrower,
                                        count -> {
                                            assertThat(signed).as("before the first").isEmpty();
                                            told.add(count);
                                        }))
                .isInstanceOf(TaskCertification.Refused.class)
                .hasMessageContaining("not released for what was asked");
        assertThat(told).containsExactly(2);
        assertThat(stock.left(PROJECT, PURPOSE)).isEmpty();
    }

    private String signReleased(
            KeyStock.Wanted wanted,
            Instant until,
            @org.jspecify.annotations.Nullable String release)
            throws IOException, InterruptedException {
        return signAs(
                "certifier",
                wanted.key(),
                wanted.principal(),
                wanted.keyId(),
                "-1m",
                stamp(until),
                release);
    }

    private void certifyAll(int count, Instant until) throws Exception {
        final List<String> lines = new ArrayList<>();
        for (final KeyStock.Wanted each :
                stock.keyStock(PROJECT, PURPOSE, RELEASE, count, until).wanted()) {
            lines.add(sign("certifier", each.key(), each.principal(), "-1m", stamp(until)));
        }
        assertThat(stock.certify(PROJECT, PURPOSE, lines)).isEqualTo(count);
    }

    private void assertRefused(String line, String name, String reason) {
        assertThatThrownBy(() -> stock.certify(PROJECT, PURPOSE, List.of(line)))
                .isInstanceOfSatisfying(
                        KeyStock.CertificateRefused.class,
                        ex -> {
                            assertThat(ex.name()).isEqualTo(name);
                            assertThat(ex.reason()).contains(reason);
                        });
    }

    private List<VaultEntry> vaultStockEntries() {
        final Map<String, VaultEntry> entries =
                context.vault().read(context.opener().orElseThrow());
        return entries.entrySet().stream()
                .filter(each -> each.getKey().startsWith("task/stock-"))
                .map(Map.Entry::getValue)
                .toList();
    }

    private void unlock() {
        context.requireOpener(() -> Optional.of("passphrase".toCharArray()));
    }

    private static String stamp(Instant instant) {
        return DateTimeFormatter.ofPattern("uuuuMMddHHmmss")
                        .withZone(ZoneOffset.UTC)
                        .format(instant)
                + "Z";
    }

    /** Signs a key with {@code ssh-keygen -s}, as the person's own agent does. */
    private String sign(String ca, String key, String principal, String start, String end)
            throws IOException, InterruptedException {
        return signAs(
                ca,
                key,
                principal,
                "porelo task "
                        + principal.substring(principal.lastIndexOf(':') + 1)
                        + " by "
                        + LOGIN,
                start,
                end);
    }

    private String signAs(
            String ca, String key, String principal, String keyId, String start, String end)
            throws IOException, InterruptedException {
        return signAs(ca, key, principal, keyId, start, end, "=" + RELEASE.value());
    }

    /**
     * Signs a key with {@code ssh-keygen -s}, its release given as the extension's suffix: {@code
     * =<value>}, or {@code null} for no release at all.
     */
    private String signAs(
            String ca,
            String key,
            String principal,
            String keyId,
            String start,
            String end,
            @org.jspecify.annotations.Nullable String release)
            throws IOException, InterruptedException {
        final Path work = Files.createTempDirectory(dir, "sign-");
        Files.writeString(work.resolve("key.pub"), key + " stock\n");
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                "ssh-keygen",
                                "-q",
                                "-s",
                                dir.resolve(ca).toString(),
                                "-I",
                                keyId,
                                "-n",
                                principal,
                                "-V",
                                start + ":" + end));
        if (release != null) {
            command.addAll(List.of("-O", "extension:" + KeyRelease.EXTENSION + release));
        }
        command.add(work.resolve("key.pub").toString());
        run(command.toArray(String[]::new));
        return Files.readString(work.resolve("key-cert.pub")).strip();
    }

    /** A release of the test's repository for a purpose, or the test's own for one not taken. */
    private static KeyRelease release(String purpose) {
        return KeyRelease.purposeRefusal(purpose) == null
                ? new KeyRelease(purpose, "", List.of(REPOSITORY), false)
                : RELEASE;
    }

    private String keygen(String name) throws IOException, InterruptedException {
        run(
                "ssh-keygen",
                "-q",
                "-t",
                "ed25519",
                "-N",
                "",
                "-C",
                name,
                "-f",
                dir.resolve(name).toString());
        final String[] fields = Files.readString(dir.resolve(name + ".pub")).strip().split(" ");
        return fields[0] + " " + fields[1];
    }

    private void run(String... command) throws IOException, InterruptedException {
        final Process process =
                new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        assertThat(process.waitFor()).as(String.join(" ", command)).isZero();
    }

    /** A clock a test moves. */
    private static final class Now extends Clock {

        private Instant now;

        Now(Instant now) {
            this.now = now;
        }

        void set(Instant instant) {
            this.now = instant;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
