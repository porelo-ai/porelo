package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.fuin.porelo.app.model.StartStep.Step;
import org.fuin.porelo.app.task.StartProgress.Taken;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests the kept times of starts. Harm: a start that ends in an error over a broken file of times,
 * times lost to a start beside it, or a file that tells other accounts what a person works on.
 */
class StartTimesTest {

    @TempDir Path dir;

    private StartTimes times() {
        return new StartTimes(dir, LimitFactors.DEFAULT);
    }

    private Path file() {
        return dir.resolve("start-times.json");
    }

    private static Taken taken(final long ms) {
        return new Taken(Map.of(Step.IMAGE, ms), Map.of("front", ms));
    }

    @Test
    void theLastFiveStartsOfEachProjectAreKept() throws IOException {
        for (long ms = 1; ms <= 7; ms++) {
            times().keep("shop", taken(ms));
        }
        times().keep("other", taken(100));

        assertThat(times().of("shop"))
                .containsExactly(taken(3), taken(4), taken(5), taken(6), taken(7));
        assertThat(times().of("other")).containsExactly(taken(100));
        assertThat(times().of("never")).isEmpty();
    }

    @Test
    void theFileIsTheAccountsAloneAndNoHalfWrittenOneIsLeft() throws IOException {
        times().keep("shop", taken(5));

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file())))
                .isEqualTo("rw-------");
        try (var all = Files.list(dir)) {
            assertThat(all.map(each -> each.getFileName().toString()))
                    .containsExactlyInAnyOrder("start-times.json", "start-times.lock");
        }
    }

    @Test
    void aFileThatDoesNotReadCountsAsNoneAndIsReplacedByTheNextStart() throws IOException {
        times().keep("shop", taken(5));
        Files.writeString(file(), "{\"shop\":[{");

        assertThat(times().of("shop")).isEmpty();
        times().keep("shop", taken(6));
        assertThat(times().of("shop")).containsExactly(taken(6));
    }

    @Test
    void anEntryThatIsNotWhatWasWrittenIsPassedOverAlone() throws IOException {
        times().keep("shop", taken(5));
        Files.writeString(
                file(),
                """
                {"shop":[{"steps":{"IMAGE":-1},"repositories":{}},
                 {"steps":{"NO_STEP":1},"repositories":{}},
                 {"steps":{"IMAGE":9223372036854775807},"repositories":{}},
                 {"steps":{"IMAGE":1.5},"repositories":{}},
                 {"steps":{"IMAGE":3},"repositories":{"front":"x"}},
                 "text",
                 {"steps":{"IMAGE":3},"repositories":{"front":3}}],
                 "other":7}
                """);

        assertThat(times().of("shop")).containsExactly(taken(3));
        assertThat(times().of("other")).isEmpty();
    }

    @Test
    void aFileOtherAccountsMayOpenCountsAsNone() throws IOException {
        times().keep("shop", taken(5));
        Files.setPosixFilePermissions(file(), PosixFilePermissions.fromString("rw-rw-rw-"));

        assertThat(times().of("shop")).as("anybody may have written it").isEmpty();
    }

    @Test
    void startsThatEndAtOnceAllKeepTheirTimes() throws Exception {
        final CountDownLatch go = new CountDownLatch(1);
        final List<Future<Void>> ends = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(5)) {
            for (long ms = 1; ms <= 5; ms++) {
                final Taken each = taken(ms);
                final Callable<Void> end =
                        () -> {
                            go.await();
                            times().keep("shop", each);
                            return null;
                        };
                ends.add(threads.submit(end));
            }
            go.countDown();
            for (final Future<Void> each : ends) {
                each.get();
            }
        }

        assertThat(times().of("shop"))
                .containsExactlyInAnyOrder(taken(1), taken(2), taken(3), taken(4), taken(5));
    }
}
