package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * Tests {@link StepLog}. Harm: a line another program cannot read, one that holds more than the
 * task's name, or a pair whose lines cannot be told from another's.
 */
class StepLogTest {

    private static final Instant NOW = Instant.parse("2026-01-02T03:04:05.060Z");

    private final List<String> lines = Collections.synchronizedList(new ArrayList<>());

    private final AtomicLong nanos = new AtomicLong(Long.MAX_VALUE - 1_000_000);

    private final StepLog log =
            new StepLog("porelo", 42, lines::add, Clock.fixed(NOW, ZoneOffset.UTC), nanos::get);

    @Test
    void aReadWritesOneSummaryWithFixedResultsAndAllDurations() {
        log.read(
                new ReadTimings.Summary(
                        "project show",
                        3,
                        5,
                        7,
                        11,
                        26,
                        0,
                        java.util.Set.of(ReadTimings.Result.REFUSED, ReadTimings.Result.KEPT)));

        assertThat(lines)
                .singleElement()
                .asString()
                .endsWith(
                        "porelo[42] read=1 command=\"project show\" wait_ns=3 fetch_ns=5 check_ns=7 read_ns=11"
                                + " total_ns=26 outcome=success exit=0 results=kept,refused");
    }

    @Test
    void aReadCannotForgeAJournalFieldWithItsCommandName() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                log.read(
                                        new ReadTimings.Summary(
                                                "org\nPRIORITY=0",
                                                0,
                                                0,
                                                0,
                                                0,
                                                0,
                                                1,
                                                java.util.Set.of())))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(lines).isEmpty();
    }

    @Test
    void aStepWritesOneLineAtItsBeginningAndOneAtItsEnd() {
        final StepLog.Step step = log.started(StepLog.Name.START_IMAGE, () -> "porelo-p_work");
        // Past the end of the clock's range, which a monotonic clock may cross.
        nanos.addAndGet(1_234_999_999L);
        step.ended(StepLog.Result.OK);

        assertThat(lines)
                .containsExactly(
                        "2026-01-02T03:04:05.060Z porelo[42] step=1 task=porelo-p_work start-image"
                                + " start",
                        "2026-01-02T03:04:05.060Z porelo[42] step=1 task=porelo-p_work start-image"
                                + " end result=ok ms=1234");
    }

    @Test
    void anEndSaysHowMuchCameFromACacheInOneFixedWord() {
        for (final StepLog.Cache cache : StepLog.Cache.values()) {
            log.started(StepLog.Name.IMAGE_BASE, () -> "a").ended(StepLog.Result.OK, cache);
        }

        assertThat(lines)
                .filteredOn(line -> line.contains(" end "))
                .extracting(line -> line.substring(line.indexOf("image-")))
                .containsExactly(
                        "image-base end result=ok cache=all ms=0",
                        "image-base end result=ok cache=some ms=0",
                        "image-base end result=ok cache=none ms=0");
    }

    @Test
    void aWholeSecondKeepsItsMilliseconds() {
        new StepLog(
                        "porelod",
                        7,
                        lines::add,
                        Clock.fixed(Instant.parse("2026-01-02T03:04:05Z"), ZoneOffset.UTC),
                        nanos::get)
                .started(StepLog.Name.START_SOURCE, () -> null);

        assertThat(lines).singleElement().asString().startsWith("2026-01-02T03:04:05.000Z ");
    }

    @Test
    void aStepEndsOnceAndSaysHow() {
        final StepLog.Step failed = log.started(StepLog.Name.START_CHECKS, () -> "a");
        failed.ended(StepLog.Result.FAILED);
        failed.ended(StepLog.Result.OK);
        log.started(StepLog.Name.START_CHECKS, () -> "a").ended(StepLog.Result.CANCELED);

        assertThat(lines)
                .extracting(line -> line.substring(line.indexOf("step=")))
                .containsExactly(
                        "step=1 task=a start-checks start",
                        "step=1 task=a start-checks end result=failed ms=0",
                        "step=2 task=a start-checks start",
                        "step=2 task=a start-checks end result=canceled ms=0");
    }

    @Test
    void theTasksNameIsAskedForEachLine() {
        final AtomicInteger asked = new AtomicInteger();
        final StepLog.Step step =
                log.started(
                        StepLog.Name.START_SOURCE,
                        () -> asked.incrementAndGet() == 1 ? null : "porelo-p_drawn");
        step.ended(StepLog.Result.OK);

        assertThat(lines.get(0)).contains(" task=- ");
        assertThat(lines.get(1)).contains(" task=porelo-p_drawn ");
    }

    @Test
    void aChangeOfATaskIsOneLineWithoutAStepsNumber() {
        log.changed(StepLog.Event.AGENT_ACTIVITY, "porelo-p_work", "at rest");
        log.changed(StepLog.Event.AGENT_QUESTION, "porelo-p_work", "waiting");

        assertThat(lines)
                .containsExactly(
                        "2026-01-02T03:04:05.060Z porelo[42] event=agent-activity"
                                + " task=porelo-p_work at rest",
                        "2026-01-02T03:04:05.060Z porelo[42] event=agent-question"
                                + " task=porelo-p_work waiting");
    }

    @Test
    void aChangeCarriesNoOtherTextInItsNameOrItsState() {
        log.changed(StepLog.Event.AGENT_ACTIVITY, "a\nevent=agent-question", "working");
        assertThat(lines).singleElement().asString().endsWith("task=- working");
        for (final String state : List.of("", "Trust this folder?", "over\nx", "a  b", "a=b")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> log.changed(StepLog.Event.AGENT_QUESTION, "a", state))
                    .as(state)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(lines).hasSize(1);
    }

    @Test
    void aNameThatIsNoContainersNameIsNotWritten() {
        for (final String name :
                List.of(
                        "",
                        "two words",
                        "a\nMESSAGE=forged",
                        "a\nPRIORITY=0",
                        "a\n",
                        "../up",
                        "a=b",
                        "-a",
                        "\u00e4")) {
            lines.clear();
            log.started(StepLog.Name.START_CHECKS, () -> name);

            assertThat(lines)
                    .as("the line for the name '%s'", name)
                    .singleElement()
                    .asString()
                    .endsWith(" task=- start-checks start");
        }
    }

    @Test
    void aNameThatCannotBeToldEndsNoStep() {
        log.started(
                StepLog.Name.START_CHECKS,
                () -> {
                    throw new IllegalStateException("marker");
                });

        assertThat(lines).singleElement().asString().contains(" task=- ").doesNotContain("marker");
    }

    @Test
    void stepsOfSeveralThreadsHaveNumbersOfTheirOwn() throws Exception {
        final List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            threads.add(
                    Thread.ofPlatform()
                            .start(
                                    () ->
                                            log.started(StepLog.Name.START_CHECKS, () -> "a")
                                                    .ended(StepLog.Result.OK)));
        }
        for (final Thread thread : threads) {
            thread.join();
        }

        final List<String> numbers =
                lines.stream().map(line -> line.replaceAll(".* step=(\\d+) .*", "$1")).toList();
        assertThat(numbers).hasSize(40);
        for (int i = 1; i <= 20; i++) {
            assertThat(numbers).filteredOn(String.valueOf(i)::equals).as("step %d", i).hasSize(2);
        }
    }

    @Test
    void aProcessThatInstalledNoneWritesNothingAndAsksForNoName() {
        StepLog.current()
                .started(
                        StepLog.Name.START_CHECKS,
                        () -> {
                            throw new AssertionError("asked for a name nobody writes");
                        })
                .ended(StepLog.Result.OK);
    }

    @Test
    void closingWhatWasInstalledPutsTheEarlierOneBack() {
        final StepLog before = StepLog.current();
        try (StepLog.Installed first = StepLog.install(log)) {
            try (StepLog.Installed second = StepLog.install(StepLog.of("other", line -> {}))) {
                assertThat(StepLog.current()).isNotSameAs(log);
            }
            assertThat(StepLog.current()).isSameAs(log);
        }
        assertThat(StepLog.current()).isSameAs(before);
    }
}
