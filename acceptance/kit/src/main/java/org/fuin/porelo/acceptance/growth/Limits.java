package org.fuin.porelo.acceptance.growth;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.ToLongFunction;

/**
 * What a growth check allows: for each step to a larger size, at most a factor of the smaller
 * size's cost, and optionally at most a number of allocated bytes per unit of size.
 *
 * <p>A factor is stated for a doubling. A step of another ratio is allowed the factor raised to the
 * power of the ratio's binary logarithm, so 2.5 for a doubling allows 6.25 for a quadrupling. A
 * linear cost doubles; a quadratic one quadruples, which any factor below 4 refuses.
 *
 * <p>A factor of {@link #UNCHECKED} leaves that cost unchecked, for a chain too short for its time
 * to say anything; the allocated bytes, which are exact, are always checked.
 *
 * @param timeFactor Wall time, for a doubling, or {@link #UNCHECKED}.
 * @param allocationFactor Allocated bytes, for a doubling.
 * @param cpuFactor CPU time, for a doubling, or {@link #UNCHECKED}.
 * @param allocationPerUnit Allocated bytes per unit of size at any size, or {@code 0} for no
 *     budget.
 */
public record Limits(
        double timeFactor, double allocationFactor, double cpuFactor, long allocationPerUnit) {

    /** A factor that leaves wall time or CPU time unchecked. */
    public static final double UNCHECKED = 0;

    /** Refuses a factor that allows no growth at all, or allows anything. */
    public Limits {
        factor(timeFactor, true);
        factor(allocationFactor, false);
        factor(cpuFactor, true);
        if (allocationPerUnit < 0) {
            throw new IllegalArgumentException("A budget of no bytes: " + allocationPerUnit);
        }
    }

    private static void factor(final double factor, final boolean uncheckable) {
        if (!(factor >= 1.0 && factor < 16.0) && !(uncheckable && factor == UNCHECKED)) {
            throw new IllegalArgumentException("A factor from 1 to below 16: " + factor);
        }
    }

    /** Defaults that refuse a quadratic step: 2.5 for bytes, 3 for time and CPU. */
    public static Limits linear() {
        return new Limits(3.0, 2.5, 3.0, 0);
    }

    /**
     * What the points break.
     *
     * @param points The sizes measured, smallest first.
     * @param unit What the size counts, for the messages.
     * @return One line per broken limit, saying what was allowed and what was measured.
     */
    public List<String> broken(final List<Point> points, final String unit) {
        final List<String> broken = new ArrayList<>();
        for (int i = 1; i < points.size(); i++) {
            final Point smaller = points.get(i - 1);
            final Point larger = points.get(i);
            step(broken, smaller, larger, "wall time", timeFactor, Point::wallNanos);
            step(
                    broken,
                    smaller,
                    larger,
                    "allocated bytes",
                    allocationFactor,
                    Point::allocatedBytes);
            step(broken, smaller, larger, "CPU time", cpuFactor, Point::cpuNanos);
        }
        if (allocationPerUnit > 0) {
            for (final Point point : points) {
                final long perUnit = point.allocatedBytes() / Math.max(1, point.size());
                if (perUnit > allocationPerUnit) {
                    broken.add(
                            String.format(
                                    Locale.ROOT,
                                    "allocated bytes per %s at %d: allowed at most %d, measured %d",
                                    unit,
                                    point.size(),
                                    allocationPerUnit,
                                    perUnit));
                }
            }
        }
        return broken;
    }

    private static void step(
            final List<String> broken,
            final Point smaller,
            final Point larger,
            final String what,
            final double factor,
            final ToLongFunction<Point> cost) {
        if (factor == UNCHECKED) {
            return;
        }
        final double ratio = (double) larger.size() / smaller.size();
        final double allowed = Math.pow(factor, Math.log(ratio) / Math.log(2));
        final double measured =
                (double) cost.applyAsLong(larger) / Math.max(1, cost.applyAsLong(smaller));
        if (measured > allowed) {
            broken.add(
                    String.format(
                            Locale.ROOT,
                            "%s from %d to %d: allowed at most %.2f times, measured %.2f times",
                            what,
                            smaller.size(),
                            larger.size(),
                            allowed,
                            measured));
        }
    }
}
