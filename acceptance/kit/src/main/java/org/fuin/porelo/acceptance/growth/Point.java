package org.fuin.porelo.acceptance.growth;

import java.nio.file.Path;
import java.util.List;

/**
 * What one size cost.
 *
 * @param size The size, in the check's unit.
 * @param wallNanos The median wall time of one run.
 * @param allocatedBytes The median bytes all threads allocated during one run.
 * @param cpuNanos The median CPU time the JVM's platform threads spent during one run.
 * @param gcPauseNanos The GC pauses of one run, from the recorded runs.
 * @param topCpu The methods with the most CPU samples in the recorded runs, most first.
 * @param topAllocation The methods that allocated the most in the recorded runs, most first.
 * @param recording The JFR recording of the recorded runs.
 */
public record Point(
        int size,
        long wallNanos,
        long allocatedBytes,
        long cpuNanos,
        long gcPauseNanos,
        List<String> topCpu,
        List<String> topAllocation,
        Path recording) {

    /** Copies the lists. */
    public Point {
        topCpu = List.copyOf(topCpu);
        topAllocation = List.copyOf(topAllocation);
    }
}
