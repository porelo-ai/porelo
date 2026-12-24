package org.fuin.porelo.core.process;

import java.net.URI;
import java.util.Map;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.wire.CollectorRule;
import org.jspecify.annotations.Nullable;

/** The telemetry library's own rule, so that Porelo hands on only what it would send to itself. */
public final class LibraryCollectorRule implements CollectorRule {

    /** For {@link java.util.ServiceLoader}. */
    public LibraryCollectorRule() {}

    @Override
    public @Nullable URI collector(final Map<String, String> settings) {
        return Telemetry.collector(settings);
    }
}
