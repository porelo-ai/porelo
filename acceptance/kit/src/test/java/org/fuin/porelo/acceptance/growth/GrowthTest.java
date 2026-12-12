package org.fuin.porelo.acceptance.growth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;

// Harm guarded: the check measures nothing, or misses what another thread allocates, and passes a
// chain whose cost grows quadratically.
class GrowthTest {

    /** Keeps what a workload allocates from being optimized away. */
    static volatile byte[] kept = new byte[0];

    /** Time and CPU are not checked here: these workloads take well under a millisecond. */
    private static final Limits BYTES_ONLY = new Limits(Limits.UNCHECKED, 2.5, Limits.UNCHECKED, 0);

    private final ByteArrayOutputStream logged = new ByteArrayOutputStream();

    private Growth growth(final Path directory) {
        return new Growth(
                        "GrowthTest.probe",
                        directory,
                        new PrintStream(logged, true, StandardCharsets.UTF_8))
                .unit("item")
                .sizes(1000, 2000, 4000)
                .limits(BYTES_ONLY)
                .runs(2, 3, 2);
    }

    @Test
    void aLinearChainPassesAndItsCostIsMeasuredExactly(@TempDir final Path directory)
            throws Exception {
        final List<Point> points =
                growth(directory).check(size -> () -> kept = new byte[size * 1024]);

        assertThat(points).extracting(Point::size).containsExactly(1000, 2000, 4000);
        for (final Point point : points) {
            assertThat(point.allocatedBytes())
                    .as(
                            "the array, and what the JVM's other threads did meanwhile, at %d",
                            point.size())
                    .isBetween(point.size() * 1024L, point.size() * 1280L);
            assertThat(point.recording()).exists().isNotEmptyFile();
        }
        assertThat(logged.toString(StandardCharsets.UTF_8))
                .contains("Growth of GrowthTest.probe, by item")
                .contains("Within the limits.");
        assertThat(directory.resolve("GrowthTest.probe.txt")).exists();
    }

    @Test
    void aChainThatWorksIsSeenInCpuTimeAndInTheRecordingsTopMethods(@TempDir final Path directory)
            throws Exception {
        final List<Point> points =
                growth(directory)
                        .sizes(200, 400)
                        .check(
                                size ->
                                        () -> {
                                            for (int i = 0; i < size * 20_000; i++) {
                                                kept = new byte[64 + i % 64];
                                            }
                                        });

        for (final Point point : points) {
            assertThat(point.cpuNanos()).as("CPU at %d", point.size()).isPositive();
            assertThat(point.wallNanos()).as("wall time at %d", point.size()).isPositive();
        }
        assertThat(points.getLast().topCpu()).as("methods with CPU samples").isNotEmpty();
        assertThat(points.getLast().topAllocation())
                .as("methods that allocated")
                .anyMatch(each -> each.startsWith(GrowthTest.class.getName()));
    }

    // Harm: a recording kept as a Build artifact holds the test JVM's environment, and with it a
    // secret a Build step passed in.
    @Test
    void theRecordingHoldsNoEnvironmentSystemPropertyOrCommandLine(@TempDir final Path directory)
            throws Exception {
        final List<Point> points =
                growth(directory).check(size -> () -> kept = new byte[size * 1024]);

        final List<String> kept =
                jdk.jfr.consumer.RecordingFile.readAllEvents(points.getFirst().recording()).stream()
                        .map(event -> event.getEventType().getName())
                        .distinct()
                        .toList();
        assertThat(kept)
                .as("the event kinds read back, a sample of them present")
                .contains("jdk.ObjectAllocationSample")
                .doesNotContain(
                        "jdk.InitialEnvironmentVariable",
                        "jdk.InitialSystemProperty",
                        "jdk.InitialSecurityProperty",
                        "jdk.JVMInformation");
    }

    // Harm: a workload that never ran, or a JVM whose counters read nothing, passes every factor
    // and every budget. A real run always measures something, as the measuring itself allocates,
    // so the check is held on points as such a run would give them.
    @Test
    void aSizeThatMeasuredNothingIsNamedAsBroken() {
        final Point nothing = new Point(1000, 0, 0, 0, 0, List.of(), List.of(), Path.of("none"));
        final Point measured =
                new Point(2000, 5, 2048, 3, 0, List.of(), List.of(), Path.of("some"));

        assertThat(Growth.nothingMeasured(List.of(nothing, measured), Limits.linear()))
                .containsExactly(
                        "measured no allocated bytes at 1000",
                        "measured no wall time at 1000",
                        "measured no CPU time at 1000");
        assertThat(Growth.nothingMeasured(List.of(nothing), BYTES_ONLY))
                .as("CPU left out where it is not checked")
                .containsExactly(
                        "measured no allocated bytes at 1000", "measured no wall time at 1000");
    }

    // Seen once to lose a joined thread's bytes when the total was read at once; repeated so a
    // return of that is seen.
    @org.junit.jupiter.api.RepeatedTest(5)
    void whatAnotherThreadAllocatesIsCounted(@TempDir final Path directory) throws Exception {
        final List<Point> points =
                growth(directory)
                        .check(
                                size ->
                                        () -> {
                                            final Thread thread =
                                                    Thread.ofPlatform()
                                                            .start(
                                                                    () ->
                                                                            kept =
                                                                                    new byte
                                                                                            [size
                                                                                                    * 1024]);
                                            thread.join();
                                        });

        assertThat(points.getFirst().allocatedBytes())
                .as("a thread that started and ended within the run")
                .isGreaterThanOrEqualTo(1000 * 1024L);
    }

    @Test
    void aQuadraticChainFailsNamingTheStepAndTheMeasuredFactor(@TempDir final Path directory) {
        final AtomicInteger runs = new AtomicInteger();

        assertThatThrownBy(
                        () ->
                                growth(directory)
                                        .check(
                                                size ->
                                                        () -> {
                                                            runs.incrementAndGet();
                                                            for (int i = 0; i < size; i++) {
                                                                kept = new byte[size];
                                                            }
                                                        }))
                .isInstanceOf(AssertionFailedError.class)
                .hasMessageContaining(
                        "allocated bytes from 1000 to 2000: allowed at most 2.50 times, measured 3.")
                .hasMessageContaining("allocated bytes from 2000 to 4000")
                .hasMessageContaining("| allocated MiB |");
        assertThat(runs).as("warm-ups, measured and recorded runs at three sizes").hasValue(21);
        assertThat(logged.toString(StandardCharsets.UTF_8)).contains("Limits broken: 2.");
    }

    @Test
    void sizesMustGrow() {
        final Growth growth = new Growth("x", Path.of("."), System.out);

        assertThatThrownBy(() -> growth.sizes(1000)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> growth.sizes(2000, 1000))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> growth.runs(1, 2, 1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aWorkloadThatHoldsResourcesIsClosedAfterItsSize(@TempDir final Path directory)
            throws Exception {
        final AtomicInteger closed = new AtomicInteger();

        growth(directory).check(size -> new ClosingWorkload(closed, size));

        assertThat(closed).hasValue(3);
        assertThat(Files.list(directory).filter(each -> each.toString().endsWith(".jfr")))
                .hasSize(3);
    }

    private record ClosingWorkload(AtomicInteger closed, int size)
            implements Workload, AutoCloseable {

        @Override
        public void run() {
            kept = new byte[size];
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }
}
