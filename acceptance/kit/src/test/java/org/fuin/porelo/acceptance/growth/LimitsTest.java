package org.fuin.porelo.acceptance.growth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

// Harm guarded: a quadratic step, or a chain that allocates past its budget, passes the check, and
// the next slow list reaches the person before any Build sees it.
class LimitsTest {

    private static Point point(final int size, final long nanos, final long bytes, final long cpu) {
        return new Point(size, nanos, bytes, cpu, 0, List.of(), List.of(), Path.of("x.jfr"));
    }

    @Test
    void aLinearChainIsWithinTheDefaults() {
        final List<Point> linear =
                List.of(
                        point(1000, 10, 1_000_000, 20),
                        point(2000, 21, 2_100_000, 41),
                        point(4000, 40, 4_000_000, 80));

        assertThat(Limits.linear().broken(linear, "item")).isEmpty();
    }

    @Test
    void aQuadraticStepIsRefusedInEachCostNamingWhatWasAllowedAndMeasured() {
        final List<Point> quadratic =
                List.of(point(1000, 10, 1_000_000, 20), point(2000, 40, 4_000_000, 80));

        assertThat(Limits.linear().broken(quadratic, "item"))
                .containsExactly(
                        "wall time from 1000 to 2000: allowed at most 3.00 times, measured 4.00 times",
                        "allocated bytes from 1000 to 2000: allowed at most 2.50 times, measured 4.00 times",
                        "CPU time from 1000 to 2000: allowed at most 3.00 times, measured 4.00 times");
    }

    @Test
    void aStepOfAnotherRatioIsAllowedTheFactorPerDoubling() {
        final Limits limits = new Limits(2.0, 2.0, 2.0, 0);

        assertThat(limits.broken(List.of(point(1000, 10, 10, 10), point(4000, 40, 40, 40)), "item"))
                .as("a quadrupling may cost four times at 2 per doubling")
                .isEmpty();
        assertThat(limits.broken(List.of(point(1000, 10, 10, 10), point(4000, 10, 41, 10)), "item"))
                .containsExactly(
                        "allocated bytes from 1000 to 4000: allowed at most 4.00 times, measured 4.10 times");
    }

    @Test
    void aBudgetPerUnitIsHeldAtEverySize() {
        final Limits limits = new Limits(3.0, 2.5, 3.0, 1000);

        assertThat(
                        limits.broken(
                                List.of(
                                        point(1000, 10, 900_000, 10),
                                        point(2000, 20, 2_002_000, 20)),
                                "item"))
                .containsExactly(
                        "allocated bytes per item at 2000: allowed at most 1000, measured 1001");
    }

    @Test
    void aFactorThatAllowsNoGrowthOrAnythingIsRefused() {
        assertThatThrownBy(() -> new Limits(0.9, 2.0, 2.0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limits(2.0, 16.0, 2.0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limits(2.0, 2.0, Double.NaN, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limits(2.0, 2.0, 2.0, -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Limits(2.0, Limits.UNCHECKED, 2.0, 0))
                .as("the exact cost is always checked")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anUncheckedTimeOrCpuIsLeftAloneButBytesAreNot() {
        final Limits limits = new Limits(Limits.UNCHECKED, 2.5, Limits.UNCHECKED, 0);

        assertThat(
                        limits.broken(
                                List.of(point(1000, 1, 1000, 0), point(2000, 30, 4000, 10)),
                                "item"))
                .containsExactly(
                        "allocated bytes from 1000 to 2000: allowed at most 2.50 times, measured 4.00 times");
    }
}
