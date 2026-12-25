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
                        address -> {
                            allowed.add(address);
                        });
        hub.onDecision(announced::add);
        return hub;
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
                        address -> {
                            allowed.add(address);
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
                        address -> {
                            allowed.add(address);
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
                        address -> {
                            allowed.add(address);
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
                        address -> {
                            allowed.add(address);
                        });
        hub.onDecision(announced::add);
        hub.holdFor(java.time.Duration.ofMillis(200));

        assertThat(hub.handle(ONE_ONE_ONE_ONE).allows()).isFalse();
        assertThat(announced.getLast().verdict()).isEqualTo(Verdict.TIMEOUT);
        assertThat(allowed).isEmpty();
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
                        address -> {
                            allowed.add(address);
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
                        address -> {
                            allowed.add(address);
                        });
        hub.holdFor(java.time.Duration.ofMillis(600));

        final long started = System.nanoTime();
        hub.handle(ONE_ONE_ONE_ONE);
        final long took = (System.nanoTime() - started) / 1_000_000;

        assertThat(took).as("ms from the question to its end").isBetween(550L, 950L);
    }

    /** What the hub told of its questions, each with the number it began with. */
    private final List<String> told = new java.util.concurrent.CopyOnWriteArrayList<>();

    private ClearanceHub telling(final ClearanceHub hub) {
        final AtomicInteger number = new AtomicInteger();
        hub.onQuestion(
                () -> {
                    final int one = number.incrementAndGet();
                    told.add(one + " begins");
                    return ending -> told.add(one + " " + ending + " allowed=" + allowed);
                });
        return hub;
    }

    @Test
    void anAnswerAtTheDesktopIsToldOnceItsDecisionTookEffectAndNoRepeatIsTold() {
        final ClearanceHub hub = telling(hub(Verdict.ALLOW));

        hub.handle(ONE_ONE_ONE_ONE, question -> told.add("published"));
        hub.handle(ONE_ONE_ONE_ONE);

        assertThat(told).containsExactly("1 begins", "published", "1 ANSWERED allowed=[1.1.1.1]");
    }

    @Test
    void aClientsAnswerEndsTheQuestionWhileItsPromptIsStillShown() {
        final ClearanceHub[] holder = new ClearanceHub[1];
        final List<String> whileShown = new ArrayList<>();
        holder[0] =
                telling(
                        new ClearanceHub(
                                "uc",
                                "shell",
                                request -> {
                                    holder[0].decide(
                                            "tcp/1.1.1.1/443", "1.1.1.1", Verdict.ALLOW, null);
                                    whileShown.addAll(told);
                                    return Verdict.TIMEOUT;
                                },
                                address -> {
                                    allowed.add(address);
                                }));

        holder[0].handle(ONE_ONE_ONE_ONE);

        assertThat(whileShown)
                .as("the person answered; what still runs is the notification")
                .containsExactly("1 begins", "1 ANSWERED allowed=[1.1.1.1]");
        assertThat(told).as("told once").hasSize(2);
    }

    @Test
    void aClientsAnswerToWhatWasJustPublishedEndsTheQuestionBeforeAnyPrompt() {
        final ClearanceHub hub = telling(hub(Verdict.ALLOW));

        hub.handle(
                ONE_ONE_ONE_ONE,
                question -> hub.decide("tcp/1.1.1.1/443", "1.1.1.1", Verdict.DENY, null));

        assertThat(asked).as("prompts shown").hasValue(0);
        assertThat(told).containsExactly("1 begins", "1 ANSWERED allowed=[]");
    }

    @Test
    void aQuestionThatRanOutIsUnansweredAndOneThatBrokeFailed() {
        telling(hub(Verdict.TIMEOUT)).handle(ONE_ONE_ONE_ONE);
        final Error broken = new Error("marker");
        final ClearanceHub breaking =
                telling(
                        new ClearanceHub(
                                "uc",
                                "shell",
                                request -> {
                                    throw broken;
                                },
                                address -> {}));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> breaking.handle(ONE_ONE_ONE_ONE))
                .isSameAs(broken);

        assertThat(told)
                .containsExactly(
                        "1 begins", "1 UNANSWERED allowed=[]", "1 begins", "1 FAILED allowed=[]");
    }

    @Test
    void whatIsSettledWithoutAPersonIsNoQuestion() {
        final ClearanceHub hub = telling(hub(Verdict.ALLOW));
        hub.decide("tcp/1.1.1.1/443", "1.1.1.1", Verdict.DENY, null);
        hub.unasked("9.9.9.9"::equals);

        hub.handle(ONE_ONE_ONE_ONE);
        hub.handle(QUAD_NINE);
        assertThat(told).as("decided already, or never asked about").isEmpty();
        for (int i = 0; i < ClearanceHub.MAX_QUESTIONS; i++) {
            hub.handle(new Blocked("10.0.0." + i, 443, "tcp", "10.0.0." + i + ":443"));
        }
        told.clear();
        hub.handle(new Blocked("10.0.1.1", 443, "tcp", "10.0.1.1:443"));

        assertThat(asked).as("prompts shown").hasValue(ClearanceHub.MAX_QUESTIONS);
        assertThat(told).as("past the limit nobody is asked").isEmpty();
    }

    @Test
    void twoQuestionsAtOnceEachHaveTheirOwnEnd() throws Exception {
        final java.util.concurrent.CountDownLatch bothOpen =
                new java.util.concurrent.CountDownLatch(2);
        final java.util.concurrent.CountDownLatch firstOver =
                new java.util.concurrent.CountDownLatch(1);
        final ClearanceHub hub =
                telling(
                        new ClearanceHub(
                                "uc",
                                "shell",
                                request -> {
                                    bothOpen.countDown();
                                    await(bothOpen);
                                    if (request.address().equals("1.1.1.1")) {
                                        await(firstOver);
                                        return Verdict.TIMEOUT;
                                    }
                                    return Verdict.DENY;
                                },
                                address -> {}));
        final Thread one = Thread.ofPlatform().start(() -> hub.handle(ONE_ONE_ONE_ONE));
        while (told.isEmpty()) {
            Thread.onSpinWait();
        }
        hub.handle(QUAD_NINE);
        firstOver.countDown();
        one.join(5_000);

        assertThat(told)
                .containsExactly(
                        "1 begins", "2 begins", "2 ANSWERED allowed=[]", "1 UNANSWERED allowed=[]");
    }

    private static void await(final java.util.concurrent.CountDownLatch latch) {
        try {
            latch.await(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void anotherAnswerNeverWaitsWhileAQuestionIsTold() {
        // The journal may take a second for a line: under the hub's lock, a person's allow would
        // wait for it, and with it the task.
        final ClearanceHub hub = hub(Verdict.ALLOW);
        final List<Boolean> free = new ArrayList<>();
        final Runnable another =
                () -> {
                    final Thread answering =
                            Thread.ofPlatform()
                                    .daemon()
                                    .start(
                                            () ->
                                                    hub.decide(
                                                            "tcp/9.9.9.9/443",
                                                            "9.9.9.9",
                                                            Verdict.DENY,
                                                            null));
                    try {
                        free.add(answering.join(java.time.Duration.ofSeconds(2)));
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                };
        hub.onQuestion(
                () -> {
                    another.run();
                    return ending -> another.run();
                });

        hub.handle(ONE_ONE_ONE_ONE);
        hub.handle(
                new Blocked("8.8.8.8", 443, "tcp", "8.8.8.8:443"),
                question -> hub.decide("tcp/8.8.8.8/443", "8.8.8.8", Verdict.DENY, null));

        assertThat(free)
                .as("another answer goes through while a beginning or an end is told")
                .containsExactly(true, true, true, true);
    }

    /** A hub whose log holds the first question it is told of until the latch opens. */
    private ClearanceHub holdingItsFirstLine(
            final java.util.concurrent.CountDownLatch reached,
            final java.util.concurrent.CountDownLatch goOn) {
        final ClearanceHub hub = hub(Verdict.DENY);
        hub.onQuestion(
                () -> {
                    told.add("begins");
                    if (reached.getCount() > 0) {
                        reached.countDown();
                        await(goOn);
                    }
                    return ending -> told.add(ending.name());
                });
        return hub;
    }

    @Test
    void aRetryWhileTheFirstOnesLineIsWrittenPutsNoQuestionOfItsOwn() throws Exception {
        // The retry was shown to the person instead, and the wait in the log ended at once.
        final var reached = new java.util.concurrent.CountDownLatch(1);
        final var goOn = new java.util.concurrent.CountDownLatch(1);
        final ClearanceHub hub = holdingItsFirstLine(reached, goOn);
        final Thread first =
                Thread.ofPlatform()
                        .start(
                                () ->
                                        hub.handle(
                                                ONE_ONE_ONE_ONE,
                                                question -> told.add("first " + question)));
        await(reached);

        final Verdict retried =
                hub.handle(ONE_ONE_ONE_ONE, question -> told.add("retry " + question));
        final int askedByTheRetry = asked.get();
        goOn.countDown();
        first.join(5_000);

        assertThat(retried).as("blocked while the person is asked").isEqualTo(Verdict.DENY);
        assertThat(askedByTheRetry).as("prompts the retry put").isZero();
        assertThat(asked).as("prompts in all").hasValue(1);
        assertThat(told).containsExactly("begins", "retry false", "first true", "ANSWERED");
    }

    @Test
    void theLastPlaceIsTakenBeforeItsLineIsWritten() throws Exception {
        // Counted only afterwards, every connection of a burst began a line of its own.
        final var reached = new java.util.concurrent.CountDownLatch(1);
        final var goOn = new java.util.concurrent.CountDownLatch(1);
        final ClearanceHub hub = hub(Verdict.DENY);
        for (int i = 1; i < ClearanceHub.MAX_QUESTIONS; i++) {
            hub.handle(new Blocked("10.0.0." + i, 443, "tcp", "10.0.0." + i + ":443"));
        }
        hub.onQuestion(
                () -> {
                    told.add("begins");
                    reached.countDown();
                    await(goOn);
                    return ending -> told.add(ending.name());
                });
        final Thread last = Thread.ofPlatform().start(() -> hub.handle(ONE_ONE_ONE_ONE));
        await(reached);

        final Thread past =
                Thread.ofPlatform()
                        .start(
                                () ->
                                        hub.handle(
                                                QUAD_NINE,
                                                question -> told.add("past " + question)));
        final boolean over = past.join(java.time.Duration.ofSeconds(2));
        goOn.countDown();
        last.join(5_000);
        past.join(5_000);

        assertThat(over).as("one past the limit waits for no line").isTrue();
        assertThat(told).containsExactly("begins", "past true", "ANSWERED");
        assertThat(announced)
                .filteredOn(decision -> decision.source().equals(Decision.LIMIT))
                .as("refused for the limit, once")
                .hasSize(1);
        assertThat(asked).hasValue(ClearanceHub.MAX_QUESTIONS);
    }

    @Test
    void aQuestionThatCouldNotBePublishedIsAskedAtTheNextPacket() {
        // Its place kept, a destination nobody was ever asked about stayed denied for the run.
        final ClearanceHub hub = telling(hub(Verdict.ALLOW));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                hub.handle(
                                        ONE_ONE_ONE_ONE,
                                        question -> {
                                            throw new IllegalStateException("marker");
                                        }))
                .isInstanceOf(IllegalStateException.class);
        final Verdict next = hub.handle(ONE_ONE_ONE_ONE);

        assertThat(next).isEqualTo(Verdict.ALLOW);
        assertThat(told)
                .containsExactly(
                        "1 begins",
                        "1 FAILED allowed=[]",
                        "2 begins",
                        "2 ANSWERED allowed=[1.1.1.1]");
    }
}
