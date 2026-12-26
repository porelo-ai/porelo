package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.app.certify.StdinCertifier;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.contracts.daemon.taskcontrol.CertificateAsk;
import org.fuin.porelo.core.process.PersonWait;
import org.fuin.porelo.testing.StepLines;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** Tests for a start waiting for its certificate from a person's own computer. */
class CertificateWaitsTest {

    private static final String KEY = "ssh-ed25519 AAAA";

    private static final Instant END = Instant.parse("2026-11-11T00:00:00Z");

    /** Records what a start asked, and says whether anyone is there. */
    private static final class Asked implements CertificateWaits.Asker {
        final CompletableFuture<CertificateAsk> request = new CompletableFuture<>();
        volatile boolean open = true;

        @Override
        public void ask(final CertificateAsk asked) {
            request.complete(asked);
        }

        @Override
        public boolean open() {
            return open;
        }

        String start() throws Exception {
            return request.get(5, TimeUnit.SECONDS).start();
        }
    }

    private static String certifying(final CertificateWaits waits, final Asked asked) {
        return waits.certifier(asked, List.of("ssh-ed25519 BBBB"))
                .certify(KEY, "task:foo:first", "porelo task first by alice", END);
    }

    @Test
    void aStartAsksWhatATerminalsStartAsksAndTakesTheAnswer() throws Exception {
        final CertificateWaits waits = new CertificateWaits(LimitFactors.DEFAULT);
        final Asked asked = new Asked();

        final CompletableFuture<String> line =
                CompletableFuture.supplyAsync(() -> certifying(waits, asked));

        assertThat(asked.request.get(5, TimeUnit.SECONDS).toDocument())
                .containsEntry("key", KEY)
                .containsEntry("principal", "task:foo:first")
                .containsEntry("key_id", "porelo task first by alice")
                .containsEntry("valid_before", "2026-11-11T00:00:00Z")
                .containsEntry("certifiers", List.of("ssh-ed25519 BBBB"));
        assertThat(waits.certificate(asked.start(), "the line\n")).isTrue();
        assertThat(line.get(5, TimeUnit.SECONDS)).isEqualTo("the line");
        assertThat(waits.size()).as("nothing is left behind").isZero();
    }

    @Test
    void anIdNobodyWaitsByChangesNothing() throws Exception {
        final CertificateWaits waits = new CertificateWaits(LimitFactors.DEFAULT);
        final Asked asked = new Asked();
        final CompletableFuture<String> line =
                CompletableFuture.supplyAsync(() -> certifying(waits, asked));
        asked.start();

        assertThat(waits.certificate("no such start", "the line")).isFalse();
        assertThat(waits.refused("no such start", "no")).isFalse();

        assertThat(line).isNotDone();
        assertThat(waits.refused(asked.start(), "done")).isTrue();
        assertThatThrownBy(() -> line.get(5, TimeUnit.SECONDS)).hasMessageContaining("done");
    }

    @Test
    void anAnsweredIdIsSpent() throws Exception {
        final CertificateWaits waits = new CertificateWaits(LimitFactors.DEFAULT);
        final Asked asked = new Asked();
        final CompletableFuture<String> line =
                CompletableFuture.supplyAsync(() -> certifying(waits, asked));

        final String start = asked.start();
        assertThat(waits.certificate(start, "first")).isTrue();
        assertThat(waits.certificate(start, "second")).isFalse();
        assertThat(line.get(5, TimeUnit.SECONDS)).isEqualTo("first");
    }

    @Test
    void refusingEndsTheStartWithThosePersonsWordsOnOneBoundedLine() throws Exception {
        final CertificateWaits waits = new CertificateWaits(LimitFactors.DEFAULT);
        final Asked asked = new Asked();
        final CompletableFuture<String> line =
                CompletableFuture.supplyAsync(() -> certifying(waits, asked));

        waits.refused(
                asked.start(),
                "no key\n\u001b[31m\u202e\u009b\u2028here " + "\uD83D\uDE00".repeat(2000));

        assertThatThrownBy(() -> line.get(5, TimeUnit.SECONDS))
                .hasRootCauseInstanceOf(TaskCertification.Refused.class)
                .rootCause()
                .hasMessageContaining("did not certify task:foo:first: no key here")
                .hasMessageNotContaining("\n")
                .hasMessageNotContaining("\u001b")
                .hasMessageNotContaining("\u202e")
                .hasMessageNotContaining("\u009b")
                .hasMessageNotContaining("\u2028")
                .satisfies(
                        ex ->
                                assertThat(ex.getMessage())
                                        .as("no character is cut in half")
                                        .endsWith("\uD83D\uDE00"))
                .satisfies(
                        ex ->
                                assertThat(
                                                ex.getMessage()
                                                        .codePointCount(
                                                                0, ex.getMessage().length()))
                                        .as("bounded")
                                        .isLessThan(600));
    }

    @Test
    void anEmptyRefusalStillEndsTheStart() throws Exception {
        final CertificateWaits waits = new CertificateWaits(LimitFactors.DEFAULT);
        final Asked asked = new Asked();
        final CompletableFuture<String> line =
                CompletableFuture.supplyAsync(() -> certifying(waits, asked));

        assertThat(waits.answer(asked.start(), null, "")).isTrue();

        assertThatThrownBy(() -> line.get(5, TimeUnit.SECONDS))
                .as("it does not wait out the limit for words nobody owes it")
                .rootCause()
                .hasMessageContaining("gave no reason");
    }

    @Test
    void anAnswerIsOneOfTheTwo() {
        final CertificateWaits waits = new CertificateWaits(LimitFactors.DEFAULT);

        assertThatThrownBy(() -> waits.answer("any", null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> waits.answer("any", "a line", "no"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLineLongerThanACertificateEndsTheStart() throws Exception {
        final CertificateWaits waits = new CertificateWaits(LimitFactors.DEFAULT);
        final Asked asked = new Asked();
        final CompletableFuture<String> line =
                CompletableFuture.supplyAsync(() -> certifying(waits, asked));

        waits.certificate(asked.start(), "x".repeat(StdinCertifier.MAX_LINE + 1));

        assertThatThrownBy(() -> line.get(5, TimeUnit.SECONDS))
                .rootCause()
                .hasMessageContaining("longer than a certificate");
    }

    @Test
    void aWaitEndsAtItsLimitAndLeavesNothing() {
        final CertificateWaits waits =
                new CertificateWaits(Duration.ZERO, Duration.ofMillis(200), Clock.systemUTC());

        assertThatThrownBy(() -> certifying(waits, new Asked()))
                .isInstanceOf(TaskCertification.Refused.class)
                .hasMessageContaining("no certificate came for task:foo:first");
        assertThat(waits.size()).isZero();
    }

    @Test
    void aWaitEndsWhenItsStreamCloses() throws Exception {
        final CertificateWaits waits = new CertificateWaits(LimitFactors.DEFAULT);
        final Asked asked = new Asked();
        final CompletableFuture<String> line =
                CompletableFuture.supplyAsync(() -> certifying(waits, asked));
        asked.start();

        asked.open = false;

        assertThatThrownBy(() -> line.get(5, TimeUnit.SECONDS))
                .rootCause()
                .hasMessageContaining("went away");
        assertThat(waits.size()).isZero();
    }

    @Test
    void aWaitNamesItsStartsTaskBeginsBeforeItAsksAndACertificateOrARefusalAnswersIt()
            throws Exception {
        try (StepLines steps = new StepLines()) {
            for (final boolean certified : List.of(true, false)) {
                final CertificateWaits waits = new CertificateWaits(LimitFactors.DEFAULT);
                final Asked asked = new Asked();
                final CompletableFuture<String> line =
                        CompletableFuture.supplyAsync(
                                () -> {
                                    try (PersonWait.Within start =
                                            PersonWait.start(() -> "porelo-foo_first")) {
                                        return certifying(waits, asked);
                                    }
                                });
                final String start = asked.start();
                assertThat(steps.lines())
                        .as("the wait stands once its request is out")
                        .last()
                        .isEqualTo("task=porelo-foo_first wait-certificate start");
                if (certified) {
                    waits.certificate(start, "the line\n");
                } else {
                    waits.refused(start, "not now");
                }
                line.handle((given, refused) -> "over").get(5, TimeUnit.SECONDS);
            }

            assertThat(steps.lines())
                    .filteredOn(line -> line.contains(" end "))
                    .containsExactly(
                            "task=porelo-foo_first wait-certificate end result=ok",
                            "task=porelo-foo_first wait-certificate end result=ok");
        }
    }

    @Test
    void aLimitAClientThatWentAndARequestThatFailedEachEndTheirWait() {
        final CertificateWaits waits =
                new CertificateWaits(Duration.ZERO, Duration.ofMillis(200), Clock.systemUTC());
        final Asked gone = new Asked();
        gone.open = false;
        final CertificateWaits.Asker failing =
                new CertificateWaits.Asker() {
                    @Override
                    public void ask(final CertificateAsk asked) {
                        throw new IllegalStateException("marker");
                    }

                    @Override
                    public boolean open() {
                        return true;
                    }
                };
        try (StepLines steps = new StepLines()) {
            assertThatThrownBy(() -> certifying(waits, new Asked()))
                    .isInstanceOf(TaskCertification.Refused.class);
            assertThatThrownBy(() -> certifying(new CertificateWaits(LimitFactors.DEFAULT), gone))
                    .isInstanceOf(TaskCertification.Refused.class);
            assertThatThrownBy(
                            () ->
                                    waits.certifier(failing, List.of())
                                            .certify(KEY, "task:foo:first", "marker", END))
                    .isInstanceOf(IllegalStateException.class);

            assertThat(steps.lines())
                    .filteredOn(line -> line.contains(" end "))
                    .containsExactly(
                            "task=- wait-certificate end result=canceled",
                            "task=- wait-certificate end result=canceled",
                            "task=- wait-certificate end result=failed");
        }
    }
}
