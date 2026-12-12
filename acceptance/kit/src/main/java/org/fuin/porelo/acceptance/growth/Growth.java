package org.fuin.porelo.acceptance.growth;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParseException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordingFile;
import org.jspecify.annotations.Nullable;
import org.opentest4j.AssertionFailedError;

/**
 * Measures one chain at several sizes and fails when its cost grows faster than its {@link Limits}
 * allow; given to a test by {@link GrowthExtension}.
 *
 * <p>Each size runs a few times unmeasured first, so the JIT has compiled what the run takes. Then
 * it runs measured, and each figure is the median of those runs:
 *
 * <ul>
 *   <li>wall time;
 *   <li>the bytes every thread allocated, exact, from {@code ThreadMXBean}, so a thread the chain
 *       starts and ends is counted too. What the JVM's other threads allocate meanwhile counts as
 *       well, so a growth test runs nothing else at the same time;
 *   <li>the CPU time of the JVM's platform threads, each read to the nanosecond; a thread that
 *       starts and ends within one run is not counted, which the process's own CPU time, read in
 *       steps of 10 ms, would count but not resolve.
 * </ul>
 *
 * <p>Then it runs a few times under JFR, and the recording is kept beside the build's other output.
 * From it the check reads the GC pauses and the methods that took the most CPU samples and
 * allocated the most. The table of all of it goes into the build's log, whether the check holds or
 * not, so a growth that is still allowed is seen before it is not.
 */
public final class Growth {

    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    /** How many methods the table names for CPU and for allocation. */
    private static final int TOP = 5;

    private final String name;

    private final Path directory;

    private final PrintStream log;

    private int[] sizes = {1000, 2000, 4000};

    private Limits limits = Limits.linear();

    private String unit = "unit";

    private int warmups = 5;

    private int runs = 5;

    private int recordedRuns = 5;

    /**
     * A check that names its recordings after a test.
     *
     * @param name What the recordings and the table are named after.
     * @param directory Where the recordings are kept.
     * @param log Where the table goes.
     */
    public Growth(final String name, final Path directory, final PrintStream log) {
        this.name = name;
        this.directory = directory;
        this.log = log;
    }

    /**
     * The sizes to measure, at least two, each larger than the one before.
     *
     * @param sizes The sizes.
     * @return This check.
     */
    public Growth sizes(final int... sizes) {
        if (sizes.length < 2) {
            throw new IllegalArgumentException("Growth needs two sizes at least");
        }
        for (int i = 0; i < sizes.length; i++) {
            if (sizes[i] < 1 || (i > 0 && sizes[i] <= sizes[i - 1])) {
                throw new IllegalArgumentException(
                        "Sizes above 0, each larger than the one before: "
                                + Arrays.toString(sizes));
            }
        }
        this.sizes = sizes.clone();
        return this;
    }

    /**
     * What the check allows.
     *
     * @param limits The limits.
     * @return This check.
     */
    public Growth limits(final Limits limits) {
        this.limits = limits;
        return this;
    }

    /**
     * What a size counts, as the table and the messages say it.
     *
     * @param unit For example {@code item}.
     * @return This check.
     */
    public Growth unit(final String unit) {
        this.unit = unit;
        return this;
    }

    /**
     * How often each size runs: unmeasured first, measured, and recorded.
     *
     * @param warmups Runs before measuring.
     * @param runs Measured runs, of which the median counts; odd.
     * @param recordedRuns Runs under JFR.
     * @return This check.
     */
    public Growth runs(final int warmups, final int runs, final int recordedRuns) {
        if (warmups < 0 || runs < 1 || runs % 2 == 0 || recordedRuns < 1) {
            throw new IllegalArgumentException(
                    "Warm-ups of 0 or more, an odd number of runs and one recorded run at least");
        }
        this.warmups = warmups;
        this.runs = runs;
        this.recordedRuns = recordedRuns;
        return this;
    }

    /**
     * Measures every size and fails when a limit is broken.
     *
     * @param sized Makes the workload of each size.
     * @return What each size cost, smallest first.
     * @throws Exception If a workload fails.
     * @throws AssertionFailedError If a limit is broken: it names each one, what was allowed and
     *     what was measured, and holds the table.
     */
    public List<Point> check(final Workload.Sized sized) throws Exception {
        final List<Point> points = measure(sized);
        final List<String> broken = new ArrayList<>(nothingMeasured(points, limits));
        broken.addAll(limits.broken(points, unit));
        final String table = table(points, broken);
        log.println(table);
        keep(table);
        if (!broken.isEmpty()) {
            throw new AssertionFailedError(
                    name
                            + " grows faster than allowed:\n  "
                            + String.join("\n  ", broken)
                            + "\n"
                            + table);
        }
        return points;
    }

    /**
     * A size whose run measured no bytes, no time or, where CPU is checked, no CPU: a workload that
     * did nothing would pass every factor and every budget.
     */
    static List<String> nothingMeasured(final List<Point> points, final Limits limits) {
        final List<String> nothing = new ArrayList<>();
        for (final Point point : points) {
            if (point.allocatedBytes() <= 0) {
                nothing.add("measured no allocated bytes at " + point.size());
            }
            if (point.wallNanos() <= 0) {
                nothing.add("measured no wall time at " + point.size());
            }
            if (limits.cpuFactor() != Limits.UNCHECKED && point.cpuNanos() <= 0) {
                nothing.add("measured no CPU time at " + point.size());
            }
        }
        return nothing;
    }

    private List<Point> measure(final Workload.Sized sized) throws Exception {
        if (THREADS.getTotalThreadAllocatedBytes() < 0
                || !THREADS.isThreadCpuTimeSupported()
                || !THREADS.isThreadCpuTimeEnabled()) {
            // Without them the check would measure nothing and pass.
            throw new IllegalStateException(
                    "This JVM does not measure allocated bytes or CPU time; no growth can be checked");
        }
        Files.createDirectories(directory);
        final List<Point> points = new ArrayList<>();
        for (final int size : sizes) {
            final Workload workload = sized.at(size);
            try {
                points.add(measure(size, workload));
            } finally {
                if (workload instanceof AutoCloseable closeable) {
                    closeable.close();
                }
            }
        }
        return points;
    }

    private Point measure(final int size, final Workload workload) throws Exception {
        for (int i = 0; i < warmups; i++) {
            workload.run();
        }
        // What the smaller size left behind is not collected in the larger one's runs.
        System.gc();
        final long[] wall = new long[runs];
        final long[] allocated = new long[runs];
        final long[] cpu = new long[runs];
        for (int i = 0; i < runs; i++) {
            final Map<Long, Long> cpuBefore = threadCpu();
            final long allocatedBefore = THREADS.getTotalThreadAllocatedBytes();
            final long started = System.nanoTime();
            workload.run();
            wall[i] = System.nanoTime() - started;
            allocated[i] = settledTotal() - allocatedBefore;
            cpu[i] = cpuSince(cpuBefore);
        }
        final Path recording = directory.resolve(fileName(name) + "-" + size + ".jfr");
        final Profile profile = record(workload, recording);
        return new Point(
                size,
                median(wall),
                median(allocated),
                median(cpu),
                profile.gcPauseNanos() / recordedRuns,
                profile.topCpu(),
                profile.topAllocation(),
                recording);
    }

    /**
     * The bytes all threads allocated, read until two reads agree: a thread the run started and
     * joined is added to the total only as it exits, a moment after {@code join} returned, and was
     * seen missing from a read taken at once.
     */
    private static long settledTotal() throws InterruptedException {
        long total = THREADS.getTotalThreadAllocatedBytes();
        for (int i = 0; i < 20; i++) {
            Thread.sleep(1);
            final long again = THREADS.getTotalThreadAllocatedBytes();
            if (again == total) {
                return total;
            }
            total = again;
        }
        return total;
    }

    private static Map<Long, Long> threadCpu() {
        final long[] ids = THREADS.getAllThreadIds();
        final long[] times = THREADS.getThreadCpuTime(ids);
        final Map<Long, Long> cpu = new HashMap<>();
        for (int i = 0; i < ids.length; i++) {
            if (times[i] >= 0) {
                cpu.put(ids[i], times[i]);
            }
        }
        return cpu;
    }

    /** The CPU time each live thread spent since, a thread started meanwhile from its start. */
    private static long cpuSince(final Map<Long, Long> before) {
        long spent = 0;
        for (final Map.Entry<Long, Long> thread : threadCpu().entrySet()) {
            spent += thread.getValue() - before.getOrDefault(thread.getKey(), 0L);
        }
        return spent;
    }

    private record Profile(long gcPauseNanos, List<String> topCpu, List<String> topAllocation) {}

    private Profile record(final Workload workload, final Path file) throws Exception {
        final Configuration profile;
        try {
            profile = Configuration.getConfiguration("profile");
        } catch (IOException | ParseException ex) {
            throw new IllegalStateException("JFR's profile settings cannot be read", ex);
        }
        try (Recording recording = new Recording(profile)) {
            // A run takes milliseconds, so samples are taken more often than the profile does.
            recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(1));
            recording.enable("jdk.ObjectAllocationSample").with("throttle", "10000/s");
            recording.enable("jdk.GarbageCollection");
            // The recording is kept as a Build artifact: nothing of the environment, the system
            // properties or the command line goes into it, where a secret could stand.
            recording.disable("jdk.InitialEnvironmentVariable");
            recording.disable("jdk.InitialSystemProperty");
            recording.disable("jdk.InitialSecurityProperty");
            recording.disable("jdk.JVMInformation");
            recording.start();
            for (int i = 0; i < recordedRuns; i++) {
                workload.run();
            }
            recording.stop();
            recording.dump(file);
        }
        long pauses = 0;
        final Map<String, Long> cpu = new HashMap<>();
        final Map<String, Long> allocation = new HashMap<>();
        for (final RecordedEvent event : RecordingFile.readAllEvents(file)) {
            switch (event.getEventType().getName()) {
                case "jdk.GarbageCollection" ->
                        pauses += event.getDuration("sumOfPauses").toNanos();
                case "jdk.ExecutionSample" ->
                        cpu.merge(where(event.getStackTrace()), 1L, Long::sum);
                case "jdk.ObjectAllocationSample" ->
                        allocation.merge(
                                where(event.getStackTrace()), event.getLong("weight"), Long::sum);
                default -> {
                    // Only these three are read.
                }
            }
        }
        return new Profile(pauses, top(cpu, " samples"), top(allocation, " bytes"));
    }

    /**
     * The first frame outside the JDK, which names the chain's own code; the top frame where every
     * frame is the JDK's.
     */
    private static String where(final @Nullable RecordedStackTrace trace) {
        if (trace == null || trace.getFrames().isEmpty()) {
            return "(no stack)";
        }
        for (final RecordedFrame frame : trace.getFrames()) {
            final String type = frame.getMethod().getType().getName();
            if (!(type.startsWith("java.")
                    || type.startsWith("jdk.")
                    || type.startsWith("sun.")
                    || type.startsWith("com.sun."))) {
                return type + "." + frame.getMethod().getName();
            }
        }
        final RecordedFrame top = trace.getFrames().getFirst();
        return top.getMethod().getType().getName() + "." + top.getMethod().getName();
    }

    private static List<String> top(final Map<String, Long> counts, final String what) {
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(TOP)
                .map(entry -> entry.getKey() + " (" + entry.getValue() + what + ")")
                .toList();
    }

    private static long median(final long[] values) {
        final long[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    private static String fileName(final String name) {
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private String table(final List<Point> points, final List<String> broken) {
        final StringBuilder out = new StringBuilder();
        out.append("Growth of ").append(name).append(", by ").append(unit).append(":\n");
        out.append(
                String.format(
                        Locale.ROOT,
                        "| %8s | %10s | %13s | %12s | %10s | %12s |%n",
                        unit,
                        "wall ms",
                        "allocated MiB",
                        "bytes/" + unit,
                        "CPU ms",
                        "GC pause ms"));
        for (final Point point : points) {
            out.append(
                    String.format(
                            Locale.ROOT,
                            "| %8d | %10.1f | %13.1f | %12d | %10.1f | %12.2f |%n",
                            point.size(),
                            point.wallNanos() / 1e6,
                            point.allocatedBytes() / 1048576.0,
                            point.allocatedBytes() / point.size(),
                            point.cpuNanos() / 1e6,
                            point.gcPauseNanos() / 1e6));
        }
        final Point largest = points.getLast();
        out.append("At ").append(largest.size()).append(", most CPU samples:\n");
        largest.topCpu().forEach(each -> out.append("  ").append(each).append('\n'));
        out.append("At ").append(largest.size()).append(", most allocated:\n");
        largest.topAllocation().forEach(each -> out.append("  ").append(each).append('\n'));
        out.append("Recordings: ").append(directory.toAbsolutePath()).append('\n');
        out.append(
                broken.isEmpty() ? "Within the limits." : "Limits broken: " + broken.size() + ".");
        return out.toString();
    }

    /** Keeps the table beside the recordings, for a run whose log is not at hand. */
    private void keep(final String table) throws IOException {
        Files.writeString(
                directory.resolve(fileName(name) + ".txt"), table, StandardCharsets.UTF_8);
    }
}
