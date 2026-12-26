package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.process.ProcessCommandRunner;
import org.fuin.porelo.core.process.StepLog;
import org.fuin.porelo.gate.GitCredentials;
import org.fuin.porelo.gate.SourceRemote;
import org.fuin.porelo.gate.SubtreeHistory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Whether each source of a checkout can take part in a start; the sources are real repositories.
 */
class SourceChecksTest {

    private static final String TASK = "porelo/t";

    /** A remote address; the runner answers for it from the repository it stands for. */
    private static final String FORGE = "https://forge.example/acme/lib.git";

    @TempDir Path dir;

    private final CommandRunner real = new ProcessCommandRunner();

    private final List<String> asked = new CopyOnWriteArrayList<>();

    private final Map<String, SourceChecks.Confirmed> confirmed = new HashMap<>();

    private String refusedPush = "";

    private UpstreamProbe.Cause cause = UpstreamProbe.Cause.UNREADABLE;

    private boolean covered = true;

    private boolean credentialMissing;

    private boolean traced = true;

    private KeptAnswers.Reading kept = KeptAnswers.Reading.NONE;

    private CheckParts lines = CheckParts.UNWRITTEN;

    /** What happens before a command runs, by its line. */
    private Consumer<String> running = line -> {};

    /** What git prints for the branches asked for, or {@code null} for what the repository says. */
    private String listing;

    private GitCredentials lending = url -> GitCredentials.Lease.EMPTY;

    private Path one;

    private Path two;

    private String split;

    @BeforeEach
    void sources() {
        one = repository("one");
        two = repository("two");
        split = git(one, "rev-parse", "HEAD");
        git(one, "commit", "-q", "--allow-empty", "-m", "later");
    }

    @Test
    void theChecksOfAMadeCheckoutTakeTheOrderItsSourcesWereChosenIn() {
        assertThat(
                        SourceChecks.inOrderOf(
                                List.of(named("app"), named("lib"), named("zoo")),
                                List.of("zoo", "app", "lib")))
                .extracting(SourceChecks.Check::directory)
                .containsExactly("zoo", "app", "lib");
        assertThat(SourceChecks.inOrderOf(List.of(named("app"), named("lib")), List.of()))
                .as("a checkout nobody chose sources for")
                .extracting(SourceChecks.Check::directory)
                .containsExactly("app", "lib");
    }

    private static SourceChecks.Check named(final String directory) {
        return new SourceChecks.Check(
                directory, null, null, SourceChecks.Outcome.READY, null, "", null, null, "", "");
    }

    @Test
    void aSourceThatCannotTakePartIsNeverRecorded() {
        final SourceChecks.Check refused =
                new SourceChecks.Check(
                        "lib",
                        "/srv/lib.git",
                        "main",
                        SourceChecks.Outcome.ADDRESS_UNCONFIRMED,
                        null,
                        "",
                        null,
                        null,
                        "a".repeat(40),
                        "c".repeat(40));

        assertThatThrownBy(
                        () -> SourceChecks.recorded("c".repeat(40), List.of(refused), "porelo/t"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCheckoutWithoutASubtreeHasNoSourceEvenWithASubmodule() {
        assertThat(
                        check(
                                new SubtreeHistory.Reading(
                                        "c", List.of(), List.of(), List.of("m"), false)))
                .isEmpty();
        assertThat(asked).isEmpty();
    }

    @Test
    void aConfirmedSourceOnThisMachineIsReadyWithItsPushUnchecked() {
        confirmed.put("lib", at(one));

        final SourceChecks.Check check = only(check(reading(found("lib", split))));

        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.READY);
        assertThat(check.pushChecked()).isFalse();
        assertThat(check.address()).isEqualTo(one.toString());
        assertThat(check.split()).isEqualTo(split);
        assertThat(asked).noneMatch(command -> command.contains(" push "));
    }

    @Test
    void anAddressARemoteSuggestsIsNamedAndNeverAsked() {
        final SourceChecks.Check check =
                only(
                        check(
                                reading(
                                        found(
                                                "lib",
                                                split,
                                                true,
                                                new SubtreeHistory.Remote(
                                                        "up", one.toString(), "main")))));

        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.ADDRESS_UNCONFIRMED);
        assertThat(check.address()).isEqualTo(one.toString());
        assertThat(check.branch()).isEqualTo("main");
        assertThat(check.detail()).contains("porelo task subtree-source keep 'lib'");
        assertThat(asked).isEmpty();
    }

    @Test
    void withoutOneAddressToSuggestItIsUnknown() {
        assertThat(only(check(reading(found("lib", split)))).outcome())
                .isEqualTo(SourceChecks.Outcome.ADDRESS_UNKNOWN);
        assertThat(
                        only(check(
                                        reading(
                                                found(
                                                        "lib",
                                                        split,
                                                        true,
                                                        new SubtreeHistory.Remote(
                                                                "a", one.toString(), null),
                                                        new SubtreeHistory.Remote(
                                                                "b", two.toString(), null)))))
                                .outcome())
                .isEqualTo(SourceChecks.Outcome.ADDRESS_UNKNOWN);
    }

    @Test
    void anAddressThatDoesNotHoldItsCommitIsNotItsAddress() {
        confirmed.put("lib", at(two));

        assertThat(only(check(reading(found("lib", split)))).outcome())
                .isEqualTo(SourceChecks.Outcome.ADDRESS_UNKNOWN);
    }

    @Test
    void aWholeHistoryIsRefused() {
        confirmed.put("lib", at(one));

        assertThat(only(check(reading(found("lib", split, false)))).outcome())
                .isEqualTo(SourceChecks.Outcome.NOT_SQUASHED);
    }

    @Test
    void aSubmoduleBesideASubtreeIsRefusedAndNoSourceIsAsked() {
        confirmed.put("lib", at(one));

        final List<SourceChecks.Check> checks =
                check(
                        new SubtreeHistory.Reading(
                                "c",
                                List.of(found("lib", split)),
                                List.of(),
                                List.of("vendored"),
                                false));

        assertThat(checks)
                .extracting(SourceChecks.Check::directory, SourceChecks.Check::outcome)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("lib", SourceChecks.Outcome.READY),
                        org.assertj.core.groups.Tuple.tuple(
                                "vendored", SourceChecks.Outcome.SUBMODULE));
        assertThat(SourceChecks.ready(checks)).isFalse();
        assertThat(asked).isEmpty();
    }

    @Test
    void aSubtreeOnlyTheCheckoutHasIsNotOnTheBase() {
        final List<SourceChecks.Check> checks =
                checks().of(
                                new SourceChecks.Asked(
                                        reading(), reading(found("lib", split)), List.of(), TASK));

        assertThat(only(checks).outcome()).isEqualTo(SourceChecks.Outcome.NOT_ON_BASE);
    }

    @Test
    void sourcesThatWouldMeetAreRefused() {
        confirmed.put("a", at(one));
        confirmed.put("b", at(one));
        assertThat(check(reading(found("a", split), found("b", split))))
                .extracting(SourceChecks.Check::outcome)
                .as("one address")
                .containsOnly(SourceChecks.Outcome.NOT_ALLOWED)
                .hasSize(2);

        confirmed.put("b", at(two));
        confirmed.put("a/b", at(two));
        assertThat(check(reading(found("a", split), found("a/b", split))))
                .extracting(SourceChecks.Check::outcome)
                .as("one directory in the other")
                .containsOnly(SourceChecks.Outcome.NOT_ALLOWED)
                .hasSize(2);

        confirmed.put("A", at(two));
        assertThat(check(reading(found("a", split), found("A", split))))
                .extracting(SourceChecks.Check::outcome)
                .as("one directory in other letters")
                .containsOnly(SourceChecks.Outcome.DIRECTORY_TAKEN)
                .hasSize(2);

        assertThat(
                        only(checks().of(
                                                new SourceChecks.Asked(
                                                        reading(found("a", split)),
                                                        null,
                                                        List.of(one.toString()),
                                                        TASK)))
                                .outcome())
                .as("the checkout's own address")
                .isEqualTo(SourceChecks.Outcome.NOT_ALLOWED);
        assertThat(asked).isEmpty();
    }

    @Test
    void aBranchThatIsMissingOrTakenIsSaid() {
        confirmed.put("lib", new SourceChecks.Confirmed(one.toString(), "gone"));
        assertThat(only(check(reading(found("lib", split)))).outcome())
                .isEqualTo(SourceChecks.Outcome.UNKNOWN_BRANCH);

        confirmed.put("lib", at(one));
        git(one, "branch", TASK);
        assertThat(only(check(reading(found("lib", split)))).outcome())
                .isEqualTo(SourceChecks.Outcome.BRANCH_TAKEN);
    }

    @Test
    void aPathWithoutARepositoryIsUnreadableInOurOwnWords() {
        confirmed.put("lib", at(dir.resolve("none")));

        final SourceChecks.Check check = only(check(reading(found("lib", split))));

        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.UNREADABLE);
        assertThat(check.detail()).doesNotContain("fatal");
    }

    @Test
    void aForgesAnswerToAPushCountsOnlyWhereAnAdapterCoversIt() {
        confirmed.put("lib", new SourceChecks.Confirmed(FORGE, "main"));
        assertThat(only(check(reading(found("lib", split)))).pushChecked()).isTrue();

        covered = false;
        final SourceChecks.Check plain = only(check(reading(found("lib", split))));
        assertThat(plain.outcome()).isEqualTo(SourceChecks.Outcome.READY);
        assertThat(plain.pushChecked()).isFalse();
    }

    @Test
    void aForgeThatTakesNoPushRefusesTheStartWithoutItsWords() {
        confirmed.put("lib", new SourceChecks.Confirmed(FORGE, "main"));
        refusedPush = "marker-said: the requested URL returned error: 403";
        cause = UpstreamProbe.Cause.KEY_REFUSED;

        final SourceChecks.Check check = only(check(reading(found("lib", split))));
        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.PUSH_REFUSED);
        assertThat(check.detail()).doesNotContain("marker-said");
        assertThat(check.toString()).doesNotContain("marker-said");

        credentialMissing = true;
        assertThat(only(check(reading(found("lib", split)))).outcome())
                .isEqualTo(SourceChecks.Outcome.CREDENTIAL_MISSING);

        cause = UpstreamProbe.Cause.UNKNOWN_HOST_KEY;
        final SourceChecks.Check unmet = only(check(reading(found("lib", split))));
        assertThat(unmet.outcome()).isEqualTo(SourceChecks.Outcome.UNKNOWN_HOST_KEY);
        assertThat(unmet.host()).isEqualTo("forge.example");
    }

    @Test
    void theAddressIsNotInWhatAMistakenLogLineWouldPrint() {
        confirmed.put("lib", at(one));

        assertThat(only(check(reading(found("lib", split)))).toString())
                .doesNotContain(one.toString());
        assertThat(at(one).toString()).doesNotContain(one.toString());
    }

    private static final String COMMIT = "a".repeat(40);

    private SourceChecks.Check chosen(final String branch, final String task) {
        return only(checks().chosen(List.of(new SourceChecks.Chosen("lib", FORGE, branch)), task));
    }

    private long times(final String question) {
        return asked.stream().filter(line -> line.contains(" " + question + " ")).count();
    }

    @Test
    void theFirstAnswerGivesTheDefaultBranchAndItsCommit() {
        final SourceChecks.Check check = chosen(null, TASK);

        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.READY);
        assertThat(check.branch()).isEqualTo("main");
        assertThat(times("ls-remote")).as("questions for branches").isEqualTo(1);
    }

    @Test
    void aDefaultBranchWithoutACommitIsAskedForAndRefused() {
        for (final String said :
                List.of(
                        "ref: refs/heads/main\tHEAD\n",
                        "ref: refs/heads/main\tHEAD\nno-commit\tHEAD\n")) {
            asked.clear();
            listing = said;

            final SourceChecks.Check check = chosen(null, TASK);

            assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.UNKNOWN_BRANCH);
            assertThat(check.detail()).isEqualTo("it has no commit on its default branch yet");
            assertThat(times("ls-remote")).isEqualTo(2);
        }
    }

    @Test
    void aDefaultBranchMissingAmongAllThatWereListedIsRefusedWhateverTheHeadSays() {
        listing =
                "ref: refs/heads/main\tHEAD\n"
                        + COMMIT
                        + "\tHEAD\n"
                        + COMMIT
                        + "\trefs/heads/other\n";
        running =
                line -> {
                    if (line.contains(" ls-remote ") && line.endsWith(" refs/heads/main")) {
                        listing = "ref: refs/heads/main\tHEAD\n" + COMMIT + "\tHEAD\n";
                    }
                };

        final SourceChecks.Check check = chosen(null, null);

        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.UNKNOWN_BRANCH);
        assertThat(check.detail()).isEqualTo("it has no commit on its default branch yet");
    }

    @Test
    void aDetachedHeadNamesNoDefaultBranch() {
        listing = COMMIT + "\tHEAD\n";

        final SourceChecks.Check check = chosen(null, TASK);

        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.UNKNOWN_BRANCH);
        assertThat(check.detail()).isEqualTo("its address names no default branch: choose one");
    }

    private static void await(final CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("what the test waits for did not come");
            }
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw CommandException.cancelled(Command.of("git"), "");
        }
    }

    @Test
    void thePushIsAskedBesideTheFirstQuestion() {
        final CountDownLatch both = new CountDownLatch(2);
        running =
                line -> {
                    if (line.contains(" ls-remote ") || line.contains(" push ")) {
                        both.countDown();
                        await(both);
                    }
                };

        final SourceChecks.Check check = chosen("main", TASK);

        assertThat(check.outcome()).as(check.detail()).isEqualTo(SourceChecks.Outcome.READY);
        assertThat(check.pushChecked()).isTrue();
    }

    /** Lends as the vault would, noting who takes a loan and when each comes back. */
    private final class Lending implements GitCredentials {

        private final List<String> events = new CopyOnWriteArrayList<>();

        private final Set<Thread> takers = ConcurrentHashMap.newKeySet();

        private RuntimeException refusingPush;

        @Override
        public Lease forUrl(final String url) {
            return lend("read");
        }

        @Override
        public Lease forPush(final String url) {
            if (refusingPush != null) {
                events.add("push refused");
                throw refusingPush;
            }
            return lend("push");
        }

        private Lease lend(final String what) {
            takers.add(Thread.currentThread());
            events.add(what + " lent");
            return new Lease() {
                @Override
                public Map<String, String> environment() {
                    return Map.of();
                }

                @Override
                public List<String> arguments() {
                    return List.of();
                }

                @Override
                public void close() {
                    events.add(what + " returned");
                }
            };
        }
    }

    /** Holds the push's git until it is ended, and notes that in the loans' events. */
    private AtomicReference<Thread> heldPush(final Lending loans, final Runnable first) {
        final CountDownLatch pushing = new CountDownLatch(1);
        final AtomicReference<Thread> pusher = new AtomicReference<>();
        running =
                line -> {
                    if (line.contains(" push ")) {
                        pusher.set(Thread.currentThread());
                        pushing.countDown();
                        try {
                            await(new CountDownLatch(1));
                        } finally {
                            loans.events.add("push ended");
                        }
                    } else if (line.contains(" ls-remote ")) {
                        await(pushing);
                        first.run();
                    }
                };
        lending = loans;
        return pusher;
    }

    @Test
    void aTakenBranchEndsThePushAndItsThreadBeforeTheLoansGoBack() {
        git(one, "branch", TASK);
        final Lending loans = new Lending();
        final AtomicReference<Thread> pusher = heldPush(loans, () -> {});

        assertThat(chosen("main", TASK).outcome()).isEqualTo(SourceChecks.Outcome.BRANCH_TAKEN);

        assertThat(pusher.get().isAlive()).as("the push's thread").isFalse();
        assertThat(loans.events)
                .containsExactly(
                        "read lent", "push lent", "push ended", "push returned", "read returned");
    }

    @Test
    void aFirstQuestionThatThrowsEndsThePushToo() {
        final Lending loans = new Lending();
        final AtomicReference<Thread> pusher =
                heldPush(
                        loans,
                        () -> {
                            throw new CommandException(
                                    Command.of("git"), new java.io.IOException("no git"));
                        });

        final SourceChecks.Check check = chosen("main", TASK);

        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.UNREADABLE);
        assertThat(check.detail()).isEqualTo("it could not be asked (CommandException)");
        assertThat(pusher.get().isAlive()).as("the push's thread").isFalse();
        assertThat(loans.events).endsWith("push ended", "push returned", "read returned");
    }

    @Test
    void bothLoansAreTakenInTurnOnOneThreadBeforeEitherQuestion() {
        final Lending loans = new Lending();
        lending = loans;
        running =
                line -> {
                    if (line.contains(" ls-remote ") || line.contains(" push ")) {
                        loans.events.add("asked");
                    }
                };

        assertThat(chosen("main", TASK).outcome()).isEqualTo(SourceChecks.Outcome.READY);

        assertThat(loans.events)
                .containsExactly(
                        "read lent",
                        "push lent",
                        "asked",
                        "asked",
                        "push returned",
                        "read returned");
        assertThat(loans.takers).hasSize(1);
    }

    @Test
    void anAddressThatCannotBeReadIsRefusedForThatWhateverThePushSays() {
        running =
                line -> {
                    if (line.contains(" ls-remote ")) {
                        throw CommandException.timedOut(
                                Command.of("git"), Duration.ofSeconds(30), "");
                    }
                };
        assertThat(chosen("main", TASK).detail())
                .as("the push would be taken")
                .isEqualTo("its address did not answer in time");

        final Lending loans = new Lending();
        lending = loans;
        for (final RuntimeException refusal :
                List.of(
                        new CredentialRefusal("CREDENTIAL_ENDED", "ended"),
                        CommandException.timedOut(Command.of("git"), Duration.ofSeconds(30), ""))) {
            loans.refusingPush = refusal;
            credentialMissing = true;
            final SourceChecks.Check check = chosen("main", TASK);
            assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.UNREADABLE);
            assertThat(check.detail()).isEqualTo("its address did not answer in time");
        }
        assertThat(loans.events).contains("push refused");
    }

    @Test
    void aBranchTakenIsSaidBeforeALoanThatWasRefused() {
        git(one, "branch", TASK);
        final Lending loans = new Lending();
        loans.refusingPush = new CredentialRefusal("CREDENTIAL_ENDED", "ended");
        lending = loans;
        credentialMissing = true;

        assertThat(chosen("main", TASK).outcome()).isEqualTo(SourceChecks.Outcome.BRANCH_TAKEN);
    }

    @Test
    void aLoanRefusedForThePushIsSaidAsItCame() {
        final Lending loans = new Lending();
        lending = loans;
        loans.refusingPush = new CredentialRefusal("CREDENTIAL_ENDED", "ended");
        credentialMissing = true;
        assertThat(chosen("main", TASK).outcome())
                .isEqualTo(SourceChecks.Outcome.CREDENTIAL_MISSING);

        loans.refusingPush =
                new CommandException(Command.of("git"), new java.io.IOException("no git"));
        assertThat(chosen("main", TASK).detail())
                .isEqualTo("it could not be asked (CommandException)");
        assertThat(loans.events).endsWith("read lent", "push refused", "read returned");
    }

    @Test
    void aPushThatFailsBesideAReadableAddressIsSaidAsBefore() {
        refusedPush = "marker-said: 403";
        cause = UpstreamProbe.Cause.KEY_REFUSED;
        assertThat(chosen("main", TASK).outcome()).isEqualTo(SourceChecks.Outcome.PUSH_REFUSED);

        running =
                line -> {
                    if (line.contains(" push ")) {
                        throw CommandException.timedOut(
                                Command.of("git"), Duration.ofSeconds(30), "");
                    }
                };
        assertThat(chosen("main", TASK).detail()).isEqualTo("its address did not answer in time");
    }

    @Test
    void aSubtreesPushIsLentAndAskedOnlyOnceItsHistoryIsFound() {
        final Lending loans = new Lending();
        lending = loans;
        confirmed.put("lib", new SourceChecks.Confirmed(FORGE, "main"));
        running =
                line -> {
                    if (line.contains(" push ")) {
                        loans.events.add("pushed");
                    } else if (line.contains(" ls-remote ") || line.contains(" fetch ")) {
                        loans.events.add("read");
                    }
                };

        assertThat(only(check(reading(found("lib", split)))).outcome())
                .isEqualTo(SourceChecks.Outcome.READY);
        assertThat(loans.events.stream().filter("read"::equals).count())
                .as("its branches, then its history")
                .isGreaterThanOrEqualTo(2);
        assertThat(loans.events.indexOf("push lent"))
                .as("the push's credential is taken after all that is read")
                .isGreaterThan(loans.events.lastIndexOf("read"));
        assertThat(loans.events).endsWith("push lent", "pushed", "push returned");

        loans.events.clear();
        assertThat(only(check(reading(found("lib", COMMIT)))).outcome())
                .isEqualTo(SourceChecks.Outcome.ADDRESS_UNKNOWN);
        assertThat(loans.events).as("the wrong address").doesNotContain("push lent", "pushed");
    }

    @Test
    void aRepositoryChosenOnThisMachineIsNeverAskedForAPush() {
        final Lending loans = new Lending();
        lending = loans;

        final SourceChecks.Check check =
                only(
                        checks().chosen(
                                        List.of(
                                                new SourceChecks.Chosen(
                                                        "lib", one.toString(), "main")),
                                        TASK));

        assertThat(check.outcome()).isEqualTo(SourceChecks.Outcome.READY);
        assertThat(times("push")).isZero();
        assertThat(loans.events).doesNotContain("push lent");
    }

    // Harm: a check that waits for one repository does not say for which question, or names it.
    @Test
    void eachQuestionOfACheckHasItsLinesAndNoneNamesARepository() {
        lines = CheckParts.WRITTEN;
        confirmed.put("lib", new SourceChecks.Confirmed(FORGE, "main"));
        confirmed.put("two", at(two));
        final String other = git(two, "rev-parse", "HEAD");

        final List<String> written =
                written(() -> check(reading(found("lib", split), found("two", other))));

        assertThat(written)
                .extracting(line -> line.split(" ")[4])
                .containsExactlyInAnyOrder(
                        "check-source-branches",
                        "check-source-branches",
                        "check-source-branches",
                        "check-source-branches",
                        "check-source-history",
                        "check-source-history",
                        "check-source-history",
                        "check-source-history",
                        "check-source-push",
                        "check-source-push");
        assertThat(written).filteredOn(line -> line.contains(" end result=ok ")).hasSize(5);
        assertThat(written)
                .allMatch(line -> line.contains(" task=- "))
                .noneMatch(line -> line.contains("lib") || line.contains("two"));
        assertThat(written)
                .extracting(line -> line.split(" ")[2])
                .as("each question's own number")
                .containsOnly("step=1", "step=2", "step=3", "step=4", "step=5");
    }

    @Test
    void aHistoryThatLacksTheCommitHasFailed() {
        lines = CheckParts.WRITTEN;
        confirmed.put("lib", at(two));

        assertThat(written(() -> check(reading(found("lib", split)))))
                .filteredOn(line -> line.contains(" check-source-history end "))
                .singleElement()
                .asString()
                .contains(" result=failed ");
    }

    @Test
    void aQuestionThatGotNoAnswerHasFailed() {
        lines = CheckParts.WRITTEN;
        confirmed.put("lib", new SourceChecks.Confirmed(FORGE, "main"));
        refusedPush = "marker-said";

        assertThat(written(() -> check(reading(found("lib", split)))))
                .last()
                .asString()
                .contains(" check-source-push end result=failed ")
                .doesNotContain("marker-said");
    }

    // Harm: a start shows its repositories' questions beside the step that holds them already.
    @Test
    void theSameQuestionsOfAStartHaveNoLines() {
        confirmed.put("lib", new SourceChecks.Confirmed(FORGE, "main"));

        assertThat(written(() -> check(reading(found("lib", split))))).isEmpty();
        assertThat(asked).as("they were asked").isNotEmpty();
    }

    private static List<String> written(final Runnable check) {
        final List<String> written = new CopyOnWriteArrayList<>();
        try (StepLog.Installed _ = StepLog.install(StepLog.of("porelod", written::add))) {
            check.run();
        }
        return written;
    }

    private List<SourceChecks.Check> check(final SubtreeHistory.Reading reading) {
        return checks().of(new SourceChecks.Asked(reading, null, List.of(), TASK));
    }

    private SourceChecks checks() {
        final CommandRunner runner =
                command -> {
                    final String line = String.join(" ", command.arguments());
                    asked.add(line);
                    running.accept(line);
                    if (listing != null && line.contains(" ls-remote ")) {
                        return new CommandResult(command, 0, listing, "", false);
                    }
                    if (line.contains(" push ") && !refusedPush.isEmpty()) {
                        return new CommandResult(command, 128, "", refusedPush, false);
                    }
                    // The forge's address stands for the repository on this machine.
                    final List<String> mapped =
                            command.arguments().stream()
                                    .map(each -> each.equals(FORGE) ? one.toString() : each)
                                    .toList();
                    return real.run(
                            new Command(
                                            mapped,
                                            command.workingDirectory(),
                                            command.environment(),
                                            command.input(),
                                            true)
                                    .withEnvironment(Map.of("GIT_ALLOW_PROTOCOL", "file")));
                };
        return new SourceChecks(
                new SourceChecks.Parts(
                        new SourceRemote(
                                runner, lending, UnaryOperator.identity(), Duration.ofSeconds(30)),
                        confirmed::get,
                        (address, said) -> new UpstreamProbe.Answer(cause, "our words", ""),
                        address -> covered,
                        address -> credentialMissing ? missing(address) : null,
                        RepositoryAddress::sameUpstream,
                        address -> traced),
                lines,
                kept);
    }

    private static MissingCredential missing(final String address) {
        return new MissingCredential(
                "git",
                null,
                new CredentialNeed(
                        Credential.Instance.at("git", address),
                        "git",
                        null,
                        NeedCredentials.PERSON,
                        null,
                        null),
                "",
                List.of("porelo", "credentials", "declare"),
                "ask-again");
    }

    private static SourceChecks.Check only(final List<SourceChecks.Check> checks) {
        assertThat(checks).hasSize(1);
        return checks.getFirst();
    }

    private static SourceChecks.Confirmed at(final Path repository) {
        return new SourceChecks.Confirmed(repository.toString(), "main");
    }

    private static SubtreeHistory.Reading reading(final SubtreeHistory.Found... found) {
        return new SubtreeHistory.Reading("c", List.of(found), List.of(), List.of(), false);
    }

    private static SubtreeHistory.Found found(final String directory, final String split) {
        return found(directory, split, true);
    }

    private static SubtreeHistory.Found found(
            final String directory,
            final String split,
            final boolean squashed,
            final SubtreeHistory.Remote... remotes) {
        return new SubtreeHistory.Found(directory, split, "c", squashed, List.of(remotes));
    }

    private Path repository(final String name) {
        final Path made = dir.resolve(name);
        git(dir, "init", "-q", "-b", "main", made.toString());
        git(made, "commit", "-q", "--allow-empty", "-m", name);
        assertThat(Files.isDirectory(made.resolve(".git"))).isTrue();
        return made;
    }

    private String git(final Path where, final String... arguments) {
        final List<String> all = new ArrayList<>(List.of("git"));
        all.addAll(List.of(arguments));
        return real.runOrFail(
                        Command.of(all)
                                .in(where)
                                .withEnvironment(
                                        Map.of(
                                                "GIT_CONFIG_GLOBAL", "/dev/null",
                                                "GIT_AUTHOR_NAME", "T",
                                                "GIT_AUTHOR_EMAIL", "t@example.org",
                                                "GIT_COMMITTER_NAME", "T",
                                                "GIT_COMMITTER_EMAIL", "t@example.org")))
                .standardOutput()
                .strip();
    }

    /** Checks as a machine does on which nothing changes. */
    private void keeping() {
        final AccessStamp stamp =
                AccessStamp.of(
                        AccessStamp.Parts.of(
                                new PoreloContext(
                                        real,
                                        new PoreloPaths(
                                                XdgPaths.of(name -> null, dir), dir.resolve("bin")),
                                        arguments -> 0)),
                        "p",
                        dir.resolve("project.yml"));
        assertThat(stamp).isNotNull();
        kept = new KeptAnswers().reading(() -> stamp, org.fuin.porelo.wire.LimitFactors.DEFAULT);
    }

    @Test
    void aReadySourceIsNotAskedAgainForTheSameQuestionAndIsAnsweredTheSame() {
        keeping();
        final SourceChecks.Check first = chosen(null, TASK);
        assertThat(first.outcome()).as(first.detail()).isEqualTo(SourceChecks.Outcome.READY);
        final int questions = asked.size();

        assertThat(chosen(null, TASK)).as("with its default branch named").isEqualTo(first);
        assertThat(asked).as("nothing was asked").hasSize(questions);

        chosen("main", TASK);
        assertThat(asked).as("another branch").hasSizeGreaterThan(questions);
        final int then = asked.size();
        chosen(null, TASK + "2");
        assertThat(asked).as("another branch of the task").hasSizeGreaterThan(then);
    }

    // Harm: the person puts a refusal right and is told of it again.
    @Test
    void aRefusedSourceIsAskedAgain() {
        keeping();
        refusedPush = "marker-said";
        assertThat(chosen("main", TASK).outcome()).isNotEqualTo(SourceChecks.Outcome.READY);
        refusedPush = "";

        assertThat(chosen("main", TASK).outcome()).isEqualTo(SourceChecks.Outcome.READY);
    }

    // Harm: a key taken out of the ssh agent still counts, since nothing here shows it is gone.
    @Test
    void whatAnUntracedAccessAnsweredIsNotKept() {
        keeping();
        traced = false;
        chosen("main", TASK);
        final int questions = asked.size();

        chosen("main", TASK);

        assertThat(asked).hasSize(2 * questions);
    }

    // Harm: a check nobody waits for any more is taken for a refusal, or for an answer to keep.
    @Test
    void aCheckCalledOffIsNoAnswerAndNothingOfItIsKept() {
        keeping();
        final Thread check = Thread.currentThread();
        running =
                line -> {
                    if (line.contains(" ls-remote ")) {
                        check.interrupt();
                        real.run(Command.of("sleep", "30"));
                    }
                };
        try {
            assertThatThrownBy(() -> chosen("main", TASK)).isInstanceOf(CalledOff.class);
            assertThat(Thread.currentThread().isInterrupted())
                    .as("whoever asked still sees the interrupt")
                    .isTrue();
        } finally {
            Thread.interrupted();
        }
        running = line -> {};
        final int questions = asked.size();

        assertThat(chosen("main", TASK).outcome()).isEqualTo(SourceChecks.Outcome.READY);
        assertThat(asked).hasSizeGreaterThan(questions);
    }
}
