package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

/** A slow or failed read must be explainable without logging anyone's data. */
@Isolated("Installs the process's journal and telemetry")
class ReadTimingsTest {
    private final ByteArrayOutputStream printed = new ByteArrayOutputStream();
    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service(
                    "test", "1", Map.of(), new PrintStream(printed, true, StandardCharsets.UTF_8));
    private final Telemetry before = RunningTelemetry.install(telemetry);
    private final StepLog.Installed journal =
            StepLog.install(
                    StepLog.of(
                            "porelo",
                            new PrintStream(printed, true, StandardCharsets.UTF_8)::println));

    private final AtomicLong nanos = new AtomicLong();

    @AfterEach
    void restore() {
        journal.close();
        RunningTelemetry.install(before);
        telemetry.close();
    }

    @Test
    void oneLineSeparatesNestedStepsWithoutCountingTheirTimeTwice() {
        final int code =
                ReadTimings.command(
                        () -> {
                            measured(ReadTimings.Phase.WAIT, 3);
                            measured(ReadTimings.Phase.FETCH, 5);
                            measure(
                                    ReadTimings.Phase.CHECK,
                                    () -> {
                                        nanos.addAndGet(7);
                                        measured(ReadTimings.Phase.READ, 11);
                                    });
                            return 0;
                        },
                        nanos::get);

        assertThat(code).isZero();
        assertThat(fields())
                .containsExactly(
                        "command=\"read\" wait_ns=3 fetch_ns=5 check_ns=7 read_ns=11 total_ns=26 outcome=success exit=0 results=unknown");
        assertThat(telemetry.lines()).isEmpty();
    }

    @Test
    void aFailureRecordsTheUnfinishedStepAndPropagatesWithoutItsMessage() {
        final IOException failure = new IOException("marker-value person@example.org /home/person");
        assertThatThrownBy(
                        () ->
                                ReadTimings.command(
                                        () -> {
                                            measure(
                                                    ReadTimings.Phase.FETCH,
                                                    () -> {
                                                        nanos.addAndGet(13);
                                                        throw failure;
                                                    });
                                            return 0;
                                        },
                                        nanos::get))
                .hasCauseReference(failure);

        assertThat(fields())
                .containsExactly(
                        "command=\"read\" wait_ns=0 fetch_ns=13 check_ns=0 read_ns=0 total_ns=13 outcome=failed exit=unknown results=unknown");
        assertThat(telemetry.lines().toString()).doesNotContain("marker-value", "person", "/home");
    }

    @Test
    void aNonzeroAnswerAndASecondCommandHaveSeparateSummaries() {
        ReadTimings.command(
                () -> {
                    measured(ReadTimings.Phase.CHECK, 17);
                    return 65;
                },
                nanos::get);
        ReadTimings.command(
                () -> {
                    measured(ReadTimings.Phase.READ, 19);
                    return 0;
                },
                nanos::get);

        assertThat(fields())
                .containsExactly(
                        "command=\"read\" wait_ns=0 fetch_ns=0 check_ns=17 read_ns=0 total_ns=17 outcome=nonzero exit=65 results=unknown",
                        "command=\"read\" wait_ns=0 fetch_ns=0 check_ns=0 read_ns=19 total_ns=19 outcome=success exit=0 results=unknown");
    }

    @Test
    void aCommandWithNoReadAndAnUnscopedStepPrintNothing() {
        ReadTimings.command(() -> 0, nanos::get);
        measured(ReadTimings.Phase.READ, 5);

        assertThat(printed.size()).isZero();
        assertThat(telemetry.lines()).isEmpty();
    }

    @Test
    void aCarriedWorkerContributesAndALateWorkerCannotPrintAnotherSummary() throws Exception {
        final CountDownLatch began = new CountDownLatch(1);
        final CountDownLatch finish = new CountDownLatch(1);
        final Thread[] worker = new Thread[1];
        try {
            ReadTimings.command(
                    () -> {
                        worker[0] =
                                RunningTelemetry.carrying(Thread.ofPlatform().factory())
                                        .newThread(
                                                () ->
                                                        measure(
                                                                ReadTimings.Phase.FETCH,
                                                                () -> {
                                                                    nanos.addAndGet(23);
                                                                    began.countDown();
                                                                    await(finish);
                                                                }));
                        worker[0].start();
                        await(began);
                        return 1;
                    },
                    nanos::get);
        } finally {
            finish.countDown();
            if (worker[0] != null) worker[0].join(TimeUnit.SECONDS.toMillis(5));
        }

        assertThat(worker[0].isAlive()).isFalse();
        assertThat(fields())
                .containsExactly(
                        "command=\"read\" wait_ns=0 fetch_ns=23 check_ns=0 read_ns=0 total_ns=23 outcome=nonzero exit=1 results=unknown");
    }

    private java.util.stream.Stream<String> fields() {
        return printed.toString(StandardCharsets.UTF_8)
                .lines()
                .map(line -> line.substring(line.indexOf(" command=") + 1));
    }

    @Test
    void nestedCommandsAndReadResultsBelongToOneSummary() {
        ReadTimings.command(
                () ->
                        ReadTimings.command(
                                () -> {
                                    measured(ReadTimings.Phase.CHECK, 29);
                                    ReadTimings.result(ReadTimings.Result.REFUSED);
                                    ReadTimings.result(ReadTimings.Result.KEPT);
                                    return 0;
                                }),
                nanos::get);

        assertThat(fields())
                .containsExactly(
                        "command=\"read\" wait_ns=0 fetch_ns=0 check_ns=29 read_ns=0 total_ns=29"
                                + " outcome=success exit=0 results=kept,refused");
    }

    @Test
    void aMonotonicCounterWrappingDoesNotProduceANegativeDuration() {
        nanos.set(Long.MAX_VALUE - 4);
        ReadTimings.command(
                () -> {
                    measured(ReadTimings.Phase.FETCH, 11);
                    return 0;
                },
                nanos::get);

        assertThat(fields())
                .containsExactly(
                        "command=\"read\" wait_ns=0 fetch_ns=11 check_ns=0 read_ns=0 total_ns=11"
                                + " outcome=success exit=0 results=unknown");
    }

    /** Harm: a command that did its work ends as a crash, or its own failure is lost. */
    @Test
    void aLogThatCannotBeWrittenChangesNoCommand() {
        try (StepLog.Installed broken =
                StepLog.install(
                        StepLog.of(
                                "porelo",
                                line -> {
                                    throw new IllegalStateException("no log");
                                }))) {
            assertThat(
                            ReadTimings.command(
                                    () -> {
                                        measured(ReadTimings.Phase.FETCH, 1);
                                        return 3;
                                    },
                                    nanos::get))
                    .isEqualTo(3);
            assertThatThrownBy(
                            () ->
                                    ReadTimings.command(
                                            () -> {
                                                measured(ReadTimings.Phase.FETCH, 1);
                                                throw new IllegalArgumentException("its own");
                                            },
                                            nanos::get))
                    .hasMessage("its own");
        }
    }

    private void measured(ReadTimings.Phase phase, long duration) {
        measure(phase, () -> nanos.addAndGet(duration));
    }

    private static void measure(ReadTimings.Phase phase, Work work) {
        try {
            ReadTimings.measure(
                    phase,
                    () -> {
                        work.run();
                        return null;
                    });
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    @FunctionalInterface
    private interface Work {
        void run() throws IOException;
    }
}
