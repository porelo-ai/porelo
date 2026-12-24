package org.fuin.porelo.wire;

import java.net.URI;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Judges the telemetry settings a program was given before it hands them to one it starts. The
 * program's telemetry library knows the rule, and the modules that start adapters know no such
 * library, so the program brings it, found by {@link java.util.ServiceLoader}.
 */
@FunctionalInterface
public interface CollectorRule {

    /**
     * Returns the address the settings lead to.
     *
     * @param settings The settings, by the names of their variables.
     * @return The address, or {@code null} when telemetry is off or the address is refused, since
     *     it may hold a key.
     */
    @Nullable URI collector(Map<String, String> settings);
}
