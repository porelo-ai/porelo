package org.fuin.porelo.clearance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Tests for {@link ClearanceHub}. */
class ClearanceHubTest {

    private static final Blocked ONE_ONE_ONE_ONE =
            new Blocked("1.1.1.1", 443, "tcp", "1.1.1.1:443");

    private static final Blocked QUAD_NINE = new Blocked("9.9.9.9", 443, "tcp", "9.9.9.9:443");

    private final List<String> allowed = new ArrayList<>();

    private final List<Decision> announced = new java.util.concurrent.CopyOnWriteArrayList<>();

    private final AtomicInteger asked = new AtomicInteger();

    private ClearanceHub hub(Verdict answer) {
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            asked.incrementAndGet();
                            return answer;
                        },
                        (address, name, sequence) -> {
                            allowed.add(address);
                            return ClearanceHub.AllowResult.APPLIED;
                        });
        hub.onDecision(announced::add);
        return hub;
    }

    @Test
    void anAnswerOvertakingHandleStillUsesThePublishedQuestionsNameAndSequence() {
        final java.util.concurrent.atomic.AtomicLong sequence =
                new java.util.concurrent.atomic.AtomicLong(7);
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> Verdict.ALLOW,
                        (address, name, raised) -> {
                            assertThat(name).isEqualTo(DOCS.name());
                            assertThat(raised).isEqualTo(7);
                            return ClearanceHub.AllowResult.WITHDRAWN;
                        });
        hub.questionSequence(sequence::get);
        hub.prepare(DOCS);
        sequence.set(8);

        assertThat(hub.decide(DOCS.key(), DOCS.destination(), Verdict.ALLOW, null))
                .isEqualTo(Verdict.WITHDRAWN);
        assertThat(hub.decisions()).isEmpty();
    }

    @Test
    void aWithdrawnAllowIsNeitherDecidedNorJournaledOrReplayed(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        final ClearanceJournal journal = new ClearanceJournal(dir.resolve("journal.jsonl"));
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> Verdict.ALLOW,
                        (address, name, sequence) -> ClearanceHub.AllowResult.WITHDRAWN);
        hub.onDecision(journal::record);
        final List<Decision> overtaken = new java.util.concurrent.CopyOnWriteArrayList<>();
        hub.onWithdrawn(overtaken::add);

        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.WITHDRAWN);
        assertThat(hub.decisions()).doesNotContainKey(DOCS.key());
        assertThat(journal.read()).isEmpty();
        assertThat(overtaken)
                .as("its question is ended for clients, as nothing decided")
                .singleElement()
                .satisfies(
                        each -> {
                            assertThat(each.key()).isEqualTo(DOCS.key());
                            assertThat(each.verdict()).isEqualTo(Verdict.WITHDRAWN);
                            assertThat(each.source()).isEqualTo(Decision.WITHDRAWAL);
                        });
        final ClearanceHub restored = hub(Verdict.DENY);
        restored.restore(journal.read());
        assertThat(allowed).isEmpty();
    }

    @Test
    void aWithdrawnGrantedAllowIsNotAnnouncedAndCanBeAskedAgain() {
        final java.util.concurrent.atomic.AtomicBoolean granted =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            asked.incrementAndGet();
                            return Verdict.DENY;
                        },
                        (address, name, sequence) -> {
                            assertThat(sequence).isEqualTo(ClearanceHub.GRANTED);
                            granted.set(false);
                            return ClearanceHub.AllowResult.WITHDRAWN;
                        });
        hub.granted(name -> granted.get());
        hub.onDecision(announced::add);

        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.WITHDRAWN);
        assertThat(hub.decisions()).isEmpty();
        assertThat(announced).isEmpty();
        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.DENY);
        assertThat(asked).hasValue(1);
    }

    @Test
    void aClientAnswerUsesTheNameAndSequenceOfTheQuestionAndReportsWithdrawal() {
        final java.util.concurrent.atomic.AtomicLong sequence =
                new java.util.concurrent.atomic.AtomicLong(7);
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> Verdict.TIMEOUT,
                        (address, name, raised) -> {
                            assertThat(name).isEqualTo(DOCS.name());
                            assertThat(raised).isEqualTo(7);
                            return ClearanceHub.AllowResult.WITHDRAWN;
                        });
        hub.questionSequence(sequence::get);
        hub.onDecision(announced::add);
        hub.handle(DOCS);
        announced.clear();
        sequence.set(8);

        assertThat(hub.decide(DOCS.key(), DOCS.destination(), Verdict.ALLOW, null))
                .isEqualTo(Verdict.WITHDRAWN);
        assertThat(hub.decisions()).doesNotContainKey(DOCS.key());
        assertThat(announced).isEmpty();
    }

    @Test
    void anAnswerAtTheDesktopNamesThePersonWhoClickedIt() {
        final org.fuin.porelo.contracts.http.Caller.Owner person =
                new org.fuin.porelo.contracts.http.Caller.Owner("person");
        final ClearanceHub allowing = hub(Verdict.ALLOW);
        allowing.promptAnsweredBy(person);
        allowing.handle(ONE_ONE_ONE_ONE);
        final ClearanceHub denying = hub(Verdict.DENY);
        denying.promptAnsweredBy(person);
        denying.handle(QUAD_NINE);

        assertThat(announced)
                .extracting(Decision::source, Decision::by)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(Decision.PROMPT, person),
                        org.assertj.core.groups.Tuple.tuple(Decision.PROMPT, person));
    }

    @Test
    void aQuestionThatRanOutAtTheDesktopNamesNobody() {
        final ClearanceHub hub = hub(Verdict.TIMEOUT);
        hub.promptAnsweredBy(new org.fuin.porelo.contracts.http.Caller.Owner("person"));

        hub.handle(ONE_ONE_ONE_ONE);

        assertThat(announced)
                .singleElement()
                .satisfies(decision -> assertThat(decision.by()).as("nobody clicked").isNull());
    }

    @Test
    void aPromptNobodyNamedAsItsAnswererNamesNobody() {
        // A fixed answer of the watcher's own, given without asking anyone.
        hub(Verdict.ALLOW).handle(ONE_ONE_ONE_ONE);

        assertThat(announced).singleElement().extracting(Decision::by).isNull();
    }

    @Test
    void allowingAddsTheAddress() {

        assertThat(hub(Verdict.ALLOW).handle(ONE_ONE_ONE_ONE)).isEqualTo(Verdict.ALLOW);
        assertThat(allowed).containsExactly("1.1.1.1");
    }

    @Test
    void denyingAddsNothing() {

        hub(Verdict.DENY).handle(ONE_ONE_ONE_ONE);

        assertThat(allowed).isEmpty();
    }

    @Test
    void silenceIsNotConsent() {

        // An operator away from the machine must not open a container's egress by doing nothing.
        assertThat(hub(Verdict.TIMEOUT).handle(ONE_ONE_ONE_ONE).allows()).isFalse();
        assertThat(allowed).isEmpty();
    }

    @Test
    void asksOncePerDestinationHoweverOftenItIsRetried() {

        // A build tool produces hundreds of identical drops a second. One notification each would
        // bury the desktop and make the answer meaningless.
        final ClearanceHub hub = hub(Verdict.ALLOW);
        for (int i = 0; i < 500; i++) {
            hub.handle(ONE_ONE_ONE_ONE);
        }

        assertThat(asked).hasValue(1);
        assertThat(allowed).containsExactly("1.1.1.1");
    }

    @Test
    void doesNotReAskAfterADeny() {

        // Otherwise an agent could extract an allow by retrying until the operator's attention
        // slipped.
        final ClearanceHub hub = hub(Verdict.DENY);
        hub.handle(QUAD_NINE);
        hub.handle(QUAD_NINE);

        assertThat(asked).hasValue(1);
    }

    @Test
    void treatsDifferentDestinationsSeparately() {

        final ClearanceHub hub = hub(Verdict.ALLOW);
        hub.handle(ONE_ONE_ONE_ONE);
        hub.handle(new Blocked("1.1.1.1", 80, "tcp", "1.1.1.1:80"));
        hub.handle(QUAD_NINE);

        assertThat(asked).hasValue(3);
        assertThat(hub.allowed()).hasSize(3);
    }

    @Test
    void aRetryArrivingWhileTheQuestionIsOnScreenDoesNotAskAgain() {

        // The key is recorded as denied before the prompt returns, so a burst during the wait
        // cannot produce a second notification.
        final ClearanceHub[] holder = new ClearanceHub[1];
        holder[0] =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            asked.incrementAndGet();
                            holder[0].handle(ONE_ONE_ONE_ONE);
                            return Verdict.ALLOW;
                        },
                        (address, name, sequence) -> {
                            allowed.add(address);
                            return ClearanceHub.AllowResult.APPLIED;
                        });

        holder[0].handle(ONE_ONE_ONE_ONE);

        assertThat(asked).hasValue(1);
    }

    @Test
    void reportsWhatWasDecided() {

        final ClearanceHub hub = hub(Verdict.ALLOW);
        hub.handle(ONE_ONE_ONE_ONE);

        assertThat(hub.decisions()).containsEntry("tcp/1.1.1.1/443", Verdict.ALLOW);
    }

    @Test
    void announcesEachDecisionOnceWithWhatItWasAbout() {

        final ClearanceHub hub = hub(Verdict.DENY);
        hub.handle(new Blocked("1.1.1.1", 443, "tcp", "api.example.test:443 (1.1.1.1)"));
        hub.handle(new Blocked("1.1.1.1", 443, "tcp", "api.example.test:443 (1.1.1.1)"));

        assertThat(announced).hasSize(1);
        assertThat(announced.get(0).project()).isEqualTo("uc");
        assertThat(announced.get(0).task()).isEqualTo("shell");
        assertThat(announced.get(0).key()).isEqualTo("tcp/1.1.1.1/443");
        assertThat(announced.get(0).port()).isEqualTo(443);
        assertThat(announced.get(0).shown()).isEqualTo("api.example.test:443 (1.1.1.1)");
        assertThat(announced.get(0).verdict()).isEqualTo(Verdict.DENY);
        assertThat(announced.get(0).source()).isEqualTo(Decision.PROMPT);
    }

    @Test
    void announcesAQuestionNobodyAnswered() {

        // The case with nothing else to show for it: the task went on running with that destination
        // blocked, and an unanswered question that is never written down is indistinguishable
        // afterwards from one that was never asked.
        hub(Verdict.TIMEOUT).handle(ONE_ONE_ONE_ONE);

        assertThat(announced)
                .singleElement()
                .satisfies(
                        decision -> {
                            assertThat(decision.verdict()).isEqualTo(Verdict.TIMEOUT);
                            assertThat(decision.source()).isEqualTo(Decision.PROMPT);
                        });
    }

    @Test
    void announcesAnAnswerThatCameFromAClient() {

        final ClearanceHub hub = hub(Verdict.DENY);
        hub.decide("tcp/1.1.1.1/443", "1.1.1.1", Verdict.ALLOW, null);

        assertThat(allowed).containsExactly("1.1.1.1");
        assertThat(announced)
                .singleElement()
                .satisfies(
                        decision -> {
                            assertThat(decision.source()).isEqualTo(Decision.CLIENT);
                            assertThat(decision.destination()).isEqualTo("1.1.1.1");
                            assertThat(decision.port()).isEqualTo(443);
                            assertThat(decision.protocol()).isEqualTo("tcp");
                        });
    }

    @Test
    void asksNobodyAboutANameThisRunWasGranted() {

        // Somebody has already said this run may reach it. Asking would put a question on screen
        // whose answer is already known, which is how an operator learns to click without reading.
        final ClearanceHub hub = hub(Verdict.DENY);
        hub.granted("docs.example.test"::equals);

        final Blocked blocked =
                new Blocked("1.1.1.1", 443, "tcp", "docs.example.test:443", "docs.example.test");

        assertThat(hub.handle(blocked)).isEqualTo(Verdict.ALLOW);
        assertThat(asked).hasValue(0);
        assertThat(allowed).containsExactly("1.1.1.1");
    }

    @Test
    void recordsThatNobodyWasAskedAboutAGrantedName() {

        // "Allowed without being asked" and "allowed by somebody" are different events, and the
        // record is the only place that can tell them apart afterwards.
        final ClearanceHub hub = hub(Verdict.DENY);
        hub.granted(name -> true);

        hub.handle(new Blocked("1.1.1.1", 443, "tcp", "docs:443", "docs.example.test"));

        assertThat(announced)
                .singleElement()
                .satisfies(decision -> assertThat(decision.source()).isEqualTo(Decision.GRANTED));
    }

    @Test
    void neverAsksAboutTheHostAndRecordsWhy() {

        // An allow would put the host's address into the allow set and open every port it listens
        // on, so the question is never put, however the run answers questions.
        final ClearanceHub hub = hub(Verdict.ALLOW);
        hub.unasked("169.254.1.2"::equals);

        assertThat(hub.handle(new Blocked("169.254.1.2", 3000, "tcp", "169.254.1.2:3000")))
                .as("denied even by a run that allows everything")
                .isEqualTo(Verdict.DENY);
        assertThat(asked).as("nobody was asked").hasValue(0);
        assertThat(allowed).as("nothing opened").isEmpty();
        assertThat(announced)
                .as("the record says why nobody was asked")
                .singleElement()
                .satisfies(decision -> assertThat(decision.source()).isEqualTo(Decision.HOST));
    }

    @Test
    void aClientCannotAllowTheHost() {

        final ClearanceHub hub = hub(Verdict.DENY);
        hub.unasked("169.254.1.2"::equals);

        hub.handle(new Blocked("169.254.1.2", 22, "tcp", "169.254.1.2:22"));
        hub.decide(
                ClearanceService.key("tcp", "169.254.1.2", 22),
                " 169.254.1.2 ",
                Verdict.ALLOW,
                null);

        assertThat(allowed).as("an address padded with blanks is still the host").isEmpty();
        assertThat(hub.decisions())
                .as("the client's allow does not stand")
                .containsValue(Verdict.DENY)
                .doesNotContainValue(Verdict.ALLOW);
        assertThat(announced).as("recorded once, when it was first denied").hasSize(1);
    }

    @Test
    void anAllowOfTheHostFromAnEarlierWatcherIsNotPutBack() {

        final ClearanceHub hub = hub(Verdict.DENY);
        hub.unasked("169.254.1.2"::equals);

        hub.restore(
                List.of(
                        new Decision(
                                Instant.EPOCH,
                                "uc",
                                "shell",
                                "tcp/169.254.1.2/22",
                                "169.254.1.2",
                                22,
                                "tcp",
                                "169.254.1.2:22",
                                Verdict.ALLOW,
                                Decision.CLIENT,
                                null)));

        assertThat(allowed).as("the old allow is not applied again").isEmpty();
        assertThat(hub.decisions())
                .as("the host stays denied")
                .containsEntry("tcp/169.254.1.2/22", Verdict.DENY);
    }

    @Test
    void aGrantDoesNotCoverADestinationNothingResolved() {

        // A grant is made for a name; an address on its own can never match one, and treating it as
        // covered would open a host nobody granted.
        final ClearanceHub hub = hub(Verdict.DENY);
        hub.granted(name -> true);

        hub.handle(ONE_ONE_ONE_ONE);

        assertThat(asked).hasValue(1);
    }

    @Test
    void doesNotAskAgainAboutSomethingAnEarlierWatcherDecided() {

        // A resumed task re-reads its events file from the beginning, so every destination it was
        // ever refused arrives again within seconds. Without the decisions back, retrying until the
        // watcher restarts is all it takes to be asked a second time.
        final ClearanceHub hub = hub(Verdict.ALLOW);
        hub.restore(List.of(decision(QUAD_NINE, Verdict.DENY)));

        assertThat(hub.handle(QUAD_NINE)).isEqualTo(Verdict.DENY);
        assertThat(asked).hasValue(0);
        assertThat(announced).isEmpty();
    }

    @Test
    void putsARestoredAllowBackIntoTheFirewall() {

        // A resumed task gets a fresh namespace and a ruleset rebuilt from the project, so an
        // address the operator cleared last time is no longer in it. Remembering the answer without
        // re-applying it leaves the hub saying allow while the packets are still dropped, and
        // nothing will ask again.
        final ClearanceHub hub = hub(Verdict.DENY);
        hub.restore(List.of(decision(ONE_ONE_ONE_ONE, Verdict.ALLOW)));

        assertThat(allowed).containsExactly("1.1.1.1");
        assertThat(hub.handle(ONE_ONE_ONE_ONE)).isEqualTo(Verdict.ALLOW);
        assertThat(asked).hasValue(0);
    }

    @Test
    void restoringKeepsTheLastAnswerAboutADestination() {

        // A client may answer what the prompt already timed out on, and the file holds both.
        final ClearanceHub hub = hub(Verdict.DENY);
        hub.restore(
                List.of(
                        decision(ONE_ONE_ONE_ONE, Verdict.TIMEOUT),
                        decision(ONE_ONE_ONE_ONE, Verdict.ALLOW)));

        assertThat(hub.decisions()).containsEntry("tcp/1.1.1.1/443", Verdict.ALLOW);
        assertThat(allowed).containsExactly("1.1.1.1");
    }

    @Test
    void aRestoredAllowOfAGrantAsksWhetherItsNameIsStillGrantedAndOpensNothingOnceWithdrawn() {

        // A resumed watcher replayed a granted allow with no name, so the callback could not ask
        // whether the grant still stood: a grant withdrawn while the task was down came back open.
        final List<String> names = new ArrayList<>();
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> Verdict.DENY,
                        (address, name, raised) -> {
                            names.add(String.valueOf(name));
                            assertThat(raised).isEqualTo(ClearanceHub.GRANTED);
                            if ("docs.withdrawn.test".equals(name)) {
                                return ClearanceHub.AllowResult.WITHDRAWN;
                            }
                            allowed.add(address);
                            return ClearanceHub.AllowResult.APPLIED;
                        });
        hub.onDecision(announced::add);
        final Blocked withdrawn =
                new Blocked("192.0.2.1", 443, "tcp", "192.0.2.1:443", "docs.withdrawn.test");
        final Blocked kept =
                new Blocked("192.0.2.2", 443, "tcp", "192.0.2.2:443", "docs.kept.test");
        final Blocked answered =
                new Blocked("192.0.2.3", 443, "tcp", "192.0.2.3:443", "docs.withdrawn.test");

        hub.restore(
                List.of(
                        named(withdrawn, Decision.GRANTED),
                        named(kept, Decision.GRANTED),
                        named(answered, Decision.CLIENT)));

        assertThat(names)
                .as("a granted allow is replayed with its name, a person's answer as it was given")
                .containsExactly("docs.withdrawn.test", "docs.kept.test", "null");
        assertThat(allowed)
                .as("the withdrawn grant's address is not opened again")
                .containsExactly("192.0.2.2", "192.0.2.3");
        assertThat(hub.decisions())
                .doesNotContainKey(withdrawn.key())
                .containsEntry(kept.key(), Verdict.ALLOW)
                .containsEntry(answered.key(), Verdict.ALLOW);
        assertThat(announced).as("a restore records nothing").isEmpty();
    }

    @Test
    void aClientsAllowOfARestoredQuestionIsMeasuredFromTheResumeNotFromZero() {

        // A restored deny or timeout had no sequence: the allow that answered it later went out
        // raised at 0 and was refused for any withdrawal older than the resume.
        final List<Long> raisedAt = new ArrayList<>();
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> Verdict.DENY,
                        (address, name, raised) -> {
                            raisedAt.add(raised);
                            return ClearanceHub.AllowResult.APPLIED;
                        });
        hub.questionSequence(() -> 5);
        hub.restore(List.of(decision(DOCS, Verdict.TIMEOUT)));

        assertThat(hub.decide(DOCS.key(), DOCS.destination(), Verdict.ALLOW, null))
                .isEqualTo(Verdict.ALLOW);
        assertThat(raisedAt).containsExactly(5L);
    }

    @Test
    void anAllowThatFollowedAGrantIsRecordedWithItsName() {

        final ClearanceHub hub = hub(Verdict.DENY);
        hub.granted("docs.example.test"::equals);
        final Blocked blocked =
                new Blocked("192.0.2.4", 443, "tcp", "192.0.2.4:443", "docs.example.test");

        assertThat(hub.handle(blocked)).isEqualTo(Verdict.ALLOW);

        assertThat(announced)
                .singleElement()
                .satisfies(
                        decision -> {
                            assertThat(decision.source()).isEqualTo(Decision.GRANTED);
                            assertThat(decision.name()).isEqualTo("docs.example.test");
                            assertThat(decision.event()).doesNotContainKey("name");
                        });
    }

    private static Decision named(Blocked blocked, String source) {
        return new Decision(
                Instant.parse("2026-09-07T10:15:30Z"),
                "uc",
                "shell",
                blocked.key(),
                blocked.destination(),
                blocked.port(),
                blocked.protocol(),
                blocked.shown(),
                Verdict.ALLOW,
                source,
                null,
                blocked.name());
    }

    private static Decision decision(Blocked blocked, Verdict verdict) {
        return new Decision(
                Instant.parse("2026-09-07T10:15:30Z"),
                "uc",
                "shell",
                blocked.key(),
                blocked.destination(),
                blocked.port(),
                blocked.protocol(),
                blocked.shown(),
                verdict,
                Decision.PROMPT,
                null);
    }

    @Test
    void anAnswerFromAClientWhileTheNotificationWaitsIsNotUndoneByItRunningOut() {

        // The notification timing out wrote TIMEOUT over the person's ALLOW from an interface: the
        // firewall was open, the hub said it was not, and after a resume it was never allowed
        // again.
        final ClearanceHub[] holder = new ClearanceHub[1];
        holder[0] =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            holder[0].decide("tcp/1.1.1.1/443", "1.1.1.1", Verdict.ALLOW, null);
                            return Verdict.TIMEOUT;
                        },
                        (address, name, sequence) -> {
                            allowed.add(address);
                            return ClearanceHub.AllowResult.APPLIED;
                        });
        holder[0].onDecision(announced::add);

        assertThat(holder[0].handle(ONE_ONE_ONE_ONE)).isEqualTo(Verdict.ALLOW);
        assertThat(holder[0].decisions()).containsEntry("tcp/1.1.1.1/443", Verdict.ALLOW);
        assertThat(announced.getLast().verdict()).isEqualTo(Verdict.ALLOW);
        assertThat(allowed).containsExactly("1.1.1.1");
    }

    @Test
    void anAgentCannotKeepAPersonAnsweringOneQuestionAfterAnother() {

        // Each port of one address was a question of its own, asked for the whole prompt time: a
        // thousand in a row, and a real one waited behind them.
        final ClearanceHub hub = hub(Verdict.DENY);
        for (int port = 1; port <= ClearanceHub.MAX_QUESTIONS + 5; port++) {
            hub.handle(new Blocked("1.1.1.1", port, "tcp", "1.1.1.1:" + port));
        }

        assertThat(asked).hasValue(ClearanceHub.MAX_QUESTIONS);
        assertThat(announced.getLast().source()).isEqualTo(Decision.LIMIT);
        assertThat(announced.getLast().verdict()).isEqualTo(Verdict.DENY);
    }

    @Test
    void aQuestionTheDesktopCannotShowWaitsForAClientAndSaysItIsAsking() throws Exception {

        // A session bus without a notification service: the question went at once, nothing said
        // the task was waiting, and nobody could answer it from the list or an interface.
        final List<String> waiting = new java.util.concurrent.CopyOnWriteArrayList<>();
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            throw new ClearanceException("no notification service");
                        },
                        (address, name, sequence) -> {
                            allowed.add(address);
                            return ClearanceHub.AllowResult.APPLIED;
                        });
        hub.onDecision(announced::add);
        hub.holdFor(java.time.Duration.ofSeconds(10));
        hub.onAsking(waiting::add, () -> waiting.add("answered"));
        final Thread client =
                Thread.ofPlatform()
                        .start(
                                () -> {
                                    while (waiting.isEmpty()) {
                                        Thread.onSpinWait();
                                    }
                                    hub.decide("tcp/1.1.1.1/443", "1.1.1.1", Verdict.ALLOW, null);
                                });

        assertThat(hub.handle(ONE_ONE_ONE_ONE)).isEqualTo(Verdict.ALLOW);
        client.join(5_000);
        assertThat(waiting).containsExactly("1.1.1.1:443", "answered");
        assertThat(allowed).containsExactly("1.1.1.1");
    }

    @Test
    void aQuestionNobodyCanShowRunsOutAfterItsHold() {

        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            throw new ClearanceException("no notification service");
                        },
                        (address, name, sequence) -> {
                            allowed.add(address);
                            return ClearanceHub.AllowResult.APPLIED;
                        });
        hub.onDecision(announced::add);
        hub.holdFor(java.time.Duration.ofMillis(200));

        assertThat(hub.handle(ONE_ONE_ONE_ONE).allows()).isFalse();
        assertThat(announced.getLast().verdict()).isEqualTo(Verdict.TIMEOUT);
        assertThat(allowed).isEmpty();
    }

    private static final Blocked DOCS =
            new Blocked("1.1.1.1", 443, "tcp", "docs.example.test:443", "docs.example.test");

    @Test
    void aGrantAfterAQuestionNobodyAnsweredAllowsTheAddress() {

        // Granting the name live did nothing while the address kept its earlier, unanswered
        // verdict: every connection was still dropped.
        final ClearanceHub hub = hub(Verdict.TIMEOUT);
        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.TIMEOUT);

        hub.granted("docs.example.test"::equals);

        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.ALLOW);
        assertThat(allowed).containsExactly("1.1.1.1");
        assertThat(announced.getLast().source()).isEqualTo(Decision.GRANTED);
    }

    @Test
    void aGrantAfterTheLimitOfQuestionsAllowsTheAddress() {

        final ClearanceHub hub = hub(Verdict.TIMEOUT);
        for (int port = 1; port <= ClearanceHub.MAX_QUESTIONS; port++) {
            hub.handle(new Blocked("9.9.9.9", port, "tcp", "9.9.9.9:" + port));
        }
        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.DENY);
        assertThat(announced.getLast().source()).isEqualTo(Decision.LIMIT);

        hub.granted("docs.example.test"::equals);

        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.ALLOW);
        assertThat(allowed).containsExactly("1.1.1.1");
    }

    @Test
    void aGrantWhileTheQuestionWaitsAllowsAndItsRunningOutDoesNotUndoIt() {

        // Not the watcher's way, which handles one line at a time; the hub's own promise to a
        // caller that handles from more than one thread.
        final ClearanceHub[] holder = new ClearanceHub[1];
        final List<Verdict> meanwhile = new ArrayList<>();
        holder[0] =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            holder[0].granted("docs.example.test"::equals);
                            meanwhile.add(holder[0].handle(DOCS));
                            return Verdict.TIMEOUT;
                        },
                        (address, name, sequence) -> {
                            allowed.add(address);
                            return ClearanceHub.AllowResult.APPLIED;
                        });

        assertThat(holder[0].handle(DOCS)).isEqualTo(Verdict.ALLOW);
        assertThat(meanwhile).containsExactly(Verdict.ALLOW);
        assertThat(holder[0].decisions()).containsEntry(DOCS.key(), Verdict.ALLOW);
        assertThat(allowed).containsExactly("1.1.1.1");
    }

    @Test
    void aGrantDoesNotUndoAPersonsDeny() {

        // A person said no to this address; a grant of a name it answers for does not overrule
        // them.
        final ClearanceHub hub = hub(Verdict.DENY);
        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.DENY);
        hub.decide(QUAD_NINE.key(), "9.9.9.9", Verdict.DENY, null);

        hub.granted(name -> true);

        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.DENY);
        assertThat(
                        hub.handle(
                                new Blocked(
                                        "9.9.9.9",
                                        443,
                                        "tcp",
                                        "docs.example.test:443",
                                        "docs.example.test")))
                .as("nor a client's")
                .isEqualTo(Verdict.DENY);
        assertThat(allowed).isEmpty();
    }

    @Test
    void aPersonsDenyThatLandsWhileAGrantIsCheckedIsNotWrittenOver() throws Exception {

        // The check that nobody answered and the grant's write were two steps: a client's deny
        // that came between them was overwritten by the grant, and the firewall opened against it.
        final ClearanceHub hub = hub(Verdict.TIMEOUT);
        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.TIMEOUT);
        final java.util.concurrent.atomic.AtomicBoolean once =
                new java.util.concurrent.atomic.AtomicBoolean();
        hub.granted(
                name -> {
                    if (once.compareAndSet(false, true)) {
                        final Thread client =
                                Thread.ofPlatform()
                                        .start(
                                                () ->
                                                        hub.decide(
                                                                DOCS.key(),
                                                                "1.1.1.1",
                                                                Verdict.DENY,
                                                                null));
                        // Until the client either answered or waits for the hub.
                        while (client.getState() != Thread.State.BLOCKED
                                && client.getState() != Thread.State.TERMINATED) {
                            Thread.onSpinWait();
                        }
                    }
                    return true;
                });

        hub.handle(DOCS);
        final long until = System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
        while (announced.stream().noneMatch(each -> Decision.CLIENT.equals(each.source()))
                && System.nanoTime() < until) {
            Thread.onSpinWait();
        }

        // Whichever came first, the person's answer is the one in force and the last one told.
        assertThat(hub.decisions()).containsEntry(DOCS.key(), Verdict.DENY);
        assertThat(announced.getLast().verdict()).isEqualTo(Verdict.DENY);
    }

    @Test
    void aGrantMadeWhileTheQuestionIsOpenAllowsTheRetryAfterItRunsOut() {

        // As the watcher drives the hub: one event line after another on one thread, so the
        // grant made while the question is on screen is seen by the retry after it ran out, not
        // by a second handle while it waits.
        final java.util.concurrent.atomic.AtomicBoolean grantFile =
                new java.util.concurrent.atomic.AtomicBoolean();
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            grantFile.set(true);
                            return Verdict.TIMEOUT;
                        },
                        (address, name, sequence) -> {
                            allowed.add(address);
                            return ClearanceHub.AllowResult.APPLIED;
                        });
        hub.onDecision(announced::add);
        hub.granted(name -> grantFile.get() && "docs.example.test".equals(name));

        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.TIMEOUT);
        assertThat(hub.handle(DOCS)).isEqualTo(Verdict.ALLOW);
        assertThat(hub.decisions()).containsEntry(DOCS.key(), Verdict.ALLOW);
        assertThat(allowed).containsExactly("1.1.1.1");
        assertThat(announced.getLast().source()).isEqualTo(Decision.GRANTED);
    }

    @Test
    void aSecondAnswerFromAClientDoesNotReplaceAPersonsFirst() {

        // DENY then ALLOW opened the firewall; ALLOW then DENY left it open while the hub said
        // deny. A person's answer is final.
        final ClearanceHub hub = hub(Verdict.TIMEOUT);
        hub.handle(ONE_ONE_ONE_ONE);

        hub.decide("tcp/1.1.1.1/443", "1.1.1.1", Verdict.DENY, null);
        hub.decide("tcp/1.1.1.1/443", "1.1.1.1", Verdict.ALLOW, null);

        assertThat(hub.decisions()).containsEntry("tcp/1.1.1.1/443", Verdict.DENY);
        assertThat(allowed).isEmpty();
        assertThat(announced)
                .extracting(Decision::verdict)
                .containsExactly(Verdict.TIMEOUT, Verdict.DENY);
    }

    @Test
    void aNotificationAnsweredAfterAClientKeepsTheClientsAnswer() {

        final ClearanceHub[] holder = new ClearanceHub[1];
        holder[0] =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            holder[0].decide("tcp/1.1.1.1/443", "1.1.1.1", Verdict.DENY, null);
                            return Verdict.ALLOW;
                        },
                        (address, name, sequence) -> {
                            allowed.add(address);
                            return ClearanceHub.AllowResult.APPLIED;
                        });
        holder[0].onDecision(announced::add);

        assertThat(holder[0].handle(ONE_ONE_ONE_ONE)).isEqualTo(Verdict.DENY);
        assertThat(allowed).isEmpty();
        assertThat(announced).extracting(Decision::verdict).containsExactly(Verdict.DENY);
    }

    @Test
    void aQuestionHeldAfterItsPromptFailedEndsAtItsOwnDeadline() {

        // Counted from the failure, a slow failure kept the question open past the deadline its
        // subscribers were shown.
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            try {
                                Thread.sleep(500);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            throw new ClearanceException("no notification service");
                        },
                        (address, name, sequence) -> {
                            allowed.add(address);
                            return ClearanceHub.AllowResult.APPLIED;
                        });
        hub.holdFor(java.time.Duration.ofMillis(600));

        final long started = System.nanoTime();
        hub.handle(ONE_ONE_ONE_ONE);
        final long took = (System.nanoTime() - started) / 1_000_000;

        assertThat(took).as("ms from the question to its end").isBetween(550L, 950L);
    }
}
