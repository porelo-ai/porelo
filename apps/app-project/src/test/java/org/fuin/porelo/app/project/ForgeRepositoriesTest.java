package org.fuin.porelo.app.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.app.project.ForgeRefusal.Reason;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.api.ReachablePage;
import org.fuin.porelo.build.api.ReachableRepository;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** What the forges answer is judged and bounded, and one forge's failure is only its own. */
class ForgeRepositoriesTest {

    private static final String ONE = "https://one.example/";

    private static final String TWO = "https://two.example/";

    private static final String SHOP = "https://one.example/acme/shop";

    /** A harmless marker, never a token. */
    private static final String TOKEN = "marker";

    private final Map<String, ForgeRepositories.Pages> forges = new HashMap<>();

    private final List<String> asked = Collections.synchronizedList(new ArrayList<>());

    private final AtomicReference<Instant> now =
            new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));

    /** How often the instances were looked up, which every call does first. */
    private final AtomicInteger calls = new AtomicInteger();

    private String token = TOKEN;

    private String credential = "forge-token";

    private final ForgeRepositories repositories = within(Duration.ofMinutes(1));

    private ForgeRepositories within(final Duration limit) {
        return new ForgeRepositories(
                new ForgeRepositories.Parts(
                        chosen -> {
                            calls.incrementAndGet();
                            return new ForgeRepositories.Reach(
                                    instances(chosen),
                                    (instance, reading) -> {
                                        asked.add(instance.address());
                                        return reading.apply(forges.get(instance.address()));
                                    });
                        },
                        now::get,
                        limit));
    }

    private List<ForgeInstances.Instance> instances(final @Nullable String chosen) {
        return forges.keySet().stream()
                .sorted()
                .filter(each -> chosen == null || chosen.equals(each))
                .map(
                        each ->
                                new ForgeInstances.Instance(
                                        "forge-a", each, credential, null, token, null))
                .toList();
    }

    private static ReachableRepository row(final String https) {
        return row("acme/shop", https, null, "main");
    }

    private static ReachableRepository row(
            final String name,
            final String https,
            final @Nullable String ssh,
            final @Nullable String branch) {
        return new ReachableRepository(name, https, ssh, branch, true, null);
    }

    private static ForgeRepositories.Pages one(final ReachableRepository... rows) {
        return cursor -> new ReachablePage(List.of(rows), null);
    }

    private static ForgeRepositories.Pages failing(final RuntimeException failure) {
        return cursor -> {
            throw failure;
        };
    }

    private ForgeRefusal refusalOf(final ForgeRepositories.Pages pages) {
        forges.put(ONE, pages);
        now.set(now.get().plus(ForgeRepositories.LONGEST_REMEMBERED));
        final ForgeRepositories.Answer answer = repositories.read(null);
        assertThat(answer.refused()).as("the instances refused").hasSize(1);
        return answer.refused().getFirst();
    }

    private static ForgeRepositories.Pages numbered(final int[] asked, final int pages) {
        return cursor -> {
            final int page = ++asked[0];
            return new ReachablePage(
                    List.of(row("https://one.example/acme/r" + page)),
                    page < pages ? "p" + page : null);
        };
    }

    // Harm: a token withheld on this machine reads as a forge that is down.
    @Test
    void aWithheldTokenIsRefusedInItsOwnWords() {
        final ForgeRefusal refusal =
                refusalOf(
                        failing(
                                new org.fuin.porelo.build.api.LendingRefused(
                                        "this host's forge is being taken out", 75)));

        assertThat(refusal.reason()).as("why").isEqualTo(Reason.UNREACHABLE);
        assertThat(refusal.detail())
                .as("the words of the refusal, after the credential asked with")
                .isEqualTo("credential forge-token: this host's forge is being taken out");
    }

    // Harm: one forge that is down hides every other forge's repositories.
    @Test
    void anInstanceThatCannotAnswerIsNamedAndTheOthersStillAnswer() {
        forges.put(
                ONE, failing(new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.UNREACHABLE)));
        forges.put(TWO, one(row("https://two.example/acme/shop")));

        final ForgeRepositories.Answer answer = repositories.read(null);

        assertThat(answer.repositories())
                .as("the repositories")
                .extracting(ForgeRepository::instance)
                .containsExactly(TWO);
        assertThat(answer.refused())
                .as("the refused")
                .extracting(ForgeRefusal::instance, ForgeRefusal::reason)
                .containsExactly(tuple(ONE, Reason.UNREACHABLE));
    }

    // Harm: a person is told to renew a token when the forge is only busy.
    @Test
    void eachFailureHasItsOwnReasonAndNoneCarriesWhatAnAdapterWrote() {
        final ForgeRefusal limited = refusalOf(failing(ForgeDirectoryRefused.rateLimited(30)));
        assertThat(limited.reason()).as("a forge's limit").isEqualTo(Reason.RATE_LIMITED);
        assertThat(limited.detail()).as("when to ask again").contains("30 seconds");
        assertThat(
                        refusalOf(
                                        failing(
                                                new ForgeDirectoryRefused(
                                                        ForgeDirectoryRefused.Reason
                                                                .CREDENTIAL_REFUSED)))
                                .reason())
                .as("a token the forge does not honor")
                .isEqualTo(Reason.CREDENTIAL_REFUSED);
        assertThat(refusalOf(failing(new FunctionNotSupported("reachable"))).reason())
                .as("an adapter without the function")
                .isEqualTo(Reason.NOT_SUPPORTED);
        assertThat(refusalOf(failing(new BuildReaderException("lost", true))).reason())
                .as("no answer in time, or a connection that broke off")
                .isEqualTo(Reason.UNREACHABLE);
        final ForgeRefusal unread =
                refusalOf(failing(new BuildReaderException("adapter said " + TOKEN)));
        assertThat(unread.reason()).as("an answer that is none").isEqualTo(Reason.FORGE_ANSWER);
        assertThat(unread.detail()).as("its words").doesNotContain(TOKEN);
    }

    // Harm: the rest of the repositories is missing after a page that held none.
    @Test
    void aPageWithoutRowsIsNotTheEndWhileItNamesTheNext() {
        forges.put(
                ONE,
                cursor ->
                        cursor == null
                                ? new ReachablePage(List.of(), "next")
                                : new ReachablePage(List.of(row(SHOP)), null));

        assertThat(repositories.read(null).repositories()).as("the second page's").hasSize(1);
    }

    // Harm: a person takes the first hundred pages for everything there is.
    @Test
    void thePageAfterTheHundredthRefusesTheInstanceAndShowsNoneOfIt() {
        final int[] pages = {0};
        forges.put(ONE, numbered(pages, ForgeRepositories.MOST_PAGES));
        final ForgeRepositories.Answer all = repositories.read(null);
        assertThat(all.refused()).as("refused at a hundred pages").isEmpty();
        assertThat(all.repositories()).as("a hundred pages").hasSize(ForgeRepositories.MOST_PAGES);

        pages[0] = 0;
        forges.put(ONE, numbered(pages, ForgeRepositories.MOST_PAGES + 1));
        final ForgeRepositories.Answer answer = repositories.read(null);

        assertThat(answer.repositories()).as("rows of an instance past the bound").isEmpty();
        assertThat(answer.refused())
                .as("the refused")
                .extracting(ForgeRefusal::reason)
                .containsExactly(Reason.BOUNDS);
        assertThat(pages[0]).as("pages asked").isEqualTo(ForgeRepositories.MOST_PAGES);
    }

    // Harm: an adapter whose pages never end spends a hundred of the person's requests.
    @Test
    void aCursorThatComesAgainEndsTheReadingAtOnce() {
        final int[] calls = {0};
        final ForgeRefusal refusal =
                refusalOf(
                        cursor -> {
                            calls[0]++;
                            return new ReachablePage(List.of(), "same");
                        });

        assertThat(refusal.reason()).as("the reason").isEqualTo(Reason.FORGE_ANSWER);
        assertThat(calls[0]).as("pages asked").isEqualTo(2);
    }

    // Harm: a forge's text leads a start to another host, or moves the terminal's cursor.
    @Test
    void aRowThatIsNotSafeIsLeftOutAndCountedBesideTheGoodOnes() {
        for (final ReachableRepository each :
                List.of(
                        row("https://other.example/acme/shop"),
                        row("https://one.example:8443/acme/shop"),
                        row("https://marker@one.example/acme/shop"),
                        row("http://one.example/acme/shop"),
                        row("ssh://git@one.example/acme/shop"),
                        row("acme/sh\u001b[2Jop", SHOP, null, "main"),
                        row("acme/\u202epohs", SHOP, null, "main"),
                        row("a".repeat(ForgeRepositories.LONGEST + 1), SHOP, null, "main"),
                        row("acme/shop", SHOP, "ext::echo marker", "main"),
                        row("acme/shop", SHOP, "https://other.example/acme/shop", "main"),
                        row("acme/shop", SHOP, null, "-x"))) {
            forges.put(ONE, one(each, row(SHOP)));

            final ForgeRepositories.Answer answer = repositories.read(null);

            assertThat(answer.repositories())
                    .as("beside %s", each)
                    .extracting(ForgeRepository::https)
                    .containsExactly(SHOP);
            assertThat(answer.refused()).as("refused for %s", each).hasSize(1);
            assertThat(answer.refused().getFirst().reason()).isEqualTo(Reason.BOUNDS);
            assertThat(answer.refused().getFirst().detail())
                    .as("the count of what is left out")
                    .startsWith("credential forge-token: 1 repository is left out");
        }
    }

    @Test
    void anSshAddressMayHaveAHostOfItsOwnAndAnEmptyRepositoryHasNoDefaultBranch() {
        forges.put(ONE, one(row("acme/shop", SHOP, "git@ssh.one.example:acme/shop.git", null)));

        final ForgeRepositories.Answer answer = repositories.read(null);

        assertThat(answer.refused()).as("the refused").isEmpty();
        assertThat(answer.repositories())
                .as("the row, absent fields left out")
                .containsExactly(
                        new ForgeRepository(
                                ONE,
                                "forge-a",
                                "acme/shop",
                                SHOP,
                                "git@ssh.one.example:acme/shop.git",
                                null,
                                true,
                                null));
    }

    // Harm: forges together fill the daemon's memory, each of them inside its own bound.
    @Test
    void whatPassesTheBoundOfAllInstancesTogetherRefusesOnlyTheOneThatPassesIt() {
        final ReachableRepository[] most = new ReachableRepository[ForgeRepositories.MOST_ROWS];
        Arrays.fill(most, row(SHOP));
        forges.put(ONE, one(most));
        forges.put(TWO, one(row("https://two.example/acme/shop")));

        final ForgeRepositories.Answer answer = repositories.read(null);

        assertThat(answer.repositories()).as("rows shown").hasSize(ForgeRepositories.MOST_ROWS);
        assertThat(answer.refused())
                .as("the refused")
                .extracting(ForgeRefusal::instance, ForgeRefusal::reason)
                .containsExactly(tuple(TWO, Reason.BOUNDS));
    }

    /** One instance asked with two credentials: one for the whole, one for the part acme. */
    private ForgeRepositories withTwoCredentials(
            final ForgeRepositories.Pages whole, final ForgeRepositories.Pages part) {
        return new ForgeRepositories(
                new ForgeRepositories.Parts(
                        chosen ->
                                new ForgeRepositories.Reach(
                                        List.of(
                                                new ForgeInstances.Instance(
                                                        "forge-a", ONE, "whole", null, TOKEN, null),
                                                new ForgeInstances.Instance(
                                                        "forge-a", ONE, "part", "acme", TOKEN,
                                                        null)),
                                        (instance, reading) -> {
                                            asked.add(String.valueOf(instance.credential()));
                                            return reading.apply(
                                                    instance.part() == null ? whole : part);
                                        }),
                        now::get,
                        Duration.ofMinutes(1)));
    }

    // Harm: a list that is said to be left out still changes what another credential showed.
    @Test
    void aCredentialPastTheBoundChangesNoRowOfAnother() {
        final ReachableRepository[] most = new ReachableRepository[ForgeRepositories.MOST_ROWS];
        Arrays.setAll(most, i -> row("https://one.example/acme/r" + i));
        most[0] = row("acme/shop", SHOP, null, "other");

        final ForgeRepositories.Answer answer =
                withTwoCredentials(
                                one(
                                        row(SHOP),
                                        row("https://one.example/else/a"),
                                        row("https://one.example/else/b")),
                                one(most))
                        .read(null);

        assertThat(answer.repositories())
                .as("the rows of the one within the bound")
                .extracting(ForgeRepository::https, ForgeRepository::defaultBranch)
                .containsExactly(
                        tuple(SHOP, "main"),
                        tuple("https://one.example/else/a", "main"),
                        tuple("https://one.example/else/b", "main"));
        assertThat(answer.refused())
                .as("the one past it")
                .singleElement()
                .satisfies(
                        each -> {
                            assertThat(each.reason()).isEqualTo(Reason.BOUNDS);
                            assertThat(each.detail()).startsWith("credential part for acme: ");
                        });
    }

    // Harm: one token's limit hides what the person's other token of the same forge reaches.
    @Test
    void aLimitedCredentialIsLeftAloneWhileAnotherOfTheSameForgeIsAskedOn() {
        final ForgeRepositories both =
                withTwoCredentials(failing(ForgeDirectoryRefused.rateLimited(30)), one(row(SHOP)));
        both.read(null);

        final ForgeRepositories.Answer again = both.read(null);

        assertThat(again.repositories()).as("the other's").hasSize(1);
        assertThat(again.refused())
                .extracting(ForgeRefusal::reason)
                .containsExactly(Reason.RATE_LIMITED);
        assertThat(asked).as("asked").containsExactlyInAnyOrder("whole", "part", "part");
    }

    // Harm: a client's text becomes an address a token is sent to.
    @Test
    void theInstanceOnlyChoosesAmongThoseThePersonHasACredentialFor() {
        forges.put(ONE, one(row(SHOP)));
        forges.put(TWO, one(row("https://two.example/acme/shop")));

        assertThat(repositories.read(TWO).repositories())
                .as("of the one chosen")
                .extracting(ForgeRepository::instance)
                .containsExactly(TWO);
        assertThat(repositories.read("https://third.example/").refused())
                .as("of one without a credential")
                .extracting(ForgeRefusal::instance, ForgeRefusal::reason)
                .containsExactly(tuple("https://third.example/", Reason.NO_CREDENTIAL));
        assertThat(asked).as("the instances asked").containsExactly(TWO);
    }

    // Harm: typing in a window spends the person's requests on a forge that refuses.
    @Test
    void aRefusalIsAnsweredAgainForAMomentWithoutAskingTheForge() {
        forges.put(
                ONE, failing(new ForgeDirectoryRefused(ForgeDirectoryRefused.Reason.UNREACHABLE)));
        repositories.read(null);
        now.set(now.get().plus(ForgeRepositories.REMEMBERED).minusMillis(1));

        assertThat(repositories.read(null).refused()).as("the refusal again").hasSize(1);
        assertThat(asked).as("times asked within the moment").hasSize(1);

        now.set(now.get().plusMillis(1));
        repositories.read(null);
        assertThat(asked).as("times asked after it").hasSize(2);
    }

    // Harm: two windows opened at once read every page of a forge twice.
    @Test
    void callersAtTheSameTimeShareOneReading() throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch go = new CountDownLatch(1);
        forges.put(
                ONE,
                cursor -> {
                    started.countDown();
                    await(go);
                    return new ReachablePage(List.of(row(SHOP)), null);
                });
        final CompletableFuture<ForgeRepositories.Answer> first = new CompletableFuture<>();
        final CompletableFuture<ForgeRepositories.Answer> second = new CompletableFuture<>();
        Thread.ofPlatform().start(() -> first.complete(repositories.read(null)));
        assertThat(started.await(10, TimeUnit.SECONDS)).as("the first reading began").isTrue();
        final Thread joining =
                Thread.ofPlatform().start(() -> second.complete(repositories.read(null)));
        // Only waiting for a reading is left to it once it has looked up the instances.
        while (calls.get() < 2 || joining.getState() != Thread.State.WAITING) {
            assertThat(joining.isAlive()).as("the second caller waits").isTrue();
            Thread.sleep(5);
        }
        go.countDown();

        assertThat(first.get(10, TimeUnit.SECONDS).repositories()).as("the first's").hasSize(1);
        assertThat(second.get(10, TimeUnit.SECONDS).repositories()).as("the second's").hasSize(1);
        assertThat(asked).as("readings of the forge").hasSize(1);
    }

    // Harm: an adapter that answers slowly, page after page, holds every window for hours.
    @Test
    void anInstancePastItsDeadlineIsRefusedForAllWhoWaitAndAskedNoFurther() throws Exception {
        final CountDownLatch go = new CountDownLatch(1);
        final CountDownLatch ended = new CountDownLatch(1);
        final AtomicInteger pages = new AtomicInteger();
        final ForgeRepositories hurried =
                new ForgeRepositories(
                        new ForgeRepositories.Parts(
                                chosen ->
                                        new ForgeRepositories.Reach(
                                                instances(chosen),
                                                (instance, reading) -> {
                                                    asked.add(instance.address());
                                                    try {
                                                        return reading.apply(
                                                                forges.get(instance.address()));
                                                    } finally {
                                                        if (ONE.equals(instance.address())) {
                                                            ended.countDown();
                                                        }
                                                    }
                                                }),
                                now::get,
                                Duration.ofMillis(300)));
        forges.put(
                ONE,
                cursor -> {
                    await(go);
                    return new ReachablePage(List.of(), "p" + pages.incrementAndGet());
                });
        forges.put(TWO, one(row("https://two.example/acme/shop")));
        final CompletableFuture<ForgeRepositories.Answer> follower =
                CompletableFuture.supplyAsync(() -> hurried.read(ONE));

        final ForgeRepositories.Answer answer =
                CompletableFuture.supplyAsync(() -> hurried.read(null)).get(5, TimeUnit.SECONDS);

        assertThat(answer.repositories()).as("the other's").hasSize(1);
        for (final ForgeRepositories.Answer each :
                List.of(answer, follower.get(5, TimeUnit.SECONDS))) {
            assertThat(each.refused())
                    .as("the refused")
                    .extracting(ForgeRefusal::instance, ForgeRefusal::reason)
                    .containsExactly(tuple(ONE, Reason.UNREACHABLE));
            assertThat(each.refused().getFirst().detail()).as("why").contains("in time");
        }
        assertThat(asked).as("readings of the stuck one").containsOnlyOnce(ONE);
        go.countDown();
        assertThat(ended.await(5, TimeUnit.SECONDS)).as("the late reading ended").isTrue();
        assertThat(pages.get()).as("pages asked past the deadline").isEqualTo(1);
    }

    // Harm: a window that asks every few seconds spends the requests a forge has limited.
    @Test
    void aForgesOwnWaitIsKeptUpToABoundAndCountsDown() {
        forges.put(ONE, failing(ForgeDirectoryRefused.rateLimited(30)));
        repositories.read(null);
        now.set(now.get().plusSeconds(29));

        assertThat(repositories.read(null).refused().getFirst().detail())
                .as("what is left of the wait")
                .contains("ask again in 1 seconds");
        assertThat(asked).as("times asked within the wait").hasSize(1);

        now.set(now.get().plusSeconds(1));
        forges.put(ONE, failing(ForgeDirectoryRefused.rateLimited(Long.MAX_VALUE)));
        repositories.read(null);
        now.set(now.get().plus(ForgeRepositories.LONGEST_REMEMBERED).minusMillis(1));
        repositories.read(null);
        assertThat(asked).as("times asked within the bound").hasSize(2);

        now.set(now.get().plusMillis(1));
        repositories.read(null);
        assertThat(asked).as("times asked past the bound").hasSize(3);
    }

    // Harm: a person stores a new token and is still told that the old one is refused.
    @Test
    void anotherValueOrAnotherCredentialIsAskedWithAtOnce() {
        forges.put(
                ONE,
                failing(
                        new ForgeDirectoryRefused(
                                ForgeDirectoryRefused.Reason.CREDENTIAL_REFUSED)));
        repositories.read(null);
        repositories.read(null);
        assertThat(asked).as("times asked with the same one").hasSize(1);

        token = "marker-renewed";
        repositories.read(null);
        assertThat(asked).as("times asked after another value").hasSize(2);

        credential = "another-token";
        repositories.read(null);
        assertThat(asked).as("times asked after another credential").hasSize(3);
    }

    @Test
    void aCancelledReadingIsNotRemembered() {
        forges.put(ONE, failing(CommandException.cancelled(Command.of("echo", "marker"), "")));
        assertThat(repositories.read(null).refused()).as("the refused").hasSize(1);

        forges.put(ONE, one(row(SHOP)));
        assertThat(repositories.read(null).repositories()).as("the next call's").hasSize(1);
    }

    // Harm: one forge's answer that fills the memory hides every other forge's repositories.
    @Test
    void anErrorInOneReadingNamesItsInstanceAndLeavesTheOthersAnswered() {
        forges.put(
                ONE,
                cursor -> {
                    throw new StackOverflowError("marker");
                });
        forges.put(TWO, one(row("https://two.example/acme/shop")));

        final ForgeRepositories.Answer answer = repositories.read(null);

        assertThat(answer.repositories()).as("the other's").hasSize(1);
        assertThat(answer.refused())
                .as("the refused")
                .extracting(ForgeRefusal::instance, ForgeRefusal::reason)
                .containsExactly(tuple(ONE, Reason.UNREACHABLE));
    }

    // Harm: few rows of long names fill the memory the count of rows is to keep free.
    @Test
    void theCharactersOfTheRowsAreBoundedOfOneInstanceAndOfAllTogether() {
        final ReachableRepository large =
                row("a".repeat(ForgeRepositories.LONGEST), SHOP, null, "main");
        final long each = ForgeRepositories.LONGEST + SHOP.length() + "main".length();
        final int most = Math.toIntExact(ForgeRepositories.MOST_CHARACTERS / each);
        final ReachableRepository[] fitting = new ReachableRepository[most];
        Arrays.fill(fitting, large);
        final ReachableRepository[] tooMany = new ReachableRepository[most + 1];
        Arrays.fill(tooMany, large);
        forges.put(ONE, one(tooMany));
        assertThat(repositories.read(null).refused())
                .as("one instance past the bound")
                .extracting(ForgeRefusal::reason)
                .containsExactly(Reason.BOUNDS);

        now.set(now.get().plus(ForgeRepositories.REMEMBERED));
        forges.put(ONE, one(fitting));
        forges.put(
                TWO,
                one(
                        row(
                                "a".repeat(ForgeRepositories.LONGEST),
                                "https://two.example/acme/shop",
                                null,
                                "main")));
        final ForgeRepositories.Answer answer = repositories.read(null);
        assertThat(answer.repositories()).as("the one within it").hasSize(most);
        assertThat(answer.refused())
                .as("the one that passes it")
                .extracting(ForgeRefusal::instance, ForgeRefusal::reason)
                .containsExactly(tuple(TWO, Reason.BOUNDS));
    }

    @Test
    void aCursorLongerThanAnyIsNotTakenBackToTheAdapter() {
        final int[] calls = {0};
        final ForgeRefusal refusal =
                refusalOf(
                        cursor -> {
                            calls[0]++;
                            return new ReachablePage(
                                    List.of(),
                                    cursor == null
                                            ? "c".repeat(ForgeRepositories.LONGEST_CURSOR + 1)
                                            : null);
                        });

        assertThat(refusal.reason()).as("the reason").isEqualTo(Reason.FORGE_ANSWER);
        assertThat(calls[0]).as("pages asked").isEqualTo(1);
    }

    @Test
    void thePortHttpsImpliesIsTheSameAsNone() {
        forges.put(ONE, one(row("https://one.example:443/acme/shop")));

        assertThat(repositories.read(null).repositories()).as("the rows").hasSize(1);
    }

    private static void await(final CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (final InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
    }

    // Harm: a token reaches a log through an instance's words.
    @Test
    void anInstanceNamesNoToken() {
        assertThat(new ForgeInstances.Instance("forge-a", ONE, "a", null, TOKEN, null).toString())
                .as("as it may reach a log")
                .doesNotContain(TOKEN);
    }
}
