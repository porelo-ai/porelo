package org.fuin.porelo.clearance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.testing.DaemonClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link ClearanceService}: what a report carries to every subscriber. */
class ClearanceServiceTest {

    @Test
    void aWithdrawnAnswerTellsTheClientWhyItWasNotApplied(@TempDir Path dir) throws Exception {
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> Verdict.TIMEOUT,
                        (address, name, sequence) -> ClearanceHub.AllowResult.WITHDRAWN);
        final ClearanceJournal journal = new ClearanceJournal(dir.resolve("journal.jsonl"));
        hub.onDecision(journal::record);
        try (ClearanceService service = new ClearanceService(dir.resolve("c.sock"), hub)) {
            service.start();
            try (DaemonClient client = new DaemonClient(dir.resolve("c.sock"))) {
                final Map<String, Object> answer =
                        client.call(
                                "Clearance/Verdict",
                                Map.of(
                                        "key",
                                        "tcp/198.51.100.7/443",
                                        "address",
                                        "198.51.100.7",
                                        "allow",
                                        true));
                assertThat(answer)
                        .containsEntry("ok", false)
                        .containsEntry("error", "the name was withdrawn");
            }
        }
        assertThat(hub.decisions()).isEmpty();
        assertThat(journal.read()).isEmpty();
    }

    @Test
    void aReportReachesSubscribersAsWhatWasBlockedAndNothingItsSenderAdded(@TempDir Path dir)
            throws Exception {

        // Forwarded as it came, a report carrying 'verdict' and 'source' read to an interface like
        // an answer.
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> Verdict.DENY,
                        (address, name, sequence) -> ClearanceHub.AllowResult.APPLIED);
        final List<Map<String, Object>> events = new CopyOnWriteArrayList<>();
        try (ClearanceService service = new ClearanceService(dir.resolve("c.sock"), hub)) {
            service.start();
            final Thread listener =
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try (DaemonClient client =
                                                new DaemonClient(dir.resolve("c.sock"))) {
                                            client.callMore(
                                                    "Clearance/Subscribe",
                                                    Map.of(),
                                                    event ->
                                                            events.add(event) && events.size() < 2);
                                        } catch (Exception ex) {
                                            // The test reads what arrived.
                                        }
                                    });
            for (int i = 0; i < 50 && service.subscriberCount() == 0; i++) {
                Thread.sleep(20);
            }
            try (DaemonClient reporter = new DaemonClient(dir.resolve("c.sock"))) {
                reporter.call(
                        "Clearance/Report",
                        Map.of(
                                "destination",
                                "1.1.1.1",
                                "port",
                                443,
                                "protocol",
                                "tcp",
                                "verdict",
                                "allow",
                                "source",
                                "client"));
            }
            listener.join(TimeUnit.SECONDS.toMillis(5));
        }

        assertThat(events).isNotEmpty();
        assertThat(events.getFirst())
                .containsEntry("destination", "1.1.1.1")
                .doesNotContainKeys("verdict", "source");
    }

    @Test
    void aSubscriberThatComesLaterIsStillToldTheQuestionsStillOpen(@TempDir Path dir)
            throws Exception {

        // The daemon subscribes when a list asks it to: a question put before then reached
        // nobody, and its retries are not put again, so the list never showed it.
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> Verdict.DENY,
                        (address, name, sequence) -> ClearanceHub.AllowResult.APPLIED);
        final List<Map<String, Object>> events = new CopyOnWriteArrayList<>();
        try (ClearanceService service = new ClearanceService(dir.resolve("c.sock"), hub)) {
            service.start();
            service.publish(question("tcp/1.1.1.1/443", "1.1.1.1"));
            service.publish(question("tcp/9.9.9.9/443", "9.9.9.9"));
            hub.decide("tcp/9.9.9.9/443", "9.9.9.9", Verdict.DENY, null);

            subscribe(dir, events, 1);
        }

        assertThat(events).hasSize(1);
        assertThat(events.getFirst())
                .containsEntry("key", "tcp/1.1.1.1/443")
                .doesNotContainKey("verdict");
    }

    private static Map<String, Object> question(String key, String address) {
        final Map<String, Object> question = new java.util.LinkedHashMap<>();
        question.put("key", key);
        question.put("destination", address);
        question.put("address", address);
        question.put("protocol", "tcp");
        question.put("port", 443);
        return question;
    }

    @Test
    void aVerdictNamesItsCallerWithTheDecisionItMakesAndALaterOneNamesNobody(@TempDir Path dir)
            throws Exception {
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> Verdict.DENY,
                        (address, name, sequence) -> ClearanceHub.AllowResult.APPLIED);
        final List<Decision> decided = new CopyOnWriteArrayList<>();
        hub.onDecision(decided::add);
        try (ClearanceService service = new ClearanceService(dir.resolve("c.sock"), hub)) {
            service.start();
            try (DaemonClient client = new DaemonClient(dir.resolve("c.sock"))) {
                for (final String login : List.of("person", "latecomer")) {
                    client.call(
                            "Clearance/Verdict",
                            Map.of(
                                    "key",
                                    ClearanceService.key("tcp", "1.1.1.1", 443),
                                    "address",
                                    "1.1.1.1",
                                    "allow",
                                    true,
                                    "by",
                                    ClearanceService.by(new Caller.Owner(login)).toDocument()));
                }
            }
        }

        assertThat(decided)
                .as(
                        "the first answer decides, and names who gave it; the later one records"
                                + " nothing")
                .singleElement()
                .satisfies(
                        decision -> {
                            assertThat(decision.source()).isEqualTo(Decision.CLIENT);
                            assertThat(decision.by()).isEqualTo(new Caller.Owner("person"));
                        });
        assertThat(decided.getFirst().event())
                .as("what a subscriber is told carries no caller")
                .doesNotContainKey("by");
    }

    @Test
    void theCallerAVerdictCarriesIsTheOneItsDecisionNames(@TempDir Path dir) throws Exception {
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> Verdict.DENY,
                        (address, name, sequence) -> ClearanceHub.AllowResult.APPLIED);
        final List<Decision> decided = new CopyOnWriteArrayList<>();
        hub.onDecision(decided::add);
        final Caller task = new Caller.Task("uc", "porelo-uc-lead");
        try (ClearanceService service = new ClearanceService(dir.resolve("c.sock"), hub)) {
            service.start();
            try (DaemonClient client = new DaemonClient(dir.resolve("c.sock"))) {
                client.call(
                        "Clearance/Verdict",
                        Map.of(
                                "key",
                                ClearanceService.key("tcp", "9.9.9.9", 53),
                                "address",
                                "9.9.9.9",
                                "allow",
                                false,
                                "by",
                                ClearanceService.by(task).toDocument()));
            }
        }

        assertThat(decided)
                .as("the watcher records the by its Verdict carried, as it came")
                .singleElement()
                .extracting(Decision::by)
                .isEqualTo(task);
    }

    @Test
    void aPortNoSocketHasIsRefusedAndNeverAskedAsAnother(@TempDir Path dir) throws Exception {
        final List<ClearanceRequest> asked = new CopyOnWriteArrayList<>();
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            asked.add(request);
                            return Verdict.DENY;
                        },
                        (address, name, sequence) -> ClearanceHub.AllowResult.APPLIED);
        try (ClearanceService service = new ClearanceService(dir.resolve("c.sock"), hub)) {
            service.start();
            try (DaemonClient client = new DaemonClient(dir.resolve("c.sock"))) {
                // Cut to 16 or 32 bits this is port 443, which a person might allow.
                for (final long port : new long[] {65_979L, 4_294_967_739L, -1L}) {
                    assertThatThrownBy(
                                    () ->
                                            client.call(
                                                    "Clearance/Report",
                                                    Map.of(
                                                            "destination",
                                                            "198.51.100.7",
                                                            "protocol",
                                                            "tcp",
                                                            "port",
                                                            port)))
                            .as("port %s", port)
                            .isInstanceOfSatisfying(
                                    ContractException.class,
                                    ex -> {
                                        assertThat(ex.error()).isEqualTo("InvalidParameter");
                                        assertThat(ex.parameters())
                                                .containsEntry("parameter", "port");
                                    });
                }
            }
        }
        assertThat(asked).isEmpty();
    }

    /** Takes what arrives within a second, at most this many events. */
    private static void subscribe(Path dir, List<Map<String, Object>> events, int most)
            throws InterruptedException {
        final Thread listener =
                Thread.ofVirtual()
                        .start(
                                () -> {
                                    try (DaemonClient client =
                                            new DaemonClient(dir.resolve("c.sock"))) {
                                        client.callMore(
                                                "Clearance/Subscribe",
                                                Map.of(),
                                                event -> events.add(event) && events.size() < most);
                                    } catch (Exception ex) {
                                        // The test reads what arrived.
                                    }
                                });
        listener.join(TimeUnit.SECONDS.toMillis(1));
        Thread.sleep(300);
    }

    @Test
    void aQuestionHeldThroughAReportIsToldToALaterSubscriber(@TempDir Path dir) throws Exception {

        // A watcher with its own reader reports through Report: that event carried no key, so a
        // held question was kept for nobody who came later.
        final java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);
        final ClearanceHub hub =
                new ClearanceHub(
                        "uc",
                        "shell",
                        request -> {
                            try {
                                release.await(5, TimeUnit.SECONDS);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            return Verdict.DENY;
                        },
                        (address, name, sequence) -> ClearanceHub.AllowResult.APPLIED);
        final List<Map<String, Object>> events = new CopyOnWriteArrayList<>();
        try (ClearanceService service = new ClearanceService(dir.resolve("c.sock"), hub)) {
            service.start();
            final Thread reporting =
                    Thread.ofVirtual()
                            .start(
                                    () -> {
                                        try (DaemonClient reporter =
                                                new DaemonClient(dir.resolve("c.sock"))) {
                                            reporter.call(
                                                    "Clearance/Report",
                                                    Map.of(
                                                            "destination",
                                                            "1.1.1.1",
                                                            "port",
                                                            443,
                                                            "protocol",
                                                            "tcp"));
                                        } catch (Exception ex) {
                                            // The test reads what the subscriber got.
                                        }
                                    });
            Thread.sleep(300);

            subscribe(dir, events, 1);
            release.countDown();
            reporting.join(5_000);
        }

        assertThat(events).hasSize(1);
        assertThat(events.getFirst())
                .containsEntry("key", "tcp/1.1.1.1/443")
                .doesNotContainKey("verdict");
    }
}
