package org.fuin.porelo.host;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** A time span as systemd prints one for a unit's property. */
final class SystemdSpan {
    private static final BigDecimal MICROSECOND = BigDecimal.valueOf(1_000);
    private static final BigDecimal SECOND = BigDecimal.valueOf(1_000_000_000);

    /** Each unit systemd prints, in nanoseconds; its year is 365.25 days and its month a 12th. */
    private static final Map<String, BigDecimal> UNITS =
            Map.of(
                    "us", MICROSECOND,
                    "ms", BigDecimal.valueOf(1_000_000),
                    "s", SECOND,
                    "min", SECOND.multiply(BigDecimal.valueOf(60)),
                    "h", SECOND.multiply(BigDecimal.valueOf(3_600)),
                    "d", SECOND.multiply(BigDecimal.valueOf(86_400)),
                    "w", SECOND.multiply(BigDecimal.valueOf(604_800)),
                    "month", SECOND.multiply(BigDecimal.valueOf(2_629_800)),
                    "y", SECOND.multiply(BigDecimal.valueOf(31_557_600)));

    /** The longest span taken for a length, a year; a longer one is as good as endless. */
    private static final BigDecimal LONGEST = SECOND.multiply(BigDecimal.valueOf(31_557_600));

    private static final Pattern PART = Pattern.compile("([0-9]{1,19}(?:\\.[0-9]{1,9})?)([a-z]+)");

    private SystemdSpan() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reads a span such as {@code 1min 30s}, or a bare number of microseconds.
     *
     * @param text What systemctl printed.
     * @return The span, or {@code null} for {@code infinity}, one of more than a year, an empty
     *     text and anything else that names no length.
     */
    static @Nullable Duration parse(String text) {
        final String span = text.strip();
        BigDecimal nanos = BigDecimal.ZERO;
        if (span.matches("[0-9]{1,19}")) {
            nanos = new BigDecimal(span).multiply(MICROSECOND);
        } else {
            for (String part : span.split(" +")) {
                final Matcher matcher = PART.matcher(part);
                final BigDecimal unit = matcher.matches() ? UNITS.get(matcher.group(2)) : null;
                if (unit == null) {
                    return null;
                }
                nanos = nanos.add(new BigDecimal(matcher.group(1)).multiply(unit));
            }
        }
        return nanos.compareTo(LONGEST) > 0
                ? null
                : Duration.ofNanos(nanos.setScale(0, RoundingMode.DOWN).longValueExact());
    }
}
